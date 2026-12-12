package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * D-01 / C-01（P0，数据丢失）：**单本书扫描失败不得被当成"书被删除"**。
 *
 * ## 缺陷回顾
 *
 * 旧实现三处把"读不到"与"读到空"合并：
 *  - `listFilesSafely()` 吞异常返回 `emptyList()`；
 *  - `collectChapters()` 因此得到空章节列表；
 *  - 该书不进 snapshot → `synchronize()` 判定它"已从磁盘删除" → `deleteNovel()`
 *    → `novel_chapters` 通过 `ON DELETE CASCADE` 一起消失（含已读/进度）。
 *
 * 而全库删除开关 `deletionAllowed()` 只要求"快照非空"，也就是说**只要库里还有别的书**，
 * 这本书就会被删干净。这正是本测试要钉死的第二件事：全库非空不是"可以删这本书"的证据。
 *
 * ## 本测试锁定的契约
 *
 * 1. `mayDeleteRecord` 必须同时满足三个**互相独立**的条件（全库开关 + 本轮扫描完整 +
 *    这本书本轮有证据）；
 * 2. 任意一个条件不满足 → 保留记录；
 * 3. 三个都满足 → 仍然允许删除（**不能**为了安全把正常删除永久禁掉）。
 */
class NovelScanDeletionEvidenceTest {

    // ------------------------------------------------ 逐书证据（D-01 核心）

    @Test
    fun `unverified book is never deleted even when the library scan allows deletion`() {
        // 典型故障现场：库里 50 本书，49 本正常，第 50 本的目录这次 SAF 读不到。
        // 全库开关 = 允许删除；这本书 = 没有证据。结果必须是"保留"。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = true,
            scanComplete = true,
            allowDeletion = true,
        ) shouldBe false
    }

    @Test
    fun `incomplete scan never deletes anything`() {
        // 顶层 novel/ 都枚举失败：整轮没有任何证据，一本都不能删。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = false,
            scanComplete = false,
            allowDeletion = true,
        ) shouldBe false
    }

    @Test
    fun `library level deletion switch still gates every record`() {
        // root 刚切换 / 删除暂停 / 空快照 → 即使这本书有证据也不能删。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = false,
            scanComplete = true,
            allowDeletion = false,
        ) shouldBe false
    }

    @Test
    fun `verified book is still deleted so normal removal keeps working`() {
        // 反向保护：不能"为了安全"把真实删除也禁掉。
        // 用户删掉了这本书的目录、本轮成功枚举了库 → 必须删。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = false,
            scanComplete = true,
            allowDeletion = true,
        ) shouldBe true
    }

    // ------------------------------------------------ 全库级开关（原有语义不变）

    @Test
    fun `library level gate keeps existing behaviour`() {
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 3, paused = false) shouldBe true
        NovelLibraryScanner.deletionAllowed(rootChanged = true, snapshotSize = 3, paused = false) shouldBe false
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 3, paused = true) shouldBe false
        NovelLibraryScanner.deletionAllowed(rootChanged = false, snapshotSize = 0, paused = false) shouldBe false
    }

    /**
     * 审计报告 D-01 的原话是"保护条件 `deletionAllowed` 只要求全库快照非空"。
     *
     * 这条测试把它翻译成可执行的断言：**全库非空 + 无 root 切换 + 未暂停** 依然不能让
     * 一本"本轮没读到"的书通过。也就是说修复不能只靠 `deletionAllowed`。
     */
    @Test
    fun `non-empty library alone is not evidence that this book was deleted`() {
        val libraryAllowsDeletion = NovelLibraryScanner.deletionAllowed(
            rootChanged = false,
            snapshotSize = 49, // 库里还有 49 本书
            paused = false,
        )
        libraryAllowsDeletion shouldBe true // 全库层面确实"允许删除"

        // 但那本书自己没有证据 → 仍然不能删。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = true,
            scanComplete = true,
            allowDeletion = libraryAllowsDeletion,
        ) shouldBe false

        // 对照：同一轮里另一本**成功枚举**且确实消失的书，正常删除。
        NovelLibraryScanner.mayDeleteRecord(
            pathUnverified = false,
            scanComplete = true,
            allowDeletion = libraryAllowsDeletion,
        ) shouldBe true
    }
}
