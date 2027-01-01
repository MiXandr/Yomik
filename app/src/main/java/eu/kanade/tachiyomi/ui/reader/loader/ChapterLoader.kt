package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import eu.kanade.tachiyomi.source.remote.YacReaderRemoteComicPageSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val manga: Manga,
    private val source: Source,
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(chapter: ReaderChapter, requireReference: Boolean = false) {
        // Same-chapter requests (preload vs toolbar/viewer navigation) are serialized. The second
        // request waits, then observes Loaded + loader and returns without opening a second handle.
        chapter.loadMutex.withLock {
            if (chapterIsReady(chapter)) {
                return
            }
            // Preload / adjacent loads must still belong to the currently referenced ViewerChapters.
            // Initial load has no reference yet and is allowed explicitly.
            if (requireReference && !chapter.isReferenced()) {
                return
            }

            chapter.beginLoad()
            chapter.state = ReaderChapter.State.Loading
            var createdLoader: PageLoader? = null
            try {
                withIOContext {
                    logcat { "Loading pages for ${chapter.chapter.name}" }
                    val loader = getPageLoader(chapter)
                    createdLoader = loader

                    val pages = loader.getPages()
                        .onEach { it.chapter = chapter }

                    if (pages.isEmpty()) {
                        throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                    }

                    // If the chapter is partially read, set the starting page to the last the user read
                    // otherwise use the requested page.
                    if (!chapter.chapter.read) {
                        chapter.requestedPage = chapter.chapter.last_page_read
                    }

                    // publishLoaded owns the Loaded transition: it drops/recycles the loader if
                    // unref() invalidated this chapter while pages were being read.
                    if (chapter.publishLoaded(loader, pages)) {
                        android.util.Log.i("ZipPerfTrace", "chapter_pages_ready count=${pages.size}")
                    }
                }
            } catch (e: CancellationException) {
                chapter.abortLoad(createdLoader, e, cancelled = true)
                throw e
            } catch (e: Throwable) {
                // Only the loader created by this task is recycled, and only this task publishes
                // Error. Another task can never have its live loader closed by this failure path.
                chapter.abortLoad(createdLoader, e, cancelled = false)
                throw e
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private fun getPageLoader(chapter: ReaderChapter): PageLoader {
        return when {
            source is LocalSource -> source.getFormat(chapter.chapter).let { format ->
                when (format) {
                    is Format.Directory -> DirectoryPageLoader(format.file)
                    is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                    is Format.ArchiveSubdir -> ArchivePageLoader(format.file.archiveReader(context), format.subdir)
                    is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                }
            }
            source is RemoteMangaSource -> RemotePageLoader(
                chapter = chapter,
                source = YacReaderRemoteComicPageSource(
                    mangaUrl = manga.url,
                    chapterUrl = chapter.chapter.url,
                    api = Injekt.get(),
                    conn = Injekt.get(),
                    serverStore = Injekt.get(),
                    indexDb = Injekt.get(),
                ),
            )
            source is StubSource -> error(context.stringResource(MR.strings.source_not_installed, source.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }
}

/**
 * 章节加载失败后的统一清理：回收 [ReaderChapter.pageLoader] 并清空引用。
 *
 * 为什么必须做：`loadChapter` 是先把 loader 赋给 `chapter.pageLoader` 再 `getPages()` 的。
 * 只要 `getPages()`/空页判断抛异常，调用方 `ReaderViewModel.init()` 的 catch 只写 `initError`，
 * `ViewerChapters` 不会创建 → 该 chapter 从未 `ref()` 过 → 永远不会 `unref()` →
 * `ReaderChapter.unref()` 里的 `pageLoader?.recycle()` 永远不会执行。结果是：
 * - [RemotePageLoader] 的进度轮询协程（每 [RemotePageLoader] 的 800ms 循环）存活到进程结束；
 * - [ArchivePageLoader] / [EpubPageLoader] 一直持着已打开的归档 / EPUB 句柄。
 *
 * 幂等：`PageLoader.recycle()` 自身幂等（各实现只是关流 / 取消已取消的 scope），
 * 正常路径下 `unref()` 再回收一次也不会重复副作用。
 *
 * internal + 非 inline 是为了让 JVM 单测可以直接覆盖这条错误路径（不依赖 Android 运行时）。
 */
internal fun ReaderChapter.recycleFailedPageLoader() {
    try {
        pageLoader?.recycle()
    } catch (e: Throwable) {
        if (e is CancellationException) throw e
        // 回收失败绝不能再让 loadChapter 的原始异常被掩盖：只记录，继续向外抛原始异常。
        logcat(LogPriority.WARN, e) { "Failed to recycle page loader of chapter '${chapter.name}'" }
    } finally {
        pageLoader = null
    }
}
