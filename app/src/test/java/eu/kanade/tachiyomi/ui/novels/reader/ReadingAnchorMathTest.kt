package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 阅读位置守恒的单元测试。
 *
 * 用户明确要求：调整字号/行距/段距后，**正在读的那一行**必须留在屏幕上原来的位置。
 * 这个性质不满足时不会崩溃，只会"一调字体内容就往上窜几行"，非常影响阅读，且很难定位。
 *
 * 实测踩过一次真实缺陷：锚点记录了行顶相对视口顶的偏移，但还原时忘了把它减回去，
 * 于是每次调参都系统性偏移。这些用例把正确公式钉死。
 */
class ReadingAnchorMathTest {

    /** 参考：26 sp @ 420 dpi = 68.25 px，行距 1.0 时自然行高约 81 px。 */
    private val lineHeight = 81f

    // ---- 1) 基本守恒 -------------------------------------------------------

    @Test
    fun `same geometry keeps the scroll position unchanged`() {
        // 参数没变（或变化后几何恰好相同）时，滚动位置必须原地不动。
        val segDocY = 1000
        val lineTop = 5 * lineHeight // 段内第 6 行
        val offsetFromViewTop = 0 // 这一行正好贴着视口顶

        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = segDocY,
            newLineTop = lineTop,
            lineTopFromViewTop = offsetFromViewTop,
            minScroll = 0,
            maxScroll = 100_000,
        )

