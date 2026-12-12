package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

/**
 * Guards the "content must stay complete and identical" requirement for the large-TXT path.
 *
 * The fast-path work changed how chapter headings are located. Chapter byte ranges come from
 * `buildByteChapters`, which is driven by `ChapterHeading.start`; if an offset moved even by one
 * character, the decoded chapter text would shift, drop or duplicate content. These tests pin the
 * decoded text of the first, middle and last chapters — plus multi-byte character boundaries — to
 * the reference (whole-text scan) implementation.
 */
class TxtNovelParserContentFidelityTest {

    /** Builds a novel whose chapters contain multi-byte chars, emoji (surrogate pairs) and ASCII. */
    private fun buildNovel(chapters: Int, paragraphsPerChapter: Int): String {
        val sb = StringBuilder()
        repeat(chapters) { i ->
            val n = i + 1
            sb.append("\n\n第").append(n).append("章 第").append(n).append("章标题\n")
            repeat(paragraphsPerChapter) { p ->
                sb.append("　　")
                    .append("第").append(n).append("章第").append(p + 1)
                    .append("段：多字节测试 汉字/漢字/한글/日本語/Русский，")
                    .append("emoji 😀🎉，数字 ")
                    .append(p)
                    .append("\n")
            }
        }
        return sb.toString()
    }

    /**
     * Decodes every chapter exactly like the production large-file path does: slice the raw bytes
     * at [ByteChapter.startByte]..[ByteChapter.endByte] and decode with the detected charset.
     */
    private fun decodeChapters(bytes: ByteArray, index: LargeTxtIndex): Map<Int, String> =
        index.chapters.mapIndexed { i, ch ->
            i to TextEncodingDetector.decode(bytes.copyOfRange(ch.startByte, ch.endByte), index.charset)
        }.toMap()

    /** Index built from the reference scanning implementation (whole-text `findAll`). */
    private fun referenceIndex(bytes: ByteArray): LargeTxtIndex {
        val charset = TextEncodingDetector.detect(bytes)
        val text = TextEncodingDetector.decode(bytes, charset)
        val headings = ChapterRecognizer.recognizeWholeText(text, ChapterRecognizer.DEFAULT_PATTERNS)
        // Rebuild the byte chapter table with the reference headings via the production pipeline.
        return rebuildWithHeadings(bytes, text, charset, headings)
    }

    /**
     * Mirrors `TxtNovelParser.buildByteChapters` so the reference table is produced from reference
     * headings. Kept local to the test so a future refactor of the parser cannot weaken the check.
     */
    private fun rebuildWithHeadings(
        bytes: ByteArray,
        text: String,
        charset: Charset,
        headings: List<ChapterHeading>,
    ): LargeTxtIndex {
        if (headings.isEmpty()) {
            return LargeTxtIndex(listOf(ByteChapter("正文", 0, bytes.size)), charset, bytes.size)
        }
        val headingBytes = IntArray(headings.size)
        var charCursor = 0
        var byteCursor = 0
        for (i in headings.indices) {
            byteCursor += text.substring(charCursor, headings[i].start).toByteArray(charset).size
            headingBytes[i] = byteCursor
            charCursor = headings[i].start
        }
        val chapters = mutableListOf<ByteChapter>()
        headings.forEachIndexed { i, h ->
            val start = headingBytes[i]
            val end = if (i + 1 < headings.size) headingBytes[i + 1] else bytes.size
            chapters += ByteChapter(h.title, start, end)
        }
        return LargeTxtIndex(chapters, charset, bytes.size)
    }

