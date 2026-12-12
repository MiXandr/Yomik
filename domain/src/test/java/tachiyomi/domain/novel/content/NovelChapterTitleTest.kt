package tachiyomi.domain.novel.content

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Unit tests for [NovelChapterTitles.split].
 *
 * The splitter feeds the reader's title block (kicker / main / subtitle) and is also reused by the
 * full-text-search subsystem, so the cases below double as the behavioural contract: every split
 * must *cover the source title exactly once* and `main` must never be blank.
 */
class NovelChapterTitleTest {

    private fun load(raw: String): NovelTitleParts = NovelChapterTitles.split(raw)

    /**
     * Whitespace and pure glue separators are ignored on both sides: a kicker may legitimately be
     * separated from the main title where the source glued them (`第一章剑来` -> kicker `第一章` +
     * main `剑来`), and the dash/`·`/`:` joining a title to its Latin subtitle belongs to neither
     * rendered line (`白帝城 - Bai Di Cheng` -> `白帝城` + `Bai Di Cheng`).
     */
    private fun squash(s: String): String =
        s.replace(Regex("[\\s\\u3000\\-—–·:：|｜]+"), "")

    /**
     * The invariant every split must satisfy: the three roles, in order, reproduce the source text
     * with nothing duplicated and nothing dropped, and `main` is never blank.
     */
    private fun assertCoversExactlyOnce(raw: String) {
        val parts = load(raw)
        parts.main.isNotBlank() shouldBe true
        val joined = squash(listOfNotNull(parts.kicker, parts.main, parts.subtitle).joinToString(""))
        joined shouldBe squash(raw)
    }

    @Test
    fun `numbered cjk chapter splits into kicker and main`() {
        load("第一章 剑来") shouldBe NovelTitleParts(kicker = "第一章", main = "剑来", subtitle = null)
        load("第四幕 元老") shouldBe NovelTitleParts(kicker = "第四幕", main = "元老", subtitle = null)
        load("第一卷 白帝城") shouldBe NovelTitleParts(kicker = "第一卷", main = "白帝城", subtitle = null)
        load("第3章 剑来") shouldBe NovelTitleParts(kicker = "第3章", main = "剑来", subtitle = null)
        load("第 3 章 剑来") shouldBe NovelTitleParts(kicker = "第 3 章", main = "剑来", subtitle = null)
    }

    @Test
    fun `numbered cjk chapter without separator still splits`() {
        // TXT novels routinely glue the title to the marker; the measure word delimits it.
        load("第一章剑来") shouldBe NovelTitleParts(kicker = "第一章", main = "剑来", subtitle = null)
    }

    @Test
    fun `bare prefix kickers split only when delimited`() {
        load("序幕 白帝城") shouldBe NovelTitleParts(kicker = "序幕", main = "白帝城", subtitle = null)
        load("楔子 引子") shouldBe NovelTitleParts(kicker = "楔子", main = "引子", subtitle = null)
        // No delimiter: "尾声之后" is one title, not kicker "尾声" + main "之后".
        load("尾声之后") shouldBe NovelTitleParts(kicker = null, main = "尾声之后", subtitle = null)
    }

    @Test
    fun `latin subtitle is split off the chinese main title`() {
        load("白帝城 Bai Di Cheng") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城", subtitle = "Bai Di Cheng")
        load("第四幕 元老 Old Head") shouldBe
            NovelTitleParts(kicker = "第四幕", main = "元老", subtitle = "Old Head")
    }

    @Test
    fun `subtitle separator glue is dropped from both roles`() {
        load("白帝城 - Bai Di Cheng") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城", subtitle = "Bai Di Cheng")
        load("白帝城 · Bai Di Cheng") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城", subtitle = "Bai Di Cheng")
    }

    @Test
    fun `chinese punctuation is never swallowed into the subtitle`() {
        // Full-width parenthesis around the Latin run: nothing can be promoted safely.
        load("白帝城（Bai Di Cheng）") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城（Bai Di Cheng）", subtitle = null)
        // Trailing Chinese punctuation after the Latin run.
        load("白帝城 Bai Di Cheng！") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城 Bai Di Cheng！", subtitle = null)
    }

    @Test
    fun `lone number is not a subtitle`() {
        load("白帝城 3") shouldBe NovelTitleParts(kicker = null, main = "白帝城 3", subtitle = null)
        load("第一卷 3") shouldBe NovelTitleParts(kicker = "第一卷", main = "3", subtitle = null)
    }

    @Test
    fun `already english title keeps kicker and main without subtitle`() {
        load("Chapter 3 The Road") shouldBe
            NovelTitleParts(kicker = "Chapter 3", main = "The Road", subtitle = null)
        load("Prologue A Quiet Night") shouldBe
            NovelTitleParts(kicker = "Prologue", main = "A Quiet Night", subtitle = null)
    }

