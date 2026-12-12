package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P1-15 回归测试：小说扫描必须**在页面生命周期之外**仍能被执行/去重。
 *
 * ## 缺陷复现
 *
 * 旧实现：`NovelLibraryViewModel.scan() = viewModelScope.launch { scanner.scan() }`。
 * 用户下拉刷新后立刻切走页面 → ViewModel 被清除 → `viewModelScope` 取消 →
 * 正在跑的全库扫描被中途掐断（DB 只写了一半增量结果）。进程被杀同样丢失。
 *
 * ## 本测试能证明什么
 *
 * 纯 JVM 单测里无法启动 WorkManager（需要 `WorkManagerTestInitHelper`，属 instrumentation
 * 范畴），所以这里锁定的是**调度契约**：
 *  - 只有一个唯一任务名（手动/自动共用），因此并发去重（自动 KEEP / 手动 REPLACE）能真正生效；
 *  - 入队参数编码正确（silent 决定是否点亮下拉指示器）；
 *  - worker 的类名稳定（ProGuard/R8 下 WorkManager 靠类名反射实例化）。
 *
 * 真正的"页面销毁后仍继续"由 `WorkManager` 的语义保证，并在模拟器上做了行为验证
 * （见 `P1-BATCH3-FIX-REPORT` 的验证章节）。
 */
class NovelScanJobContractTest {

    @Test
    fun `manual and automatic scans share one unique work name`() {
        // 共用唯一任务名是并发去重的前提：自动扫描与在跑任务合并，手动 REPLACE 在跑任务。
        NovelScanJob.WORK_NAME shouldBe "NovelLibraryScan"
    }

    @Test
    fun `manual refresh must REPLACE while auto scan keeps`() {
        // 手动刷新绝不静默丢弃：打开书架的静默自动扫描运行期间，KEEP 会把用户的下拉刷新
        // 整体吞掉（无提示、无扫描、快照还可能是旧的）——"要反复刷新才看到新书"的直接根因。
        // 自动扫描保持 KEEP（与在跑任务合并，不重启别人的扫描）。
        NovelScanJob.workPolicyFor(silent = false) shouldBe androidx.work.ExistingWorkPolicy.REPLACE
        NovelScanJob.workPolicyFor(silent = true) shouldBe androidx.work.ExistingWorkPolicy.KEEP
    }

    @Test
    fun `worker class name is stable for reflection-based instantiation`() {
        // AndroidX WorkManager 用 Class.forName(workerClassName) 实例化 Worker；
        // 类名被混淆/改名会导致任务永远失败。app 的 proguard 规则保留了
        // eu.kanade.** ，这里把这条依赖显式锁住。
        NovelScanJob::class.java.name shouldBe "eu.kanade.tachiyomi.data.novel.NovelScanJob"
    }

    @Test
    fun `scan summary distinguishes an empty scan from a failed one`() {
        // 调度层要把"扫了但没书"与"扫描失败"分开，不能都当成空结果吞掉。
        val empty = ScanSummary.empty()
        empty.totalNovels shouldBe 0
        empty.addedNovels shouldBe 0
        empty.removedNovels shouldBe 0

        // 扫描失败时扫描器把 state 置 Error（而不是伪造一个空 summary），
        // 这一点由 NovelLibraryState.Error 表达；两者必须是不同的值。
        org.junit.jupiter.api.Assertions.assertNotEquals(
            NovelLibraryState.Error,
            NovelLibraryState.Idle(),
        )
    }

    @Test
    fun `auto scan interval is positive so policy is meaningful`() {
        // 自动扫描的频率下限：0 或负数会让"每次进入书架都全库扫描"重新出现。
        (NovelLibraryScanner.AUTO_SCAN_INTERVAL_MS > 0) shouldBe true
    }
}
