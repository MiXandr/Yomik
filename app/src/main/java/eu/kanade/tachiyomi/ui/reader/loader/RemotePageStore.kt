package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * 远程漫画页字节的**存放位置**（P1-18）。
 *
 * ## 修复的问题
 *
 * 修复前 `readyPage()` 直接写 `page.stream = { bytes.inputStream() }` —— 这个闭包捕获了
 * **整页 JPEG 字节数组**，而 `ReaderPage` 会被 `ReaderChapter.State.Loaded(pages)` 整章持有：
 * 于是整个章节的每一页都常驻堆内存，直到章节 unref。长章节（数十页 × 数 MB）+ 邻章预载
 * 叠加，在低内存设备上就是 OOM 风险；页面退出后字节也回收不掉。
 *
 * ## 现在的策略（优先磁盘，失败回退内存）
 *
 * 1. 页字节校验通过后先尝试写入**已有的** [ChapterCache]（DiskLruCache，容量 100MB、
 *    LRU 淘汰、进程内单例）——不新增第二套磁盘缓存，也不引入无限增长的目录；
 * 2. 写成功 → `page.stream` 只捕获**缓存键字符串**，每次打开时现读文件；
 *    调用方随后即可丢弃内存里的字节数组（本类不持有它）；
 * 3. 写失败（磁盘满/缓存被禁用/并发编辑锁竞争）→ 回退到内存字节（旧行为），
 *    **绝不**让页面因此打不开；
 * 4. 缓存被 LRU 淘汰或用户清缓存后，[openPageStreamOrReload] 会回退到
 *    [RemotePageLoader.loadPage] 重新取页，不会出现"空白页"。
 *
 * 并发：DiskLruCache 自身对同一 key 的 edit 是互斥的（拿不到 editor 时直接返回 false，
 * 我们回退到内存字节）。这里不需要额外锁，也不做无界重试。
 */
internal object RemotePageStore {

    /**
     * 页字节的磁盘存放抽象。
     *
     * 存在的理由：生产实现是 [ChapterCache]（依赖 Android Context/DiskLruCache），
     * 抽象成接口后**生产策略本身**可以在 JVM 单测里用假实现验证（而不是测试一份复制品）。
     * 接口只有三个方法，与 [ChapterCache] 一一对应，不引入第二套缓存语义。
     */
    interface Disk {
        /** 写入（覆盖）一页；返回 false 表示没写成（调用方回退内存）。 */
        fun put(cacheKey: String, bytes: ByteArray): Boolean

        /** 该页的缓存文件路径（可能不存在）。 */
        fun fileFor(cacheKey: String): File

        /** 该页当前是否确实可读（journal + 文件都在）。 */
        fun isCached(cacheKey: String): Boolean
    }

    /** 生产实现：复用既有 [ChapterCache]（100MB DiskLruCache，LRU 淘汰）。 */
    fun diskOf(cache: ChapterCache?): Disk? = cache?.let { ChapterCacheDisk(it) }

    /** 一页的落盘结果。 */
    sealed interface Stored {
        /** 已落盘：之后只需按 [cacheKey] 现读文件。 */
        data class OnDisk(val cacheKey: String) : Stored

        /** 未能落盘：保留内存字节（旧行为，安全回退）。 */
        data class InMemory(val bytes: ByteArray) : Stored
    }

