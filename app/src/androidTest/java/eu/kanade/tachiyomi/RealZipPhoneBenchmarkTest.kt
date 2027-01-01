package eu.kanade.tachiyomi

import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import mihon.core.archive.archiveReader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * 与具体夹具无关的真实多章节 ZIP 性能基准：用于真机真实 `大王饶命.zip`（22.99 GB、ZIP64、GBK 名）
 * 在 0.0.6-3 基线与 0.0.6-4 优化版上的同条件前后对比。
 *
 * 不引用任何新版本专有 API，可在未修改的基线测试包里原样编译运行。
 * 同时记录章节 URL 顺序哈希与连续页字节 SHA-256 序列哈希，用于证明前后章节识别、排序、页序和实际字节完全一致。
 */
@RunWith(AndroidJUnit4::class)
class RealZipPhoneBenchmarkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val results = LinkedHashMap<String, Any>()
    private var peakPssKb = 0L
    private var peakRssKb = 0L

    private fun sampleMemory() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss())
        try {
            val status = File("/proc/self/status").readLines()
            val rssLine = status.firstOrNull { it.startsWith("VmRSS:") }
            val kb = rssLine?.substringAfter(':')?.trim()?.removeSuffix(" kB")?.trim()?.toLongOrNull() ?: 0L
            if (kb > peakRssKb) peakRssKb = kb
        } catch (_: Exception) {
        }
    }

    private fun record(key: String, value: Any) {
        results[key] = value
        Log.i(TAG, "$key=$value")
        sampleMemory()
    }

    private fun sha256(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        return d.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
    }

    private fun sha256String(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

    private fun fdCount(): Int = File("/proc/self/fd").list()?.size ?: -1

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        return s[s.size / 2]
    }

    private fun timeMs(block: suspend () -> Unit): Double = runBlocking {
        val t0 = System.nanoTime()
        block()
        (System.nanoTime() - t0) / 1_000_000.0
    }

    @Test
    fun realZipBenchmark(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("fixture") ?: "大王饶命.zip"
        val label = args.getString("label") ?: "run"

        val source = Injekt.get<SourceManager>().get(LocalSource.ID) as LocalSource
        val sManga = SManga.create().apply {
            url = fixture
            title = fixture.substringBeforeLast('.')
            initialized = true
        }
        val mangaDomain = Manga.create().copy(
            id = 990002L,
            source = LocalSource.ID,
            url = fixture,
            title = sManga.title,
            favorite = true,
        )

        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        record("package_name", context.packageName)
        record("version_name", pkg.versionName ?: "")
        record("version_code", pkg.longVersionCode)
        val fdBefore = fdCount()
        record("fd_before", fdBefore)
        record("pss_start_mb", Debug.getPss() / 1024.0)

        // 1. 书架打开/再次打开 + 章节列表（与 LocalComicOpenGuard、详情页同一入口）。
        var valid1: List<String> = emptyList()
        record("open_resolve_first_ms", timeMs { valid1 = source.listValidChapterUrls(sManga) })
        var valid2: List<String> = emptyList()
        record("open_resolve_second_ms", timeMs { valid2 = source.listValidChapterUrls(sManga) })
        assertEquals(valid1, valid2)

        var chapters = emptyList<eu.kanade.tachiyomi.source.model.SChapter>()
        record("chapter_list_first_ms", timeMs { chapters = source.getMangaUpdate(sManga, emptyList(), false, true).chapters })
        var chapters2 = emptyList<eu.kanade.tachiyomi.source.model.SChapter>()
        record("chapter_list_second_ms", timeMs { chapters2 = source.getMangaUpdate(sManga, emptyList(), false, true).chapters })
        record("chapter_count", chapters.size)
        assertTrue("expected multi-chapter zip, got ${chapters.size}", chapters.size >= 2)
        assertEquals(chapters.map { it.url }, chapters2.map { it.url })
        record("chapter_urls_order_sha256", sha256String(chapters.joinToString("\n") { it.url }))
        record("chapter_names_sample", chapters.take(3).joinToString("|") { it.name } + " ... " + chapters.takeLast(3).joinToString("|") { it.name })

        // 文件大小（通过 LocalSource 文件系统解析）。
        val entryUniFile = source.getFormat(chapters[0]).let { fmt ->
            when (fmt) {
                is tachiyomi.source.local.io.Format.ArchiveSubdir -> fmt.file
                is tachiyomi.source.local.io.Format.Archive -> fmt.file
                else -> null
            }
        }
        if (entryUniFile != null) record("zip_size_bytes", entryUniFile.length())

        val openTimes = (0 until 5).map {
            val f = checkNotNull(entryUniFile)
            val t0 = System.nanoTime()
            f.archiveReader(context).close()
            (System.nanoTime() - t0) / 1_000_000.0
        }
        record("open_archive_reader_median_ms", median(openTimes))
        var totalEntries = 0
        val scanTimes = (0 until 3).map {
            timeMs {
                checkNotNull(entryUniFile).archiveReader(context).use { r ->
                    totalEntries = r.useEntries { seq -> seq.count() }
                }
            }
        }
        record("full_entry_scan_median_ms", median(scanTimes))
        record("entry_count", totalEntries)

        // 2. 详情页首屏 12 章页数统计。
        val sampleCounts = LinkedHashMap<String, Int>()
        record("page_count_12_first_ms", timeMs {
            chapters.take(12).forEach { ch -> sampleCounts[ch.name] = source.getChapterPageCount(ch) ?: -1 }
        })
        record("page_count_12_values", sampleCounts.values.joinToString(","))
        assertTrue(sampleCounts.values.all { it > 0 })
        record("page_count_next_12_ms", timeMs {
            chapters.drop(12).take(12).forEach { ch ->
                assertTrue((source.getChapterPageCount(ch) ?: -1) > 0)
            }
        })

        suspend fun readAndHash(page: ReaderPage): Pair<ByteArray, String> {
            val bytes = page.stream!!.invoke().use { it.readBytes() }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            assertTrue("JPEG header decode failed for ${page.url}, outWidth=${opts.outWidth}", opts.outWidth > 0)
            return Pair(bytes, sha256(bytes))
        }

        // 3. 靠前/中间/靠后三个真实章节进入 + 首图字节读取与哈希。
        val indices = listOf(0, chapters.size / 2, chapters.lastIndex)
        val loader = ChapterLoader(context, mangaDomain, source)
        val keep = mutableListOf<ReaderChapter>()
        val firstShas = LinkedHashMap<String, String>()
        indices.forEachIndexed { slot, chIdx ->
            val ch = chapters[chIdx]
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = (1000 + slot).toLong(), mangaId = mangaDomain.id, url = ch.url, name = ch.name, chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            record("enter_slot${slot}_chapter_name", ch.name)
            record("enter_slot${slot}_ms", timeMs { loader.loadChapter(rc) })
            val pages = rc.pages!!
            record("enter_slot${slot}_page_count", pages.size)
            assertTrue(pages.isNotEmpty())

            val t0 = System.nanoTime()
            val (_, sha) = readAndHash(pages[0])
            record("first_image_slot${slot}_read_hash_ms", (System.nanoTime() - t0) / 1_000_000.0)
            firstShas["slot$slot"] = sha
            record("first_image_slot${slot}_sha256", sha)
            keep.add(rc)
        }

        // 4. 连续翻页（最多 12 页，记录页序哈希证明顺序/内容未变）。
        val turnRc = keep[1]
        val turnCount = minOf(12, turnRc.pages!!.size)
        val turnTimes = mutableListOf<Double>()
        val turnShas = ArrayList<String>()
        for (p in 0 until turnCount) {
            val t0 = System.nanoTime()
            val (_, sha) = readAndHash(turnRc.pages!![p])
            turnTimes.add((System.nanoTime() - t0) / 1_000_000.0)
            turnShas.add(sha)
        }
        record("page_turn_count", turnCount)
        record("page_turn_avg_ms", turnTimes.average())
        record("page_turn_p50_ms", median(turnTimes))
        record("page_turn_p95_ms", turnTimes.sorted()[minOf(turnTimes.lastIndex, (turnTimes.size * 0.95).toInt())])
        record("page_turn_max_ms", turnTimes.max())
        record("page_turn_seq_sha256", sha256String(turnShas.joinToString(",")))

        // 5. 重复进入同一章节。
        val repeatTimes = mutableListOf<Double>()
        repeat(3) {
            val ch = chapters[chapters.size / 2]
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = 555L, mangaId = mangaDomain.id, url = ch.url, name = ch.name, chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            val t0 = System.nanoTime()
            loader.loadChapter(rc)
            readAndHash(rc.pages!!.first())
            repeatTimes.add((System.nanoTime() - t0) / 1_000_000.0)
            rc.unref()
        }
        record("reenter_with_first_page_median_ms", median(repeatTimes))

        // 6. 快速连续翻页并发压力（24 个并发页读取 + JPEG 头校验）。
        val rapidPageCount = keep[2].pages!!.size
        val rapidPages = keep[2].pages!!
        var rapidErrors = 0
        val rapidCompleted = java.util.concurrent.atomic.AtomicInteger(0)
        val rapidErrAtomic = java.util.concurrent.atomic.AtomicInteger(0)
        val tRapid = System.nanoTime()
        coroutineScope {
            (0 until 24).map { i ->
                async(Dispatchers.IO) {
                    try {
                        val idx = (i * 3) % rapidPageCount
                        val b = rapidPages[idx].stream!!.invoke().use { s -> s.readBytes() }
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(b, 0, b.size, opts)
                        if (opts.outWidth > 0) rapidCompleted.incrementAndGet() else rapidErrAtomic.incrementAndGet()
                    } catch (e: Throwable) {
                        rapidErrAtomic.incrementAndGet()
                    }
                }
            }.awaitAll()
        }
        rapidErrors = rapidErrAtomic.get()
        record("rapid_24_wall_ms", (System.nanoTime() - tRapid) / 1_000_000.0)
        record("rapid_24_completed", rapidCompleted.get())
        record("rapid_24_errors", rapidErrors)
        assertEquals(0, rapidErrors)
        assertEquals(24, rapidCompleted.get())

        // 7. 章节切换（含首图读取）。
        val switchTimes = mutableListOf<Double>()
        val switchIdxList = listOf(chapters.size / 3, (chapters.size * 2) / 3, chapters.lastIndex / 2)
        switchIdxList.forEach { targetIdx ->
            val ch = chapters[targetIdx]
            val rc = ReaderChapter(
                tachiyomi.domain.chapter.model.Chapter.create().copy(
                    id = (7000 + targetIdx).toLong(), mangaId = mangaDomain.id, url = ch.url, name = ch.name, chapterNumber = ch.chapter_number.toDouble(),
                ),
            )
            rc.ref()
            val t0 = System.nanoTime()
            loader.loadChapter(rc)
            readAndHash(rc.pages!!.first())
            switchTimes.add((System.nanoTime() - t0) / 1_000_000.0)
            record("switch_to_${targetIdx}_ms", (System.nanoTime() - t0) / 1_000_000.0)
            keep.add(rc)
        }
        record("chapter_switch_median_ms", median(switchTimes))

        keep.forEach { it.unref() }
        System.gc()
        Thread.sleep(500)
        sampleMemory()
        val fdAfter = fdCount()
        record("fd_after", fdAfter)
        record("fd_delta", fdAfter - fdBefore)
        record("pss_end_mb", Debug.getPss() / 1024.0)
        record("pss_peak_mb", peakPssKb / 1024.0)
        record("rss_peak_mb", peakRssKb / 1024.0)

        File(context.filesDir, "real_zip_bench_${label}.json").writeText(JSONObject(results).toString(2))
        Log.i(TAG, "REAL_BENCH_DONE label=$label")
    }

    private companion object {
        const val TAG = "REAL_ZIP_BENCH"
    }
}
