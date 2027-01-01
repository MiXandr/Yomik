package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import logcat.LogPriority
import mihon.core.archive.EpubReader
import tachiyomi.core.common.util.system.logcat

/**
 * Loader used to load a chapter from a .epub file.
 */
internal class EpubPageLoader(private val reader: EpubReader) : PageLoader() {

    override var isLocal: Boolean = true

    override val retryable: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        return reader.getImagesFromPages().mapIndexed { i, path ->
            ReaderPage(
                i,
                // P2-23：重试需要按页重新定位 EPUB 内部资源 → 记录其路径。
                url = path,
            ).apply {
                    stream = { openEpubStreamOrThrow(path) }
                status = Page.State.Ready
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        // A page holder coroutine may still reach the old loader after recycle; drop the load.
        if (isRecycled) return
    }

    /**
     * P2-23：本地 EPUB 页的**有效重试**（语义与 [ArchivePageLoader.retryPage] 完全相同）。
     *
     * 复用同一个 [EpubReader]：重试的语义是"再读一次该资源"，不是"重新解析 EPUB"。
     * 已回收时 reader 已关闭 → 直接返回，不触碰已关闭句柄。
     */
    override fun retryPage(page: ReaderPage) {
        if (!beginRetry(page)) return
        try {
            if (isRecycled) return
            val path = page.url
            if (path.isBlank()) return
            val stream = runCatching { reader.getInputStream(path) }
                .getOrNull()
                ?: run {
                    logcat(LogPriority.WARN) {
                        "EpubPageLoader: retry source unavailable for page ${page.index + 1}"
                    }
                    return
                }
            stream.close()
            page.stream = { openEpubStreamOrThrow(path) }
            if (page.status is Page.State.Error) {
                page.status = Page.State.Ready
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "EpubPageLoader: retry failed for page ${page.index + 1}" }
            page.status = Page.State.Error(e)
        } finally {
            endRetry(page)
        }
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        reader.close()
    }

    private fun openEpubStreamOrThrow(path: String): java.io.InputStream {
        if (isRecycled) throw java.io.IOException("Epub loader for this chapter has been recycled")
        return reader.getInputStream(path) ?: throw java.io.IOException("EPUB entry not found: $path")
    }
}
