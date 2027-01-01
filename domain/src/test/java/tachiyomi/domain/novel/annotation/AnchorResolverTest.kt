package tachiyomi.domain.novel.annotation

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class AnchorResolverTest {

    private fun joinedText(blocks: List<AnchorBlock>): String =
        blocks.filter { it.selectable }.joinToString("\n") { it.rawText }

    private fun makeAnchor(
        blocks: List<AnchorBlock>,
        startBlock: Int,
        startUtf16: Int,
        endBlock: Int,
        endUtf16: Int,
        withHash: Boolean = true,
        elementId: String? = null,
    ): TextAnchorV1 {
        val slices = blocks
            .filter { it.selectable && it.ordinal in startBlock..endBlock }
            .sortedBy { it.ordinal }
            .map { block ->
                val s = if (block.ordinal == startBlock) startUtf16 else 0
                val e = if (block.ordinal == endBlock) endUtf16 else block.rawText.length
                block.rawText.substring(s, e)
            }
        val canonical = slices.filter { it.isNotEmpty() }.joinToString("\n")

        // Reconstruct context in chapter order around the selection.
        val ordered = blocks.filter { it.selectable }.sortedBy { it.ordinal }
        val sb = StringBuilder()
        var globalStart = -1
        var globalEnd = -1
        for (block in ordered) {
            if (sb.isNotEmpty()) sb.append('\n')
            val cs = sb.length
            sb.append(block.rawText)
            val ce = sb.length
            if (block.ordinal == startBlock) globalStart = cs + startUtf16
            if (block.ordinal == endBlock) globalEnd = cs + endUtf16
        }
        val fullText = sb.toString()
        val contextBefore = fullText.substring(0, globalStart).takeLast(24)
        val contextAfter = fullText.substring(globalEnd).take(24)
        val ids = blocks.firstOrNull { it.ordinal == startBlock }?.elementIds.orEmpty()

        return TextAnchorV1(
            chapterKey = "chapter-1",
            chapterIndexHint = 0,
            startBlock = startBlock,
            startUtf16 = startUtf16,
            endBlock = endBlock,
            endUtf16 = endUtf16,
            quoteText = canonical,
            quoteTail = canonical.takeLast(24),
            quoteLength = if (withHash) canonical.length else 0,
            quoteHash = if (withHash) AnchorResolver.quoteHash(canonical) else "",
            contextBefore = contextBefore,
            contextAfter = contextAfter,
            startElementId = elementId ?: ids.firstOrNull(),
            endElementId = elementId,
        )
    }

    @Test
    fun `EXACT resolves by ordinal not list position`() {
        val blocks = listOf(
            AnchorBlock(ordinal = 20, rawText = "第二十段 目标句子 末尾"),
            AnchorBlock(ordinal = 10, rawText = "第十段 前面的内容"),
            AnchorBlock(ordinal = 30, rawText = "第三十段"),
        )
        val anchor = makeAnchor(blocks, startBlock = 20, startUtf16 = 5, endBlock = 20, endUtf16 = 9)
        anchor.quoteText shouldBe "目标句子"

        val result = AnchorResolver.resolve(anchor, blocks)
        result.status shouldBe AnchorResolutionStatus.EXACT
        result.score shouldBe 1.0
        result.ranges shouldContainExactly listOf(ResolvedRawRange(20, 5, 9))
    }

    @Test
    fun `EXACT falls back to quoteText when length and hash are missing`() {
        val blocks = listOf(AnchorBlock(0, "abcdefgh"))
        val anchor = makeAnchor(blocks, 0, 2, 0, 6, withHash = false)
        AnchorResolver.resolve(anchor, blocks).status shouldBe AnchorResolutionStatus.EXACT

        val wrongQuote = anchor.copy(quoteText = "不是这段文字")
        val result = AnchorResolver.resolve(wrongQuote, blocks)
        result.status shouldBe AnchorResolutionStatus.ORPHANED
        result.ranges shouldBe emptyList()
    }

    @Test
    fun `EXACT non selectable start or end block is not accepted`() {
        val blocks = listOf(
            AnchorBlock(0, "正常段落", selectable = true),
            AnchorBlock(1, "吸收占位段", selectable = false),
        )
        val anchor = makeAnchor(listOf(blocks[0], blocks[1].copy(selectable = true)), 1, 0, 1, 2, withHash = false)
        val result = AnchorResolver.resolve(anchor, blocks)
        (result.status == AnchorResolutionStatus.EXACT) shouldBe false
    }

    @Test
    fun `EXACT cross block quote joins non empty slices and covers middle blocks`() {
        val blocks = listOf(
            AnchorBlock(0, "alpha beta"),
            AnchorBlock(1, "middle line"),
            AnchorBlock(2, "gamma delta"),
        )
        val anchor = makeAnchor(blocks, startBlock = 0, startUtf16 = 6, endBlock = 2, endUtf16 = 5)
        anchor.quoteText shouldBe "beta\nmiddle line\ngamma"

        val result = AnchorResolver.resolve(anchor, blocks)
        result.status shouldBe AnchorResolutionStatus.EXACT
        result.ranges shouldContainExactly listOf(
            ResolvedRawRange(0, 6, 10),
            ResolvedRawRange(1, 0, 11),
            ResolvedRawRange(2, 0, 5),
        )
    }

    @Test
    fun `CONTEXT_RECOVERED after inserting a paragraph before target block`() {
        val original = listOf(
            AnchorBlock(0, "这是第一章开头，天气晴朗，大家正在院子里聊天。"),
            AnchorBlock(1, "他低声说：风起于青萍之末，这句话值得记住。", elementIds = listOf("p-key")),
            AnchorBlock(2, "随后的日子平静如水，大家都在等待消息传来。"),
        )
        val anchor = makeAnchor(original, startBlock = 1, startUtf16 = 5, endBlock = 1, endUtf16 = 20)
        anchor.quoteText shouldContain "风起于青萍"

        val updated = listOf(
            AnchorBlock(0, "新插入的一段前言：今天额外补充了作者修订的背景说明。"),
            AnchorBlock(1, original[0].rawText),
            AnchorBlock(2, original[1].rawText, elementIds = listOf("p-key")),
            AnchorBlock(3, original[2].rawText),
        )

        val result = AnchorResolver.resolve(anchor, updated)
        result.status shouldBe AnchorResolutionStatus.CONTEXT_RECOVERED
        (result.score >= 0.85) shouldBe true
        result.ranges shouldContainExactly listOf(ResolvedRawRange(2, 5, 20))
    }

    @Test
    fun `CONTEXT_RECOVERED cross block quote after shift preserves per block ranges`() {
        val original = listOf(
            AnchorBlock(0, "前文背景介绍段落，包含足够多的上下文文字以便定位。"),
            AnchorBlock(1, "第一段开头内容加上被标记的前半部分引文。"),
            AnchorBlock(2, "第二段的整段内容也会被一起选中。"),
            AnchorBlock(3, "第三段里被标记的后半部分引文结束啦。"),
            AnchorBlock(4, "后文总结与后续说明文字，用来提供后置语境。"),
        )
        val anchor = makeAnchor(original, startBlock = 1, startUtf16 = 10, endBlock = 3, endUtf16 = 12)

        val updated = listOf(
            AnchorBlock(0, "突然多出来的一章题记，改变后续所有块的序号。"),
            AnchorBlock(1, original[0].rawText),
            AnchorBlock(2, original[1].rawText),
            AnchorBlock(3, original[2].rawText),
            AnchorBlock(4, original[3].rawText),
            AnchorBlock(5, original[4].rawText),
        )

        val result = AnchorResolver.resolve(anchor, updated)
        result.status shouldBe AnchorResolutionStatus.CONTEXT_RECOVERED
        result.ranges shouldContainExactly listOf(
            ResolvedRawRange(2, 10, original[1].rawText.length),
            ResolvedRawRange(3, 0, original[2].rawText.length),
            ResolvedRawRange(4, 0, 12),
        )
    }

    @Test
    fun `startElementId distinguishes two identical quotes with different contexts`() {
        val targetText = "完全相同的引文内容片段"
        val original = listOf(
            AnchorBlock(0, "远端另一处上下文甲乙丙丁。$targetText。完全不同的后续内容"),
            AnchorBlock(1, "原文位置前文提示句子。$targetText。原文位置后文提示句子。", elementIds = listOf("target-anchor")),
        )
        val anchor = makeAnchor(
            original,
            1,
            "原文位置前文提示句子。".length,
            1,
            "原文位置前文提示句子。".length + targetText.length,
            elementId = "target-anchor",
        )

        // Move the target block far away and rewrite its surrounding text so context alone is weak;
        // elementId and exact hash together identify it uniquely despite the decoy hash candidate.
        val updated = listOf(
            AnchorBlock(0, "远端另一处上下文甲乙丙丁。$targetText。完全不同的后续内容"),
            AnchorBlock(1, "被重写的前置语境一。$targetText。被重写的后置语境一", elementIds = listOf("target-anchor")),
        )
        val result = AnchorResolver.resolve(anchor, updated)
        result.status shouldBe AnchorResolutionStatus.CONTEXT_RECOVERED
        result.ranges shouldContainExactly listOf(ResolvedRawRange(1, "被重写的前置语境一。".length, "被重写的前置语境一。".length + targetText.length))
    }

    @Test
    fun `ORPHANED returns empty ranges when quoted text disappeared`() {
        val original = listOf(
            AnchorBlock(0, "一段独特的原文内容，包含彩虹独角兽四个字的特殊标记。"),
            AnchorBlock(1, "另一段完全不同的普通内容。"),
        )
        val anchor = makeAnchor(original, 0, 7, 0, 20)
        val modified = listOf(
            AnchorBlock(0, "这段已经被彻底改写替换了，完全没有任何原来的措辞。"),
            AnchorBlock(1, "另一段完全不同的普通内容。"),
        )

        val result = AnchorResolver.resolve(anchor, modified)
        result.status shouldBe AnchorResolutionStatus.ORPHANED
        result.ranges shouldBe emptyList()
    }

    @Test
    fun `ORPHANED on ambiguous repeated short phrases with similar contexts`() {
        val sentence = "前缀语境。重复短句。后缀语境。"
        val startOffset = "前缀语境。".length
        val original = listOf(
            AnchorBlock(0, sentence),
            AnchorBlock(1, "其他过渡段落文字。"),
        )
        val anchor = makeAnchor(original, 0, startOffset, 0, startOffset + "重复短句".length, withHash = false)
        // Remove hash requirement so exact hash tie-break cannot resolve ambiguity; also drop hash from anchor.
        val noHashAnchor = anchor.copy(quoteHash = "", quoteLength = 0, startElementId = null)

        val updated = listOf(
            AnchorBlock(0, "原文第一句已经被删除改成了毫不相干的新句子内容。"),
            AnchorBlock(1, sentence),
            AnchorBlock(2, sentence),
        )
        val result = AnchorResolver.resolve(noHashAnchor, updated)
        result.status shouldBe AnchorResolutionStatus.ORPHANED
        result.ranges shouldBe emptyList()
    }

    @Test
    fun `surrogate pairs are never cut in half during snap and recovery`() {
        val text = "开头😀😀结尾的特殊句子内容"
        AnchorResolver.snapToCodePointBoundary(text, 3) shouldBe 2 // index 2..3 is first emoji

        val blocks = listOf(
            AnchorBlock(0, "前面引导句内容。$text。后面补充说明内容"),
            AnchorBlock(1, "另一段无关紧要的段落。"),
        )
        val emojiStart = text.indexOf("😀") + "前面引导句内容。".length
        val anchor = makeAnchor(blocks, 0, emojiStart, 0, emojiStart + 4)
        anchor.quoteText shouldBe "😀😀"

        // Deliberately point anchor start mid-surrogate: snapping back yields the intact emoji slice
        // so the quote hash still matches EXACT without ever cutting the surrogate pair in half.
        val midPairStart = emojiStart + 1
        val corrupted = anchor.copy(startUtf16 = midPairStart)
        val exactSnapped = AnchorResolver.resolve(corrupted, blocks)
        exactSnapped.status shouldBe AnchorResolutionStatus.EXACT
        exactSnapped.ranges shouldContainExactly listOf(ResolvedRawRange(0, emojiStart, emojiStart + 4))

        // Recovery still lands on clean code point boundaries with emoji text intact.
        val updated = listOf(AnchorBlock(0, "插入的新引导段落改变了块序号。"), blocks[0].copy(ordinal = 1), blocks[1].copy(ordinal = 2))
        val recovered = AnchorResolver.resolve(anchor, updated)
        recovered.status shouldBe AnchorResolutionStatus.CONTEXT_RECOVERED
        val r = recovered.ranges.single()
        val raw = updated.first { it.ordinal == r.block }.rawText
        (Character.isLowSurrogate(raw[r.rawStart])) shouldBe false
        (Character.isHighSurrogate(raw[r.rawEnd - 1])) shouldBe false
        raw.substring(r.rawStart, r.rawEnd) shouldBe "😀😀"
    }

    @Test
    fun `resolved ranges never include non selectable blocks`() {
        val blocks = listOf(
            AnchorBlock(0, "abc", selectable = true),
            AnchorBlock(1, "占位", selectable = false),
            AnchorBlock(2, "def", selectable = true),
        )
        val canonical = "abc\ndef"
        val anchor = TextAnchorV1(
            chapterKey = "chapter-1",
            startBlock = 0,
            startUtf16 = 0,
            endBlock = 2,
            endUtf16 = 3,
            quoteText = canonical,
            quoteLength = canonical.length,
            quoteHash = AnchorResolver.quoteHash(canonical),
        )
        val result = AnchorResolver.resolve(anchor, blocks)
        result.status shouldBe AnchorResolutionStatus.EXACT
        result.ranges shouldContainExactly listOf(ResolvedRawRange(0, 0, 3), ResolvedRawRange(2, 0, 3))
    }
}