    @Test
    fun `fast path yields byte-identical chapter text for utf8 chinese with emoji`() {
        val text = buildNovel(chapters = 30, paragraphsPerChapter = 6)
        val bytes = text.toByteArray(Charsets.UTF_8)

        val actual = TxtNovelParser.parseLarge(bytes)
        val expected = referenceIndex(bytes)

        actual.chapters.map { it.title } shouldBe expected.chapters.map { it.title }
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        actual.chapters.map { it.endByte } shouldBe expected.chapters.map { it.endByte }

        val actualText = decodeChapters(bytes, actual)
        val expectedText = decodeChapters(bytes, expected)
        actualText shouldBe expectedText
        actualText.size shouldBe 30

        // First / middle / last chapters must be present and non-empty, and must carry the heading
        // line (i.e. nothing was dropped or shifted forward). A chapter may legitimately begin with
        // the blank-line run that precedes its heading, so the heading is the first *non-blank* line.
        val indices = listOf(0, actual.chapters.size / 2, actual.chapters.size - 1).distinct()
        for (i in indices) {
            val s = actualText.getValue(i)
            s.isNotBlank() shouldBe true
            s.lineSequence().firstOrNull { it.isNotBlank() }?.trim() shouldBe actual.chapters[i].title
        }
        println("FIDELITY[utf8] chapters=${actual.chapters.size} chars=${text.length} OK")
    }

    @Test
    fun `chapter byte ranges stay contiguous and cover the whole file`() {
        val text = buildNovel(chapters = 12, paragraphsPerChapter = 4)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)

        index.chapters.first().startByte shouldBe 0
        index.chapters.last().endByte shouldBe bytes.size
        index.chapters.zipWithNext().forEach { (a, b) -> a.endByte shouldBe b.startByte }
    }

    @Test
    fun `no chapter boundary splits a multibyte character`() {
        val text = buildNovel(chapters = 20, paragraphsPerChapter = 5)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)

        index.chapters.forEachIndexed { i, ch ->
            val decoded = TextEncodingDetector.decode(
                bytes.copyOfRange(ch.startByte, ch.endByte),
                index.charset,
            )
            (decoded.contains('\uFFFD')) shouldBe false
            decoded.isNotBlank() shouldBe true
        }
    }

    private fun decodeAll(bytes: ByteArray, charset: Charset): String =
        TextEncodingDetector.decode(bytes, charset)

    @Test
    fun `concatenated chapter text equals the whole decoded text`() {
        val text = buildNovel(chapters = 15, paragraphsPerChapter = 3)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val index = TxtNovelParser.parseLarge(bytes)
        val joined = index.chapters.joinToString("") { ch ->
            TextEncodingDetector.decode(bytes.copyOfRange(ch.startByte, ch.endByte), index.charset)
        }
        // Nothing dropped, nothing duplicated, order preserved.
        joined.length shouldBe decodeAll(bytes, index.charset).length
        joined shouldBe decodeAll(bytes, index.charset)
    }

    @Test
    fun `gb18030 multibyte novel keeps identical chapter text`() {
        val gbk = Charset.forName("GB18030")
        val text = buildNovel(chapters = 16, paragraphsPerChapter = 4)
        val bytes = text.toByteArray(gbk)

        val actual = TxtNovelParser.parseLarge(bytes)
        val expected = referenceIndex(bytes)
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        decodeChapters(bytes, actual) shouldBe decodeChapters(bytes, expected)
        actual.charset shouldNotBe null
        println("FIDELITY[gb18030] chapters=${actual.chapters.size} charset=${actual.charset} OK")
    }

    @Test
    fun `blank lines before headings do not shift chapter content`() {
        // Regression for the `\s` includes `\n` subtlety: the match start (and therefore the
        // chapter byte start) sits on the blank-line run, not on the heading's own line.
        val text = "\n\n\n第1章 甲\n正文一\n\n\n第2章 乙\n正文二\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val actual = TxtNovelParser.parseLarge(bytes)
        val expected = referenceIndex(bytes)
        actual.chapters.map { it.startByte } shouldBe expected.chapters.map { it.startByte }
        decodeChapters(bytes, actual) shouldBe decodeChapters(bytes, expected)

        // Chapter 1 owns both the leading blank lines and the heading, and ends right where the
        // blank run preceding chapter 2 begins (the blank run belongs to chapter 2's match), which
        // leaves the newline that terminates chapter 1's last body line inside chapter 1.
        val first = decodeChapters(bytes, actual).getValue(0)
        first shouldBe "\n\n\n第1章 甲\n正文一\n"
        first.startsWith("\n\n\n第1章 甲") shouldBe true
        val second = decodeChapters(bytes, actual).getValue(1)
        second.startsWith("\n\n第2章 乙") shouldBe true
    }
}
