package eu.kanade.tachiyomi.data.remotemanga

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 电脑漫画**页面请求并发闸门** —— 真正作用在网络请求层，而不是某个预取入口。
 *
 * 为什么需要它：电脑端服务端单页解压有 IO 互斥（`common/comic.cpp` 的 `m_ioMutex`），
 * 并发取页只会让后面的页在服务端排队，表现为"手机加载特别慢"。修复前客户端**完全没有**
 * 并发限制：
 *  - Pager 的 `offscreenPageLimit=1` → 当前页 ±1 约 3 个 holder 同时取页；
 *  - 条漫 `LazyColumn` 可见页数量随屏幕高度变化；
 *  - `ReaderViewModel.preload()` 预载**邻章**（另一本漫画）时是另一套 loader 并行取页；
 *  - 距末 5 页时还会再次 `requestPreloadChapter`。
 * 真实并发可达 7+。因此闸门必须放在 [YacReaderApi.getPageBytes] 的调用点（本类），
 * 让所有取页入口（可见页、预取、邻章预载、重试）共用同一组配额。
 *
 * 设计要点（对应任务 P4）：
 *  1. **总并发硬上限 [MAX_CONCURRENT]**；
 *  2. **低优先级最多占 [MAX_LOW_PRIORITY] 个槽位** → 永远为可见页保留至少 1 个槽位，
 *     远处预取不可能把当前页饿死（"不允许预取队列阻塞当前可见页面加载"）；
 *  3. **单飞去重**：同一 `(comicKey, page)` 的并发请求共享同一次网络调用，
 *     避免重复请求同一页（Pager 抖动 / 重试与预取撞车）；
 *  4. **可取消**：等待许可期间协程被取消即退出排队（快速滚动丢弃不再需要的任务）；
 *  5. **结果不被过期任务污染**：调用方（loader）负责会话代次校验，本类只管配额与去重。
 *
 * 注意：配额统计的是**真实并发网络请求数**，`maxObservedConcurrency` 供日志与单测断言。
 */
class RemotePageRequestGate(
    private val maxConcurrent: Int = MAX_CONCURRENT,
    private val maxLowPriority: Int = MAX_LOW_PRIORITY,
) {

    /** 页面请求优先级。[VISIBLE] 是用户正在看的页，[PREFETCH] 是预取/邻章预载。 */
    enum class Priority {
        VISIBLE,
        PREFETCH,
    }

    /** 全量配额（可见页 + 预取合计）。 */
    private val totalSlots = Semaphore(maxConcurrent)

    /** 预取专用配额：低于总量，为可见页保留余量。 */
    private val prefetchSlots = Semaphore(maxLowPriority)

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<RemotePageResult>>()

    private val running = AtomicInteger(0)

    /** 观测到的最大并发数（仅统计真正进入网络阶段的请求），供日志/诊断/单测。 */
    private val observedMax = AtomicInteger(0)

    /** 当前正在执行网络请求的数量。 */
    val inFlightCount: Int get() = running.get()

    /** 进程内观测到的最大并发（诊断用）。 */
    val maxObservedConcurrency: Int get() = observedMax.get()

    /**
     * 在并发配额内执行一次取页。
     *
     * @param comicKey 请求所属漫画身份（含 server/library/comic），用于去重与日志；
     * @param page 0-based 页号；
     * @param priority 可见页优先；
     * @param block 真正的网络请求（必须可取消）。
     */
    suspend fun <T : RemotePageResult> fetch(
        comicKey: String,
        page: Int,
        priority: Priority,
        block: suspend () -> T,
    ): RemotePageResult {
        val key = "$comicKey#$page"

        // 单飞：已有同页请求在飞 → 直接复用其结果（不产生第二个网络请求）。
        val mine = CompletableDeferred<RemotePageResult>()
        val existing = inFlight.putIfAbsent(key, mine)
        if (existing != null) {
            logcat(LogPriority.DEBUG) { "Remote gate: page $page joined in-flight request (comic=$comicKey)" }
            return existing.await()
        }

        try {
            acquire(priority)
            running.incrementAndGet()
            observedMax.updateAndGet { current -> maxOf(current, running.get()) }
            val result = try {
                block()
            } finally {
                running.decrementAndGet()
                release(priority)
            }
            mine.complete(result)
            return result
        } catch (e: CancellationException) {
            // 等待许可/执行中被取消：唤醒 joiner，让它们各自重试（而不是永久挂住）。
            mine.cancel(e)
            throw e
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(key, mine)
        }
    }

    /**
     * 获取配额。
     *
     * 先拿"预取专用配额"再拿"总配额"的顺序只对预取有意义：可见页直接拿总配额，
     * 因此即便预取已占满自己的额度，可见页仍有至少 [maxConcurrent] - [maxLowPriority]
     * 个槽位可用（默认 3-2=1），不会被饿死。
     */
    private suspend fun acquire(priority: Priority) {
        when (priority) {
            Priority.VISIBLE -> totalSlots.acquire()
            Priority.PREFETCH -> {
                prefetchSlots.acquire()
                try {
                    totalSlots.acquire()
                } catch (e: Throwable) {
                    prefetchSlots.release()
                    throw e
                }
            }
        }
    }

    private fun release(priority: Priority) {
        totalSlots.release()
        if (priority == Priority.PREFETCH) prefetchSlots.release()
    }

    /**
     * 打开一本漫画时的会话切换钩子：同一漫画重新 openComic 后，旧的同页在飞请求
     * 属于**上一个会话**，其结果不得被新会话复用（否则会把旧代次的 404/内容当成新的）。
     * 这里丢弃该漫画全部在飞去重登记，让后续请求重新发起。
     */
    fun invalidateComic(comicKey: String) {
        val prefix = "$comicKey#"
        val stale = inFlight.keys.filter { it.startsWith(prefix) }
        for (key in stale) {
            inFlight.remove(key)?.cancel()
        }
        if (stale.isNotEmpty()) {
            logcat(LogPriority.DEBUG) { "Remote gate: invalidated ${stale.size} in-flight page(s) for comic=$comicKey" }
        }
    }

    companion object {
        /**
         * 总并发上限。取 3 是因为电脑端单页解压是串行的：并发超过 3 只会增加排队，
         * 而 Pager 本身就需要当前页 ±1 三个槽位才能顺滑翻页。
         */
        const val MAX_CONCURRENT = 3

        /**
         * 预取可占用的最大槽位。设为 2 → 总上限 3 时始终为"当前可见页"留 1 个槽位，
         * 即使预取队列已满，可见页也能立即开跑。
         */
        const val MAX_LOW_PRIORITY = 2
    }
}

/**
 * 面向全进程的轻量持有者：**所有** [YacReaderApi.getPageBytes] 调用共用一个闸门实例，
 * 保证"并发限制作用于真正的网络请求层"而不是每个 loader 各自为政
 * （各 loader 独立配额会让邻章预载 + 当前章叠加出 2×3=6 的并发）。
 */
object RemotePageRequestGateHolder {
    /** 进程级单例闸门。 */
    val gate: RemotePageRequestGate by lazy { RemotePageRequestGate() }

    /** 供测试注入替身（默认走真实单例）。 */
    @Volatile
    var override: RemotePageRequestGate? = null

    fun current(): RemotePageRequestGate = override ?: gate
}