    /**
     * 把页字节写入磁盘并返回**新的**存放方式。
     *
     * 返回值语义：调用方必须用返回的 [Stored] 去设置 `page.stream`，
     * 而不是继续持有 `bytes` —— 否则优化无效。
     */
    fun store(disk: Disk?, cacheKey: String, bytes: ByteArray): Stored {
        if (disk == null) return Stored.InMemory(bytes)
        return try {
            if (disk.put(cacheKey, bytes)) {
                Stored.OnDisk(cacheKey)
            } else {
                Stored.InMemory(bytes)
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Remote page: disk cache write failed, keeping bytes in memory" }
            Stored.InMemory(bytes)
        }
    }

    /**
     * 为落盘结果构造 stream 工厂。
     *
     * 关键：`OnDisk` 分支的闭包**只捕获 disk 与 key 字符串**，不引用 `bytes`，
     * 因此整页字节在 `readyPage` 返回后即可被 GC 回收（见 RemotePageLifecycleTest）。
     */
    fun factory(disk: Disk?, stored: Stored): () -> InputStream = when (stored) {
        is Stored.OnDisk -> {
            val d = disk
            val key = stored.cacheKey
            if (d == null) {
                { ByteArrayInputStream(ByteArray(0)) }
            } else {
                // 每次调用都从磁盘现读：页面回看/重绘都可用（不依赖首次打开的流实例）。
                { d.fileFor(key).inputStream() }
            }
        }
        is Stored.InMemory -> {
            val bytes = stored.bytes
            { ByteArrayInputStream(bytes) }
        }
    }

    /** 该页是否已在磁盘缓存里（回看/缓存命中判定）。 */
    fun isOnDisk(disk: Disk?, cacheKey: String): Boolean =
        disk != null && runCatching { disk.isCached(cacheKey) }.getOrDefault(false)

    /** 缓存文件（诊断/测试用；不存在时返回 null）。 */
    fun cacheFile(disk: Disk?, cacheKey: String): File? {
        if (disk == null) return null
        return runCatching { disk.fileFor(cacheKey).takeIf { it.exists() } }.getOrNull()
    }

    /** 日志：缓存文件消失、正在重取（顶层函数没有 logcat 扩展的接收者，故放在对象内）。 */
    fun logReload(pageIndex: Int, e: IOException) {
        logcat(LogPriority.WARN, e) {
            "Remote page: cached bytes gone (evicted?), refetching page ${pageIndex + 1}"
        }
    }
}

/** [ChapterCache] → [RemotePageStore.Disk] 的适配（只做转调，不改语义）。 */
private class ChapterCacheDisk(private val cache: ChapterCache) : RemotePageStore.Disk {
    override fun put(cacheKey: String, bytes: ByteArray): Boolean = cache.putImageToCache(cacheKey, bytes)

    override fun fileFor(cacheKey: String): File = cache.getImageFile(cacheKey)

    override fun isCached(cacheKey: String): Boolean = cache.isImageInCache(cacheKey)
}

/**
 * 打开一页的流，**磁盘缓存已被淘汰时自动重取**（P1-18 的"页面恢复"保证）。
 *
 * 为什么需要：150 页的长章节 × 每页数 MB 会超过 [ChapterCache] 的 100MB 容量，
 * 早期页的缓存文件会被 LRU 淘汰。若此时用户回看，闭包直读文件会抛
 * `FileNotFoundException`，界面变成错误页——那就等于"把字节从内存挪到磁盘"换来一个
 * 新的坏体验。这里在失败时对**远程页**触发一次 [RemotePageLoader.loadPage] 重新取页
 * （成功后 stream 已指向新写入的缓存文件），因此回看、重绘、页面恢复都仍然可用。
 *
 * 只对 [RemotePageLoader] 生效：其它 loader 的 `loadPage` 是"入队后挂起"的语义
 * （如 [HttpPageLoader] 会一直挂到页面加载完），在这里等待会挂住调用方，因此保持原样抛错。
 */
internal suspend fun openPageStreamOrReload(page: ReaderPage): InputStream {
    val streamFn = page.stream ?: throw IOException("page ${page.index + 1} has no stream")
    return try {
        streamFn()
    } catch (e: IOException) {
        val loader = page.chapter.pageLoader
        if (loader !is RemotePageLoader) throw e
        RemotePageStore.logReload(page.index, e)
        // 只有一次重试：重取后仍失败就把原始异常抛给 UI（错误页 + 可手动重试）。
        loader.loadPage(page)
        page.stream?.invoke() ?: throw e
    }
}

/**
 * 以 64 KiB 分块读取页面字节并逐块检查协程取消。
 *
 * 解决快速滚动时旧 holder 已回收/换绑（`loadJob.cancel()`），但非挂起的 `Buffer().readFrom`
 * 仍把几 MB 的解压流完整读完、继续占用 IO 线程与 CPU，导致当前屏幕底部图片排队出现短暂黑屏。
 * 一旦协程取消立即抛 `CancellationException`，`.use` 关闭输入流（流式归档流随即终止解压并释放句柄计数）。
 */
internal suspend fun readPageSourceCancellable(page: ReaderPage): BufferedSource = withContext(Dispatchers.IO) {
    openPageStreamOrReload(page).use { input ->
        val out = Buffer()
        val chunk = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(chunk, 0, chunk.size)
            if (n <= 0) break
            out.write(chunk, 0, n)
        }
        out
    }
}
