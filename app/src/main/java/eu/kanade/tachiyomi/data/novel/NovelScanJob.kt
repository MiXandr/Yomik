package eu.kanade.tachiyomi.data.novel

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.util.system.workManager
import eu.kanade.tachiyomi.data.library.UnifiedRefreshCoordinator
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * P1-15：把"扫本地小说库"从 **ViewModel 生命周期**里移出来，交给 WorkManager。
 *
 * ## 修复的真实缺陷
 *
 * 旧实现是 `NovelLibraryViewModel.scan() { viewModelScope.launch { scanner.scan() } }`：
 *  - 用户下拉刷新后立刻切走页面/切后台（Viewport 销毁、ViewModel 清除）→ `viewModelScope`
 *    被取消 → 正在跑的**全库扫描被中途掐断**，DB 只写了一半的增量结果；
 *  - 扫描期间进程被系统回收，同样丢失进度，所有工作白做；
 *  - 重新进入书架时没有"是否已有扫描在跑"的跨页面认知，只能靠扫描器内部的
 *    `AtomicBoolean` 兜底（进程内有效，进程重建后无效）。
 *
 * 现在扫描作为一次性 WorkManager 任务执行：
 *  - **页面销毁不影响扫描**（WorkManager 拥有执行权，进程被杀后系统会重新调度）；
 *  - `ExistingWorkPolicy.KEEP` + 唯一任务名 → 同一时刻只有一次扫描，重复触发不会叠加；
 *  - 页面只 `collect` 扫描器状态（[NovelLibraryScanner.state]），不拥有任务生命周期。
 *
 * ## 为什么不用前台服务
 *
 * 小说库扫描只读目录元数据（TXT 不读正文，EPUB 封面有 size+mtime 缓存），本地库规模下
 * 远低于 WorkManager 非前台任务的 10 分钟执行上限；加前台通知会让"每次打开书架"都弹一条
 * 通知，属于明显的体验倒退。这里刻意**不**调用 `setForeground`。
 */
class NovelScanJob(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val coordinator = try {
            Injekt.get<UnifiedRefreshCoordinator>()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelScanJob: coordinator unavailable" }
            return Result.failure()
        }

        val silent = inputData.getBoolean(KEY_SILENT, true)
        // 手动刷新（下拉/工具栏）同时刷新本地漫画与小说：用户"刷新"的意图是整个阅读库，
        // 不是"只刷新我刚才所在的那一侧"。这样同一次刷新发现的漫画与小说会合并成
        // **一个**「发现新内容」批次（需求 6.1/6.2）。
        //
        // 静默自动扫描仍然**只扫小说**：
        //  - 漫画侧有自己的 `shouldAutoScan()` 限频（打开漫画书架时触发），
        //    在这里重复触发会绕过它的限频语义；
        //  - 自动扫描不应在用户背后弹窗。
        val includeComics = !silent
        return try {
            // 扫描器本身不会抛（失败写进 state），这里再加一层兜底：
            // Worker 抛异常会被 WorkManager 标记为失败并可能重试，但那会把
            // "文件暂时不可读"升级成"任务失败"，没有必要。
            //
            // `coroutineScope` 包住整个刷新：协调器内部用 scope.launch 并发跑两侧，
            // 作用域必须活到两侧都结束（`coroutineScope { this }` 当参数会在返回时
            // 立刻取消子任务，是错的写法）。
            kotlinx.coroutines.coroutineScope {
                coordinator.refresh(
                    includeComics = includeComics,
                    includeNovels = true,
                    silent = silent,
                    scope = this,
                )
            }
            Result.success()
        } catch (e: CancellationException) {
            // 系统取消（用户/任务被替换）不是错误，也不是可重试失败。
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelScanJob: scan failed" }
            Result.success()
        }
    }

    companion object {
        /** 唯一任务名：手动与自动扫描共用，保证"同一时刻只有一次全库扫描"。 */
        const val WORK_NAME = "NovelLibraryScan"

        private const val KEY_SILENT = "silent"

        /**
         * 入队一次扫描。
         *
         * @param silent true = 后台静默扫描（不点亮下拉指示器）；false = 用户手动刷新
         *   （扫描器会发布 `Scanning`，书架据此显示转圈）。
         * @return true 表示本次请求被接受（或已有等价任务在跑）；false 表示入队失败。
         */
        fun enqueue(
            context: Context,
            silent: Boolean,
            workManager: WorkManager = context.workManager,
        ): Boolean {
            val request = OneTimeWorkRequestBuilder<NovelScanJob>()
                .addTag(WORK_NAME)
                .setInputData(
                    androidx.work.workDataOf(KEY_SILENT to silent),
                )
                .build()
            return try {
                workManager.enqueueUniqueWork(WORK_NAME, workPolicyFor(silent), request)
                true
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "NovelScanJob: enqueue failed" }
                false
            }
        }

        /**
         * 两种策略的语义差异是"默认刷新必须可靠"的关键（用户实测：刷新要反复好几次才生效）：
         *  - 静默自动扫描用 KEEP：已有任务（排队或运行中）时不重复入队，直接复用——
         *    自动扫描本就该与在跑任务合并，不应重启别人的扫描；
         *  - 手动刷新用 REPLACE：取消在跑/排队的扫描并用**当前快照**重扫。旧实现手动也用
         *    KEEP，打开书架触发的静默自动扫描运行期间，用户的下拉刷新会被整体丢弃
         *    （无提示、无转圈、无扫描），而静默扫描的快照多半在用户放入新文件之前取好，
         *    结果"刷新了但没变化"，只能反复刷新。
         *
         * 提取成独立函数是为了让策略选择可以被契约测试锁定（见 NovelScanJobContractTest）。
         */
        internal fun workPolicyFor(silent: Boolean): ExistingWorkPolicy =
            if (silent) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE

        /** 当前是否有扫描任务在排队或运行（跨页面/跨进程重建都成立）。 */
        fun isRunning(workManager: WorkManager): Boolean {
            return try {
                workManager.getWorkInfosForUniqueWork(WORK_NAME).get().any {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED ||
                        it.state == WorkInfo.State.BLOCKED
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "NovelScanJob: could not read work state" }
                false
            }
        }

        /** 取消在跑的扫描（当前没有 UI 入口，保留给"停止扫描"与测试使用）。 */
        fun cancel(workManager: WorkManager) {
            workManager.cancelUniqueWork(WORK_NAME)
        }
    }
}
