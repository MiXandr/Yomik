package eu.kanade.tachiyomi.ui.reader.loader

import androidx.annotation.CallSuper
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage

/**
 * A loader used to load pages into the reader. Any open resources must be cleaned up when the
 * method [recycle] is called.
 */
abstract class PageLoader {

    /**
     * Whether this loader has been already recycled.
     */
    @Volatile
    var isRecycled = false
        private set

    abstract var isLocal: Boolean

    /**
     * Returns the list of pages of a chapter.
     */
    abstract suspend fun getPages(): List<ReaderPage>

    /**
     * Loads the page. May also preload other pages.
     * Progress of the page loading should be followed via [page.statusFlow].
     * [loadPage] is not currently guaranteed to complete, so it should be launched asynchronously.
     */
    open suspend fun loadPage(page: ReaderPage) {}

    /**
     * Retries the given [page] in case it failed to load.
     *
     * ## 契约（P2-23）
     *
     * 本方法由阅读器的错误页"重试"按钮调用（`PagerPageHolder` / `WebtoonPageHolder`），因此实现
     * **必须真的重新执行**该页的读取/解码/加载流程，并且：
     * 1. **先恢复状态**：把 `Error` 改回 `Queue`/`LoadPage`（否则 UI 仍停在错误页、观察者收不到新状态；
     *    `HttpPageLoader` 内部 `internalLoadPage` 只在真正开始时才改状态，重试等于没反应）；
     * 2. **可重复点击**：同一页的重复重试不能叠加出无限任务或并发读同一文件/归档 —— 用
     *    [beginRetry]/[endRetry] 串行化同一页（后到的点击直接返回，不排队）；
     * 3. **可取消**：loader 回收（切章/关阅读器）后必须立刻放弃，不得继续读已关闭的归档；
     * 4. **不泄漏**：不得为每次重试新建长期存活的协程/线程/流。
     *
     * 基类默认实现是**空实现**（历史上本地 loader 全都落在这里，按钮点了没反应 —— 这也是本项的
     * 缺陷根因）。子类若不覆盖，[retryable] 应为 false，UI 侧据此不展示无效按钮。
     */
    open fun retryPage(page: ReaderPage) {}

    /**
     * Whether [retryPage] can actually do something for an errored page.
     *
     * 本地 loader（目录/归档/EPUB）的重试是同步重读同一文件，必然有效；在线/远程 loader 视实现而定。
     * 基类保守返回 false，避免 UI 展示"点了没反应"的按钮。
     */
    open val retryable: Boolean = false

    // ---- 重试串行化（子类共用） ------------------------------------------------------

    /**
     * 每页一个互斥标记：同一页的并发 [retryPage] 只允许一个真正执行，其余直接返回。
     *
     * 用 [java.util.concurrent.ConcurrentHashMap.newKeySet] 而不是协程 Mutex：`retryPage` 是**非挂起**
     * 的 UI 回调，不能阻塞等待锁；"已在重试中"就应该是一个廉价的快速失败，而不是排队。
     * 重试本身很短（同步读一个文件/一个归档条目），排队反而会让用户连点后连续重绘多次。
     */
    private val retryInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /**
     * 尝试取得 [page] 的重试权；返回 true 表示调用方**拥有**本次重试，必须配对调用 [endRetry]。
     * 已在重试中 / 已回收 → 返回 false（调用方安静返回，不报错、不排队）。
     *
     * internal 而非 protected：JVM 单测（同模块）需要直接验证"闸门真的会拦下第二次点击"，
     * 而 Kotlin 的 protected 只对子类可见、同包也不可见。它不属于对外契约，因此不进 public API。
     */
    internal fun beginRetry(page: ReaderPage): Boolean {
        if (isRecycled) return false
        return retryInFlight.add(page.index)
    }

    /** 释放 [page] 的重试权（必须与 [beginRetry] 配对，建议放在 finally）。 */
    internal fun endRetry(page: ReaderPage) {
        retryInFlight.remove(page.index)
    }

    /**
     * Recycles this loader. Implementations must override this method to clean up any active
     * resources.
     */
    @CallSuper
    open fun recycle() {
        isRecycled = true
        // 回收后不允许再有"进行中"的重试权：避免异常路径下 beginRetry 永久返回 false。
        retryInFlight.clear()
    }
}
