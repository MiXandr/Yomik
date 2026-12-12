package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * TxtParagraphs 判定规则测试：合并“硬换行续行”、保留真正的段落边界。
 * 这些用例直接对应排版需求「不要错误地将普通换行全部识别为新段落」。
 */
class TxtParagraphsTest {

    @Test
    fun `blank line separated paragraphs stay separate`() {
        val text = "第一段内容。\n\n第二段内容。"
        TxtParagraphs.split(text) shouldBe listOf("第一段内容。", "第二段内容。")
    }

    @Test
    fun `one line per paragraph file stays one paragraph per line`() {
        // 短行排版（无满宽行）：每行一段，绝不合并。
        val text = "他走了。\n“你小心。”\n天亮了。\n她还没回来。"
        TxtParagraphs.split(text) shouldBe listOf("他走了。", "“你小心。”", "天亮了。", "她还没回来。")
    }

    @Test
    fun `hard wrapped lines merge into one paragraph`() {
        // 无空行、无缩进、上一行未以句末标点结束、行宽接近满宽 → 续行。
        val line1 = "雨下得很大，街上没有行人，屋檐下的水声连成一片".repeat(2)
        val line2 = "，他站在门口看了很久才转身进去。"
        val merged = TxtParagraphs.split("$line1\n$line2")
        merged.size shouldBe 1
        merged[0] shouldBe line1 + line2
    }

    @Test
    fun `sentence ending line is a real paragraph break even when short`() {
        val wide = "这是一段很长很长的正文，用来模拟硬换行排版里占满整行的那一行文字内容".repeat(2)
        val text = "$wide。\n下一段从这里开始。"
        val out = TxtParagraphs.split(text)
        out.size shouldBe 2
        out[0] shouldBe "$wide。"
        out[1] shouldBe "下一段从这里开始。"
    }

    @Test
    fun `indented line always starts a new paragraph`() {
        val wide = "这是一段很长很长的正文，用来模拟硬换行排版里占满整行的那一行文字内容".repeat(2)
        val text = "$wide\n\u3000\u3000缩进表示作者显式另起一段。"
        val out = TxtParagraphs.split(text)
        out.size shouldBe 2
        out[1] shouldBe "缩进表示作者显式另起一段。"
    }

    @Test
    fun `closing quote after sentence end still counts as sentence end`() {
        TxtParagraphs.endsSentence("他说：“明天见。”") shouldBe true
        TxtParagraphs.endsSentence("他说：“明天") shouldBe false
        TxtParagraphs.endsSentence("……") shouldBe true
        TxtParagraphs.endsSentence("“你小心”") shouldBe false
    }

    @Test
    fun `leading indent detection`() {
        TxtParagraphs.hasLeadingIndent("\u3000\u3000正文") shouldBe true
        TxtParagraphs.hasLeadingIndent("  正文") shouldBe true
        TxtParagraphs.hasLeadingIndent("正文") shouldBe false
        TxtParagraphs.hasLeadingIndent(" 单空格") shouldBe false
    }

    @Test
    fun `carriage returns are tolerated`() {
        TxtParagraphs.split("第一段。\r\n\r\n第二段。") shouldBe listOf("第一段。", "第二段。")
    }

    @Test
    fun `blank input yields no paragraphs`() {
        TxtParagraphs.split("") shouldBe emptyList()
        TxtParagraphs.split("\n\n\n") shouldBe emptyList()
    }

    @Test
    fun `display width counts CJK as two columns`() {
        TxtParagraphs.displayWidth("中文") shouldBe 4
        TxtParagraphs.displayWidth("ab") shouldBe 2
        TxtParagraphs.displayWidth("中a") shouldBe 3
    }
}
