package eu.kanade.tachiyomi.data.remotemanga

import eu.kanade.tachiyomi.data.remotemanga.RemoteComicRecoveryPolicy.RecoveryStep
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * 404 受控恢复策略测试（P1/P2/P3 的核心逻辑）。
 *
 * 覆盖任务书里要求的场景：
 *  - 首次取页 404 成功恢复会话（ReopenSession）；
 *  - 连续两次 404 后刷新书库索引（RefreshLibrary）；
 *  - 目标页超出最新 numpages（PageOutOfRange，停止重试）；
 *  - 恢复预算耗尽后停止（GiveUp），**不允许无限重试**；
 *  - 按 UUID 解析 libraryId，UUID 不存在时报 Gone（**不允许按名称兜底**）。
 */
class RemoteComicRecoveryPolicyTest {

    @Test
    fun `first 404 asks for one controlled session reopen`() {
        val policy = RemoteComicRecoveryPolicy()
        policy.onNotFound(3) shouldBe RecoveryStep.ReopenSession
    }

    @Test
    fun `second consecutive 404 refreshes the library index`() {
        val policy = RemoteComicRecoveryPolicy()
        policy.onNotFound(3) shouldBe RecoveryStep.ReopenSession
        policy.onNotFound(3) shouldBe RecoveryStep.RefreshLibrary
    }

    @Test
    fun `third 404 gives up instead of retrying forever`() {
        val policy = RemoteComicRecoveryPolicy()
        policy.onNotFound(3) shouldBe RecoveryStep.ReopenSession
        policy.onNotFound(3) shouldBe RecoveryStep.RefreshLibrary
        policy.onNotFound(3) shouldBe RecoveryStep.GiveUp
        // 预算耗尽后依然是 GiveUp：绝不回到可重试分支（禁止无限循环）。
        policy.onNotFound(3) shouldBe RecoveryStep.GiveUp
        policy.onNotFound(3) shouldBe RecoveryStep.GiveUp
    }

    @Test
    fun `page beyond latest numpages stops immediately without retry`() {
        // 重开漫画后页数变少（例如文件被替换）：目标页已不可能存在。
        val policy = RemoteComicRecoveryPolicy()
        policy.onOpened(10)
        policy.onNotFound(12) shouldBe RecoveryStep.PageOutOfRange(12, 10)
    }

    @Test
    fun `latest numpages is authoritative over stale cached value`() {
        // 先记录旧的 30 页，重开后服务端返回 5 页 → 以 5 为准。
        val policy = RemoteComicRecoveryPolicy()
        policy.onOpened(30)
        policy.onOpened(5)
        policy.latestNumPages shouldBe 5
        policy.onNotFound(7) shouldBe RecoveryStep.PageOutOfRange(7, 5)
    }

    @Test
    fun `numPages zero does not trigger a false out-of-range`() {
        // 页数未知（0）时不能把任何页判成越界，否则会把可恢复情况误报成"页不存在"。
        val policy = RemoteComicRecoveryPolicy()
        policy.onOpened(0)
        policy.onNotFound(200) shouldBe RecoveryStep.ReopenSession
    }

    @Test
    fun `success resets the recovery budget`() {
        val policy = RemoteComicRecoveryPolicy()
        policy.onNotFound(1) shouldBe RecoveryStep.ReopenSession
        policy.onNotFound(1) shouldBe RecoveryStep.RefreshLibrary
        policy.onSuccess()
        // 新一轮 404 重新从"重开会话"开始（预算按连续 404 语义）。
        policy.onNotFound(1) shouldBe RecoveryStep.ReopenSession
    }

    @Test
    fun `library gone is reported as an explicit step`() {
        val policy = RemoteComicRecoveryPolicy()
        policy.onLibraryGone() shouldBe RecoveryStep.LibraryGone
    }

    @Test
    fun `reopen and library refresh budgets are each bounded`() {
        val policy = RemoteComicRecoveryPolicy()
        var reopens = 0
        var refreshes = 0
        repeat(20) {
            when (policy.onNotFound(2)) {
                RecoveryStep.ReopenSession -> reopens++
                RecoveryStep.RefreshLibrary -> refreshes++
                else -> Unit
            }
        }
        reopens shouldBe RemoteComicRecoveryPolicy.MAX_REOPEN_ATTEMPTS
        refreshes shouldBe RemoteComicRecoveryPolicy.MAX_LIBRARY_REFRESHES
    }

    // ---- 按 UUID 解析 libraryId（P3） ----

    @Test
    fun `resolves library id by uuid even when the id changed`() {
        // 服务端库被重建：uuid 不变、id 从 3 变成 7（真机实测过同类漂移）。
        val libs = listOf(
            RemoteLibrary(id = 7, name = "Y", uuid = "{61086024-aab6-4bd4-9463-27824e3aa177}"),
            RemoteLibrary(id = 4, name = "N", uuid = "{d683bb69-cafd-446f-921d-845dfc085421}"),
        )
        val result = resolveLibraryIdByUuid("{61086024-aab6-4bd4-9463-27824e3aa177}", libs)
        result.shouldBeInstanceOf<LibraryResolution.Resolved>().libraryId shouldBe 7
    }

    @Test
    fun `does not fall back to name matching when uuid is gone`() {
        // 多库环境下存在**同名**书库：UUID 不存在时必须返回 Gone，
        // 绝不能按 name="Y" 匹配到另一本库（会串库读错漫画）。
        val libs = listOf(
            RemoteLibrary(id = 9, name = "Y", uuid = "{different-uuid}"),
            RemoteLibrary(id = 10, name = "Y", uuid = "{another-different-uuid}"),
        )
        resolveLibraryIdByUuid("{61086024-aab6-4bd4-9463-27824e3aa177}", libs) shouldBe LibraryResolution.Gone
    }

    @Test
    fun `blank uuid is treated as gone instead of matching the first library`() {
        val libs = listOf(RemoteLibrary(id = 1, name = "Y", uuid = ""))
        resolveLibraryIdByUuid("", libs) shouldBe LibraryResolution.Gone
    }

    @Test
    fun `empty library list is gone`() {
        resolveLibraryIdByUuid("{uuid}", emptyList()) shouldBe LibraryResolution.Gone
    }
}
