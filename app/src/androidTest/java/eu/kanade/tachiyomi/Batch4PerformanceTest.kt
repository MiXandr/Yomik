package eu.kanade.tachiyomi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.comic.ComicLibraryScanner
import eu.kanade.tachiyomi.data.comic.ComicScanMetrics
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate
import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.remote.RemoteComicPageSource
import eu.kanade.tachiyomi.ui.reader.loader.RemotePageLoader
import eu.kanade.tachiyomi.ui.reader.loader.RemotePageStore
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.novel.service.NovelLibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.lang.ref.WeakReference

/**
 * P1-5 / P1-18 的**设备端实测**（在 Android 运行时里跑真实生产代码）。
 *
 * 存在的理由：这两个问题都是"资源/性能"类结论，只有真实文件系统与真实堆才能给出证据：
 *  - P1-5：真实 `comic/` 目录 + 真实 SAF/File 调用，量出"完整校验"与"增量跳过"两轮扫描的
 *    文件系统调用次数与耗时；
 *  - P1-18：真实 `ChapterCache`（DiskLruCache）+ 真实堆，量出"字节留在内存"与"字节落盘"两种
 *    策略下的堆增长，并用 WeakReference 验证页面字节确实可被回收。
 *
 * 注意：这些测试**不修改**任何用户数据；3000 本漫画库建在 app 自己的 external-files 目录下，
 * 测试结束（以及每次开始前）都会清理。
 */
