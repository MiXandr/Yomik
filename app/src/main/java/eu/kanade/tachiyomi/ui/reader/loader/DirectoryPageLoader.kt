package eu.kanade.tachiyomi.ui.reader.loader

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import logcat.LogPriority
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.source.local.isDirectoryComicPageName

/**
 * Loader used to load a chapter from a directory given on [file].
 */
internal class DirectoryPageLoader(val file: UniFile) : PageLoader() {

    override var isLocal: Boolean = true

    override val retryable: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val children = file.listFiles().orEmpty()
        // 目录页判定（P2-22）：扫描器为书架预提取写入的 cover.jpg 是元数据，不应作为阅读页
        // （否则纯图片目录漫画会多一个重复尾页）；但**只剩 cover.jpg 的目录**里它就是唯一内容，
        // 必须可读 —— 详见 tachiyomi.source.local.isDirectoryComicPageName。
        // 该规则与 LocalSource 的页数统计 / 章节封面共用，避免"入库却 0 页"这类自相矛盾。
        val names = children.mapNotNull { it.name }
        return children
            .filter {
                !it.isDirectory &&
                    isDirectoryComicPageName(it.name.orEmpty(), names) &&
                    ImageUtil.isImage(it.name) { it.openInputStream() }
            }
            .sortedWith { f1, f2 -> f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty()) }
            .mapIndexed { i, file ->
                ReaderPage(
                    i,
                    // P2-23：重试需要按页重新定位文件 → 记录条目名（而非只留匿名闭包）。
                    url = file.name.orEmpty(),
                ).apply {
                    stream = { file.openInputStream() }
                    status = Page.State.Ready
                }
            }
    }

    /**
     * P2-23：本地目录页的**有效重试**。
     *
     * 目录页失败几乎只有两种原因：文件被外部改动/暂时不可读，或解码失败（图片损坏/内存不足）。
     * 无论哪种都必须重新打开文件并重新走解码流程，而不是"什么都没做"。
     *
     * 分工（与 `PagerPageHolder` / `WebtoonPageHolder` 的重试按钮配合）：
     * - **状态型失败**（`page.status is Error`）→ 这里把它恢复为 [Page.State.Ready]（新流已就绪），
     *   `statusFlow` 的观察者收到新值后自动重新解码；
     * - **解码型失败**（状态本来就是 Ready，错误由视图层显示）→ 这里只换新流、**不改状态**，
     *   由视图层重跑一次解码（见按钮回调），避免"改状态却没变化 → 观察者收不到"的死角。
     *
     * 并发/重复点击：同一页的第二次点击被 [beginRetry] 直接丢弃（不排队、不叠加任务）。
     * 已回收（切章/退出）→ 立刻返回，不去碰可能已失效的 UniFile。
     */
    override fun retryPage(page: ReaderPage) {
        if (!beginRetry(page)) return
        try {
            if (isRecycled) return
            val name = page.url
            val target = runCatching { file.listFiles()?.firstOrNull { !it.isDirectory && it.name == name } }
                .getOrNull()
            if (target == null) {
                // 文件在阅读期间被重命名/删除：保持原状态，给出可归因的日志。
                logcat(LogPriority.WARN) { "DirectoryPageLoader: retry target missing for page ${page.index + 1}" }
                return
            }
            page.stream = { target.openInputStream() }
            if (page.status is Page.State.Error) {
                page.status = Page.State.Ready
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "DirectoryPageLoader: retry failed for page ${page.index + 1}" }
            page.status = Page.State.Error(e)
        } finally {
            endRetry(page)
        }
    }
}
