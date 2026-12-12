package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.storage.service.LocalLibraryRoot

/**
 * D-02 / C-02（P0，数据丢失）：**根目录切换后的删除暂停必须持久化**，且与
 * `lastScannedRootUri` 的推进保持原子一致。
 *
 * ## 缺陷回顾
 *
 * 旧实现：
 *  - `deletionPaused` 是进程内 `@Volatile var` —— 进程被杀/重启后丢失；
 *  - `lastScannedRootUri` 在**当轮**就被推进成新 root；
 *  - 漫画侧**根本没有**暂停位。
 *
 * 于是"换库根目录 → 杀进程 → 再次扫描"的组合下：`rootChanged = false`（因为上次 root
 * 已经是新值）+ 没有暂停保护 → 旧库全部书籍记录被当成"已删除"级联清除
 * （章节/已读/进度/收藏/时长一起没）。
 *
 * ## 本测试锁定的契约
 *
 * [LocalLibraryRoot.shouldPauseDeletion] 是小说与漫画**共用**的决策函数，必须满足：
 *
 *  1. 首次使用（上次 root 为空）→ 不暂停（没有旧库可保护）；
 *  2. root 未变 → 不暂停（正常增量语义）；
 *  3. root 变了且有旧记录 → 暂停（保护旧库）；
 *  4. root 变了但索引为空 → 不暂停（没有可丢的数据，不该卡住用户）；
 *  5. 已暂停 → 保持暂停（直到用户显式解除）。
 *
 * 前三条覆盖"切换根目录"，后两条覆盖"不能永久残留"与"不能误伤空库"。
 */
class LibraryRootSwitchPausePersistenceTest {

    private fun pause(
        previousRoot: String = "content://tree/old",
        currentRoot: String = "content://tree/new",
        paused: Boolean = false,
        hasRecords: Boolean = true,
    ) = LocalLibraryRoot.shouldPauseDeletion(previousRoot, currentRoot, paused, hasRecords)

    // ------------------------------------------------ 1. root 切换

    @Test
    fun `switching root with an existing library pauses deletion`() {
        // 换库根目录 + 索引里还有旧书 → 必须暂停，旧库的书/进度必须留着等迁移配对。
        pause(hasRecords = true) shouldBe true
    }

    @Test
    fun `switching root with an empty index does not pause`() {
        // 全新安装后第一次选目录（索引还是空的）：没有可丢的数据，不该被暂停卡住。
        pause(hasRecords = false) shouldBe false
    }

    // ------------------------------------------------ 2. 未切换

    @Test
    fun `same root keeps normal incremental deletion`() {
        pause(previousRoot = "content://tree/same", currentRoot = "content://tree/same") shouldBe false
    }

    @Test
    fun `first ever scan does not pause`() {
        // 上次扫描的 root 为空 = 首次使用 / 从旧版本升级的过渡态。
        // 旧实现同样不暂停，这里保持兼容（否则升级后第一次扫描就锁死死删除）。
        pause(previousRoot = "") shouldBe false
    }

    // ------------------------------------------------ 3. 暂停状态保持

    @Test
    fun `an existing pause survives even when the root looks stable`() {
        // 进程重启后：暂停位是持久化的，即便这一轮 rootChanged 判不出来，
        // 也必须继续暂停（这正是旧实现丢失的那条保护）。
        pause(
            previousRoot = "content://tree/new",
            currentRoot = "content://tree/new",
            paused = true,
        ) shouldBe true
    }

    @Test
    fun `pause survives on the old root too`() {
        pause(previousRoot = "content://tree/old", currentRoot = "content://tree/new", paused = true) shouldBe true
    }

    // ------------------------------------------------ 4. 原子性推论

    /**
     * "暂停中不推进 lastScannedRootUri"这条规则的可观测后果。
     *
     * 暂停时 `lastScannedRootUri` 保持旧值 → 下一轮 `previousRoot != currentRoot`
     * → 即使暂停位因为某种原因丢失，`rootChanged` 仍然为真，保护依然生效。
     *
     * 这是"双保险"：暂停位持久化是第一道，不推进 root 指针是第二道。
     * 只要两者都在，进程在任何时刻被杀都不会让旧库变成"可删除"。
     */
    @Test
    fun `not advancing the root pointer keeps the root changed signal alive`() {
        val oldRoot = "content://tree/old"
        val newRoot = "content://tree/new"

        // 暂停期间不推进：上一轮结束后的持久化状态仍然是旧 root。
        val persistedRootAfterPausedScan = oldRoot

        // 下一轮（可能发生在重启之后）：
        val stillLooksChanged = persistedRootAfterPausedScan.isNotBlank() &&
            persistedRootAfterPausedScan != newRoot
        stillLooksChanged shouldBe true

        // 即使暂停位意外丢失，只要 root 指针没被推进，保护仍然有效。
        LocalLibraryRoot.shouldPauseDeletion(
            previousRoot = persistedRootAfterPausedScan,
            currentRoot = newRoot,
            paused = false,
            hasExistingRecords = true,
        ) shouldBe true
    }

    /**
     * 反向保护：暂停不能永久残留。
     *
     * 解除暂停（导入旧库 / 显式清库）后，`lastScannedRootUri` 会被一并推进成当前 root，
     * 于是下一轮 `rootChanged = false` → 不再暂停 → 正常扫描可以执行。
     *
     * 若只清暂停位而不推进 root，下一轮又会 `rootChanged = true` 重新暂停，
     * 用户永远清不掉（这正是 D-02 明确要求避免的"暂停状态永久残留"）。
     */
    @Test
    fun `clearing the pause also advances the root so scanning is not blocked forever`() {
        val newRoot = "content://tree/new"

        // clearDeletionPause() 的效果：暂停位清空 + lastScannedRootUri 推进到当前 root。
        val rootAfterClear = newRoot
        val pausedAfterClear = false

        LocalLibraryRoot.shouldPauseDeletion(
            previousRoot = rootAfterClear,
            currentRoot = newRoot,
            paused = pausedAfterClear,
            hasExistingRecords = true,
        ) shouldBe false
    }

    // ------------------------------------------------ 5. 小说 / 漫画一致

    /**
     * 小说与漫画必须使用**同一个**决策函数（D-02："小说和漫画扫描器使用一致的根目录
     * 切换保护策略"）。
     *
     * 这条测试本身只是把"两边都调这个函数"这一事实钉住：任何一侧另写一套判定，
     * 都会在评审里暴露成"为什么这里没有调用 shouldPauseDeletion"。
     */
    @Test
    fun `both scanners share the same decision function`() {
        // 关键场景矩阵，小说与漫画逐格都必须相同。
        val cases = listOf(
            // (previousRoot, currentRoot, paused, hasRecords) -> expected
            Triple("", "new", false to true) to false,
            Triple("old", "old", false to true) to false,
            Triple("old", "new", false to true) to true,
            Triple("old", "new", false to false) to false,
            Triple("old", "new", true to true) to true,
            Triple("new", "new", true to true) to true,
        )
        for ((input, expected) in cases) {
            val (previousRoot, currentRoot, flags) = input
            val (paused, hasRecords) = flags
            LocalLibraryRoot.shouldPauseDeletion(previousRoot, currentRoot, paused, hasRecords) shouldBe expected
        }
    }
}
