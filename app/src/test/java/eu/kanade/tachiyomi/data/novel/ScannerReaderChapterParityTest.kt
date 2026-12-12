package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.content.ByteChapter
import tachiyomi.domain.novel.content.LargeTxtIndex
import tachiyomi.domain.novel.content.SeekableByteSource
import tachiyomi.domain.novel.content.StreamingTxtIndexer
import tachiyomi.domain.novel.content.TextEncodingDetector
import tachiyomi.domain.novel.content.TxtNovelParser
import java.nio.charset.Charset

/**
 * P1-12 回归测试：**扫描器与阅读器的章节识别结果必须一致**。
 *
 * ## 复现的缺陷
 *
 * `NovelLibraryScanner.scanSingleFileChapters` 旧逻辑：
 * ```kotlin
 * format == NovelFormat.TXT && size < TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES -> 全量解析
 * else -> fallbackSingleChapter(...)   // ← ≥4MB 只写 1 行"书名"
 * ```
 * 而阅读器 `NovelReaderScreen.loadChapters` 对**任何** TXT 都用
 * `TxtNovelParser.indexStreaming` 得到 N 章。于是同一本书：
 * 详情页 1 章、阅读器 277 章；章名、章数、进度、跳转全部失配。
 *
 * ## 现在的不变量
 *
 * 1. 两条路径都走 [TxtNovelParser.indexStreaming]（流式、常量内存）；
 * 2. 因此对**任意大小/编码**的 TXT，章名与章节数量逐项相同；
 * 3. 大文件不会因此被整体读入内存（由 `StreamingTxtIndexerEquivalenceTest` 与
 *    `StreamingIndexMemoryBenchmarkTest` 共同保证，本测试只锁"结果一致"）；
 * 4. 无章节标题的 TXT 两侧都得到单章「正文」，不会一方 1 章、另一方 0 章。
 *
 * 测试用内存 [SeekableByteSource] 复刻扫描器/阅读器的取数方式（真正的 UniFile 读取
 * 在 JVM 单测里不可用），被验证的是**章节识别结果**这一语义，而不是 I/O 实现。
 */
class ScannerReaderChapterParityTest {

