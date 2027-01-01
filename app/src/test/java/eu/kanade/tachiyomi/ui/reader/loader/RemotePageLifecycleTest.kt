package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.io.File
import java.io.FileNotFoundException
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1-18：远程页字节**生命周期**测试（纯 JVM，直接覆盖生产实现 [RemotePageStore] /
 * [RemotePageLoader.readyPage]，不是复制一份逻辑）。
 *
 * 锁死的契约：
 *  1. 落盘成功时 `page.stream` **不得**捕获整页字节数组（用 WeakReference 实测回收，
 *     而不是"看代码觉得应该可以"）；
 *  2. 未落盘（缓存不可用/写入失败）时回退内存字节，页面仍可读（绝不因此打不开）；
 *  3. 同一页可被**重复打开**（回看/重绘），每次返回完整内容；
 *  4. 页面没有 stream 时抛明确 IOException（而不是 NPE）。
 */
class RemotePageLifecycleTest {

    /** 内存里的假磁盘（实现生产接口 [RemotePageStore.Disk]，因此覆盖的是真实策略代码）。 */
    private class FakeDisk(private val writable: Boolean = true) : RemotePageStore.Disk {
        private val files = HashMap<String, File>()
        val writes = AtomicInteger()
        val reads = AtomicInteger()

        override fun put(cacheKey: String, bytes: ByteArray): Boolean {
            if (!writable) return false
            writes.incrementAndGet()
            val f = File.createTempFile("page-", ".bin").apply {
                deleteOnExit()
                writeBytes(bytes)
            }
            files[cacheKey] = f
            return true
        }

        override fun fileFor(cacheKey: String): File {
            reads.incrementAndGet()
            return files[cacheKey] ?: File("/nonexistent/$cacheKey")
        }

        override fun isCached(cacheKey: String): Boolean = files[cacheKey]?.exists() == true

        /** 模拟 LRU 淘汰：文件从磁盘消失，key 仍被页面记住。 */
        fun evict(cacheKey: String) {
            files.remove(cacheKey)?.delete()
        }
    }

    // ---------- 落盘路径：字节必须可回收 ----------

    @Test
    fun `bytes are not retained by the stream factory after storing on disk`() {
        val disk = FakeDisk()
        val bytes = ByteArray(2_000_000) { 1 }
        val ref = WeakReference(bytes)

        val stored = RemotePageLoader.readyPage(ReaderPage(0), bytes, disk, "key-1")
        stored.shouldBeInstanceOf<RemotePageStore.Stored.OnDisk>()
        // 内容仍可读（每次现读文件）。
        disk.fileFor("key-1").readBytes().size shouldBe 2_000_000

        // 模拟真实调用方：readyPage 返回后局部 bytes 即出作用域。
        forceGc()
        // 若闭包/Stored 仍捕获 bytes，这里不会为 null。
        ref.get() shouldBe null
    }

    @Test
    fun `page stream keeps working after the page bytes were collected`() {
        val disk = FakeDisk()
        val bytes = ByteArray(64 * 1024) { 9 }
        val page = ReaderPage(0)
        RemotePageLoader.readyPage(page, bytes, disk, "key-2")
        forceGc()
        // 字节已回收，页面仍然可绘制（从磁盘现读）。
        page.stream!!().use { it.readBytes().size shouldBe 64 * 1024 }
        page.status shouldBe Page.State.Ready
    }

    // ---------- 内存回退：与上面互为对照 ----------

    @Test
    fun `in-memory fallback keeps bytes readable when disk write fails`() {
        val disk = FakeDisk(writable = false)
        val bytes = ByteArray(1024) { 3 }
        val stored = RemotePageLoader.readyPage(ReaderPage(0), bytes, disk, "key-3")

        stored.shouldBeInstanceOf<RemotePageStore.Stored.InMemory>()
        disk.writes.get() shouldBe 0
        // 回退路径必须保住内容（证明"字节可回收"不是恒真断言）。
        val page = ReaderPage(0)
        RemotePageLoader.readyPage(page, bytes, disk, "key-3")
        page.stream!!().use { it.readBytes() shouldBe bytes }
    }

