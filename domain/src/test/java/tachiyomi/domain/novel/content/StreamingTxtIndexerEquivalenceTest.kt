package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/**
 * P0-2a: the streaming indexer must produce the *same* table of contents as the whole-file
 * implementation it replaces — same titles, same chapter count, and above all the same byte offsets,
 * because a one-byte offset drift silently shifts, duplicates or drops chapter text.
 *
 * The reference here is `TxtNovelParser.parseLarge(ByteArray)`, i.e. exactly the implementation
 * that was shipped before this change. Keeping it as the oracle (rather than re-deriving expected
 * offsets inside the test) is what makes this a real regression check: if the streaming path and
 * the old path disagree, one of them is wrong and the test fails.
 */
class StreamingTxtIndexerEquivalenceTest {

    private class ByteArraySource(private val bytes: ByteArray) : SeekableByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readRange(start: Long, length: Long): ByteArray {
            val from = start.toInt().coerceIn(0, bytes.size)
            val to = (from + length.toInt()).coerceIn(from, bytes.size)
            return bytes.copyOfRange(from, to)
        }
    }

    private fun buildNovel(chapters: Int, paragraphsPerChapter: Int, preamble: String = ""): String {
        val sb = StringBuilder(preamble)
        repeat(chapters) { i ->
            val n = i + 1
            sb.append("\n\n第").append(n).append("章 第").append(n).append("章标题\n")
            repeat(paragraphsPerChapter) { p ->
                sb.append("　　").append("第").append(n).append("章第").append(p + 1)
                    .append("段：多字节测试 汉字/漢字/한글/日本語/Русский，emoji 😀🎉，数字 ")
                    .append(p).append("\n")
            }
        }
        return sb.toString()
    }

    private fun assertSameAsReference(bytes: ByteArray, charset: Charset? = null, blockSize: Int = 64 * 1024) {
        val expected = TxtNovelParser.parseLarge(bytes)
        val actual = StreamingTxtIndexer.index(ByteArraySource(bytes), charset, blockSize)

        actual.charset shouldBe expected.charset
        actual.totalBytes shouldBe expected.totalBytes
        actual.chapters.map { it.title } shouldBe expected.chapters.map { it.title }
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        actual.chapters.map { it.endByte } shouldBe expected.chapters.map { it.endByte }

        // The offsets must decode to identical text, not merely be numerically equal.
        expected.chapters.indices.forEach { i ->
            val a = TextEncodingDetector.decode(
                bytes.copyOfRange(actual.chapters[i].startByte, actual.chapters[i].endByte),
                actual.charset,
            )
            val e = TextEncodingDetector.decode(
                bytes.copyOfRange(expected.chapters[i].startByte, expected.chapters[i].endByte),
                expected.charset,
            )
            a shouldBe e
        }
    }

    // --- Equivalence across encodings and preamble shapes ---------------------------------

    @Test
    fun `utf8 chinese with emoji matches the whole-file implementation`() {
        assertSameAsReference(buildNovel(chapters = 30, paragraphsPerChapter = 6).toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `utf8 with preamble produces the same prefix chapter`() {
        assertSameAsReference(
            buildNovel(chapters = 8, paragraphsPerChapter = 3, preamble = "作者：某某\n来源：测试\n")
                .toByteArray(Charsets.UTF_8),
        )
    }

    @Test
    fun `utf8 bom matches the whole-file implementation`() {
        val body = buildNovel(chapters = 10, paragraphsPerChapter = 4).toByteArray(Charsets.UTF_8)
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body
        assertSameAsReference(bytes)
    }

    @Test
    fun `gb18030 matches the whole-file implementation`() {
        val gbk = Charset.forName("GB18030")
        assertSameAsReference(buildNovel(chapters = 16, paragraphsPerChapter = 4).toByteArray(gbk))
    }

    @Test
    fun `blank runs before headings keep identical offsets`() {
        val text = "\n\n\n第1章 甲\n正文一\n\n\n第2章 乙\n正文二\n"
        assertSameAsReference(text.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `file without a trailing newline matches`() {
        assertSameAsReference(
            "第1章 甲\n正文一\n第2章 乙\n正文二".toByteArray(Charsets.UTF_8),
        )
    }

    @Test
    fun `empty file yields a single empty chapter`() {
        assertSameAsReference(ByteArray(0))
    }

    @Test
    fun `file without any heading is one chapter covering everything`() {
        assertSameAsReference("没有章节划分的纯文本\n第二行".toByteArray(Charsets.UTF_8))
    }

    // --- Block-boundary behaviour (the whole point of streaming) ---------------------------

    @Test
    fun `headings split across every possible block boundary stay identical`() {
        val bytes = buildNovel(chapters = 6, paragraphsPerChapter = 2).toByteArray(Charsets.UTF_8)
        // 1-byte blocks force a multi-byte character to straddle nearly every boundary.
        for (blockSize in listOf(1, 2, 3, 5, 7, 13, 17, 31, 64, 97, 128, 1024)) {
            assertSameAsReference(bytes, blockSize = blockSize)
        }
    }

    @Test
    fun `utf8 heading split across a small block boundary is still recognized`() {
        val text = "第1章 甲\n" + "正".repeat(200) + "\n第2章 乙\n" + "文".repeat(200)
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (blockSize in listOf(1, 2, 4, 8, 16)) {
            val index = StreamingTxtIndexer.index(ByteArraySource(bytes), blockSize = blockSize)
            index.chapters.map { it.title } shouldBe listOf("第1章 甲", "第2章 乙")
        }
    }

    @Test
    fun `gb18030 heading split across a small block boundary is still recognized`() {
        val gbk = Charset.forName("GB18030")
        val text = "第一章 开始\n" + "正".repeat(300) + "\n第二章 继续\n" + "文".repeat(300)
        val bytes = text.toByteArray(gbk)
        for (blockSize in listOf(1, 2, 5, 9, 64)) {
            val index = StreamingTxtIndexer.index(ByteArraySource(bytes), blockSize = blockSize)
            index.chapters.map { it.title } shouldBe listOf("第一章 开始", "第二章 继续")
        }
    }

    @Test
    fun `crlf line endings match the reference`() {
        val text = "第1章 甲\r\n正文一\r\n第2章 乙\r\n正文二\r\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val expected = TxtNovelParser.parseLarge(bytes)
        val actual = StreamingTxtIndexer.index(ByteArraySource(bytes), blockSize = 7)
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        actual.chapters.map { it.endByte } shouldBe expected.chapters.map { it.endByte }
    }

    // --- Streaming really reads in blocks, not all at once --------------------------------

    @Test
    fun `source is read in bounded blocks and never as a single whole-file read`() {
        val bytes = buildNovel(chapters = 40, paragraphsPerChapter = 20).toByteArray(Charsets.UTF_8)
        val reads = mutableListOf<Long>()
        val source = object : SeekableByteSource {
            override val size: Long get() = bytes.size.toLong()
            override fun readRange(start: Long, length: Long): ByteArray {
                reads += length
                val from = start.toInt().coerceIn(0, bytes.size)
                val to = (from + length.toInt()).coerceIn(from, bytes.size)
                return bytes.copyOfRange(from, to)
            }
        }
        val index = StreamingTxtIndexer.index(source, blockSize = 4096)
        index.chapters.size shouldBe 40
        // Reads are bounded: the charset-detection head plus per-block reads, never the whole file
        // in one call. (The head is larger than a block on purpose — a 4 KB sample can end in the
        // middle of a multi-byte character and make valid UTF-8 look like GB18030.)
        (reads.max() <= 64 * 1024) shouldBe true
        (reads.size > 3) shouldBe true
        // At most one extra head read on top of the file's own bytes.
        (reads.sum() <= bytes.size.toLong() + 128L * 1024) shouldBe true
    }
}
