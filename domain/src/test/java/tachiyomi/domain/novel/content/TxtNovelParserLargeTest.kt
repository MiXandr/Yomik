package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

class TxtNovelParserLargeTest {

    @Test
    fun `parseLarge byte offsets decode chapters on demand`() {
        val text = "作者：某某\n第一章 开始\n正文一\n第二章 继续\n正文二"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)

        index.chapters.map { it.title } shouldBe listOf("前言", "第一章 开始", "第二章 继续")
        val expected = listOf("作者：某某\n", "第一章 开始\n正文一\n", "第二章 继续\n正文二")
        index.chapters.forEachIndexed { i, ch ->
            TextEncodingDetector.decode(bytes.copyOfRange(ch.startByte, ch.endByte), index.charset) shouldBe expected[i]
        }
    }

    @Test
    fun `parseLarge handles utf8 bom`() {
        val text = "第一章 开始\n正文一\n第二章 继续\n正文二"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)

        index.chapters.map { it.title } shouldBe listOf("第一章 开始", "第二章 继续")
        index.chapters.first().startByte shouldBe 3
        TextEncodingDetector.decode(
            bytes.copyOfRange(index.chapters[0].startByte, index.chapters[0].endByte),
            index.charset,
        ) shouldBe
            "第一章 开始\n正文一\n"
    }

    @Test
    fun `parseLarge gbk byte offsets decode correctly`() {
        val charset = Charset.forName("GBK")
        val text = "第一章 开始\n正文一\n第二章 继续\n正文二"
        val bytes = text.toByteArray(charset)
        val index = TxtNovelParser.parseLarge(bytes)

        index.charset.name() shouldBe "GB18030"
        val expected = listOf("第一章 开始\n正文一\n", "第二章 继续\n正文二")
        index.chapters.forEachIndexed { i, ch ->
            TextEncodingDetector.decode(bytes.copyOfRange(ch.startByte, ch.endByte), index.charset) shouldBe expected[i]
        }
    }

    @Test
    fun `parseLarge without chapters becomes single byte-range chapter`() {
        val text = "没有章节划分的文本"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)

        index.chapters.size shouldBe 1
        index.chapters.first().title shouldBe "正文"
        index.chapters.first().startByte shouldBe 0
        index.chapters.first().endByte shouldBe bytes.size
    }
}
