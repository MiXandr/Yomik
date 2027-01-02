package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 固定相位虚线网格：任意切分下虚线等长、间距相等，跨分段/跨批注切片拼接后与整段完全一致。 */
class UnderlineDashPhaseTest {

    private fun mergeTouching(parts: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        for (p in parts.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && kotlin.math.abs(last.second - p.first) < 1e-4f) {
                out[out.lastIndex] = last.first to p.second
            } else {
                out.add(p)
            }
        }
        return out
    }

    @Test
    fun `splitting a line into uneven slices preserves exact dash lengths and gaps`() {
        val origin = 13.5f
        val dash = 18f
        val gap = 9f
        val whole = NovelUnderlineGeometry.dashIntervalsInRange(0f, 400f, origin, dash, gap)

        // 模拟“第二季”|“ ”|“悼亡”|“者之瞳”多段宽度不等的 run 切分
        val cuts = listOf(0f, 112f, 156f, 245f, 400f)
        val sliced = ArrayList<Pair<Float, Float>>()
        for (i in 0 until cuts.size - 1) {
            sliced += NovelUnderlineGeometry.dashIntervalsInRange(cuts[i], cuts[i + 1], origin, dash, gap)
        }
        assertEquals(whole, mergeTouching(sliced))

        // 相邻虚线严格等长、间距严格为 gap（仅首尾贴边裁剪部分除外）
        for (i in whole.indices) {
            val len = whole[i].second - whole[i].first
            if (i != 0 && i != whole.lastIndex) {
                assertEquals(dash, len, 1e-4f)
            }
            if (i > 0) {
                val prevGap = whole[i].first - whole[i - 1].second
                assertEquals(gap, prevGap, 1e-4f)
            }
        }
    }

    @Test
    fun `narrow single-char slices clip shared grid without inventing per-char dashes`() {
        val origin = 0f
        val intervalsA = NovelUnderlineGeometry.dashIntervalsInRange(0f, 20f, origin, 20f, 10f)
        val intervalsB = NovelUnderlineGeometry.dashIntervalsInRange(20f, 40f, origin, 20f, 10f)
        val merged = mergeTouching(intervalsA + intervalsB)
        // 相位网格 dash [0,20) 与下一周期 dash [30,50) 的前半段 [30,40)，长度严格 20px 且间距 10px
        assertEquals(listOf(0f to 20f, 30f to 40f), merged)
        assertTrue(merged[0].second - merged[0].first == 20f)
    }
}
