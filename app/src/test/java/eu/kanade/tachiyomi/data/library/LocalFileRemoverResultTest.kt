package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import eu.kanade.tachiyomi.data.library.Presence

/**
 * P1-4 回归测试：**"找不到文件"绝不等于"删除成功"**。
 *
 * ## 复现的历史缺陷
 *
 * `LocalFileRemover.deleteEntryWithinLibraryDir` 旧实现里有两处：
 * ```kotlin
 * val next   = parent.findFile(seg) ?: return Result.Deleted   // 上层目录"找不到" → 声称删成功
 * val target = parent.findFile(name) ?: return Result.Deleted  // 目标"找不到"    → 声称删成功
 * ```
 * 而调用方把 `Deleted` 一律当成功，紧接着 `deleteNovel` / `favorite = false`。
 * 于是当**库根暂时不可读**、**文件被改名**、**SAF 授权失效**时：
 * 文件还在磁盘上，书与阅读进度却已经被清掉（不可恢复）。
 *
 * ## 现在的不变量
 *
 * 1. 只有 `delete()` 真的成功，或**复核确认**目标已不存在，才允许清数据库；
 * 2. "父目录列不出来"（授权失效/IO 错误）必须是 `Failed`，绝不能是 `Deleted`/`AlreadyAbsent`；
 * 3. `delete()` 返回 false 时**必须复核**，仍未确认 → `Failed`；
 * 4. `Refused`/`Failed` 的 `isAbsent` 恒为 false，调用方无法误用。
 *
 * 被测对象是生产代码里的纯判定函数 [LocalFileRemover.decideOutcome]（`internal`），
 * 真实的 `UniFile` / SAF 行为由调用点按 [LocalFileRemover.Presence] 归类后传入，
 * 因此本测试不需要设备即可覆盖全部组合——包括模拟器复现不出来的 SAF 授权失效分支。
 */
class LocalFileRemoverResultTest {

    private fun decide(
        before: Presence,
        deleteResult: Boolean?,
        after: Presence? = null,
    ) = LocalFileRemover.decideOutcome(before, deleteResult, after)

    // --- 正常删除 ---------------------------------------------------------------------

    @Test
    fun `successful delete is Deleted`() {
        decide(Presence.PRESENT, deleteResult = true) shouldBe
            LocalFileRemover.Result.Deleted
    }

    // --- 文件原本不存在 ---------------------------------------------------------------

    @Test
    fun `absent target without a delete attempt is AlreadyAbsent not Deleted`() {
        // 这是本问题的第二种表现：把"目标不存在"合并进"删除成功"，用户与日志都无法区分。
        decide(Presence.ABSENT, deleteResult = null) shouldBe
            LocalFileRemover.Result.AlreadyAbsent
    }

    @Test
    fun `delete returning false on an already gone target resolves to AlreadyAbsent`() {
        // 部分 provider 对已不存在的条目也返回 false；复核确认没了才算达成目标状态。
        decide(
            before = Presence.PRESENT,
            deleteResult = false,
            after = Presence.ABSENT,
        ) shouldBe LocalFileRemover.Result.AlreadyAbsent
    }

    // --- 无法确认（P1-4 数据丢失的直接来源）-------------------------------------------

    @Test
    fun `unreadable parent without a delete attempt is Failed and never AlreadyAbsent`() {
        // 父目录暂时不可访问（SAF 授权失效 / IO 错误）：目标是否存在未知。
        val result = decide(Presence.UNREADABLE, deleteResult = null)
        (result is LocalFileRemover.Result.Failed) shouldBe true
        result.isAbsent shouldBe false
    }

    @Test
    fun `delete returning false while the target is still there is Failed`() {
        val result = decide(
            before = Presence.PRESENT,
            deleteResult = false,
            after = Presence.PRESENT,
        )
        (result is LocalFileRemover.Result.Failed) shouldBe true
        result.isAbsent shouldBe false
    }

    @Test
    fun `delete returning false without verification is Failed`() {
        // 没有复核就绝不能声称成功（旧实现的另一种等价错误）。
        val result = decide(Presence.PRESENT, deleteResult = false, after = null)
        (result is LocalFileRemover.Result.Failed) shouldBe true
        result.isAbsent shouldBe false
    }

    @Test
    fun `delete returning false when recheck is unreadable is Failed`() {
        val result = decide(
            before = Presence.PRESENT,
            deleteResult = false,
            after = Presence.UNREADABLE,
        )
        (result is LocalFileRemover.Result.Failed) shouldBe true
        result.isAbsent shouldBe false
    }

    @Test
    fun `delete throwing is Failed`() {
        // 异常被调用方吞成 deleteResult = null，但 before 已知存在 → 不能算成功。
        val result = decide(Presence.PRESENT, deleteResult = null)
        (result is LocalFileRemover.Result.Failed) shouldBe true
        result.isAbsent shouldBe false
    }

    @Test
    fun `deleting something that was never confirmed present is Failed`() {
        // 防御：没有"确认存在"的删除，无法证明删掉的是这本书自己的文件。
        val result = decide(Presence.ABSENT, deleteResult = true)
        (result is LocalFileRemover.Result.Failed) shouldBe true
    }

    // --- isAbsent 的语义边界 -----------------------------------------------------------

    @Test
    fun `only Deleted and AlreadyAbsent allow database cleanup`() {
        LocalFileRemover.Result.Deleted.isAbsent shouldBe true
        LocalFileRemover.Result.AlreadyAbsent.isAbsent shouldBe true

        // 这两类都必须阻止调用方清数据库与阅读进度。
        LocalFileRemover.Result.Failed("boom").isAbsent shouldBe false
        LocalFileRemover.Result.Refused("outside library").isAbsent shouldBe false
    }

    @Test
    fun `every decision for an unreadable directory keeps the record`() {
        // 穷举：只要"查不了"参与判定，结果就绝不能允许清库。
        val cases = listOf(
            decide(Presence.UNREADABLE, null),
            decide(Presence.PRESENT, false, Presence.UNREADABLE),
        )
        cases.forEach { it.isAbsent shouldBe false }
    }

    // --- 重复操作的幂等语义 -----------------------------------------------------------

    @Test
    fun `deleting the same entry twice degrades from Deleted to AlreadyAbsent`() {
        // 第一次真正删除，第二次连父目录都枚举不到该条目 → AlreadyAbsent。
        // 两者都允许清库，但语义必须可区分（这正是拆开两个结果的目的）。
        decide(Presence.PRESENT, deleteResult = true) shouldBe
            LocalFileRemover.Result.Deleted
        decide(Presence.ABSENT, deleteResult = null) shouldBe
            LocalFileRemover.Result.AlreadyAbsent
    }
}