    @Test
    fun `single token title has no kicker and no subtitle`() {
        load("正文") shouldBe NovelTitleParts(kicker = null, main = "正文", subtitle = null)
        load("剑来") shouldBe NovelTitleParts(kicker = null, main = "剑来", subtitle = null)
    }

    @Test
    fun `title that is only its own kicker stays whole in main`() {
        // An empty main would render an empty title block, so the source is kept verbatim.
        load("第一章") shouldBe NovelTitleParts(kicker = null, main = "第一章", subtitle = null)
        load("序章") shouldBe NovelTitleParts(kicker = null, main = "序章", subtitle = null)
        load("Chapter 3") shouldBe NovelTitleParts(kicker = null, main = "Chapter 3", subtitle = null)
    }

    @Test
    fun `blank and whitespace input degrade to empty main`() {
        load("") shouldBe NovelTitleParts(kicker = null, main = "", subtitle = null)
        load("   ") shouldBe NovelTitleParts(kicker = null, main = "", subtitle = null)
        load("\u3000\u3000") shouldBe NovelTitleParts(kicker = null, main = "", subtitle = null)
    }

    @Test
    fun `inner whitespace runs collapse to single spaces`() {
        load("第一章\u3000\u3000剑来") shouldBe NovelTitleParts(kicker = "第一章", main = "剑来", subtitle = null)
        load("  白帝城   Bai   Di  Cheng  ") shouldBe
            NovelTitleParts(kicker = null, main = "白帝城", subtitle = "Bai Di Cheng")
    }

    @Test
    fun `every sample covers its source exactly once`() {
        val samples = listOf(
            "第一章 剑来",
            "第一章剑来",
            "第四幕 元老",
            "第四幕 元老 Old Head",
            "序幕 白帝城",
            "白帝城 Bai Di Cheng",
            "白帝城 - Bai Di Cheng",
            "白帝城 · Bai Di Cheng",
            "白帝城（Bai Di Cheng）",
            "白帝城 3",
            "第一卷第001章 剑来",
            "Chapter 3 The Road",
            "Prologue A Quiet Night",
            "正文",
            "尾声之后",
            "番外 一 雪夜",
            "大结局 白帝城 Bai Di Cheng",
            "第 十 章 剑来",
        )
        samples.forEach { assertCoversExactlyOnce(it) }
    }
}

/**
 * Unit tests for [NovelChapterTitles.resolve] — the chapter-head resolution that stops a chapter
 * title from rendering twice.
 *
 * The reader draws its own title block; the chapter's XHTML also carries the same title as a
 * leading run of headings. `resolve` decides which of those leading blocks are duplicates to
 * absorb, and recovers the chapter number / Latin subtitle that the parsed title alone loses.
 */
class NovelChapterTitlesResolveTest {

    private fun leading(vararg texts: String) =
        texts.map { NovelChapterTitles.LeadingBlock(it, isHeading = true) }

    @Test
    fun `marker plus title plus latin becomes a full three-row title`() {
        // Exactly the shape of the user's EPUB chapter head:
        //   <h3>第二十幕</h3><h1>漆黑之日</h1><h2>Dark Night</h2>
        val resolved = NovelChapterTitles.resolve(
            title = "漆黑之日",
            leading = leading("第二十幕", "漆黑之日", "Dark Night"),
        )
        resolved.parts shouldBe NovelTitleParts(
            kicker = "第二十幕",
            main = "漆黑之日",
            subtitle = "Dark Night",
        )
        resolved.absorbedIndices shouldBe 0..2
    }

    @Test
    fun `marker plus title without a subtitle absorbs only those two`() {
        val resolved = NovelChapterTitles.resolve(
            title = "漆黑之日",
            leading = leading("第二十幕", "漆黑之日"),
        )
        resolved.parts shouldBe NovelTitleParts(kicker = "第二十幕", main = "漆黑之日", subtitle = null)
        resolved.absorbedIndices shouldBe 0..1
    }

