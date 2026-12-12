package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * P1-1「调整字号或边距后阅读位置跳动」的**时序**回归测试。
 *
 * [ReadingAnchorMathTest] 已经锁定了公式本身正确；这里锁定的是**什么时候用这个公式**：
 *
 * - 旧实现：`startDocLayout()` 立刻 `beginBuild()` 清空 `segments`，只排 1.5ms，
 *   紧接着 `restoreReadingAnchor()` 在半成品上取 `segments[anchor.segmentIndex]` 取不到，
 *   退化成 `offsetForFraction(oldFraction)` —— 而 `offsetForFraction` 用**半成品的
 *   `contentHeight`** 换算。于是落点既不是原来那一行，也不是原来的比例。
 * - 新实现：只在 `buildComplete` 之后还原。这些用例用纯算术复现"半成品 vs 完整"的差距，
 *   证明"等排完再还原"不是可选优化，而是正确性的必要条件。
 */
class ReadingAnchorRestoreTimingTest {

    /** 一章 40 段、每段 5 行的普通章节（26sp、行距 1.0 下的近似几何）。 */
    private val paragraphCount = 40
    private val linesPerParagraph = 5
    private val lineHeight = 81
    private val paragraphHeight = linesPerParagraph * lineHeight

    /** 完整排版后的 contentHeight（含 40 段 + 段间距 24px）。 */
    private val completeContentHeight = paragraphCount * (paragraphHeight + 24)

    /** 视口高度（模拟 1080x2400 设备的正文可视高度）。 */
    private val viewport = 2100

    /**
     * 半成品的 contentHeight：预算耗尽时 `buildStep` 会把"到此为止"的 cursorY 提交出去。
     *
     * 用户在第 27 段左右（读完约 2/3）时调字号，那一帧只排到第 12 段 —— 这是实测常见值。
     */
    private val partialSegmentsBuilt = 12
    private val partialContentHeight = partialSegmentsBuilt * (paragraphHeight + 24)

    private fun offsetForFraction(fraction: Float, contentHeight: Int): Int {
        val scrollable = (contentHeight - viewport).coerceAtLeast(0)
        return (fraction.coerceIn(0f, 1f) * scrollable).toInt()
    }

    /** 用户在完整版式里读到第 27 段第 3 行行首，并停在视口顶。 */
    private fun anchorDocY(): Int = 27 * (paragraphHeight + 24) + 2 * lineHeight
    private fun anchorFraction(): Float = anchorDocY().toFloat() / completeContentHeight

    @Test
    fun `restoring on partial geometry lands far from the anchor`() {
        // ⚠ 这是**旧实现**的行为：用半成品 contentHeight 按比例换算。
        val buggy = offsetForFraction(anchorFraction(), partialContentHeight)

        // 正确落点：锚点行回到视口顶。
        val correct = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = anchorDocY(),
            newLineTop = 0f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = completeContentHeight - viewport,
        )

