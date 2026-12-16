package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/** In-memory [SeekableByteSource] for unit tests. */
private class InMemoryByteSource(private val bytes: ByteArray) : SeekableByteSource {
    private val reads = mutableListOf<Pair<Long, Long>>()
    fun readRanges(): List<Pair<Long, Long>> = reads.toList()
    fun clearReads() {
        reads.clear()
    }

    override val size: Long get() = bytes.size.toLong()

    override fun readRange(start: Long, length: Long): ByteArray {
        reads += start to length
        val from = start.toInt().coerceIn(0, bytes.size)
        val to = (start + length).toInt().coerceIn(from, bytes.size)
        return bytes.copyOfRange(from, to)
    }
}

/**
 * Unified-interface tests for TXT through [NovelParser]: metadata, TOC, on-demand chapter reads
 * (never re-reading whole file per chapter), malformed input, encodings and cover absence.
 */
class NovelParserInterfaceTest {

    @Test
    fun `txt metadata has no embedded fields`() {
        val src = InMemoryByteSource("随便一段文字".toByteArray(Charsets.UTF_8))
        val metadata = TxtNovelParser.parseMetadata(src)
        metadata.title shouldBe null
        metadata.author shouldBe null
        metadata.language shouldBe null
        metadata.publisher shouldBe null
    }

    @Test
    fun `chapter index and on-demand content match direct parse`() {
        val text = "第1章 开始\n正文一\n第2章 结束\n正文二"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val src = InMemoryByteSource(bytes)
        val index = TxtNovelParser.parseChapterIndex(src)

        index.map { it.title } shouldBe listOf("第1章 开始", "第2章 结束")
        index[0].order shouldBe 0
        index[0].endByte shouldNotBe -1L

        val direct = TxtNovelParser.parse(bytes)
        direct.chapters[0].let { c ->
            val decoded = TxtNovelParser.readChapterContent(src, index[0]).single() as NovelContent.Text
            decoded.text shouldBe text.substring(c.startOffset, c.endOffset)
        }
    }

    @Test
    fun `chapter content reads only its own byte range (large-file guarantee)`() {
        val builder = StringBuilder()
        val chapters = 50
        repeat(chapters) { i ->
            builder.append("第${i + 1}章 章节${i + 1}\n").append("这是第${i + 1}章的内容，足够长以模拟真实正文。\n".repeat(30))
        }
        val bytes = builder.toString().toByteArray(Charsets.UTF_8)
        val src = InMemoryByteSource(bytes)
        val index = TxtNovelParser.parseChapterIndex(src)
        index.size shouldBe chapters

        src.clearReads()
        val mid = index[25]
        val content = TxtNovelParser.readChapterContent(src, mid).single() as NovelContent.Text
        content.text shouldContain "第26章"
        content.text shouldNotContain "第27章"

        // 按需读取：解析章节内容时只读了该章节的字节区间，而不是整个文件。
        val read = src.readRanges()
        read.size shouldBe 1
        read.single() shouldBe (mid.startByte to (mid.endByte - mid.startByte))
    }

    @Test
    fun `empty source does not crash`() {
        val src = InMemoryByteSource(ByteArray(0))
        val index = TxtNovelParser.parseChapterIndex(src)
        index.size shouldBe 1
        // 空源的单章字节区间为 0，按需读取自然返回空内容（不崩溃）。
        TxtNovelParser.readChapterContent(src, index[0]) shouldBe emptyList()
        TxtNovelParser.readCover(src) shouldBe null
    }

    @Test
    fun `corrupt bytes do not crash`() {
        val bytes = ByteArray(2048) { (it * 37 + 13).toByte() }
        val src = InMemoryByteSource(bytes)
        val index = TxtNovelParser.parseChapterIndex(src)
        index.isNotEmpty() shouldBe true
        TxtNovelParser.readChapterContent(src, index[0]).isNotEmpty() shouldBe true
    }

    @Test
    fun `gbk encoding is carried through chapter index and content`() {
        val text = "第一章 中文\n正文内容"
        val bytes = text.toByteArray(Charset.forName("GBK"))
        val src = InMemoryByteSource(bytes)
        val index = TxtNovelParser.parseChapterIndex(src)

        index.single().encoding shouldBe "GB18030"
        val content = TxtNovelParser.readChapterContent(src, index[0]).single() as NovelContent.Text
        content.text shouldBe "第一章 中文\n正文内容"
    }

    @Test
    fun `utf16 bom txt is decoded correctly`() {
        val text = "第1章 测试\n内容一\n第2章 测试二\n内容二"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + text.toByteArray(Charsets.UTF_16LE)
        val src = InMemoryByteSource(bytes)
        val index = TxtNovelParser.parseChapterIndex(src)
        index.map { it.title } shouldBe listOf("第1章 测试", "第2章 测试二")
        val first = TxtNovelParser.readChapterContent(src, index[0]).single() as NovelContent.Text
        // 字节区间含章节间换行，解码后 trim 掉首尾空白再对比。
        first.text.trim() shouldBe "第1章 测试\n内容一"
    }
}

/** Minimal assertion helpers to avoid pulling in extra matchers. */
private infix fun String.shouldContain(substring: String) {
    if (!contains(substring)) throw AssertionError("expected <$this> to contain <$substring>")
}

private infix fun String.shouldNotContain(substring: String) {
    if (contains(substring)) throw AssertionError("expected <$this> NOT to contain <$substring>")
}