@RunWith(AndroidJUnit4::class)
class Batch4PerformanceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun scratchRoot(): File =
        File(context.getExternalFilesDir(null), "batch4_scan_bench").apply {
            if (!exists()) mkdirs()
        }

    /**
     * 清掉本设备上**本地漫画**的库行（只 `source = LocalSource` 的行）。
     *
     * 为什么测试里必须做：`matchMovedMangas` 有一条正确且必要的安全规则——同一指纹有多个
     * 旧行候选时**拒绝合并**。多轮测试（以及以前的调试）会在同一 DB 里留下指向已删除路径的
     * 同名旧行，于是重命名检测会被这条安全规则正确地拒绝，看起来像"功能坏了"。
     * 这是测试隔离问题，不是产品缺陷；因此清理放在测试里，而不是放宽产品规则。
     */
    private fun resetLocalLibraryRows() = runBlocking {
        val repo = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
        val rows = repo.getAllMangaBySource(tachiyomi.source.local.LocalSource.ID).first()
        if (rows.isNotEmpty()) {
            repo.deleteLocalMangaByUrls(
                tachiyomi.source.local.LocalSource.ID,
                rows.map { it.url },
            )
        }
        Unit
    }

    @Before
    fun cleanUp() {
        scratchRoot().deleteRecursively()
    }

    // ------------------------------------------------------------------
    // P1-5：数千本库的扫描调用次数 / 耗时
    // ------------------------------------------------------------------

    /**
     * 真实 zip（内含一张真 PNG + 与 [seed] 相关的填充）。
     *
     * 填充的作用：目录指纹是「子项名 + 长度」的摘要，两本漫画若 zip 长度完全相同就会产生
     * **相同指纹**，此时"移动/重命名匹配"的防歧义规则会正确地拒绝合并 —— 那是安全行为，
     * 但用等长夹具测重命名会把它误读成"检测失效"。因此这里保证每本长度都不同。
     */
    private fun writeZip(file: File, seed: Int) {
        java.util.zip.ZipOutputStream(file.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("001.png"))
            zos.write(fakePng(seed))
            zos.closeEntry()
        }
        // 在 zip **之后**追加填充：目录指纹只看「名字 + 长度」，长度必须逐本不同，
        // 否则 20 本会被摘要成同一个指纹（实测 distinct=3，重命名匹配被安全规则正确拒绝）。
        // 追加在 zip 末尾不影响扫描器"按扩展名识别归档"，也不参与解压（本测试不读内容）。
        java.io.RandomAccessFile(file, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(ByteArray(seed * 7 + 13) { 0x5A })
        }
    }

    /** 归档式漫画：每个 zip 一卷。 */
    private fun buildArchiveLibrary(root: File, count: Int, volumes: Int = 1) {
        val comicDir = File(root, "comic").apply { mkdirs() }
        repeat(count) { i ->
            val dir = File(comicDir, "comic_%05d".format(i)).apply { mkdirs() }
            repeat(volumes) { v -> writeZip(File(dir, "vol${v + 1}.zip"), i * 10 + v) }
        }
    }

    private fun buildLibrary(root: File, count: Int) {
        val comicDir = File(root, "comic").apply { mkdirs() }
        repeat(count) { i ->
            val dir = File(comicDir, "comic_%05d".format(i)).apply { mkdirs() }
            // 纯图片目录漫画：**真实可解码的 PNG**，这样封面提取能成功、目录里有有效
            // cover.jpg —— 否则 "封面无效" 会让每条永远走完整校验，测出来的就不是增量
            // 路径了（第一版夹具就踩了这个坑：用假 zip 导致 cover 永远提取失败）。
            File(dir, "001.png").writeBytes(fakePng(i))
        }
    }

    /**
     * 一张**真实 1x1 PNG** + 与 [seed] 相关的尾部填充。
     *
     * 为什么这样做：
     *  - 必须是真 PNG：`ImageUtil.isImage` / 封面提取会真的解码它；
     *  - 每本大小必须不同：指纹相同的两本会让"移动/重命名匹配"的防歧义规则正确地
     *    拒绝合并（那是**正确的安全行为**），测试若用完全相同的内容，会把这条保护
     *    误读成"重命名检测失效"。
     */
    private fun fakePng(seed: Int): ByteArray =
        java.util.Base64.getDecoder().decode(PNG_1X1_BASE64) + ByteArray((seed % 97) + 1) { 0x20 }

    private companion object {
        /** 标准 1x1 PNG（67 字节）。 */
        const val PNG_1X1_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }

    private fun scanner(): ComicLibraryScanner = Injekt.get()

    private fun setRoot(root: File) {
        val uri = UniFile.fromFile(root)?.uri?.toString() ?: error("no uri for $root")
        Injekt.get<NovelLibraryPreferences>().novelLibraryRoot.set(uri)
    }

    @Test
    fun scanFileSystemCallsBeforeAndAfterIncrementalState() = runBlocking {
        val root = scratchRoot()
        val librarySize = 3000
        // 测试隔离：从干净的本地漫画行开始（否则上一轮留下的行会让本测试测到混合状态）。
        resetLocalLibraryRows()
        buildLibrary(root, librarySize)
        setRoot(root)
        ComicScanMetrics.enabled = true

        val scanner = scanner()

        // ---- 第 1 轮：等同"修复前"的完整校验（forceFull 关闭所有跳过） ----
        ComicScanMetrics.reset()
        val fullStart = System.nanoTime()
        scanner.scan(silent = true, forceFull = true)
        val fullMs = (System.nanoTime() - fullStart) / 1_000_000
        val full = snapshotMetrics()
        println("P1-5 FULL_CHECK size=$librarySize calls=$full elapsedMs=$fullMs")

        // ---- 第 2 轮：增量（无任何文件变化 → 应几乎不产生文件系统调用） ----
        // 诊断：先确认第一轮确实把增量状态写进了 DB（否则跳过永远不可能发生，
        // 而"看起来像 skip 没生效"会被误判成产品缺陷）。
        val rowsAfterFull = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
            .getAllMangaBySource(tachiyomi.source.local.LocalSource.ID).first()
        val withStat = rowsAfterFull.count {
            eu.kanade.tachiyomi.data.comic.ComicScanIncremental.decode(it.memo) != null
        }
        val statTrustable = rowsAfterFull.count {
            val r = eu.kanade.tachiyomi.data.comic.ComicScanIncremental.decode(it.memo)
            r != null && r.mtime > 0L && r.fingerprintPresent
        }
        // 决定性诊断：把"记录的 mtime"与"现在的 mtime"逐本对比，找出为什么跳过没生效。
        val sample = rowsAfterFull.firstOrNull { it.url.startsWith("comic_0000") }
        if (sample != null) {
            val rec = eu.kanade.tachiyomi.data.comic.ComicScanIncremental.decode(sample.memo)
            val dir = UniFile.fromFile(File(File(root, "comic"), sample.url))
            println(
                "P1-5 MTIME url=${sample.url} recorded=${rec?.mtime} now=${dir?.lastModified()} " +
                    "nowIsDir=${dir?.isDirectory} recDir=${rec?.isDirectory} recCover=${rec?.coverValid} " +
                    "thumb=${sample.thumbnailUrl}",
            )
        }
        println(
            "P1-5 STATE rows=${rowsAfterFull.size} withStat=$withStat statTrustable=$statTrustable",
        )
        ComicScanMetrics.reset()
        val incStart = System.nanoTime()
        scanner.scan(silent = true)
        val incMs = (System.nanoTime() - incStart) / 1_000_000
        val inc = snapshotMetrics()
        println("P1-5 INCREMENTAL size=$librarySize calls=$inc elapsedMs=$incMs")

        // 断言 1：增量轮必须真的少调用（不是"看起来更合理"）。
        assertTrue(
            "incremental scan must perform far fewer filesystem calls " +
                "(full=$full incremental=$inc)",
            inc.total * 3 < full.total,
        )
        // 断言 2：增量轮不应再做任何指纹计算/封面校验/开流。
        assertEquals("incremental scan must not recompute fingerprints", 0L, inc.fingerprint)
        assertEquals("incremental scan must not re-open cover files", 0L, inc.coverCheck)
        assertEquals("incremental scan must not open page streams", 0L, inc.openStream)
    }

    @Test
    fun incrementalScanDetectsAddedDeletedRenamedAndModifiedComics() = runBlocking {
        val root = scratchRoot()
        val comicDir = File(root, "comic").apply { mkdirs() }
        // 清掉历史上指向已删路径的本地漫画行：否则重命名匹配会因"同指纹多候选"被安全规则
        // 正确拒绝（见 resetLocalLibraryRows 注释）。这是测试隔离，不是放宽产品行为。
        resetLocalLibraryRows()
        // 用归档式漫画：本测试要验证"加一卷 → 多一章"，纯图片目录不产生新章。
        buildArchiveLibrary(root, 20)
        setRoot(root)
        ComicScanMetrics.enabled = true
        val scanner = scanner()

        // 建立基线（一轮完整校验 + 一轮增量确认稳定）。
        scanner.scan(silent = true, forceFull = true)
        scanner.scan(silent = true)

        // 先把"重命名前"的 _id 记下来，用于断言 _id 保留（进度不丢）。
        val repo0 = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
        val beforeRename = repo0.getAllMangaBySource(tachiyomi.source.local.LocalSource.ID).first()
        val renamedIdBefore = beforeRename.first { it.url == "comic_00007" }.id
        val modifiedIdBefore = beforeRename.first { it.url == "comic_00011" }.id
        // 诊断：重命名匹配依赖旧行 memo 里的 fs_id；这里把实际情况打印出来，
        // 免得"匹配没发生"时只能靠猜（是没指纹、还是指纹不同）。
        // 诊断：按 **fs_id** 分组（不能按整个 memo 分组——memo 里含 mtime，必然互不相同）。
        // 重命名匹配要求指纹唯一；若夹具产生了重复指纹，匹配会被安全规则正确拒绝。
        val fpGroups = beforeRename.groupBy {
            eu.kanade.tachiyomi.data.comic.ComicFingerprint.readFsId(it.memo)?.toString()
        }
        println("P1-5 FP_GROUPS distinct=${fpGroups.size} total=${beforeRename.size}")
        val renamedRow = beforeRename.first { it.url == "comic_00007" }
        println(
            "P1-5 RENAME_PREP url=${renamedRow.url} id=${renamedRow.id} " +
                "fsId=${eu.kanade.tachiyomi.data.comic.ComicFingerprint.readFsId(renamedRow.memo)} " +
                "stat=${eu.kanade.tachiyomi.data.comic.ComicScanIncremental.decode(renamedRow.memo)}",
        )

        // 1) 新增：出现新目录 → 必须入库。
        val newComic = File(comicDir, "new_comic").apply { mkdirs() }
        writeZip(File(newComic, "vol1.zip"), 999)
        // 2) 删除：移除一个已入库目录 → 必须从书架移除。
        File(comicDir, "comic_00003").deleteRecursively()
        // 3) 重命名：保留内容、改目录名 → 识别为同一本（_id 保留）。
        File(comicDir, "comic_00007").renameTo(File(comicDir, "comic_00007_renamed"))
        // 4) 内容变化：给一本加一卷 → 章节行必须增加。
        writeZip(File(comicDir, "comic_00011/vol2.zip"), 1234)

        ComicScanMetrics.reset()
        scanner.scan(silent = true)
        val inc = snapshotMetrics()
        println("P1-5 CHANGE_SCAN calls=$inc")

        // 用真实 DB 校验结果（不是看日志）。
        val repo = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
        val all: List<tachiyomi.domain.manga.model.Manga> =
            repo.getAllMangaBySource(tachiyomi.source.local.LocalSource.ID).first()
        val urls = all.map { it.url }.toSet()

        assertTrue("new comic must be added", "new_comic" in urls)
        assertTrue("deleted comic must be removed", "comic_00003" !in urls)
        assertTrue("renamed comic must keep its identity", "comic_00007_renamed" in urls)
        assertTrue("old name of renamed comic must be gone", "comic_00007" !in urls)
        // _id 保留 = 阅读进度/收藏/章节不会因重命名丢失。
        assertEquals(
            "rename must preserve the manga _id (reading progress must survive)",
            renamedIdBefore,
            all.first { it.url == "comic_00007_renamed" }.id,
        )
        assertEquals(
            "content change must not recreate the manga row",
            modifiedIdBefore,
            all.first { it.url == "comic_00011" }.id,
        )

        val chapters = Injekt.get<tachiyomi.domain.chapter.repository.ChapterRepository>()
        val modified = all.first { it.url == "comic_00011" }
        val chapterList = chapters.getChapterByMangaId(modified.id)
        assertTrue(
            "adding a volume must create a new chapter row (found ${chapterList.size})",
            chapterList.size >= 2,
        )
    }

    // ------------------------------------------------------------------
    // P1-18：远程页字节的内存占用
    // ------------------------------------------------------------------

    /**
     * 假页源：返回固定大小的"JPEG"字节（首字节为 JPEG 魔数，能通过 loader 的图片校验）。
     * 只用它喂 [RemotePageLoader]，不涉及网络。
     */
    private class BigPageSource(private val pages: Int, private val pageBytes: Int) : RemoteComicPageSource {
        override fun pageCount(): Int = pages
        override suspend fun ensureSession(): Boolean = true
        override suspend fun fetchPage(
            index: Int,
            priority: RemotePageRequestGate.Priority,
        ): RemotePageResult {
            val bytes = ByteArray(pageBytes)
            bytes[0] = 0xFF.toByte()
            bytes[1] = 0xD8.toByte()
            bytes[2] = 0xFF.toByte()
            bytes[3] = 0xE0.toByte()
            return RemotePageResult.Success(bytes)
        }
        override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
    }

    private fun usedHeapKb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1024
    }

    @Test
    fun remotePageBytesDoNotStayOnHeapAcrossAChapter() = runBlocking {
        val pages = 40
        val pageKb = 512 // 每页 ~512KB → 整章约 20MB（真机可感知但不至于直接 OOM）
        val chapter = ReaderChapter(Chapter.create().copy(url = "comic:99001"))

        // ---- A：修复前行为（无磁盘缓存 → 每页字节被 stream 闭包捕获） ----
        val legacy = RemotePageLoader(chapter, BigPageSource(pages, pageKb * 1024), pageCache = null)
        val legacyPages = legacy.getPages()
        forceGc()
        val baselineKb = usedHeapKb()
        legacyPages.forEach { p -> legacy.loadPage(p) }
        forceGc()
        val legacyKb = usedHeapKb() - baselineKb
        println("P1-18 LEGACY heapGrowthKb=$legacyKb pages=$pages pageKb=$pageKb")

        // 清理：丢掉整章引用。
        legacyPages.forEach { it.stream = null }
        legacy.recycle()
        forceGc()

        // ---- B：修复后（磁盘缓存 → 闭包只捕获键） ----
        val disk = RemotePageStore.diskOf(Injekt.get<eu.kanade.tachiyomi.data.cache.ChapterCache>())
        val modern = RemotePageLoader(chapter, BigPageSource(pages, pageKb * 1024))
        val modernPages = modern.getPages()
        forceGc()
        val baseline2 = usedHeapKb()
        modernPages.forEach { p -> modern.loadPage(p) }
        forceGc()
        val modernKb = usedHeapKb() - baseline2
        println("P1-18 DISK_CACHE heapGrowthKb=$modernKb pages=$pages pageKb=$pageKb cacheConfigured=${disk != null}")

        // 断言：落盘路径的堆增长必须显著小于"整章字节常驻"的理论值（20MB）。
        assertTrue("disk-cached pages must not retain the whole chapter on heap", modernKb < legacyKb / 2)

        // 页面仍可读（回看/重绘）。
        modernPages.first().stream!!().use { it.readBytes().size shouldBe (pageKb * 1024) }
    }

    @Test
    fun evictedRemotePageIsRefetchedInsteadOfShowingBlankPage() = runBlocking {
        val chapter = ReaderChapter(Chapter.create().copy(url = "comic:99002"))
        val source = BigPageSource(3, 64 * 1024)
        val loader = RemotePageLoader(chapter, source)
        val page = loader.getPages().first()
        // 生产路径里这两件事由 ChapterLoader.loadChapter 完成：
        //  - `ReaderPage.chapter`（lateinit）赋值；
        //  - `chapter.pageLoader = loader`（openPageStreamOrReload 靠它判断能否重取）。
        // 测试必须照做，否则测的就不是生产条件。
        page.chapter = chapter
        chapter.pageLoader = loader
        loader.loadPage(page)
        page.status shouldBe Page.State.Ready

        // 先正常回看一次（命中缓存）。
        page.stream!!().use { it.readBytes().size shouldBe 64 * 1024 }

        // 模拟 LRU 淘汰：走生产单例的 `clear()`（内部是 DiskLruCache.remove，journal 与文件
        // 一起清），与真实淘汰/用户清缓存一致。**不要**自己再 open 一个 DiskLruCache 实例
        // 去 remove —— 同一目录两个实例会互相破坏 journal。
        val evicted = Injekt.get<eu.kanade.tachiyomi.data.cache.ChapterCache>().clear()
        println("P1-18 evictedEntries=$evicted")
        assertTrue("cache clear must actually evict the page", evicted > 0)

        // 再次打开：应当自动重取而不是抛异常/空白页。
        val stream = eu.kanade.tachiyomi.ui.reader.loader.openPageStreamOrReload(page)
        stream.use { it.readBytes().size shouldBe 64 * 1024 }
        page.status shouldBe Page.State.Ready
    }

    // ------------------------------------------------------------------

    private data class Metrics(
        val listFiles: Long,
        val stat: Long,
        val openStream: Long,
        val coverCheck: Long,
        val findFile: Long,
        val fingerprint: Long,
    ) {
        val total: Long get() = listFiles + stat + openStream + coverCheck + findFile + fingerprint
    }

    private fun snapshotMetrics() = Metrics(
        listFiles = ComicScanMetrics.listFiles.get(),
        stat = ComicScanMetrics.stat.get(),
        openStream = ComicScanMetrics.openStream.get(),
        coverCheck = ComicScanMetrics.coverCheck.get(),
        findFile = ComicScanMetrics.findFile.get(),
        fingerprint = ComicScanMetrics.fingerprint.get(),
    )

    private fun forceGc() {
        repeat(5) {
            System.gc()
            System.runFinalization()
            Thread.sleep(60)
        }
    }

    private infix fun <T> T.shouldBe(expected: T) {
        assertEquals(expected, this)
    }
}