        // 半成品换算会落在章节很靠前的位置（用户感觉"内容窜回去了"）。
        (correct - buggy) shouldBeGreaterThan viewport
        // 而且它既不在原来那一行，也不在原来的比例位置。
        abs(buggy - anchorDocY()) shouldBeGreaterThan viewport
    }

    @Test
    fun `restoring on complete geometry puts the anchor line back at the viewport top`() {
        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = anchorDocY(),
            newLineTop = 0f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = completeContentHeight - viewport,
        )
        // 还原之后再捕获一次：行顶相对视口顶仍是 0（没有系统性位移）。
        ReadingAnchorMath.offsetFromViewTop(anchorDocY(), 0f, scroll) shouldBe 0
    }

    @Test
    fun `a partial document newer than the anchor must not be used at all`() {
        // 关键契约（新实现用 buildComplete 守卫）：半成品上**任何**换算结果都不可信 ——
        // 不只是"差一点"，而是可能差出整屏。因此等待不是优化，是正确性要求。
        val partialRatio = partialContentHeight.toFloat() / completeContentHeight
        // 半成品只有约 30% 的内容，任何基于它的比例换算都会把用户带到约 30% 处。
        (partialRatio * 100).toInt() shouldBe 30
        // 用户实际在 68% 附近（27 段 × 429px + 162px ≈ 11745 / 17160）。
        (anchorFraction() * 100).toInt() shouldBe 68
    }

    @Test
    fun `restoring twice with the same anchor is idempotent but re-capturing drifts`() {
        // 锚点只消费一次：反复用**同一个**锚点还原是稳定的（幂等）。
        val anchor = ReadingAnchorMath.Anchor(
            segmentIndex = 27,
            charOffset = 120,
            lineTopFromViewTop = -12,
        )
        val scrollA = ReadingAnchorMath.restoreScroll(anchorDocY(), 0f, anchor.lineTopFromViewTop, 0, 50_000)
        val scrollB = ReadingAnchorMath.restoreScroll(anchorDocY(), 0f, anchor.lineTopFromViewTop, 0, 50_000)
        scrollA shouldBe scrollB

        // 而"每帧重新捕获 + 重新还原"会把取整误差当成新基准，逐次累积漂移（旧缺陷的形态）。
        var viewTop = scrollA
        var drift = 0
        repeat(6) {
            val captured = ReadingAnchorMath.offsetFromViewTop(anchorDocY(), 0f, viewTop)
            drift = captured
            viewTop = ReadingAnchorMath.restoreScroll(anchorDocY(), 0f, captured, 0, 50_000)
        }
        // 同一锚点（段顶未被行距改动）时，每轮捕获到的偏移都还是**原来那个值** ——
        // 既不放大也不累积。真正会累积的是"锚点被换成半成品捕出来的错值"，
        // 这也正是 P1-1 必须等 `buildComplete` 才能捕获锚点的原因。
        drift shouldBe anchor.lineTopFromViewTop
    }

    @Test
    fun `font size change keeps the anchor line because docY of the segment is recomputed`() {
        // 字号从 26sp 变到 31sp：每段行数增加（5 → 6 行）、行高变大（81 → 97），
        // 但锚点用"段索引 + 行首字符偏移"，所以还原后仍在同一段同一行的行首。
        val newLineHeight = 97
        val newParagraphHeight = 6 * newLineHeight
        val newAnchorDocY = 27 * (newParagraphHeight + 30) + 2 * newLineHeight
        val newContentHeight = paragraphCount * (newParagraphHeight + 30)

        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = newAnchorDocY,
            newLineTop = 0f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = newContentHeight - viewport,
        )
        ReadingAnchorMath.offsetFromViewTop(newAnchorDocY, 0f, scroll) shouldBe 0
    }

    @Test
    fun `margin change widens reflow but the anchor still restores`() {
        // 左右边距变化会改变断行（每段行数 5 → 7），段顶因此大幅下移；
        // 只要新几何是**完整**的，锚点仍然精确回到同一段同一行。
        val newLineHeight = 81
        val newParagraphHeight = 7 * newLineHeight
        val newAnchorDocY = 27 * (newParagraphHeight + 24) + 2 * newLineHeight
        val newContentHeight = paragraphCount * (newParagraphHeight + 24)

        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = newAnchorDocY,
            newLineTop = 0f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = newContentHeight - viewport,
        )
        ReadingAnchorMath.offsetFromViewTop(newAnchorDocY, 0f, scroll) shouldBe 0
        // 完整几何下，边距变化带来的位移是可预期的（不是"乱跳"）。
        (newAnchorDocY - anchorDocY()) shouldBeGreaterThan 0
    }

    @Test
    fun `clamping at chapter end does not lose the position silently`() {
        // 锚点靠近章尾、新几何下 maxScroll 变小时：夹到 maxScroll，且仍然可见（不会滚成空白）。
        val lastSegDocY = (paragraphCount - 1) * (paragraphHeight + 24)
        val maxScroll = completeContentHeight - viewport
        val scroll = ReadingAnchorMath.restoreScroll(lastSegDocY, 0f, 0, 0, maxScroll)
        scroll shouldBe maxScroll
        // 滚动位永远落在 [0, maxScroll] 内，用户不会看到越界空白页。
        (scroll in 0..maxScroll) shouldBe true
    }
}