        // 滚动位 = 段顶 + 行顶 − 偏移 = 1000 + 405 − 0
        assertEquals(1405, scroll)
        // 复核：在新位置下该行行顶相对视口顶仍是 0。
        assertEquals(0, (segDocY + lineTop - scroll).toInt())
    }

    @Test
    fun `the anchor line stays at the same screen offset after line spacing grows`() {
        // 行距变大 → 行顶变大，滚动位必须跟着变大，才能让这一行停在屏幕同一处。
        val segDocY = 1000
        val naturalLineTop = 5 * 81f
        val offset = 0

        val tight = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = segDocY,
            newLineTop = naturalLineTop * 0.85f,
            lineTopFromViewTop = offset,
            minScroll = 0,
            maxScroll = 100_000,
        )
        val loose = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = segDocY,
            newLineTop = naturalLineTop * 1.45f,
            lineTopFromViewTop = offset,
            minScroll = 0,
            maxScroll = 100_000,
        )

        // 更松的行距：同一行在文档里更靠下 → 滚动位更大。
        assertTrue(loose > tight, "行距变大后滚动位没有跟着变大（$tight → $loose）")

        // 两种情况下，该行在屏幕上的位置必须一致（都贴着视口顶）。
        assertEquals(0, (segDocY + naturalLineTop * 0.85f - tight).toInt())
        assertEquals(0, (segDocY + naturalLineTop * 1.45f - loose).toInt())
    }

    // ---- 2) 被截断的首行（实测踩过的坑） ----------------------------------

    @Test
    fun `a partially visible anchor line keeps its negative offset`() {
        // 锚点行有一部分在视口之上（行顶 −37px）：还原后必须仍然是 −37px，
        // 否则每次调参数都会把整段往下推，表现为系统性位移。
        val segDocY = 1000
        val lineTop = 3 * lineHeight
        val offset = -37

        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = segDocY,
            newLineTop = lineTop,
            lineTopFromViewTop = offset,
            minScroll = 0,
            maxScroll = 100_000,
        )

        // 该行行顶相对视口顶仍应是 −37。
        assertEquals(-37, (segDocY + lineTop - scroll).toInt())
    }

    @Test
    fun `ignoring the offset causes a systematic drift - the bug we fixed`() {
        // 复现"忘了减回偏移"的错误做法，证明它会带来可测量的位移。
        val segDocY = 1000
        val lineTop = 3 * lineHeight
        val offset = -37

        val correct = ReadingAnchorMath.restoreScroll(segDocY, lineTop, offset, 0, 100_000)
        val buggy = (segDocY + lineTop).toInt() // 错误做法：不减偏移

        assertEquals(37, abs(correct - buggy), "错误做法应当产生 37px 的固定偏移")
    }

    // ---- 3) 跨字号：行高不同但字符位置不变 --------------------------------

    @Test
    fun `anchor line offset is preserved across font size change`() {
        // 字号从 26 变到 31：自然行高、行顶都变了，但"行顶相对视口顶"必须保持不变。
        val segDocY26 = 1000
        val lineTop26 = 5 * 81f // 26sp 自然行高 81
        val offset = 0

        val scroll26 = ReadingAnchorMath.restoreScroll(segDocY26, lineTop26, offset, 0, 200_000)

        // 31sp：段落因断行变化而重新排过，段顶与行高都不同。
        val segDocY31 = 1240
        val lineTop31 = 4 * 97f // 假设该字符落在第 5 行，自然行高 97
        val scroll31 = ReadingAnchorMath.restoreScroll(segDocY31, lineTop31, offset, 0, 200_000)

        // 各自都应该把锚点行放到视口顶。
        assertEquals(0, (segDocY26 + lineTop26 - scroll26).toInt())
        assertEquals(0, (segDocY31 + lineTop31 - scroll31).toInt())
    }

    // ---- 4) 边界与夹紧 -----------------------------------------------------

    @Test
    fun `scroll position is clamped to the chapter range`() {
        // 锚点在最前面时不能滚成负数。
        val atTop = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = 0,
            newLineTop = 0f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = 5000,
        )
        assertEquals(0, atTop)

        // 锚点在某处、目标算出来是负数时，也要夹到 0（不能出现负滚动量）。
        val negativeTarget = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = 0,
            newLineTop = 0f,
            lineTopFromViewTop = 500, // 目标会被推到 −500
            minScroll = 0,
            maxScroll = 5000,
        )
        assertEquals(0, negativeTarget)

        // 锚点在最后面时不能超过 maxScroll。
        val atBottom = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = 9000,
            newLineTop = 400f,
            lineTopFromViewTop = 0,
            minScroll = 0,
            maxScroll = 5000,
        )
        assertEquals(5000, atBottom)
    }

    @Test
    fun `a short chapter without scroll range always lands at minScroll`() {
        // 内容不足一屏（maxScroll = 0）时，任何锚点都只能落在 0。
        val scroll = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = 300,
            newLineTop = 120f,
            lineTopFromViewTop = -10,
            minScroll = 0,
            maxScroll = 0,
        )
        assertEquals(0, scroll)
    }

    // ---- 5) 偏移计算的对称性 ----------------------------------------------

    @Test
    fun `offset and restore are inverse operations`() {
        // 捕获 → 还原 → 再捕获，偏移必须一致（保证反复调参数不会累积漂移）。
        val segDocY = 1200
        val viewTop = 850
        val lineTop = 2 * lineHeight

        val captured = ReadingAnchorMath.offsetFromViewTop(segDocY, lineTop, viewTop)
        val scroll = ReadingAnchorMath.restoreScroll(segDocY, lineTop, captured, 0, 100_000)
        val recap = ReadingAnchorMath.offsetFromViewTop(segDocY, lineTop, scroll)

        assertEquals(captured, recap, "捕获/还原不是互逆的，反复调参会累积漂移")
    }

    @Test
    fun `repeated line spacing changes do not accumulate drift`() {
        // 模拟连续多次调行距。真实流程是：**锚点只在参数变化前捕获一次**，之后每一次还原
        // 都用同一个锚点（段索引 + 字符偏移 + 偏移量），不会重新捕获。
        //
        // 之前的测试写法每轮都重新捕获，把上一轮的取整误差当成新基准，于是自己制造了漂移 ——
        // 这是测试设计错误。这里改成"同一锚点反复还原"，才对应真实行为。
        val segDocY = 1500
        val naturalLineTop = 6 * 81f
        val initialViewTop = 900

        // 捕获一次锚点：该行行顶相对视口顶的偏移。
        val anchorOffset = ReadingAnchorMath.offsetFromViewTop(segDocY, naturalLineTop, initialViewTop)

        // 反复在不同行距之间切换，每次都从同一个锚点还原。
        val multipliers = listOf(1.0f, 1.15f, 0.9f, 1.3f, 1.0f, 1.25f, 1.05f)
        for (mult in multipliers) {
            val lineTop = naturalLineTop * mult
            val scroll = ReadingAnchorMath.restoreScroll(
                newSegmentDocY = segDocY,
                newLineTop = lineTop,
                lineTopFromViewTop = anchorOffset,
                minScroll = 0,
                maxScroll = 100_000,
            )
            // 无论行距怎么变，该行相对视口顶的偏移都必须一致（±1px 取整）。
            val actualOffset = ReadingAnchorMath.offsetFromViewTop(segDocY, lineTop, scroll)
            assertTrue(
                abs(actualOffset - anchorOffset) <= 1,
                "行距 $mult 时偏移漂移到 $actualOffset（应为 $anchorOffset）",
            )
        }
    }
}
