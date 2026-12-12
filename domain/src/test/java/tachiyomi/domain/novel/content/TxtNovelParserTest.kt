package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

class TxtNovelParserTest {

    @Test
    fun `parses gbk chinese txt into chapters`() {
        val text = "作者：某某\n第一章 开始\n正文一\n第二章 结束\n正文二"
        val parsed = TxtNovelParser.parse(text.toByteArray(Charset.forName("GBK")))

        parsed.chapters.map { it.title } shouldBe listOf("前言", "第一章 开始", "第二章 结束")
        parsed.chapters[1].title shouldBe "第一章 开始"
        parsed.encoding shouldBe "GB18030"
    }

    @Test
    fun `txt without chapters becomes single chapter`() {
        val text = "这是一本没有章节划分的小说"
        val parsed = TxtNovelParser.parse(text.toByteArray(Charsets.UTF_8))

        parsed.chapters.size shouldBe 1
        parsed.chapters.first().title shouldBe "正文"
        parsed.text shouldBe text
    }

    @Test
    fun `empty file does not crash`() {
        val parsed = TxtNovelParser.parse(ByteArray(0))
        parsed.chapters.size shouldBe 1
        parsed.text shouldBe ""
    }

    @Test
    fun `corrupt bytes do not crash`() {
        val bytes = ByteArray(1024) { (it * 37 + 13).toByte() }
        val parsed = TxtNovelParser.parse(bytes)
        parsed.chapters.size shouldBe 1
        parsed.chapters.first().title shouldBe "正文"
    }

    @Test
    fun `large txt keeps correct chapter offsets`() {
        val count = 3000
        val sb = StringBuilder()
        repeat(count) { i ->
            sb.append("第").append(i + 1).append("章 标题").append(i + 1).append('\n')
            sb.append("这是第").append(i + 1).append("章的正文内容，用于验证章节切分与偏移的正确性。").append('\n')
        }
        val parsed = TxtNovelParser.parse(sb.toString().toByteArray(Charsets.UTF_8))
        parsed.chapters.size shouldBe count
        parsed.chapters.forEachIndexed { index, chapter ->
            parsed.text.substring(chapter.startOffset, chapter.endOffset)
                .startsWith("第${index + 1}章 标题${index + 1}") shouldBe true
        }
        parsed.chapters.zipWithNext().forEach { (a, b) -> (b.startOffset > a.startOffset) shouldBe true }
    }
}
