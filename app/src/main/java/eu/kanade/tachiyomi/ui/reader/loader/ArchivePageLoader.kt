package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import logcat.LogPriority
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.core.common.util.system.logcat
import tachiyomi.source.local.io.archiveContainsSubdir
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Loader used to load a chapter from an archive file.
 *
 * @param subdir 多目录 ZIP 的阅读单元过滤：null = 整个 archive（普通单 ZIP）；空串 = 只读 ZIP 根图片；
 *               非空 = 只读该顶层目录下的图片（如 "Part 1"）。
 */
internal class ArchivePageLoader(
    private val reader: ArchiveReader,
    private val subdir: String? = null,
) : PageLoader() {
    override var isLocal: Boolean = true

    override val retryable: Boolean = true

    @Volatile
    private var pageNames: List<String> = emptyList()

    @Volatile
    private var latestRequestedIndex: Int = 0

    private val prefetchInFlight = ConcurrentHashMap.newKeySet<String>()

    override suspend fun getPages(): List<ReaderPage> = reader.useEntries { entries ->
        entries
            .filter {
                it.isFile &&
                    // P1-6：macOS 打包的 CBZ 里会有 `._001.jpg`（AppleDouble）与
                    // `__MACOSX/...`，它们的扩展名同样是 .jpg，只判 isImage 必然被当成漫画页
                    // → 打开即满屏解码错误页。
                    //
                    // 这里只排除**确定的垃圾条目**（isJunkEntryName），刻意**不**套用
                    // `isComicPageImageName`：后者会一并排除 `cover.*`，而目录型漫画里的
                    // `cover.jpg` 是扫描器预提取写入的元数据（排除正确），
                    // **压缩包内部的 `cover.jpg` 却是用户自己的内容**，很可能就是第一页。
                    // 为了保证"正常 CBZ 的页数与页序完全不变"，压缩包分支只加垃圾过滤。
                    !isJunkEntryName(it.name) &&
                    archiveContainsSubdir(subdir, it.name) &&
                    ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
            }
            .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
            .mapIndexed { i, entry ->
                ReaderPage(
                    i,
                    // P2-23：重试需要按页重新定位归档条目 → 记录条目名。
                    url = entry.name,
                ).apply {
                    stream = { openEntryStreamOrThrow(entry.name) }
                    status = Page.State.Ready
                }
            }
            .toList()
            .also { pages -> pageNames = pages.map { it.url } }
    }

    override suspend fun loadPage(page: ReaderPage) {
        // 当前页字节仍由持有者的 page.stream 直接读取（不经预取队列，保证当前页优先）。
        // 这里只做有界邻页缓存预热：全局最多 2 个后台线程、队列上限 8，快速翻页时远离最新位置
        // 的排队任务会被直接丢弃，避免旧预取任务与当前页竞争 CPU/I/O。
        if (isRecycled) return
        latestRequestedIndex = page.index
        val names = pageNames
        if (names.isEmpty() || !reader.hasZipDirectoryIndex()) return

        for (delta in PREFETCH_DELTAS) {
            val targetIndex = page.index + delta
            if (targetIndex !in names.indices) continue
            val entryName = names[targetIndex]
            if (!prefetchInFlight.add(entryName)) continue
            try {
                prefetchExecutor.execute {
                    try {
                        if (isRecycled || reader.isClosed) return@execute
                        if (kotlin.math.abs(targetIndex - latestRequestedIndex) > PREFETCH_STALE_DISTANCE) {
                            return@execute
                        }
                        // 流式解压直读流：完整读完才写入共享有界 LRU；若 loader 被回收则提前中断，
                        // 半截数据不会进缓存，也不会继续消耗 CPU 解压剩余内容。
                        openEntryStreamOrThrow(entryName, bypassCache = false).use { stream ->
                            val buf = ByteArray(32 * 1024)
                            while (!isRecycled) {
                                if (stream.read(buf, 0, buf.size) <= 0) break
                            }
                        }
                    } catch (_: Throwable) {
                        // 预取是尽力而为，任何读取/关闭失败都不影响当前阅读。
                    } finally {
                        prefetchInFlight.remove(entryName)
                    }
                }
            } catch (_: RuntimeException) {
                prefetchInFlight.remove(entryName)
            }
        }
    }

    /**
     * P2-23：本地归档页的**有效重试**。
     *
     * 归档页失败的两个来源：
     * 1. 读取失败 —— 归档被外部替换/损坏，`getInputStream` 抛异常（解压到一半的 7z、被占用等）；
     * 2. 解码失败 —— 字节不是有效图片（扫描件损坏、超大图 OOM），错误在视图层显示。
     *
     * 两种都必须重新打开归档条目并重跑解码。这里刻意**复用同一个 [ArchiveReader]**（不重新打开
     * 归档文件）：`ArchiveReader` 内含随机访问缓存，重新 open 一次会多持有第二个文件句柄；
     * 而重试的语义是"再读一次这条 entry"，不是"换一个归档"。
     *
     * 归档已回收（切章/退出）时 `reader` 已关闭：直接返回，绝不触碰已关闭的句柄
     * （否则会抛 IllegalStateException 并可能在 UI 线程造成崩溃）。
     */
    override fun retryPage(page: ReaderPage) {
        if (!beginRetry(page)) return
        try {
            if (isRecycled) return
            val entryName = page.url
            if (entryName.isBlank()) return
            // getInputStream 对关闭的 reader 会抛异常 → 用 runCatching 兜住，避免击穿到 UI。
            val stream = runCatching { reader.getInputStream(entryName, bypassCache = true) }
                .getOrNull()
                ?: run {
                    logcat(LogPriority.WARN) {
                        "ArchivePageLoader: retry source unavailable for page ${page.index + 1}"
                    }
                    return
                }
            stream.close()
            page.stream = { openEntryStreamOrThrow(entryName) }
            if (page.status is Page.State.Error) {
                page.status = Page.State.Ready
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "ArchivePageLoader: retry failed for page ${page.index + 1}" }
            page.status = Page.State.Error(e)
        } finally {
            endRetry(page)
        }
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        pageNames = emptyList()
        prefetchInFlight.clear()
        reader.close()
    }

    private fun openEntryStreamOrThrow(entryName: String, bypassCache: Boolean = false): java.io.InputStream {
        if (isRecycled || reader.isClosed) {
            throw java.io.IOException("Archive loader for this chapter has been recycled")
        }
        return reader.getInputStream(entryName, bypassCache)
            ?: throw java.io.IOException("Archive entry not found: $entryName")
    }

    private companion object {
        val PREFETCH_DELTAS = intArrayOf(1, -1)
        const val PREFETCH_STALE_DISTANCE = 2

        val prefetchExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
            2,
            2,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(4),
            { r -> Thread(r, "yomik-zip-prefetch").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy(),
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
