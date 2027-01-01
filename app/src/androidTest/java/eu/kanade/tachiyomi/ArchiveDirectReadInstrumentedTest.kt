package eu.kanade.tachiyomi

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import kotlinx.coroutines.runBlocking
import mihon.core.archive.ArchiveReader
import mihon.core.archive.archiveReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.storage.service.LocalLibraryRoot
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 直读索引路径的正确性/回退/缓存失效验证（在真实 Android 设备/模拟器上运行）。
 */
@RunWith(AndroidJUnit4::class)
class ArchiveDirectReadInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun storedDeflatedAndExternalModificationWorkWithIndex() {
        val file = File(context.cacheDir, "zz_direct_read_test.zip")
        val contentA = "A".repeat(50_000).toByteArray()
        val contentB = "B".repeat(80_000).toByteArray()

        ZipOutputStream(file.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("cover.jpg")); z.write(contentA); z.closeEntry()
            z.putNextEntry(ZipEntry("第1话/001.jpg")); z.write(contentB); z.closeEntry()
            z.putNextEntry(ZipEntry("第1话/002.jpg")); z.write(contentA); z.closeEntry()
            z.putNextEntry(ZipEntry("stored.bin"))
            z.closeEntry()
            z.putNextEntry(ZipEntry("empty.txt")); z.closeEntry()
        }

        val r1 = ArchiveReader(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        assertTrue(r1.hasZipDirectoryIndex())
        assertEquals(contentA.size, r1.getInputStream("cover.jpg")!!.use { it.readBytes() }.size)
        assertEquals(contentB.size, r1.getInputStream("第1话/001.jpg")!!.use { it.readBytes() }.size)
        assertEquals(5, r1.useEntries { seq -> seq.count() })
        assertNull(r1.getInputStream("missing.jpg"))

        // 生命周期契约：close 后已读出的流（byte[] 后端）仍可读完，新 getInputStream 返回 null。
        val s = r1.getInputStream("cover.jpg")!!
        r1.close()
        assertTrue(s.read() >= 0)
        s.close()
        assertNull(r1.getInputStream("第1话/001.jpg"))

        // 外部替换同一路径文件（大小变化 + mtime 变化）后必须读到新内容，不得命中旧缓存。
        Thread.sleep(30)
        val replacement = File(context.cacheDir, "zz_direct_read_test_new.zip")
        ZipOutputStream(replacement.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("cover.jpg")); z.write(contentB); z.closeEntry()
        }
        assertTrue(replacement.renameTo(file))

        val r2 = ArchiveReader(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        try {
            val now = r2.getInputStream("cover.jpg")!!.use { it.readBytes() }
            assertEquals(contentB.size, now.size)
            assertEquals(contentB[0], now[0])
        } finally {
            r2.close()
            file.delete()
            replacement.delete()
        }
    }

    @Test
    fun fourFixtureStorageModesMatchExpectedChapterAndPageRules(): Unit = runBlocking {
        val root = UniFile.fromUri(context, android.net.Uri.parse(Injekt.get<LocalLibraryRoot>().getRootUri()))
            ?.findFile("comic")
        org.junit.Assume.assumeNotNull(root)
        val source = Injekt.get<tachiyomi.domain.source.service.SourceManager>().get(tachiyomi.source.local.LocalSource.ID)
            as tachiyomi.source.local.LocalSource

        fun smanga(name: String) = eu.kanade.tachiyomi.source.model.SManga.create().apply {
            url = name
            title = name.substringBeforeLast('.')
            initialized = true
        }

        // 1. 纯图片目录：直接 1 章（url = 目录自身），cover.jpg 在其它正文图存在时不计页。
        val plainUrls = source.listValidChapterUrls(smanga("zz_compat_plain_dir"))
        assertEquals(listOf("zz_compat_plain_dir"), plainUrls)
        val plainChapters = source.getMangaUpdate(smanga("zz_compat_plain_dir"), emptyList(), false, true).chapters
        assertEquals(1, plainChapters.size)
        val plainPages = loadPagesFor(source, plainChapters[0])
        assertEquals(listOf("1.jpg", "2.jpg", "10.jpg"), plainPages.map { it.url })

        // 2. 文件夹内多个子文件夹：3 章 Chapter 1 / Chapter 2 / Chapter 10（自然排序规则与旧实现一致）。
        val subDirManga = smanga("zz_compat_subdirs")
        val subChapters = source.getMangaUpdate(subDirManga, emptyList(), false, true).chapters
        assertEquals(3, subChapters.size)
        assertEquals(setOf("Chapter 1", "Chapter 2", "Chapter 10"), subChapters.map { it.name }.toSet())
        for (ch in subChapters) {
            val pages = loadPagesFor(source, ch)
            assertEquals(6, pages.size)
            assertTrue(pages.all { !it.url.contains('/') }) // 目录章节内图片无子目录前缀
        }

        // 3. 单 ZIP 直接根图片：单章（含 cover.jpg，与旧 ArchivePageLoader 规则一致 -> 21 页）。
        val singleUrls = source.listValidChapterUrls(smanga("zz_compat_single.zip"))
        assertEquals(listOf("zz_compat_single.zip"), singleUrls)
        val singleChapters = source.getMangaUpdate(smanga("zz_compat_single.zip"), emptyList(), false, true).chapters
        assertEquals(1, singleChapters.size)
        val singlePages = loadPagesFor(source, singleChapters[0])
        assertEquals(21, singlePages.size)
        assertTrue(singlePages.any { it.url == "cover.jpg" })
        // 阅读顺序自然排序（001..020 在 cover 前，数字按数值自然序）。
        val numeric = singlePages.filter { it.url != "cover.jpg" }.map { it.url }
        assertEquals((1..20).map { "${it.toString().padStart(3, '0')}.jpg" }, numeric)

        // 4. 多目录 ZIP：3 个目录单元 + 根图片 Root 单元，共 4 个章节，图片不串章。
        val multi3 = smanga("zz_compat_multi3.zip")
        val multiUrls = source.listValidChapterUrls(multi3)
        assertEquals(4, multiUrls.size)
        val multiChapters = source.getMangaUpdate(multi3, emptyList(), false, true).chapters
        assertEquals(4, multiChapters.size)
        val byUnit = multiChapters.associateBy { ch ->
            ch.url.removePrefix("zz_compat_multi3.zip/").let { if (it.isEmpty()) "" else it }
        }
        val alphaPages = loadPagesFor(source, byUnit["Alpha"] ?: error("missing Alpha"))
        val betaPages = loadPagesFor(source, byUnit["Beta"] ?: error("missing Beta"))
        val cnPages = loadPagesFor(source, byUnit["第3话"] ?: error("missing 第3话"))
        val rootPages = loadPagesFor(source, byUnit[""] ?: error("missing root unit"))
        assertEquals(7, alphaPages.size)
        assertEquals(9, betaPages.size)
        assertEquals(5, cnPages.size)
        assertEquals(3, rootPages.size)
        assertTrue(alphaPages.all { it.url.startsWith("Alpha/") })
        assertTrue(betaPages.all { it.url.startsWith("Beta/") })
        assertTrue(cnPages.all { it.url.startsWith("第3话/") })
        assertTrue(rootPages.all { '/' !in it.url })
    }

    private suspend fun loadPagesFor(
        source: tachiyomi.source.local.LocalSource,
        ch: eu.kanade.tachiyomi.source.model.SChapter,
    ): List<eu.kanade.tachiyomi.ui.reader.model.ReaderPage> {
        val domainCh = tachiyomi.domain.chapter.model.Chapter.create().copy(
            id = ch.name.hashCode().toLong(), mangaId = 1L, url = ch.url, name = ch.name,
        )
        val rc = eu.kanade.tachiyomi.ui.reader.model.ReaderChapter(domainCh)
        rc.ref()
        val loader = eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader(context, dummyManga(ch), source)
        try {
            loader.loadChapter(rc)
            return rc.pages ?: emptyList()
        } finally {
            rc.unref()
        }
    }

    private fun dummyManga(ch: eu.kanade.tachiyomi.source.model.SChapter) = tachiyomi.domain.manga.model.Manga.create().copy(
        id = 1L, source = tachiyomi.source.local.LocalSource.ID, url = ch.url.substringBefore('/'), title = ch.name,
    )
}