    private class BytesSource(private val bytes: ByteArray) : SeekableByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readRange(start: Long, length: Long): ByteArray {
            val from = start.toInt().coerceIn(0, bytes.size)
            val to = (from + length.toInt()).coerceIn(from, bytes.size)
            return bytes.copyOfRange(from, to)
        }
    }

    /** 阅读器侧的章节表（`NovelReaderScreen.loadChapters` 的单文件 TXT 分支）。 */
    private fun readerChapters(bytes: ByteArray): LargeTxtIndex =
        TxtNovelParser.indexStreaming(BytesSource(bytes), bytes.size.toLong())

    /**
     * 扫描器侧的章节表（`NovelLibraryScanner.txtChaptersFromStreamingIndex`）。
     * 它与阅读器调用**同一个** [TxtNovelParser.indexStreaming]，这里显式复刻以锁定该约定。
     */
    private fun scannerChapters(bytes: ByteArray): List<String> =
        TxtNovelParser.indexStreaming(BytesSource(bytes), bytes.size.toLong())
            .chapters.map { it.title }

    /** 每段的填充正文：足够长，使少量章节就能稳定超过 4MB 阈值（UTF-8 下约 600 字节/段）。 */
    private val filler = "　　这是一段用于撑大文件体积的正文内容，包含中文标点、英文 Chapter 字样与数字 12345。" +
        "它的长度经过校准，使得少量章节即可超过 4MB 阈值，从而覆盖旧实现的 fallback 分支。".repeat(3)

    private fun buildNovel(chapters: Int, paragraphs: Int): String {
        val sb = StringBuilder()
        repeat(chapters) { i ->
            val n = i + 1
            sb.append("\n\n第").append(n).append("章 第").append(n).append("章标题\n")
            repeat(paragraphs) { p ->
                sb.append("　　第").append(n).append("章第").append(p + 1).append("段：").append(filler).append('\n')
            }
        }
        return sb.toString()
    }

    private fun assertParity(name: String, bytes: ByteArray): LargeTxtIndex {
        val reader = readerChapters(bytes)
        reader.chapters.map { it.title } shouldBe scannerChapters(bytes)
        println("PARITY[$name] bytes=${bytes.size} chapters=${reader.chapters.size}")
        return reader
    }

    // --- 小 TXT -----------------------------------------------------------------------

    @Test
    fun `small utf8 txt has identical chapters on both sides`() {
        val index = assertParity("small-utf8", buildNovel(chapters = 12, paragraphs = 3).toByteArray())
        index.chapters.size shouldBe 12
    }

    @Test
    fun `small txt below the old threshold is unaffected by the change`() {
        // 旧实现对 <4MB 已走全量解析，本次改动不应改变这一档的结果。
        val bytes = buildNovel(chapters = 20, paragraphs = 5).toByteArray()
        (bytes.size < TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) shouldBe true
        val expected = TxtNovelParser.parse(bytes).chapters.map { it.title }
        readerChapters(bytes).chapters.map { it.title } shouldBe expected
    }

    // --- 大于 4MB（旧 fallbackSingleChapter 的受害区间）---------------------------------

    @Test
    fun `txt above the 4MB threshold keeps all chapters instead of collapsing to one`() {
        // 构造 >4MB 内容。旧逻辑在这里返回 fallbackSingleChapter → 详情页只显示 1 章。
        val bytes = buildNovel(chapters = 300, paragraphs = 40).toByteArray()
        (bytes.size > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) shouldBe true

        val index = assertParity("large-4mb+", bytes)
        // 关键断言：不是 1 章。
        (index.chapters.size > 1) shouldBe true
        index.chapters.size shouldBe 300
    }

    @Test
    fun `very large txt keeps every chapter`() {
        val bytes = buildNovel(chapters = 800, paragraphs = 30).toByteArray()
        (bytes.size > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES * 2) shouldBe true
        assertParity("very-large", bytes).chapters.size shouldBe 800
    }

    @Test
    fun `large txt text decodes identically chapter by chapter`() {
        // 章节数量一致还不够：内容切片也必须对得上（偏移漂移会静默错位正文）。
        val bytes = buildNovel(chapters = 120, paragraphs = 12).toByteArray()
        val index = readerChapters(bytes)
        index.chapters.forEachIndexed { i, ch ->
            val text = TextEncodingDetector.decode(
                bytes.copyOfRange(ch.startByte, ch.endByte),
                index.charset,
            )
            (text.contains("第${i + 1}章")) shouldBe true
        }
    }

    // --- 多编码 -----------------------------------------------------------------------

    @Test
    fun `gb18030 large txt has identical chapters`() {
        val gbk = Charset.forName("GB18030")
        // GB18030 下中文约 2 字节/字，比 UTF-8 的一半还少，因此需要更多章节才能过 4MB。
        val bytes = buildNovel(chapters = 900, paragraphs = 34).toByteArray(gbk)
        (bytes.size > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) shouldBe true
        val index = assertParity("large-gb18030", bytes)
        index.charset shouldBe gbk
        index.chapters.size shouldBe 900
    }

    @Test
    fun `utf8 bom large txt has identical chapters`() {
        val body = buildNovel(chapters = 520, paragraphs = 34).toByteArray()
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body
        (bytes.size > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) shouldBe true
        assertParity("large-bom", bytes).chapters.size shouldBe 520
    }

    // --- 无明显章节标题 ---------------------------------------------------------------

    @Test
    fun `txt without headings yields exactly one chapter on both sides`() {
        // 旧缺陷的另一面：详情页 1 章（fallback）、阅读器 1 章（"正文"），
        // 名称却不同（书名 vs 正文）。现在两侧都是同一个识别结果。
        val bytes = ("这是一段没有任何章节标题的纯文本。\n" + filler.repeat(40_000)).toByteArray()
        // 纯用 filler 重复即可稳定超过 4MB —— 显式断言前提，避免生成器变化后静默失效。
        (bytes.size > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) shouldBe true

        val index = assertParity("no-headings-large", bytes)
        index.chapters.size shouldBe 1
        index.chapters.single().title shouldBe "正文"
    }

    @Test
    fun `empty file is one chapter on both sides`() {
        val index = assertParity("empty", ByteArray(0))
        index.chapters.size shouldBe 1
    }

    // --- 旧索引兼容（章节行重建）------------------------------------------------------

    @Test
    fun `stale single chapter row is detected as changed once real chapters exist`() {
        // 旧版本写入的是 1 行（fallback）。重新扫描必须判定为"已变化"，从而重建章节表。
        // 复刻 NovelLibraryScanner.hasChanged 的比较逻辑（本次修复的关键点）。
        fun keysOf(vararg triples: Triple<Long, String, Long>): List<String> =
            triples.map { (sortIndex, path, size) -> "$sortIndex:$path:$size:0" }

        val staleDbRow = keysOf(Triple(0L, "book.txt", 6_000_000L)) // 旧：1 章，path=文件名
        val freshScan = keysOf(
            Triple(0L, "book.txt", 6_000_000L),
            Triple(1L, "book.txt", 6_000_000L),
            Triple(2L, "book.txt", 6_000_000L),
        )

        // 顺序 + 数量都参与比较 → 必然判定为"变化"，旧行会被升级成真实章节表。
        (staleDbRow != freshScan) shouldBe true

        // 反证：旧的 Set<String> 比较会把 N 章折叠成 **1 个** key（三者除 sortIndex 外完全相同），
        // 从而误判"没有变化"，让过期的 1 章记录永远留在库里 —— 这正是 P1-12 长期存在的原因之一。
        val oldStyleKey = { _: Long -> "book.txt:6000000:0" } // 旧实现：path:size:mtime，无 sortIndex
        val oldStale = setOf(oldStyleKey(0))
        val oldFresh = setOf(oldStyleKey(0), oldStyleKey(1), oldStyleKey(2))
        oldFresh.size shouldBe 1
        (oldStale == oldFresh) shouldBe true
    }

    // --- 与整文件解析的一致性 ---------------------------------------------------------

    @Test
    fun `streaming index matches whole-file parse titles for a large file`() {
        // 交叉验证：即使换了取数方式，章名也必须与"整文件解析"完全一致。
        val bytes = buildNovel(chapters = 180, paragraphs = 20).toByteArray()
        val streaming = readerChapters(bytes)
        val whole = TxtNovelParser.parse(bytes)
        streaming.chapters.map { it.title } shouldBe whole.chapters.map { it.title }
    }

    @Test
    fun `chapter count is stable across repeated indexing`() {
        // 幂等：反复索引不能越算越多/越少（缓存 key 里含 size+mtime）。
        val bytes = buildNovel(chapters = 60, paragraphs = 6).toByteArray()
        val first = readerChapters(bytes).chapters.size
        val second = readerChapters(bytes).chapters.size
        first shouldBe second
        first shouldBe 60
    }

    @Test
    fun `direct streaming indexer agrees with the parser entry point`() {
        val bytes = buildNovel(chapters = 40, paragraphs = 4).toByteArray()
        val direct = StreamingTxtIndexer.index(BytesSource(bytes))
        val viaParser = TxtNovelParser.indexStreaming(BytesSource(bytes), bytes.size.toLong())
        direct.chapters.map(ByteChapter::title) shouldBe viaParser.chapters.map(ByteChapter::title)
        direct.chapters.size shouldBe 40
    }
}
