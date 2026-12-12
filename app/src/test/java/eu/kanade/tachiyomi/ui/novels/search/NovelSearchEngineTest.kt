package eu.kanade.tachiyomi.ui.novels.search

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.domain.novel.content.TxtParagraphs

/**
 * Pure-logic tests for novel full-text search (no Android dependency):
 * snippet windowing + highlight offsets, query folding, per-paragraph caps, the shared progress
 * model, and an end-to-end pass over a fake in-memory book.
 */
class NovelSearchEngineTest {

    // --- Query normalization --------------------------------------------------------------

    @Test
    fun `blank query is rejected`() {
        NovelSearchText.normalizeQuery("   ") shouldBe ""
        NovelSearchMatcher.scanChapter(
            novelId = 1,
            novelTitle = "book",
            chapterIndex = 0,
            chapterTitle = "ch",
            blocks = listOf("hello world"),
            query = "   ",
            chapterCount = 1,
        ).hits shouldBe emptyList()
    }

    @Test
    fun `query is trimmed but its characters are not rewritten`() {
        NovelSearchText.normalizeQuery("  唇  ") shouldBe "唇"
        NovelSearchText.normalizeQuery("  Chapter  ") shouldBe "Chapter"
    }

    // --- Snippet windowing + highlight offsets --------------------------------------------

    @Test
    fun `match at paragraph start highlights the first characters`() {
        val paragraph = "唇亡齿寒也好，免死狐悲也罢，他们既心情沉重，又惊恐不安。"
        val hits = scan(listOf(paragraph), "唇亡")
        hits.size shouldBe 1
        hits[0].snippet.startsWith("唇亡") shouldBe true
        hits[0].snippet.substring(hits[0].highlightStart, hits[0].highlightEnd) shouldBe "唇亡"
        hits[0].highlightStart shouldBe 0
    }

    @Test
    fun `cjk match in the middle keeps the highlight inside a windowed snippet`() {
        val paragraph = "这是一段很长的中文段落，".repeat(8) +
            "目标词" +
            "后面还有很多内容。".repeat(8)
        val hit = scan(listOf(paragraph), "目标词").single()
        (hit.snippet.length <= NovelSearchText.SNIPPET_MAX_CHARS + 2) shouldBe true
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "目标词"
        // The window cut the paragraph on both sides, so both ellipses are present.
        hit.snippet.startsWith("…") shouldBe true
        hit.snippet.endsWith("…") shouldBe true
    }

    @Test
    fun `very long paragraph never produces a snippet longer than the window plus ellipses`() {
        val paragraph = "长".repeat(5000) + "关键词" + "长".repeat(5000)
        val hit = scan(listOf(paragraph), "关键词").single()
        (hit.snippet.length <= NovelSearchText.SNIPPET_MAX_CHARS + 2) shouldBe true
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "关键词"
        // The full paragraph is still carried for the reader's landing verification.
        hit.paragraphText.length shouldBe 10003
    }

    @Test
    fun `match at paragraph end is not cut off by the window`() {
        val paragraph = "前文".repeat(200) + "结尾词"
        val hit = scan(listOf(paragraph), "结尾词").single()
        hit.snippet.endsWith("结尾词") shouldBe true
        hit.snippet.startsWith("…") shouldBe true
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "结尾词"
    }

    @Test
    fun `snippet keeps a two line worth of context before the match`() {
        val paragraph = "前言".repeat(60) + "目标词" + "后记".repeat(60)
        val hit = scan(listOf(paragraph), "目标词").single()
        (hit.snippet.length <= NovelSearchText.SNIPPET_MAX_CHARS + 2) shouldBe true
        hit.snippet.startsWith("…") shouldBe true
        hit.snippet.endsWith("…") shouldBe true
        // ~32 chars of lead context before the highlighted keyword (plus the leading ellipsis).
        hit.highlightStart shouldBe NovelSearchText.SNIPPET_LEAD_CHARS + 1
    }

    @Test
    fun `whitespace in the paragraph is collapsed to a single line`() {
        val paragraph = "第一行\n\n第二行   与前文  关键词  后面"
        val hit = scan(listOf(paragraph), "关键词").single()
        hit.snippet.contains('\n') shouldBe false
        hit.snippet.contains("  ") shouldBe false
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "关键词"
    }

    @Test
    fun `repeated keyword produces one hit per occurrence up to the paragraph cap`() {
        val hits = scan(listOf("唇唇唇唇唇唇"), "唇")
        hits.size shouldBe NovelSearchMatcher.MAX_HITS_PER_PARAGRAPH
        hits.forEach { h -> h.snippet.substring(h.highlightStart, h.highlightEnd) shouldBe "唇" }
        // Non-overlapping occurrences: snippet offsets increase.
        hits.map { it.highlightStart }.zipWithNext().forEach { (a, b) -> (a < b) shouldBe true }
    }

