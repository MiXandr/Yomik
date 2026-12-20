package eu.kanade.tachiyomi.ui.novels.reader

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 选区在阅读视图坐标系中的包围盒（px）。
 *
 * 由 [NovelPagedView] 从当前 [NovelSelection] 与真实文本布局实时算出，宿主只负责显示，
 * 不再维护第二份文本/选区状态。
 */
data class NovelSelectionBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/** 宿主（Compose）显示自研选择工具栏所需的最小状态。 */
data class NovelSelectionUi(
    val bounds: NovelSelectionBounds,
)

/** 工具栏左上角位置与本次选择的方向（用于无障碍/测试确认）。 */
data class NovelSelectionToolbarPosition(
    val x: Int,
    val y: Int,
    val above: Boolean,
    val overlapsSelection: Boolean,
)

/**
 * 自研文本选择工具栏的定位算法（纯函数，可单测）。
 *
 * 规则：
 *  1. 首选选区上方；上方（安全区 + 间距后）放不下才放下方；
 *  2. 水平以选区中心对齐，并夹在左右安全边距内；
 *  3. 垂直始终限制在 `[safeTop, safeBottom]` 内（状态栏、导航栏/刘海之外）；
 *  4. 与选区之间保留 [gap]；正常能放下时绝不与选区相交；
 *  5. 若上下都放不下（例如整章全选占满视口），选择空间较大的一侧贴安全边缘放置。
 *     这是不可避免时的最后回退：仍保证按钮在屏幕内可点，不把工具栏移出屏幕。
 *
 * 注意：调用方在拖动手柄期间不显示工具栏，拖动结束后才用最终选区重新计算一次位置。
 * 因此拖动过程中不会出现工具栏逐帧追着选区来回跳、上下反复翻转的问题；每次显示都
 * 严格以当时选区为定位依据。
 */
object NovelSelectionToolbarPlacement {
    fun place(
        selection: NovelSelectionBounds,
        viewportWidth: Int,
        viewportHeight: Int,
        toolbarWidth: Int,
        toolbarHeight: Int,
        safeTop: Int,
        safeBottom: Int,
        edgeMargin: Int,
        gap: Int,
    ): NovelSelectionToolbarPosition {
        val vw = viewportWidth.coerceAtLeast(0)
        val vh = viewportHeight.coerceAtLeast(0)
        val top = safeTop.coerceIn(0, vh)
        val bottom = safeBottom.coerceIn(top, vh)
        val margin = edgeMargin.coerceAtLeast(0)
        val spacing = gap.coerceAtLeast(0)

        val maxX = (vw - margin - toolbarWidth).coerceAtLeast(margin)
        val centered = ((selection.left + selection.right) / 2f - toolbarWidth / 2f).roundToInt()
        val x = centered.coerceIn(margin, maxX)

        // floor/ceil 确保「间距」不会因为四舍五入而少 1px、进而贴住或压住文字。
        val aboveY = floor(selection.top).toInt() - spacing - toolbarHeight
        val belowY = ceil(selection.bottom).toInt() + spacing
        val fitsAbove = aboveY >= top
        val fitsBelow = belowY + toolbarHeight <= bottom

        val y: Int
        val above: Boolean
        when {
            fitsAbove -> {
                y = aboveY
                above = true
            }
            fitsBelow -> {
                y = belowY
                above = false
            }
            else -> {
                val spaceAbove = floor(selection.top).toInt() - top
                val spaceBelow = bottom - ceil(selection.bottom).toInt()
                above = spaceAbove >= spaceBelow
                y = if (above) top else (bottom - toolbarHeight).coerceAtLeast(top)
            }
        }
        val yClamped = y.coerceIn(top, (bottom - toolbarHeight).coerceAtLeast(top))
        val overlaps = yClamped < selection.bottom &&
            yClamped + toolbarHeight > selection.top &&
            x < selection.right &&
            x + toolbarWidth > selection.left
        return NovelSelectionToolbarPosition(
            x = x,
            y = yClamped,
            above = above,
            overlapsSelection = overlaps,
        )
    }
}
