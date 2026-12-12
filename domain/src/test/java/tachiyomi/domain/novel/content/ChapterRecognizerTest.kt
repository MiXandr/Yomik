package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ChapterRecognizerTest {

    @Test
    fun `recognize chinese chapters in order`() {
        val text = "第一章 开始\n内容一\n第二章 继续\n内容二\n第十章 结束\n内容三"
        ChapterRecognizer.recognize(text).map { it.title } shouldBe
            listOf("第一章 开始", "第二章 继续", "第十章 结束")
    }

    @Test
    fun `recognize arabic and spaced chapters`() {
        val text = "第1章\n第001章\n第 2 章\n第10章"
        ChapterRecognizer.recognize(text).map { it.title } shouldBe
            listOf("第1章", "第001章", "第 2 章", "第10章")
    }

    @Test
    fun `recognize english chapters`() {
        val text = "Chapter 1 Intro\nCHAPTER 2 Next\nchapter 3 End"
        val headings = ChapterRecognizer.recognize(text)
        headings.size shouldBe 3
        headings[0].title shouldBe "Chapter 1 Intro"
        headings[2].title shouldBe "chapter 3 End"
    }

    @Test
    fun `preserves full title`() {
        ChapterRecognizer.recognize("第87章 再见\n正文").first().title shouldBe "第87章 再见"
    }

    @Test
    fun `no heading returns empty`() {
        ChapterRecognizer.recognize("这是一段没有任何章节标记的普通文本").size shouldBe 0
    }

    @Test
    fun `body sentence starting with chapter marker is not a heading`() {
        val text = "第一章 开始\n内容一\n第二章 继续\n第二章的正文同样使用中文，用于确认章节切分。\n第三章 结束\n内容三"
        ChapterRecognizer.recognize(text).map { it.title } shouldBe
            listOf("第一章 开始", "第二章 继续", "第三章 结束")
    }
}
