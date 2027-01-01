package tachiyomi.domain.novel.content

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.Closeable
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

/** Byte-exact offset and ChapterRecognizer parity tests for [StreamingTxtIndexer]. */
class TxtStreamOffsetTest {

    private open class BytesSource(private val bytes: ByteArray) : SeekableByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun readRange(start: Long, length: Long): ByteArray {
            val from = start.toInt().coerceIn(0, bytes.size)
            val to = (from + length).toInt().coerceIn(from, bytes.size)
            return bytes.copyOfRange(from, to)
        }
    }

    private fun assertMatchesReference(bytes: ByteArray, charset: Charset? = null, blockSize: Int = 64 * 1024) {
        val expected = TxtNovelParser.parseLarge(bytes, charset)
        val actual = StreamingTxtIndexer.index(BytesSource(bytes), charset, blockSize)
        actual.charset shouldBe expected.charset
        actual.totalBytes shouldBe expected.totalBytes
        actual.chapters.map { it.title } shouldBe expected.chapters.map { it.title }
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        actual.chapters.map { it.endByte } shouldBe expected.chapters.map { it.endByte }
        expected.chapters.indices.forEach { i ->
            val a = TextEncodingDetector.decode(bytes.copyOfRange(actual.chapters[i].startByte, actual.chapters[i].endByte), actual.charset)
            val e = TextEncodingDetector.decode(bytes.copyOfRange(expected.chapters[i].startByte, expected.chapters[i].endByte), expected.charset)
            a shouldBe e
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        throw AssertionError("pattern not found")
    }

    @Test
    fun `lines ending with sentence punctuation are not treated as chapter headings`() {
        val text = buildString {
            appendLine("第1章 开始")
            appendLine("正文第一句。")
            appendLine("第2章 其实只是正文里提到的内容！")
            appendLine("第3章 这也被问号截断？")
            append("第4章 分号结尾；\n第5章 英文句号!\nChapter 6 ends with a question?\n")
            appendLine("普通正文收尾")
            appendLine("第2章 真正的第二章")
            append("正文二")
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = StreamingTxtIndexer.index(BytesSource(bytes))
        index.chapters.map { it.title }.shouldContainExactly("第1章 开始", "第2章 真正的第二章")
        assertMatchesReference(bytes)
    }

    @Test
    fun `over 80 char heading candidates are rejected while 80 chars still match`() {
        val eighty = "第1章 " + "甲".repeat(76) // length = 80
        val eightyOne = "第2章 " + "乙".repeat(77) // length = 81
        eighty.length shouldBe 80
        eightyOne.length shouldBe 81
        val text = "$eighty\n正文甲\n$eightyOne\n正文乙\n第3章 短\n正文丙\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        StreamingTxtIndexer.index(BytesSource(bytes)).chapters.map { it.title } shouldContainExactly
            listOf(eighty, "第3章 短")
        assertMatchesReference(bytes)
    }


    @Test
    fun `space and tab only blank lines extend heading start to the blank run`() {
        val text = "第1章 甲\n正文一\n \t \n\t \n  第2章 乙\n正文二\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val marker = "\n \t \n".toByteArray(Charsets.UTF_8)
        val blankStart = indexOf(haystack = bytes, needle = marker) + 1
        val index = StreamingTxtIndexer.index(BytesSource(bytes), blockSize = 5)
        index.chapters.map { it.title }.shouldContainExactly("第1章 甲", "第2章 乙")
        index.chapters[1].startByte shouldBe blankStart
        assertMatchesReference(bytes, blockSize = 5)
    }
    @Test
    fun `UTF-8 BOM preamble and pure blank preamble match reference`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val body = "作者：某人\n\n第1章 开始\n正文".toByteArray(Charsets.UTF_8)
        val b1 = bom + body
        val i1 = StreamingTxtIndexer.index(BytesSource(b1), blockSize = 4)
        i1.chapters.map { it.title }.shouldContainExactly("前言", "第1章 开始")
        i1.chapters[0].startByte shouldBe 0
        i1.chapters[0].endByte shouldBe i1.chapters[1].startByte
        assertMatchesReference(b1, blockSize = 4)

        val b2 = bom + "\n \t\n第1章 开始\n正文".toByteArray(Charsets.UTF_8)
        val i2 = StreamingTxtIndexer.index(BytesSource(b2), blockSize = 3)
        i2.chapters.map { it.title }.shouldContainExactly("第1章 开始")
        i2.chapters[0].startByte shouldBe 3
        assertMatchesReference(b2, blockSize = 3)
    }
    @Test
    fun `malformed UTF-8 bytes before headings do not drift real byte offsets`() {
        val prefix = byteArrayOf(0xFF.toByte(), 0xC3.toByte(), 0x28)
        val tailBytes = byteArrayOf(0xE4.toByte(), 0xB8.toByte())
        val bytes = prefix + "\n第1章 开始\n正文".toByteArray(Charsets.UTF_8) + tailBytes +
            "\n第2章 继续\n结尾".toByteArray(Charsets.UTF_8)
        val index = StreamingTxtIndexer.index(BytesSource(bytes), charset = Charsets.UTF_8)
        index.chapters.map { it.title }.shouldContainExactly("前言", "第1章 开始", "第2章 继续")
        val h2 = index.chapters[2]
        val expectedH2 = indexOf(bytes, "第2章 继续".toByteArray(Charsets.UTF_8))
        h2.startByte shouldBe expectedH2
        h2.endByte shouldBe bytes.size
        // Whole-file re-encoding reference drifts on U+FFFD expansion, proving real-byte tracking.
        TxtNovelParser.parseLarge(bytes, Charsets.UTF_8).chapters.last().startByte shouldNotBe expectedH2
        String(bytes.copyOfRange(h2.startByte, h2.endByte), Charsets.UTF_8).startsWith("第2章 继续") shouldBe true
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    fun `empty block returned mid-stream is treated as EOF without infinite loop`() {
        val data = "第1章 甲\n正文\n".toByteArray(Charsets.UTF_8)
        var bodyReads = 0
        val source = object : SeekableByteSource {
            override val size: Long get() = 100_000L
            override fun readRange(start: Long, length: Long): ByteArray {
                if (start >= data.size) { bodyReads++; return ByteArray(0) }
                return data.copyOfRange(start.toInt(), data.size)
            }
        }
        val index = StreamingTxtIndexer.index(source, charset = Charsets.UTF_8, blockSize = 64)
        index.chapters.map { it.title } shouldBe listOf("第1章 甲")
        bodyReads shouldBe 1
    }

    @Test
    fun `Closeable source is closed by index and oversized size fails clearly`() {
        val closed = IntArray(1)
        val source = object : BytesSource("第1章 甲\n正文".toByteArray(Charsets.UTF_8)), Closeable {
            override fun close() { closed[0]++ }
        }
        StreamingTxtIndexer.index(source)
        closed[0] shouldBe 1
        val huge = object : SeekableByteSource {
            override val size: Long get() = Int.MAX_VALUE.toLong() + 1L
            override fun readRange(start: Long, length: Long): ByteArray =
                throw AssertionError("must not read oversized source")
        }
        shouldThrow<IllegalArgumentException> { StreamingTxtIndexer.index(huge) }
        shouldThrow<IllegalArgumentException> { StreamingTxtIndexer.index(BytesSource(ByteArray(10)), blockSize = 0) }
    }
    @Test
    fun `multi encoding startByte equals raw byte position of heading`() {
        // Chosen characters are representable in all five charsets including Big5 (avoiding `?` replacement).
        val text = "第1章 初見\n正文一\n第2章 再會\n正文二"
        val encs = listOf(Charsets.UTF_8, Charset.forName("GB18030"), Charset.forName("Big5"), TextEncodingDetector.UTF16LE, TextEncodingDetector.UTF16BE)
        for (enc in encs) {
            val raw = text.toByteArray(enc)
            for (bs in listOf(1, 3, 64)) {
                val idx = StreamingTxtIndexer.index(BytesSource(raw), charset = enc, blockSize = bs)
                idx.chapters.map { it.title }.shouldContainExactly("第1章 初見", "第2章 再會")
                idx.chapters[1].startByte shouldBe indexOf(raw, "第2章 再會".toByteArray(enc))
                idx.chapters[1].endByte shouldBe raw.size
                String(raw.copyOfRange(idx.chapters[1].startByte, idx.chapters[1].endByte), enc).startsWith("第2章 再會") shouldBe true
            }
        }
    }
}
