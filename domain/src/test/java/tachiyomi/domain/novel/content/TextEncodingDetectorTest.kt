package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

class TextEncodingDetectorTest {

    @Test
    fun `utf8 without bom`() {
        val text = "你好，世界"
        TextEncodingDetector.detect(text.toByteArray(Charsets.UTF_8)) shouldBe TextEncodingDetector.UTF8
    }

    @Test
    fun `utf8 with bom is stripped`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "你好".toByteArray(Charsets.UTF_8)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF8
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF8) shouldBe "你好"
    }

    @Test
    fun `utf8 multibyte boundaries decode roundtrip`() {
        // 密集的三字节中文字符 + 多行，验证 UTF-8 校验与解码边界。
        val text = "第一章 中文\n" + "雪月风花天地人神".repeat(60) + "\n第二章 结束"
        val bytes = text.toByteArray(Charsets.UTF_8)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF8
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF8) shouldBe text
    }

    @Test
    fun `gbk chinese decodes correctly`() {
        val gbk = Charset.forName("GBK")
        val text = "第一章 再见，世界"
        val bytes = text.toByteArray(gbk)
        val detected = TextEncodingDetector.detect(bytes)
        TextEncodingDetector.decode(bytes, detected) shouldBe text
    }

    @Test
    fun `gbk text is not misdetected as utf8`() {
        val text = "第一章 这是GBK编码的中文文本内容，用于验证不误判为UTF-8。"
        val bytes = text.toByteArray(Charset.forName("GBK"))
        // GB18030 是 GBK 的超集；检测器把它归为 GB18030 而非 UTF-8（strict UTF-8 校验失败）。
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.GB18030
    }

    @Test
    fun `utf16le with bom`() {
        val text = "中文测试"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF16LE
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF16LE) shouldBe text
    }

    @Test
    fun `utf16be with bom`() {
        val text = "中文测试"
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF16BE
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF16BE) shouldBe text
    }

    @Test
    fun `utf16le without bom detected for ascii-heavy text`() {
        // 无 BOM 的 UTF-16：英文/数字高字节为 0x00，零字节启发式可靠。
        val text = "Chapter 1: Hello World 123\nChapter 2: Next Line"
        val bytes = text.toByteArray(Charsets.UTF_16LE)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF16LE
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF16LE) shouldBe text
    }

    @Test
    fun `utf16be without bom detected for ascii-heavy text`() {
        val text = "Chapter 1: Hello World 123\nChapter 2: Next Line"
        val bytes = text.toByteArray(Charsets.UTF_16BE)
        TextEncodingDetector.detect(bytes) shouldBe TextEncodingDetector.UTF16BE
        TextEncodingDetector.decode(bytes, TextEncodingDetector.UTF16BE) shouldBe text
    }

    @Test
    fun `corrupt bytes never throw`() {
        val bytes = ByteArray(2048) { (it * 31 + 7).toByte() }
        val detected = TextEncodingDetector.detect(bytes)
        TextEncodingDetector.decode(bytes, detected) // must not throw
    }
}
