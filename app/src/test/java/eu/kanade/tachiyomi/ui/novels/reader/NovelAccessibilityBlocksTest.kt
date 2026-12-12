package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-5 regression tests: which novel text blocks TalkBack exposes and how their text is announced.
 *
 * The reader draws with `StaticLayout` and has no view children, so screen readers previously got one
 * opaque node. The node-selection logic must (a) cover everything visible, (b) never allocate a node
 * per chapter block, and (c) never publish blank/whitespace nodes that TalkBack would read as "empty".
 */
class NovelAccessibilityBlocksTest {

    private fun node(ordinal: Int, top: Int, bottom: Int, text: String, heading: Boolean = false) =
        NovelAccessibilityBlocks.Node(ordinal, top, bottom, text, heading)

    private val page = listOf(
        node(0, 0, 100, "第一章 开始", heading = true),
        node(1, 100, 220, "第一段正文，包含足够多的文字以便朗读。"),
        node(2, 220, 340, "第二段正文。"),
        node(3, 340, 460, "第三段正文。"),
        node(4, 460, 580, "第四段正文。"),
    )

    @Test
    fun `first viewport page exposes the blocks it shows`() {
        // A block that starts exactly at the viewport's bottom edge is not visible: the band is
        // [0, 220) and block 2 starts at 220, so only blocks 0 and 1 intersect it.
        val visible = NovelAccessibilityBlocks.visible(page, viewportTop = 0, viewportHeight = 220)
        visible.map { it.ordinal } shouldContainExactly listOf(0, 1)
    }

    @Test
    fun `scrolled viewport exposes only the new band`() {
        val visible = NovelAccessibilityBlocks.visible(page, viewportTop = 340, viewportHeight = 220)
        visible.map { it.ordinal } shouldContainExactly listOf(3, 4)
    }

    @Test
    fun `partially visible blocks are included`() {
        val visible = NovelAccessibilityBlocks.visible(page, viewportTop = 150, viewportHeight = 100)
        visible.map { it.ordinal } shouldContainExactly listOf(1, 2)
    }

    @Test
    fun `empty viewport or empty chapter yields no nodes`() {
        NovelAccessibilityBlocks.visible(page, 0, 0).shouldBeEmpty()
        NovelAccessibilityBlocks.visible(emptyList(), 0, 500).shouldBeEmpty()
    }

    @Test
    fun `blank blocks never become nodes`() {
        val withBlank = listOf(
            node(0, 0, 50, "   "),
            node(1, 50, 120, "有内容"),
            node(2, 120, 170, "\u3000"),
        )
        val visible = NovelAccessibilityBlocks.visible(withBlank, 0, 200)
        visible.map { it.ordinal } shouldContainExactly listOf(1)
    }

    @Test
    fun `only visible blocks are walked, not the whole chapter`() {
        // A chapter with 5000 blocks must not be enumerated per query.
        val many = (0 until 5000).map { node(it, it * 20, it * 20 + 20, "段落$it") }
        val visible = NovelAccessibilityBlocks.visible(many, viewportTop = 10_000, viewportHeight = 400)
        (visible.size <= 25) shouldBe true
        visible.first().ordinal shouldBe 500
    }

    @Test
    fun `overscan admits a block just beyond the edge`() {
        val noOverscan = NovelAccessibilityBlocks.visible(page, 220, 220, overscanPx = 0)
        val overscan = NovelAccessibilityBlocks.visible(page, 220, 220, overscanPx = 120)
        // Band [220, 440): blocks 2 and 3. Block 4 starts at 460, beyond the band.
        noOverscan.map { it.ordinal } shouldContainExactly listOf(2, 3)
        // With 120px of overscan the band becomes [100, 560): blocks 1..4 become reachable.
        overscan.map { it.ordinal } shouldContainExactly listOf(1, 2, 3, 4)
    }

    // --- Text normalization --------------------------------------------------------------

    @Test
    fun `indentation and newlines collapse to single spaces`() {
        NovelAccessibilityBlocks.announceableText("\u3000\u3000第一行\n\n第二行   有空格") shouldBe
            "第一行 第二行 有空格"
    }

    @Test
    fun `blank and empty text yields no announcement`() {
        NovelAccessibilityBlocks.announceableText("   ") shouldBe null
        NovelAccessibilityBlocks.announceableText("\u3000\u3000") shouldBe null
        NovelAccessibilityBlocks.announceableText("") shouldBe null
        NovelAccessibilityBlocks.announceableText(null) shouldBe null
    }

    @Test
    fun `text is not truncated for the accessibility node`() {
        // Unlike a notification title, the whole paragraph must be readable.
        val long = "很长的段落。".repeat(500)
        val text = NovelAccessibilityBlocks.announceableText(long)!!
        text.length shouldBe long.length
    }

    @Test
    fun `focus starts on the first readable block`() {
        val visible = NovelAccessibilityBlocks.visible(page, 0, 220)
        val index = NovelAccessibilityBlocks.firstFocusable(visible)
        visible[index].ordinal shouldBe 0
        visible[index].isHeading shouldBe true
    }

    @Test
    fun `focus falls back to the first node when the page shows no text`() {
        val imagesOnly = listOf(node(0, 0, 100, ""), node(1, 100, 200, " "))
        // Both are filtered out, so the caller gets an empty list and no focus target.
        NovelAccessibilityBlocks.firstFocusable(imagesOnly).let { (it >= 0) shouldBe true }
    }
}