    @Test
    fun `no disk configured falls back to memory bytes`() {
        val page = ReaderPage(0)
        val stored = RemotePageLoader.readyPage(page, byteArrayOf(1, 2, 3), disk = null, cacheKey = "k")
        stored.shouldBeInstanceOf<RemotePageStore.Stored.InMemory>()
        page.stream!!().use { it.readBytes() shouldBe byteArrayOf(1, 2, 3) }
    }

    // ---------- 回看 / 缓存命中 / 淘汰后恢复 ----------

    @Test
    fun `same page can be reopened repeatedly for look-back`() {
        val disk = FakeDisk()
        val bytes = ByteArray(4096) { 7 }
        val page = ReaderPage(0)
        RemotePageLoader.readyPage(page, bytes, disk, "key-4")
        // 同一个 stream 工厂可被多次调用（翻回上一页会重新读）。
        repeat(3) { page.stream!!().use { it.readBytes() shouldBe bytes } }
        // 每次都真正读了磁盘（不是残留的内存副本）。
        disk.reads.get() shouldBe 3
    }

    @Test
    fun `evicted page reports cache miss so the caller can refetch`() {
        val disk = FakeDisk()
        val page = ReaderPage(0)
        // 先落盘并确认命中。
        RemotePageLoader.readyPage(page, ByteArray(16) { 1 }, disk, "key-5")
        RemotePageStore.isOnDisk(disk, "key-5") shouldBe true
        // 被 LRU 淘汰后：命中判定为 false（调用方据此重取），直读流抛 FileNotFoundException。
        disk.evict("key-5")
        RemotePageStore.isOnDisk(disk, "key-5") shouldBe false
        runCatching { page.stream!!().use { it.readBytes() } }.exceptionOrNull()
            .shouldBeInstanceOf<FileNotFoundException>()
    }

    @Test
    fun `cache key is unique per chapter and page`() {
        // 键必须同时包含章节身份与页号：不同章的同名 page 0 不能共用缓存。
        val chapterA = eu.kanade.tachiyomi.ui.reader.model.ReaderChapter(
            tachiyomi.domain.chapter.model.Chapter.create().copy(url = "comic:11"),
        )
        val chapterB = eu.kanade.tachiyomi.ui.reader.model.ReaderChapter(
            tachiyomi.domain.chapter.model.Chapter.create().copy(url = "comic:12"),
        )
        val source = object : eu.kanade.tachiyomi.source.remote.RemoteComicPageSource {
            override fun pageCount(): Int = 1
            override suspend fun ensureSession(): Boolean = true
            override suspend fun fetchPage(
                index: Int,
                priority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority,
            ): eu.kanade.tachiyomi.data.remotemanga.RemotePageResult =
                eu.kanade.tachiyomi.data.remotemanga.RemotePageResult.Failed
            override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
        }
        val a = RemotePageLoader(chapterA, source, 1, 1, pageCache = null)
        val b = RemotePageLoader(chapterB, source, 1, 1, pageCache = null)
        val keyA = a.cacheKeyForTest(ReaderPage(0))
        val keyB = b.cacheKeyForTest(ReaderPage(0))
        (keyA == keyB) shouldBe false
        keyA.contains("#p0") shouldBe true
    }

    @Test
    fun `missing stream raises a clear io error instead of npe`() {
        val error = runCatching {
            kotlinx.coroutines.runBlocking { openPageStreamOrReload(ReaderPage(0)) }
        }.exceptionOrNull()
        error.shouldBeInstanceOf<java.io.IOException>()
    }

    private fun forceGc() {
        repeat(8) {
            System.gc()
            System.runFinalization()
            Thread.sleep(30)
        }
    }
}