    @Test
    fun `per paragraph cap can be raised to keep every occurrence`() {
        val scan = NovelSearchMatcher.scanChapter(
            novelId = 1,
            novelTitle = "b",
            chapterIndex = 0,
            chapterTitle = "c",
            blocks = listOf("a-a-a-a-a-a-a"),
            query = "a",
            chapterCount = 1,
            maxHitsPerParagraph = 10,
        )
        scan.hits.size shouldBe 7
    }

    // --- Matching semantics ---------------------------------------------------------------

    @Test
    fun `latin matching is case insensitive`() {
        val hits = scan(listOf("The Chapter of Chapterhouse"), "chapter")
        hits.size shouldBe 2
        hits.forEach { h ->
            h.snippet.substring(h.highlightStart, h.highlightEnd).lowercase() shouldBe "chapter"
        }
    }

    @Test
    fun `full width ascii query matches half width text`() {
        val hit = scan(listOf("Chapter 12"), "Ｃｈａｐｔｅｒ").single()
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "Chapter"
    }

    @Test
    fun `chinese punctuation is matched literally`() {
        val paragraph = "他说：“这样也好。”然后走了。"
        val hit = scan(listOf(paragraph), "“这样也好。”").single()
        hit.snippet.substring(hit.highlightStart, hit.highlightEnd) shouldBe "“这样也好。”"
        // A half-width variant must NOT match full-width text (no normalization of punctuation).
        scan(listOf(paragraph), "\"这样也好。\"").size shouldBe 0
    }

    @Test
    fun `matches never cross paragraph boundaries`() {
        val blocks = listOf("上半句", "下半句")
        scan(blocks, "上半句下半句").size shouldBe 0
        scan(blocks, "上半句").size shouldBe 1
    }

    @Test
    fun `paragraph ordinal counts text blocks only and keeps their order`() {
        val blocks = listOf("无关内容", "无关内容", "这里有目标词")
        val hit = scan(blocks, "目标词").single()
        hit.paragraphOrdinal shouldBe 2
        hit.paragraphText shouldBe "这里有目标词"
    }

    // --- withinChapterFraction ------------------------------------------------------------

    @Test
    fun `fraction is zero at the start of the first paragraph`() {
        val hits = scan(listOf("目标词开头", "中间段落", "结尾目标词"), "目标词")
        hits.size shouldBe 2
        hits[0].withinChapterFraction shouldBe 0f
        (hits[1].withinChapterFraction > 0f) shouldBe true
        (hits[1].withinChapterFraction <= 1f) shouldBe true
    }

    @Test
    fun `fraction is monotonically increasing across paragraphs`() {
        val blocks = (1..12).map { "第${it}段 目标词 内容内容" }
        val hits = scan(blocks, "目标词")
        hits.size shouldBe 12
        hits.map { it.withinChapterFraction }.zipWithNext().forEach { (a, b) -> (a < b) shouldBe true }
        hits.all { it.withinChapterFraction in 0f..1f } shouldBe true
    }

    @Test
    fun `fraction accounts for the position inside the matched paragraph`() {
        val early = scan(listOf("目标词" + "后".repeat(200)), "目标词").single()
        early.withinChapterFraction shouldBe 0f

        val late = scan(listOf("前".repeat(200) + "目标词"), "目标词").single()
        (late.withinChapterFraction > 0.9f) shouldBe true
        (late.withinChapterFraction <= 1f) shouldBe true

        // A match in the middle of a symmetric paragraph is ~50% through the chapter.
        val middle = scan(listOf("前".repeat(100) + "目标词" + "后".repeat(100)), "目标词").single()
        middle.withinChapterFraction shouldBe (0.5f plusOrMinus 0.05f)
    }

    @Test
    fun `fraction uses displayWidth so wide characters weigh more`() {
        val wideHit = scan(listOf("宽".repeat(50), "目标词"), "目标词").single()
        val narrowHit = scan(listOf("n".repeat(50), "目标词"), "目标词").single()
        // 100 columns of wide text before the hit vs 50 columns of narrow text.
        wideHit.withinChapterFraction shouldBe (100f / 106f plusOrMinus 1e-3f)
        narrowHit.withinChapterFraction shouldBe (50f / 56f plusOrMinus 1e-3f)
        TxtParagraphs.displayWidth("宽") shouldBe 2
        TxtParagraphs.displayWidth("n") shouldBe 1
    }

    // --- Progress model consistency -------------------------------------------------------

    @Test
    fun `overall progress always comes from NovelProgress`() {
        val hits = scan(
            blocks = listOf("目标词一", "无关", "目标词二"),
            query = "目标词",
            chapterIndex = 3,
            chapterCount = 10,
        )
        hits.size shouldBe 2
        hits.forEach { h ->
            h.overallProgress shouldBe NovelProgress.overall(h.chapterIndex, h.withinChapterFraction, 10)
        }
        // Chapter 3 of 10, at its start (0.3; the tolerance covers the float->double widening).
        hits[0].overallProgress shouldBe (0.3 plusOrMinus 1e-6)
        (hits[1].overallProgress > hits[0].overallProgress) shouldBe true
    }

