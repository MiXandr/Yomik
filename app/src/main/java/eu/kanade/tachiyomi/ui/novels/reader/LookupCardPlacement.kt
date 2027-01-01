package eu.kanade.tachiyomi.ui.novels.reader

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

enum class LookupPlacement { BELOW, ABOVE, FALLBACK }

data class LookupCardPosition(
    val x: Int,
    val y: Int,
    val placement: LookupPlacement,
    val overlapsSelection: Boolean,
)

/**
 * 查词浮层卡片的纯定位函数（可 JVM 单测）。
 *
 * 规则：
 *  1. 优先放在选区**下方**（`selection.bottom + gap`），下方可用空间能完整容纳卡片时绝不翻转；
 *  2. 下方放不下时切到选区**上方**（`selection.top - gap - cardHeight`），上方能完整容纳则放上方；
 *  3. 上下都放不下完整卡片时，按实际可用空间选较大一侧贴边，并把 `y` 夹在
 *     `[safeTop, safeBottom - cardHeight]`（安全区本身比卡片还矮时夹在 `[safeTop, safeTop]`），
 *     `x` 以选区中心对齐并夹在左右安全边距内，保证卡片完整位于屏幕安全区。
 *  4. 每次调用都只读取当前传入的 [selection] bounds，绝不缓存旧位置：选区 bounds 改变后
 *     下一次调用的返回值随之更新。
 *
 * 注意：调用方在 Compose 外层仍应按可用视口高度约束卡片的 `maxHeight`（例如
 * `cardHeight` 过大时先在外层限制测量高度），此处保证已测量出的 [cardHeight] 落在安全区内。
 */
object LookupCardPlacement {
    fun place(
        selection: NovelSelectionBounds,
        cardWidth: Int,
        cardHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        safeTop: Int,
        safeBottom: Int,
        edgeMargin: Int,
        gap: Int,
    ): LookupCardPosition {
        val vw = viewportWidth.coerceAtLeast(0)
        val vh = viewportHeight.coerceAtLeast(0)
        val cw = cardWidth.coerceAtLeast(0)
        val ch = cardHeight.coerceAtLeast(0)
        val top = safeTop.coerceIn(0, vh)
        val bottom = safeBottom.coerceIn(top, vh)
        val margin = edgeMargin.coerceAtLeast(0)
        val spacing = gap.coerceAtLeast(0)

        // Horizontal: center on the selection, then clamp so the whole card stays inside the margins.
        val leftLimit = margin.coerceAtMost((vw - cw).coerceAtLeast(0))
        val maxX = (vw - margin - cw).coerceAtLeast(leftLimit)
        val centeredX = ((selection.left + selection.right) / 2f - cw / 2f).roundToInt()
        val x = centeredX.coerceIn(leftLimit, maxX)

        val aboveY = floor(selection.top.toDouble()).toInt() - spacing - ch
        val belowY = ceil(selection.bottom.toDouble()).toInt() + spacing
        val fitsBelow = belowY >= 0 && belowY + ch <= bottom
        val fitsAbove = aboveY >= top

        val y: Int
        val placement: LookupPlacement
        when {
            fitsBelow -> {
                y = belowY
                placement = LookupPlacement.BELOW
            }
            fitsAbove -> {
                y = aboveY
                placement = LookupPlacement.ABOVE
            }
            else -> {
                // Neither side fits the whole card: choose the side with more real free space,
                // then clamp into the safe area so the card is never pushed off-screen.
                val spaceAbove = (selection.top - top).coerceAtLeast(0f)
                val spaceBelow = (bottom - selection.bottom).coerceAtLeast(0f)
                val maxCardY = (bottom - ch).coerceAtLeast(top)
                y = if (spaceAbove >= spaceBelow) {
                    aboveY.coerceIn(top, maxCardY)
                } else {
                    belowY.coerceIn(top, maxCardY)
                }
                placement = LookupPlacement.FALLBACK
            }
        }
        val yClamped = y.coerceIn(top, (bottom - ch).coerceAtLeast(top))
        val overlaps = ch > 0 &&
            cw > 0 &&
            yClamped < selection.bottom &&
            yClamped + ch > selection.top &&
            x < selection.right &&
            x + cw > selection.left
        return LookupCardPosition(
            x = x,
            y = yClamped,
            placement = placement,
            overlapsSelection = overlaps,
        )
    }
}
