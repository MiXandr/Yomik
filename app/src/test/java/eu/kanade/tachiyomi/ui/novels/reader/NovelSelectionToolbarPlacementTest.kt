package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [NovelSelectionToolbarPlacement] 的纯几何单测：上下翻转、边缘夹取、安全区与不遮挡。 */
class NovelSelectionToolbarPlacementTest {

    private val viewportW = 1080
    private val viewportH = 2400
    private val toolbarW = 300
    private val toolbarH = 126
    private val safeTop = 72
    private val safeBottom = 2280
    private val edge = 24
    private val gap = 18

    private fun place(selection: NovelSelectionBounds): NovelSelectionToolbarPosition =
        NovelSelectionToolbarPlacement.place(
            selection = selection,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            toolbarWidth = toolbarW,
            toolbarHeight = toolbarH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            edgeMargin = edge,
            gap = gap,
        )

    @Test
    fun `toolbar is preferred above the selection and leaves a gap`() {
        val pos = place(NovelSelectionBounds(300f, 700f, 500f, 760f))
        assertTrue(pos.above)
        assertFalse(pos.overlapsSelection)
        assertEquals(700 - gap - toolbarH, pos.y)
        // 水平居中对齐选区中心。
        assertEquals(400 - toolbarW / 2, pos.x)
    }

    @Test
    fun `toolbar flips below when there is not enough room above`() {
        val pos = place(NovelSelectionBounds(300f, 120f, 500f, 180f))
        assertFalse(pos.above)
        assertFalse(pos.overlapsSelection)
        assertEquals(180 + gap, pos.y)
        assertTrue(pos.y >= 180 + gap)
    }

    @Test
    fun `toolbar never crosses the left edge of the viewport`() {
        val pos = place(NovelSelectionBounds(10f, 800f, 40f, 840f))
        assertEquals(edge, pos.x)
    }

    @Test
    fun `toolbar never crosses the right edge of the viewport`() {
        val pos = place(NovelSelectionBounds(1030f, 800f, 1070f, 840f))
        assertEquals(viewportW - edge - toolbarW, pos.x)
        assertTrue(pos.x + toolbarW <= viewportW - edge)
    }

    @Test
    fun `toolbar respects the status bar safe top`() {
        // 上方候选 y 小于 0、下方也放得下 → 应放下方，而不是贴到状态栏里。
        val pos = place(NovelSelectionBounds(300f, 20f, 500f, 60f))
        assertTrue(pos.y >= safeTop)
        assertFalse(pos.above)
    }

    @Test
    fun `toolbar stays inside the bottom safe area when below would cross navigation bar`() {
        // 构造上下都放不下的极端全屏选区：必须落在安全区内，而不是越过底部安全区。
        val pos = place(NovelSelectionBounds(100f, 300f, 800f, 2250f))
        assertTrue(pos.y >= safeTop)
        assertTrue(pos.y + toolbarH <= safeBottom)
        // 不得把工具栏甩出屏幕。
        assertTrue(pos.x >= edge && pos.x + toolbarW <= viewportW - edge)
    }

    @Test
    fun `floating toolbar placement accounts for a smaller split screen viewport`() {
        val pos = NovelSelectionToolbarPlacement.place(
            selection = NovelSelectionBounds(100f, 380f, 700f, 470f),
            viewportWidth = 720,
            viewportHeight = 900,
            toolbarWidth = 300,
            toolbarHeight = 126,
            safeTop = 60,
            safeBottom = 860,
            edgeMargin = 24,
            gap = 18,
        )
        assertTrue(pos.above)
        assertFalse(pos.overlapsSelection)
        assertEquals(380 - gap - toolbarH, pos.y)
        assertTrue(pos.x >= 24 && pos.x + toolbarW <= 720 - 24)
    }
}