    @Test
    fun `overall progress matches the reader formula for a multi chapter book`() {
        val chapters = (0 until 4).map { i ->
            NovelSearchMatcher.Chapter("第${i + 1}章", listOf("目标词", "正文"))
        }
        val hits = NovelSearchMatcher.scanAll(1, "书", chapters, "目标词")
        hits.size shouldBe 4
        hits.forEachIndexed { index, hit ->
            hit.chapterIndex shouldBe index
            hit.chapterCount shouldBe 4
            hit.overallProgress shouldBe NovelProgress.overall(index, 0f, 4)
            hit.overallProgress shouldBe (index / 4.0 plusOrMinus 1e-9)
        }
    }

    @Test
    fun `percent formatting is one decimal and matches the reader`() {
        NovelProgress.formatPercent(NovelProgress.overall(0, 0.534f, 1) * 100.0) shouldBe "53.400"
        NovelProgress.formatPercent(100.0) shouldBe "100.000"
        NovelProgress.formatPercent(0.0) shouldBe "0.000"
    }

    // --- Caps and end-to-end --------------------------------------------------------------

    @Test
    fun `total hit cap stops the scan early`() {
        val chapters = (0 until 10).map { i ->
            NovelSearchMatcher.Chapter("第${i + 1}章", (1..50).map { "目标词" })
        }
        NovelSearchMatcher.scanAll(1, "书", chapters, "目标词", totalCap = 12).size shouldBe 12
    }

    @Test
    fun `end to end search over an in memory book`() {
        val chapters = listOf(
            NovelSearchMatcher.Chapter(
                "第一章",
                listOf(
                    "总在倒计时。他们中未必每个人都喜欢昂热，但这一刻唇亡齿寒也好，免死狐悲也罢。",
                    "愣是一直没敢动……不过贴嘴的胶布倒是真给力。",
                ),
            ),
            NovelSearchMatcher.Chapter(
                "第二章",
                listOf(
                    "归国人员开公司免税呢！叔叔舔舔嘴唇：“别听你们班那个苏晓晴瞎说！”",
                    "这真是个讲故事的好天气。",
                ),
            ),
        )
        val hits = NovelSearchMatcher.scanAll(novelId = 42, novelTitle = "元老", chapters = chapters, query = "唇")

        hits.size shouldBe 2
        hits[0].novelId shouldBe 42
        hits[0].novelTitle shouldBe "元老"
        hits[0].chapterIndex shouldBe 0
        hits[0].chapterTitle shouldBe "第一章"
        hits[0].paragraphOrdinal shouldBe 0
        hits[0].snippet.substring(hits[0].highlightStart, hits[0].highlightEnd) shouldBe "唇"
        hits[1].chapterIndex shouldBe 1
        hits[1].chapterTitle shouldBe "第二章"
        hits[1].paragraphOrdinal shouldBe 0
        // The second hit is further into the book than the first.
        (hits[1].overallProgress > hits[0].overallProgress) shouldBe true
        hits.forEach { it.chapterCount shouldBe 2 }
        // Rows are addressable by a stable, unique LazyColumn key.
        hits.map { it.key }.toSet().size shouldBe 2
    }

    @Test
    fun `several matches in one paragraph are separate addressable hits`() {
        val hits = scan(listOf("唇亡齿寒，唇齿相依，唇枪舌剑。"), "唇")
        hits.size shouldBe 3
        hits.forEach { h -> h.snippet.substring(h.highlightStart, h.highlightEnd) shouldBe "唇" }
        hits.map { it.key }.toSet().size shouldBe 3
        // Distinct matches inside one paragraph still share the paragraph ordinal.
        hits.map { it.paragraphOrdinal }.toSet() shouldBe setOf(0)
    }

    @Test
    fun `hit keys differ across novels chapters and paragraphs`() {
        val a = NovelSearchMatcher.scanAll(1, "a", listOf(NovelSearchMatcher.Chapter("c", listOf("目标词"))), "目标词")
        val b = NovelSearchMatcher.scanAll(2, "b", listOf(NovelSearchMatcher.Chapter("c", listOf("目标词"))), "目标词")
        a.single().key shouldNotBe b.single().key
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun scan(
        blocks: List<String>,
        query: String,
        chapterIndex: Int = 0,
        chapterCount: Int = 1,
    ): List<NovelSearchHit> = NovelSearchMatcher.scanChapter(
        novelId = 1,
        novelTitle = "test",
        chapterIndex = chapterIndex,
        chapterTitle = "chapter",
        blocks = blocks,
        query = query,
        chapterCount = chapterCount,
    ).hits
}
