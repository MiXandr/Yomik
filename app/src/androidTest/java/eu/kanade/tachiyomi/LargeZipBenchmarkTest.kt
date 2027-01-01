package eu.kanade.tachiyomi

import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mihon.core.archive.archiveReader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.detectMultiDirUnits
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import com.hippo.unifile.UniFile
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * 超大型多目录 ZIP 性能基准（优化前后跑同一个测试类、同一测试方法、同一测试文件）。
 * 只测量与校验真实生产类，不改任何生产逻辑。
 */
@RunWith(AndroidJUnit4::class)
class LargeZipBenchmarkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val results = LinkedHashMap<String, Any>()
    private var peakPssKb = 0L

    private fun record(key: String, value: Any) {
        results[key] = value
        Log.i(TAG, "$key=$value")
        updatePss()
    }

    private fun updatePss() {
        val pss = Debug.getPss()
        if (pss > peakPssKb) peakPssKb = pss
    }

    private fun fdCount(): Int = File("/proc/self/fd").list()?.size ?: -1

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
    }

    private fun timeMs(block: () -> Unit): Double {
        val t0 = System.nanoTime()
        block()
        return (System.nanoTime() - t0) / 1_000_000.0
    }

    private fun loadManifest(): Map<String, String> {
        val rootUri = Injekt.get<LocalLibraryRoot>().getRootUri()
        val root = UniFile.fromUri(context, android.net.Uri.parse(rootUri))
        val file = root?.findFile("zz_perf_manifest.json") ?: error("manifest missing in $rootUri")
        val text = file.openInputStream().use { it.readBytes().decodeToString() }
        val json = JSONObject(text)
        val map = HashMap<String, String>(json.length())
        json.keys().forEach { key -> map[key] = json.getString(key) }
        return map
    }

    @Test
    fun largeZipBenchmark(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("fixture") ?: "zz_perf_huge_multidir.zip"
        val label = args.getString("label") ?: "run"

        val source = Injekt.get<SourceManager>().get(LocalSource.ID) as LocalSource
        val sManga = SManga.create().apply {
            url = fixture
            title = fixture.substringBeforeLast('.')
            initialized = true
        }
        val mangaDomain = Manga.create().copy(
            id = 990001L,
            source = LocalSource.ID,
            url = fixture,
            title = sManga.title,
            favorite = true,
        )

        val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        record("package_name", context.packageName)
        record("version_name", pkgInfo.versionName ?: "")
        record("version_code", pkgInfo.longVersionCode)
        val fdBefore = fdCount()
        record("fd_before", fdBefore)
        record("pss_start_mb", Debug.getPss() / 1024.0)

        val manifest = loadManifest()

        // 1. 首次/再次打开与章节枚举（shelf 点击 LocalComicOpenGuard 直接调用 listValidChapterUrls）。
        lateinit var validUrls1: List<String>
        val firstResolveMs = timeMs { validUrls1 = runBlocking { source.listValidChapterUrls(sManga) } }
        record("open_resolve_first_ms", firstResolveMs)
        var validUrls2: List<String> = emptyList()
        val secondResolveMs = timeMs { validUrls2 = runBlocking { source.listValidChapterUrls(sManga) } }
        record("open_resolve_second_ms", secondResolveMs)
        assertEquals(400, validUrls1.size)
        assertEquals(validUrls1, validUrls2)

        var chapters = emptyList<eu.kanade.tachiyomi.source.model.SChapter>()
        record("chapter_list_first_ms", timeMs { chapters = runBlocking { source.getMangaUpdate(sManga, emptyList(), false, true).chapters } })
        var chapters2 = emptyList<eu.kanade.tachiyomi.source.model.SChapter>()
        record("chapter_list_second_ms", timeMs { chapters2 = runBlocking { source.getMangaUpdate(sManga, emptyList(), false, true).chapters } })
        record("chapter_count", chapters.size)
        assertEquals(400, chapters.size)
        assertEquals(chapters.map { it.url }, chapters2.map { it.url })

        // 独立一次 libarchive 全量条目头扫描（用于报告真实条目数和纯扫描耗时）。
        val baseDir = UniFile.fromUri(context, android.net.Uri.parse(Injekt.get<LocalLibraryRoot>().getRootUri()))
            ?.findFile("comic") ?: error("comic dir missing")
        val zipUniFile = baseDir.findFile(fixture) ?: error("fixture missing")
        val fdSize = zipUniFile.length()
        record("zip_size_bytes", fdSize)

        val openCloseTimes = (0 until 5).map {
            timeMs {
                zipUniFile.archiveReader(context).close()
            }
        }
        record("open_archive_reader_median_ms", median(openCloseTimes))

        var entryCount = 0
        val fullScans = (0 until 3).map {
            timeMs {
                zipUniFile.archiveReader(context).use { reader ->
                    entryCount = reader.useEntries { seq -> seq.count() }
                }
            }
        }
        record("full_entry_scan_median_ms", median(fullScans))
        record("entry_count_libarchive", entryCount)

        val chapterByName = chapters.associateBy { it.name }
        val unitEntries = run {
            zipUniFile.archiveReader(context).use { r -> r.useEntries { detectMultiDirUnits(it) } }
        }
        record("detected_units_count", unitEntries?.size ?: -1)

        // 2. 详情页页数预取（生产首屏预取 12 章 + 滚动相邻 3 章模型）。
        val prefetch12 = chapters.take(12)
        val counts1 = LinkedHashMap<String, Int>()
        record("page_count_12_first_ms", timeMs {
            prefetch12.forEach { ch ->
                counts1[ch.name] = runBlocking { source.getChapterPageCount(ch) } ?: -1
            }
        })
        assertTrue(counts1.values.all { it == 60 })
        val next12 = chapters.drop(12).take(12)
        record("page_count_next_12_ms", timeMs {
            next12.forEach { ch ->
                assertEquals(60, runBlocking { source.getChapterPageCount(ch) } ?: -1)
            }
        })

        // 3. 进入章节 + 首图解码（覆盖 ZIP 靠前/中间/靠后章节）。
        val loader = ChapterLoader(context, mangaDomain, source)
        suspend fun readPageVerified(page: eu.kanade.tachiyomi.ui.reader.model.ReaderPage, expectedEntry: String): Long {
            val bytes = page.stream!!.invoke().use { it.readBytes() }
            val actualSha = sha256(bytes)
            assertEquals("SHA mismatch for $expectedEntry", manifest[expectedEntry], actualSha)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertNotNull("Bitmap decode failed for $expectedEntry", bmp)
            val w = bmp!!.width
            val h = bmp.height
            bmp.recycle()
            assertEquals(960, w)
            assertEquals(1400, h)
            return System.nanoTime()
        }

        val targetChapters = listOf("Chapter 2", "Chapter 200", "Chapter 399")
        val keepRefs = mutableListOf<ReaderChapter>()
        val enterResults = LinkedHashMap<String, Double>()
        val firstImageResults = LinkedHashMap<String, Double>()
        for (name in targetChapters) {
            val ch = chapterByName[name] ?: error("missing $name")
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = name.substringAfterLast(' ').toLong(),
                    mangaId = mangaDomain.id,
                    url = ch.url,
                    name = ch.name,
                    chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            val enterMs = timeMs { runBlocking { loader.loadChapter(rc) } }
            assertEquals(60, rc.pages!!.size)
            val firstPage = rc.pages!!.first()
            val p0 = System.nanoTime()
            readPageVerified(firstPage, "$name/001.jpg")
            val firstImgMs = (System.nanoTime() - p0) / 1_000_000.0
            enterResults[name] = enterMs
            firstImageResults[name] = firstImgMs
            record("enter_${name}_ms", enterMs)
            record("first_image_${name}_ms", firstImgMs)
            keepRefs.add(rc)
        }

        // 4. 连续翻页 20 页（校验每页 SHA-256 与尺寸，排除错位/混章）。
        val middleRc = keepRefs[1]
        val pageTimes = mutableListOf<Double>()
        for (p in 0 until 20) {
            val page = middleRc.pages!![p]
            val dt = timeMs {
                runBlocking { readPageVerified(page, "Chapter 200/${(p + 1).toString().padStart(3, '0')}.jpg") }
            }
            pageTimes.add(dt)
        }
        record("page_turn_avg_ms", pageTimes.average())
        record("page_turn_p50_ms", median(pageTimes))
        record("page_turn_p95_ms", pageTimes.sorted()[ (pageTimes.size * 0.95).toInt().coerceAtMost(pageTimes.lastIndex) ])
        record("page_turn_max_ms", pageTimes.max())

        // 5. 重复进入同一章节（关闭旧引用后重新加载）。
        val repeatTimes = mutableListOf<Double>()
        repeat(3) {
            val ch = chapterByName["Chapter 200"]!!
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = 200L, mangaId = mangaDomain.id, url = ch.url, name = ch.name, chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            val ms = timeMs {
                runBlocking {
                    loader.loadChapter(rc)
                    readPageVerified(rc.pages!!.first(), "Chapter 200/001.jpg")
                }
            }
            repeatTimes.add(ms)
            rc.unref()
        }
        record("reenter_chapter_with_first_page_median_ms", median(repeatTimes))

        // 6. 快速连续翻页：旧协程请求取消后最新页仍能正确解码（SHA 校验），统计错误与耗时。
        val rapidLateRc = keepRefs[2]
        val rapidErrors = java.util.concurrent.atomic.AtomicInteger(0)
        val rapidCompleted = java.util.concurrent.atomic.AtomicInteger(0)
        val rapidMs = timeMs {
            runBlocking {
                coroutineScope {
                    val pages = rapidLateRc.pages!!
                    (0 until 24).forEach { i ->
                        launch(Dispatchers.IO) {
                            try {
                                delay(i * 8L)
                                val idx = (i * 2) % 60
                                val page = pages[idx]
                                val b = page.stream!!.invoke().use { s -> s.readBytes() }
                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(b, 0, b.size, opts)
                                val expectedSha = manifest["Chapter 399/${(idx + 1).toString().padStart(3, '0')}.jpg"]
                                if (opts.outWidth == 960 && opts.outHeight == 1400 && sha256(b) == expectedSha) {
                                    rapidCompleted.incrementAndGet()
                                } else {
                                    rapidErrors.incrementAndGet()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                rapidErrors.incrementAndGet()
                            }
                        }
                    }
                }
            }
        }
        record("rapid_flip_24_concurrent_wall_ms", rapidMs)
        record("rapid_flip_completed", rapidCompleted.get())
        record("rapid_flip_errors", rapidErrors.get())
        assertEquals(0, rapidErrors.get())
        assertEquals("all rapid pages decoded & SHA-verified", 24, rapidCompleted.get())

        // 7. 章节切换耗时（连续切换 3 个章节并解码首图验证内容）。
        val switchTimes = mutableListOf<Double>()
        for (targetName in listOf("Chapter 201", "Chapter 50", "Chapter 380")) {
            val ch = chapterByName[targetName]!!
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = targetName.substringAfterLast(' ').toLong(),
                    mangaId = mangaDomain.id, url = ch.url, name = ch.name, chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            val ms = timeMs {
                runBlocking {
                    loader.loadChapter(rc)
                    readPageVerified(rc.pages!!.first(), "$targetName/001.jpg")
                }
            }
            switchTimes.add(ms)
            record("switch_to_${targetName}_ms", ms)
            keepRefs.add(rc)
        }
        record("chapter_switch_median_ms", median(switchTimes))

        // 释放全部引用（unref 触发 PageLoader.recycle -> reader.close）。
        keepRefs.forEach { it.unref() }
        System.gc()
        Thread.sleep(500)
        updatePss()
        val fdAfter = fdCount()
        record("fd_after", fdAfter)
        record("fd_delta", fdAfter - fdBefore)
        record("pss_end_mb", Debug.getPss() / 1024.0)
        record("pss_peak_mb", peakPssKb / 1024.0)

        val json = JSONObject(results).toString(2)
        File(context.filesDir, "large_zip_bench_${label}.json").writeText(json)
        Log.i(TAG, "BENCH_DONE label=$label")
    }

    private companion object {
        const val TAG = "ZIP_BENCH"
    }
}
