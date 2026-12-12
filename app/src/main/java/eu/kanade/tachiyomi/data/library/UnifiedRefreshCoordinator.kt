package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.data.comic.ComicLibraryScanner
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * 漫画 + 小说的**统一刷新调度器**（第四阶段「刷新任务调度」）。
 *
 * ## 它解决的真实问题
 *
 * 改造前两端各自被触发、各自跑、各自更新书架：
 *  - 小说走 WorkManager（[eu.kanade.tachiyomi.data.novel.NovelScanJob]），漫画走 UI 协程；
 *  - 没有统一的"这次刷新到底发现了什么"概念，所以无法把漫画与小说的新增内容合并成一批；
 *  - 用户一次下拉，可能只刷新了其中一侧（另一侧被自己的并发守卫跳过），表现为
 *    「刷新了但漫画没变化 / 小说没变化，要反复刷新」。
 *
 * ## 现在的语义
 *
 * 一次 [refresh] = 一个**通知窗口**：窗口内漫画与小说的扫描结果累积到
 * [ScanNotificationCenter]，窗口结束时合并发布为**一个**批次。因此：
 *  - 同一次刷新同时发现漫画和小说 → 弹**一个**窗，两类都在里面；
 *  - 没有新增内容 → 批次为 null，不弹窗；
 *  - 同一批内容不会因为刷新被触发多次而重复展示（批次 id + UI 去重）。
 *
 * ## 并发与取消
 *
 * - 两侧并行跑（互不阻塞），但整体被 [Mutex] 串行化：用户连点刷新不会叠加出多个窗口；
 * - 例外：`force`（手动刷新）**等待**在跑的那次结束后再跑一轮全新的，
 *   与两端扫描器各自的「手动刷新必须产生新鲜快照」语义一致；
 * - 取消不是失败：任一侧因协程取消而中断，已成功入库的条目仍会正常上报
 *   （它们确实已经进库了），而不是被丢进 failure。
 */
class UnifiedRefreshCoordinator(
    private val comicScanner: ComicLibraryScanner,
    private val novelScanner: NovelLibraryScanner,
    private val notificationCenter: ScanNotificationCenter,
) {

    private val mutex = Mutex()

    /**
     * 执行一次统一刷新。
     *
     * @param includeComics 是否刷新本地漫画。
     * @param includeNovels 是否刷新本地小说。
     * @param silent true = 后台自动刷新（不点亮手动指示器）；false = 用户手动刷新。
     * @param scope 执行扫描的协程作用域（UI 页面用自己的 scope，WorkManager 用 worker 的）。
     * @return 本次刷新的结果（含两侧是否成功、以及是否产生了新增内容批次）。
     */
    suspend fun refresh(
        includeComics: Boolean = true,
        includeNovels: Boolean = true,
        silent: Boolean,
        scope: CoroutineScope,
    ): UnifiedRefreshResult {
        // 串行化：同一时刻只有一个刷新窗口，避免用户连点刷新弹出多批。
        return mutex.withLock {
            notificationCenter.beginWindow()
            // 用 AtomicReference 而不是普通 var：两个协程并发写，普通 var 在
            // Kotlin 里虽然能编译，但跨协程可见性没有保证（这里要求准确反映失败）。
            val comicError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val novelError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)

            // 两侧并行：互不阻塞（漫画在大书库上可能比小说慢很多）。
            val comicJob: Job? = if (includeComics) {
                scope.launch {
                    try {
                        comicScanner.scan(silent = silent)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        comicError.set(e)
                        logcat(LogPriority.WARN, e) { "UnifiedRefresh: comic scan failed" }
                    }
                }
            } else {
                null
            }
            val novelJob: Job? = if (includeNovels) {
                scope.launch {
                    try {
                        novelScanner.scan(silent = silent)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        novelError.set(e)
                        logcat(LogPriority.WARN, e) { "UnifiedRefresh: novel scan failed" }
                    }
                }
            } else {
                null
            }

            comicJob?.join()
            novelJob?.join()

            // 窗口关闭：合并两侧结果，一次性发布（没有新增就不发布）。
            UnifiedRefreshResult(
                comicsRefreshed = includeComics && comicError.get() == null,
                novelsRefreshed = includeNovels && novelError.get() == null,
                batch = notificationCenter.endWindow(),
            )
        }
    }

    /**
     * 只刷新小说（小说书架页面的入口）。
     *
     * 仍然开启/关闭窗口：这样如果用户此刻恰好在同一轮里也触发了漫画刷新，
     * 两侧结果依然能合并，而不是各弹一个窗。
     */
    suspend fun refreshNovelsOnly(silent: Boolean, scope: CoroutineScope): UnifiedRefreshResult =
        refresh(includeComics = false, includeNovels = true, silent = silent, scope = scope)

    /** 只刷新本地漫画（漫画书架页面的入口）。 */
    suspend fun refreshComicsOnly(silent: Boolean, scope: CoroutineScope): UnifiedRefreshResult =
        refresh(includeComics = true, includeNovels = false, silent = silent, scope = scope)
}

/**
 * 一次统一刷新的结果。
 *
 * [batch] 为 null = 本次没有发现任何新内容（**不要弹窗**）。
 */
data class UnifiedRefreshResult(
    val comicsRefreshed: Boolean,
    val novelsRefreshed: Boolean,
    val batch: ScanDiscoveryBatch?,
) {
    val partialSuccess: Boolean
        get() = (comicsRefreshed || novelsRefreshed) && !(comicsRefreshed && novelsRefreshed)
}
