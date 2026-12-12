package tachiyomi.domain.novel.content

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Regression tests for the "100% must land on the LAST chapter's last position" contract, written
 * after a device bug where a short final chapter (one that fits entirely on one screen) reported
 * `fraction = 0` and made 100% unreachable.
 *
 * The reader view resolves a within-chapter fraction to a scroll offset and back. For a chapter
 * with no scroll range that round trip used to be lossy: `offsetForFraction(1f)` returned 0 and
 * `fractionAt(0)` returned 0f, so overall progress stopped at (n-1)/n. The view now remembers the
 * requested fraction for exactly that case (see `ChapterDoc.fractionHint`); these tests pin the
 * arithmetic that the device check depends on.
 */
class NovelProgressJumpTest {

    /** Mirrors ChapterDoc's scrollable/non-scrollable fraction round trip. */
    private class DocDouble(val contentHeight: Int, val viewportHeight: Int) {
        private var hint = 0f
        private val scrollable get() = maxOf(0, contentHeight - viewportHeight)
        fun offsetForFraction(fraction: Float): Int {
            val f = fraction.coerceIn(0f, 1f)
            hint = f
            return if (scrollable > 0) (f * scrollable).toInt() else 0
        }
        fun fractionAt(offset: Int): Float =
            if (scrollable <= 0) hint else (offset.toFloat() / scrollable).coerceIn(0f, 1f)
    }

    @Test
    fun `short last chapter reports 1_0 after a 100 percent jump`() {
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400) // fits on one screen
        val offset = doc.offsetForFraction(1f)
        doc.fractionAt(offset) shouldBe 1.0f
    }

    @Test
    fun `short chapter still reports 0_0 on a normal open`() {
        // A fresh chapter open passes fraction 0; completion detection uses >= 0.99, so this must
        // stay well below it or merely opening a short chapter would credit it as read.
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400)
        val offset = doc.offsetForFraction(0f)
        doc.fractionAt(offset) shouldBe 0.0f
    }

    @Test
    fun `short chapter resume fraction is preserved`() {
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400)
        val offset = doc.offsetForFraction(0.4f)
        doc.fractionAt(offset) shouldBe 0.4f
    }

    @Test
    fun `scrollable chapter ignores the hint and derives the fraction from the offset`() {
        val doc = DocDouble(contentHeight = 5000, viewportHeight = 2400) // 2600px scrollable
        val offset = doc.offsetForFraction(1f)
        offset shouldBe 2600
        doc.fractionAt(offset) shouldBe 1.0f
        doc.fractionAt(0) shouldBe 0.0f
    }

    @Test
    fun `100 percent resolves to the last chapter at fraction 1`() {
        NovelProgress.resolve(1.0, chapterCount = 5) shouldBe NovelProgress.Target(4, 1f)
        NovelProgress.overall(4, 1f, chapterCount = 5).toFloat() shouldBe 1.0f
    }

    @Test
    fun `short last chapter reaches exactly 100 percent overall`() {
        val n = 5
        val target = NovelProgress.resolve(1.0, n)
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400)
        val fraction = doc.fractionAt(doc.offsetForFraction(target.fraction))
        // Before the fix this was 0f and the reported overall progress was 80.0%.
        NovelProgress.format(NovelProgress.overall(target.chapterIndex, fraction, n)) shouldBe "100.000"
    }

    @Test
    fun `zero percent resolves to the first chapter at fraction 0`() {
        NovelProgress.resolve(0.0, chapterCount = 5) shouldBe NovelProgress.Target(0, 0f)
        NovelProgress.format(NovelProgress.overall(0, 0f, 5)) shouldBe "0.000"
    }

    @Test
    fun `mid progress resolves and round-trips within one percent`() {
        val n = 5
        val target = NovelProgress.resolve(0.25, n)
        target.chapterIndex shouldBe 1
        target.fraction.toDouble() shouldBe (0.25 plusOrMinus 1e-4)
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400) // short -> hint path
        val fraction = doc.fractionAt(doc.offsetForFraction(target.fraction))
        NovelProgress.format(NovelProgress.overall(target.chapterIndex, fraction, n)) shouldBe "25.000"
    }

    @Test
    fun `chapter completion threshold is not reached by opening a short chapter`() {
        val completeFraction = 0.99f
        val doc = DocDouble(contentHeight = 800, viewportHeight = 2400)
        val opened = doc.fractionAt(doc.offsetForFraction(0f))
        (opened >= completeFraction) shouldBe false
    }
}
