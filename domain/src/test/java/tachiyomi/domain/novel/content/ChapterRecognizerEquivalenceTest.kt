package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/**
 * Locks the `ChapterRecognizer` line-anchored fast path against the original whole-text scan.
 *
 * The fast path is an optimization only: for [ChapterRecognizer.DEFAULT_PATTERNS] it must return
 * exactly the same headings — same `title`, same `start`, same order — as the original
 * `findAll`-over-the-whole-text implementation. `start` is what slices chapters out of the text,
 * so any drift here would silently shift chapter boundaries.
 */
class ChapterRecognizerEquivalenceTest {

    private fun both(text: String): Pair<List<ChapterHeading>, List<ChapterHeading>> {
        val reference = ChapterRecognizer.recognizeWholeText(text, ChapterRecognizer.DEFAULT_PATTERNS)
        val fast = ChapterRecognizer.recognize(text)
        return reference to fast
    }

    private fun assertEquivalent(name: String, text: String) {
        val (reference, fast) = both(text)
        fast shouldBe reference
        // Redundant but explicit: the failure message names the case.
        fast.map { it.start } shouldBe reference.map { it.start }
        fast.map { it.title } shouldBe reference.map { it.title }
        println("EQUIV[$name] headings=${fast.size} starts=${fast.map { it.start }} OK")
    }

    @Test
    fun `blank lines before a heading shift start to the blank run`() {
        // `\s` includes `\n`, so `(?m)^\s*` starts the match at the earlier blank line.
        assertEquivalent("blank-lines", "\n\n\n第1章 A\nbody\n第2章 B\n")
    }

    @Test
    fun `spaces and blank lines`() {
        assertEquivalent("spaces+blank", "  \n  \n第1章 A\n")
    }

    @Test
    fun `indented heading`() {
        assertEquivalent("indented", "   第1章 A\n")
    }

    @Test
    fun `crlf line endings`() {
        assertEquivalent("crlf", "第1章 A\r\n正文\r\n第2章 B\r\n")
    }

    @Test
    fun `no headings at all`() {
        assertEquivalent("no-headings", "这是一段没有任何章节标题的正文。\n第二行也还是正文。\n")
    }

    @Test
    fun `english chapter headings are case insensitive`() {
        assertEquivalent("chapter-en", "Chapter 1 Intro\nbody\nchapter 2 Outro\nCHAPTER 3 End\n")
    }

    @Test
    fun `unnumbered section markers`() {
        assertEquivalent("pre-word", "序章\n正文\n第1章 A\n正文\n番外 后记\n")
    }

    @Test
    fun `heading at the very start without trailing newline`() {
        assertEquivalent("at-start-no-nl", "第1章 A")
    }

    @Test
    fun `fullwidth space is not java regex whitespace`() {
        // \u3000 is NOT in Java's \s, so `\s*` consumes nothing and `第` is mid-line -> no match.
        assertEquivalent("fullwidth-space", "\u3000\u3000第1章 A\n")
    }

    @Test
    fun `empty text`() {
        assertEquivalent("empty", "")
    }

    @Test
    fun `only whitespace`() {
        assertEquivalent("only-ws", "\n\n   \n")
    }

    @Test
    fun `heading text mid-line is not a heading`() {
        assertEquivalent("mid-line", "前缀文字   第1章 A\n")
    }

    @Test
    fun `multiple blank lines between headings`() {
        assertEquivalent("multi-blank", "第1章 A\n正文\n\n\n\n第2章 B\n正文\n\n第3章 C\n")
    }

    @Test
    fun `consecutive headings with no body`() {
        assertEquivalent("consecutive", "第1章 A\n第2章 B\n第3章 C\n")
    }

    @Test
    fun `chinese numerals and spacing variants`() {
        assertEquivalent(
            "cn-numerals",
            "第一章 开始\n第 二 章 空格\n第一百二十三章 大数\n第1章 阿拉伯\n第１２３章 全角数字\n",
        )
    }

    @Test
    fun `section marker variants all recognized`() {
        assertEquivalent(
            "section-variants",
            "序章\n楔子\n前言\n引子\n尾声\n后记\n番外\n终章\n大结局\n",
        )
    }

    @Test
    fun `heading with trailing text and punctuation`() {
        assertEquivalent("trailing", "第1章 标题：副标题（上）\n正文\n第2章 完。\n")
    }

    @Test
    fun `tabs and vertical whitespace are regex whitespace`() {
        assertEquivalent("tabs", "\t\t第1章 A\n\u000B第2章 B\n\u000C第3章 C\n")
    }

    @Test
    fun `window of real gbk content decoded then recognized`() {
        val text = "作者：某某\n第一章 开始\n正文一\n第二章 结束\n正文二"
        val bytes = text.toByteArray(Charset.forName("GBK"))
        val decoded = TextEncodingDetector.decode(bytes, TextEncodingDetector.detect(bytes))
        assertEquivalent("gbk-decoded", decoded)
    }

    @Test
    fun `large synthetic novel stays equivalent`() {
        // ~1.2 MB / 60 chapters, with blank lines and indentation to exercise the pre-filter.
        val sb = StringBuilder()
        repeat(60) { i ->
            sb.append("\n\n第").append(i + 1).append("章 标题").append(i + 1).append("\n")
            repeat(20) { p ->
                sb.append("　　这是第").append(i + 1).append("章的第").append(p + 1)
                    .append("段正文内容，包含中文标点、数字与英文 Chapter 字样以避免误判。\n")
            }
        }
        val text = sb.toString()
        val (reference, fast) = both(text)
        fast shouldBe reference
        println("EQUIV[large] chars=${text.length} headings=${fast.size} OK")
        fast.size shouldBe 60
    }

    @Test
    fun `custom patterns fall back to the whole-text scan`() {
        // A caller-supplied, NOT line-anchored pattern must keep its original semantics.
        val text = "正文第1章 A\n前缀第2章 B\n"
        val custom = listOf(Regex("""第\d+章[^\r\n]*"""))
        val reference = ChapterRecognizer.recognizeWholeText(text, custom)
        val actual = ChapterRecognizer.recognize(text, custom)
        actual shouldBe reference
        actual.size shouldBe 2
        // "正文第1章 A\n前缀第2章 B\n": `第` is at index 2 and 10 (mid-line is fine for a pattern
        // that is not line-anchored — that is exactly why custom patterns must not use the fast path).
        actual.map { it.start } shouldBe listOf(2, 10)
    }
}
