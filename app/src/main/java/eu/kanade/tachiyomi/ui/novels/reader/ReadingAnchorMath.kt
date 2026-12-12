package eu.kanade.tachiyomi.ui.novels.reader

import kotlin.math.roundToInt

/**
 * 阅读位置守恒：排版参数变化前后，**正在读的那一行**必须留在屏幕上原来的位置。
 *
 * ## 为什么单独抽出来并加单测
 *
 * 这是用户特别强调的一条（"用户正在阅读某一段的中间，即使调整字号、行距或段落间距，
 * 也应尽可能保持当前阅读位置不变"）。它出错时不是崩溃，而是"读完一段结果一调字体，
 * 内容往上窜了几行"——非常影响阅读，且很难靠肉眼定位。
 *
 * 实测已经踩过一次：锚点记录了行顶相对视口顶的偏移（`lineTopFromViewTop`），但还原时
 * **忘了把它减回去**，导致每次调参都系统性偏移一段距离。
 *
 * ## 锚点模型
 *
 * - `segmentIndex` + `charOffset` 定位到"哪一段的第几行的行首字符"（跨字号有效，
 *   因为字符偏移不受断行影响）；
 * - `lineTopFromViewTop` 记录锚点行顶相对视口顶的偏移：正常情况下第一条完整行 ≈ 0，
 *   被视口顶截断的那一行则为负。
 *
 * 还原目标是让这个偏移**保持不变**。
 */
object ReadingAnchorMath {

    /** 一次排版变化前的锚点快照。 */
    data class Anchor(
        val segmentIndex: Int,
        val charOffset: Int,
        /** 锚点行顶相对视口顶的偏移（px）。正常 ≈0；锚点行被视口顶截断时为负。 */
        val lineTopFromViewTop: Int,
    )

    /**
     * 算出参数变化后应该滚动到哪个位置。
     *
     * @param newSegmentDocY 锚点所在段在**新几何**下的段顶（document Y）
     * @param newLineTop 锚点行在**新几何**下的行顶（相对段顶，已乘新行距倍数）
     * @param lineTopFromViewTop 变化前记录的偏移（见 [Anchor.lineTopFromViewTop]）
     * @param minScroll 合法滚动下限
     * @param maxScroll 合法滚动上限
     */
    fun restoreScroll(
        newSegmentDocY: Int,
        newLineTop: Float,
        lineTopFromViewTop: Int,
        minScroll: Int,
        maxScroll: Int,
    ): Int {
        // 行顶出现在屏幕上的 Y = 段顶 + 行顶 − 滚动量。要求它与变化前相对视口顶的偏移一致：
        //   (segY + lineTop) − scroll = lineTopFromViewTop
        // ⇒ scroll = segY + lineTop − lineTopFromViewTop
        val target = (newSegmentDocY + newLineTop - lineTopFromViewTop).roundToInt()
        return target.coerceIn(minScroll, maxScroll)
    }

    /** 某行行顶相对视口顶的偏移（捕获锚点时用）。 */
    fun offsetFromViewTop(segmentDocY: Int, lineTopScaled: Float, viewTop: Int): Int =
        (segmentDocY + lineTopScaled - viewTop).toInt()
}
