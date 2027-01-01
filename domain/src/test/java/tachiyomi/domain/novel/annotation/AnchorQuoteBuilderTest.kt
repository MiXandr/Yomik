package tachiyomi.domain.novel.annotation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AnchorQuoteBuilderTest {

    @Test
    fun rebuiltFragmentAnchorResolvesExactly() {
        val blocks = listOf(
            AnchorBlock(0, "甲乙丙丁戊己庚辛", listOf("p0")),
            AnchorBlock(1, "第二段壬癸子丑", listOf("p1")),
        )
        val whole = TextAnchorV1(
            chapterKey = "file:a.txt",
            startBlock = 0,
            startUtf16 = 0,
            endBlock = 1,
            endUtf16 = 4,
        )
        val withQuote = AnchorQuoteBuilder.forRange(
            whole,
            HighlightRangeMath.BlockRange(0, 0, 1, 4),
            blocks,
        )
        val fragment = AnchorQuoteBuilder.forRange(
            withQuote,
            HighlightRangeMath.BlockRange(0, 2, 1, 2),
            blocks,
        )
        assertEquals("丙丁戊己庚辛\n第二", fragment.quoteText)
        assertEquals(AnchorResolutionStatus.EXACT, AnchorResolver.resolve(fragment, blocks).status)
        assertEquals(HighlightRangeMath.BlockRange(0, 2, 1, 2), fragment.let {
            HighlightRangeMath.BlockRange(it.startBlock, it.startUtf16, it.endBlock, it.endUtf16)
        })
    }
}