    @Test
    fun `title alone is absorbed and keeps the parsed split`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 剑来",
            leading = leading("第一章 剑来"),
        )
        resolved.parts shouldBe NovelTitleParts(kicker = "第一章", main = "剑来", subtitle = null)
        resolved.absorbedIndices shouldBe 0..0
    }

    @Test
    fun `title plus latin recovers the subtitle`() {
        val resolved = NovelChapterTitles.resolve(
            title = "白帝城",
            leading = leading("白帝城", "Bai Di Cheng"),
        )
        resolved.parts shouldBe NovelTitleParts(kicker = null, main = "白帝城", subtitle = "Bai Di Cheng")
        resolved.absorbedIndices shouldBe 0..1
    }

    @Test
    fun `a content heading that is not the chapter title is never absorbed`() {
        // A scene subtitle inside the chapter must keep rendering as a real heading.
        val resolved = NovelChapterTitles.resolve(
            title = "第二十幕 漆黑之日",
            leading = leading("机场"),
        )
        resolved.absorbedIndices shouldBe null
    }

    @Test
    fun `a latin block that is not a rendering of the title is not taken as subtitle`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第二十幕 漆黑之日",
            leading = leading("第二十幕", "漆黑之日", "Chapter Summary"),
        )
        resolved.parts.subtitle shouldBe null
        resolved.absorbedIndices shouldBe 0..1
    }

    @Test
    fun `no leading headings keeps the parsed title`() {
        val resolved = NovelChapterTitles.resolve(title = "第三章 剑来", leading = emptyList())
        resolved.parts shouldBe NovelChapterTitles.split("第三章 剑来")
        resolved.absorbedIndices shouldBe null
    }

    @Test
    fun `a chapter that is nothing but its marker keeps one row`() {
        val resolved = NovelChapterTitles.resolve(title = "序幕", leading = leading("序幕"))
        resolved.parts.main shouldBe "序幕"
        resolved.absorbedIndices shouldBe 0..0
    }
}

/**
 * The two cases the user called out explicitly: a body paragraph that happens to equal the chapter
 * title, and the same words appearing again in the middle of the chapter.
 *
 * [NovelChapterTitles.resolve] only ever looks at the chapter's **leading heading run**, and only
 * absorbs entries that are headings repeating the title. It is never a global text deletion, so a
 * body paragraph is untouched no matter what it says.
 */
class NovelChapterTitlesBodySafetyTest {

    @Test
    fun `a body paragraph equal to the title is not part of the heading run`() {
        // No leading headings at all: the title text as a normal paragraph must stay in the body.
        val resolved = NovelChapterTitles.resolve(title = "漆黑之日", leading = emptyList())
        resolved.absorbedIndices shouldBe null
        resolved.parts.main shouldBe "漆黑之日"
    }

    @Test
    fun `repeated title text later in the chapter can never be absorbed`() {
        // resolve() only considers the chapter's OPENING run and stops at the first block that
        // cannot be the head. Here block 0 is an ordinary paragraph that is not the title, so the
        // run stops immediately — a later repeat of the title text is structurally out of reach.
        val resolved = NovelChapterTitles.resolve(
            title = "第二十幕 漆黑之日",
            leading = listOf(
                NovelChapterTitles.LeadingBlock("东京都，成田机场。", isHeading = false),
                NovelChapterTitles.LeadingBlock("第二十幕 漆黑之日", isHeading = false),
            ),
        )
        resolved.absorbedIndices shouldBe null
    }

    @Test
    fun `leading heading that is not the title keeps rendering`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第二十幕 漆黑之日",
            leading = listOf(NovelChapterTitles.LeadingBlock("登场人物", isHeading = true)),
        )
        resolved.absorbedIndices shouldBe null
    }
}

/**
 * TXT chapters carry no `<h1>` markup: their opening plain paragraph IS the heading line that the
 * scanner cut the chapter at. It repeats the chapter title verbatim, so it must be absorbed —
 * otherwise the title renders twice (once in the title block, once as the first body line).
 */
class NovelChapterTitlesTxtHeadTest {

    private fun block(text: String, heading: Boolean = false) =
        NovelChapterTitles.LeadingBlock(text, isHeading = heading)

    @Test
    fun `txt first paragraph repeating the title is absorbed`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 元老 Old Head",
            leading = listOf(block("第一章 元老 Old Head")),
        )
        resolved.parts shouldBe NovelTitleParts(
            kicker = "第一章",
            main = "元老",
            subtitle = "Old Head",
        )
        resolved.absorbedIndices shouldBe 0..0
    }

    @Test
    fun `txt first paragraph repeating the main title is absorbed`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 元老",
            leading = listOf(block("第一章  元老")),
        )
        resolved.absorbedIndices shouldBe 0..0
    }

    @Test
    fun `txt first paragraph that merely starts like the title is kept`() {
        // A real opening paragraph mentioning the chapter name must stay in the body.
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 元老",
            leading = listOf(block("第一章 元老走进教堂，坐下。")),
        )
        resolved.absorbedIndices shouldBe null
    }

    @Test
    fun `only the first block can be a txt head`() {
        // Block 2 is a heading-shaped repeat, block 1 is ordinary text: nothing is absorbed.
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 元老",
            leading = listOf(block("普通开头。"), block("第一章 元老", heading = true)),
        )
        resolved.absorbedIndices shouldBe null
    }

    @Test
    fun `txt head followed by latin subtitle`() {
        val resolved = NovelChapterTitles.resolve(
            title = "第一章 元老 Old Head",
            leading = listOf(block("第一章 元老"), block("Old Head", heading = true)),
        )
        resolved.parts.subtitle shouldBe "Old Head"
        resolved.absorbedIndices shouldBe 0..1
    }
}
