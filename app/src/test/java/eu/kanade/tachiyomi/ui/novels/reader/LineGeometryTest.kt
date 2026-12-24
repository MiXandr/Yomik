package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * 「行距近乎实时」优化的正确性前提。
 *
 * 阅读器不再为调行距重建 `StaticLayout`，而是缓存一段文字在 `setLineSpacing(0f, 1f)` 下的
 * 自然断行，行距只作为倍数换算几何。这些换算**必须是精确等式**，否则：
 *
 * - 文字行错位（行顶算错 → 字压字或出现缝隙）；
 * - 滚动位置漂移（段高算错 → 一章两百段累积几百像素，用户看到"跳"）。
 *
 * 本测试把这些等式钉死。
 */
class LineGeometryTest {

    /** 参考字号：18 sp @ 420 dpi = 47.25 px；CJK 自然行框 ≈ 1.19 em ≈ 56 px。 */
    private val naturalLineBox = 56

    // ---- 1) 段高换算 -------------------------------------------------------

    @Test
    fun `natural height with multiplier 1 is unchanged`() {
        // 行距 = 1.00（用户基准 100）时，几何必须与自然断行完全一致 —— 否则"默认排版"就和
        // 实测校准的基准对不上。
        assertEquals(1234, LineGeometry.scaledHeight(1234, 1f))
    }

    @Test
    fun `height scales exactly linearly with the multiplier`() {
        // 这是 setLineSpacing 的语义：每行高度乘 mult，所以总高度 = 自然高度 × mult。
        for (mult in listOf(0.75f, 0.85f, 1.0f, 1.25f, 1.45f)) {
            val natural = 1200
            val expected = (natural * mult).toInt()
            val actual = LineGeometry.scaledHeight(natural, mult)
            // roundToInt 允许 ±0.5px 的取整差
            assertTrue(abs(actual - expected) <= 1, "mult=$mult: 期望≈$expected，实际 $actual")
        }
    }

    @Test
    fun `per-segment rounding error stays below one pixel`() {
        // 关键性质：**单段**误差必须 < 1px。只要满足这一条，整章误差就只会随段数线性增长
        // （200 段最多 ±100px），而不会像 toInt() 那样每段固定少将近 1px 一路累积。
        //
        // 这里逐段校验，而不是拿一个"整章总误差"的魔数做断言 —— 后者会随 mult 取值漂移
        // （例如 57×1.13=64.41 四舍五入后仍是 64，与截断同值），不能反映真实性质。
        for (mult in listOf(0.85f, 1.0f, 1.13f, 1.25f, 1.45f)) {
            for (natural in listOf(11, 57, 100, 1000, 1234)) {
                val scaled = LineGeometry.scaledHeight(natural, mult)
                val exact = natural * mult
                assertTrue(
                    abs(scaled - exact) < 1f,
                    "mult=$mult natural=$natural: 期望≈$exact，实际 $scaled（误差 >1px）",
                )
            }
        }
    }

    @Test
    fun `rounding is never worse than truncation across a range of multipliers`() {
        // 对每个 mult，四舍五入的总误差都不能比截断更大（这是"用 roundToInt 而不是 toInt"
        // 的直接理由）。逐个 mult 比较，避免单个魔数掩盖问题。
        val segHeights = List(200) { 57 }
        for (mult in listOf(0.85f, 0.9f, 1.0f, 1.05f, 1.1f, 1.13f, 1.2f, 1.25f, 1.35f, 1.45f)) {
            val truncated = segHeights.sumOf { (it * mult).toInt() }
            val rounded = segHeights.sumOf { LineGeometry.scaledHeight(it, mult) }
            val exact = segHeights.sum() * mult

            val truncErr = abs(truncated - exact)
            val roundErr = abs(rounded - exact)
            assertTrue(
                roundErr <= truncErr + 1f,
                "mult=$mult: 四舍五入误差 ${roundErr}px 大于截断 ${truncErr}px",
            )
        }
    }

    @Test
    fun `degenerate inputs never crash or produce negative heights`() {
        assertEquals(0, LineGeometry.scaledHeight(0, 1.2f))
        assertEquals(1234, LineGeometry.scaledHeight(1234, 0f)) // mult=0 视为无缩放，不塌成 0
        assertEquals(1234, LineGeometry.scaledHeight(1234, Float.NaN))
        assertTrue(LineGeometry.scaledHeight(10, 0.01f) >= 1) // 永不返回 0 高度
    }

    // ---- 2) 行顶 / baseline 换算 -------------------------------------------

    @Test
    fun `line top scales with the multiplier`() {
        assertEquals(0f, LineGeometry.scaledLineTop(0, 1.3f), 1e-3f)
        assertEquals(1.3f * 56, LineGeometry.scaledLineTop(56, 1.3f), 1e-3f)
        assertEquals(1.3f * 112, LineGeometry.scaledLineTop(112, 1.3f), 1e-3f)
    }

    @Test
    fun `baseline keeps its offset inside the scaled line`() {
        // 行内文字相对行顶的偏移不随 mult 变化，这是"字在行内的位置"正确的关键。
        val naturalTop = 56
        val naturalBaseline = 56 + 44 // 行顶下 44px 是基线
        for (mult in listOf(0.85f, 1.0f, 1.25f, 1.45f)) {
            val scaled = LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult)
            val scaledTop = LineGeometry.scaledLineTop(naturalTop, mult)
            assertEquals(44f, scaled - scaledTop, 1e-3f, "mult=$mult 时行内 baseline 偏移变了")
        }
    }

    @Test
    fun `consecutive line tops stay in order after scaling`() {
        // 行序不能乱：缩放后第 i 行顶必须严格小于第 i+1 行顶。
        for (mult in listOf(0.85f, 1.0f, 1.45f)) {
            val tops = (0..20).map { LineGeometry.scaledLineTop(it * naturalLineBox, mult) }
            for (i in 0 until tops.size - 1) {
                assertTrue(tops[i] < tops[i + 1], "mult=$mult 时行序被打乱：$tops")
            }
        }
    }

    // ---- 3) 屏幕坐标 → 自然坐标（绘制裁剪 / 命中测试共用） ----------------

    @Test
    fun `inverse mapping round-trips with the scaling`() {
        // 绘制、点击命中、阅读锚点都靠这个逆映射把屏幕坐标翻译回"自然 layout 的哪一行"。
        val naturalHeight = 1120
        val mult = 1.25f
        for (naturalTop in listOf(0, 56, 560, 1064)) {
            val scaled = LineGeometry.scaledLineTop(naturalTop, mult)
            val back = LineGeometry.naturalFromScaled(scaled, mult, naturalHeight)
            // 允许 1px 的取整误差
            assertTrue(abs(back - naturalTop) <= 1, "自然 $naturalTop -> 缩放 $scaled -> 还原 $back")
        }
    }

    @Test
    fun `inverse mapping clamps instead of going out of bounds`() {
        val naturalHeight = 500
        // 负偏移（视口顶部在某段上方）与超出段底的偏移都必须被夹紧，否则
        // getLineForVertical 会拿到越界值，绘制/命中都会错。
        assertEquals(0, LineGeometry.naturalFromScaled(-100f, 1.2f, naturalHeight))
        assertEquals(naturalHeight - 1, LineGeometry.naturalFromScaled(99999f, 1.2f, naturalHeight))
    }

    // ---- 4) 用户行距 × CSS 行高 -------------------------------------------

    @Test
    fun `css line height multiplies with the user setting`() {
        // 本书 CSS 的 line-height 与用户行距都只是"行高倍数"，必须相乘后一次性作用于几何。
        // 旧实现把 CSS 行高塞进 setLineSpacing、外层又乘用户行距 —— 等于放大了两次。
        assertEquals(1.0f * 1.0f, LineGeometry.effectiveMultiplier(1.0f, 1.0f), 1e-6f)
        assertEquals(1.25f * 1.2f, LineGeometry.effectiveMultiplier(1.25f, 1.2f), 1e-6f)
        assertEquals(0.85f * 1.6f, LineGeometry.effectiveMultiplier(0.85f, 1.6f), 1e-6f)
    }

    @Test
    fun `effective multiplier treats missing css line height as 1`() {
        assertEquals(1.25f, LineGeometry.effectiveMultiplier(1.25f, 1f), 1e-6f)
        assertEquals(1.25f, LineGeometry.effectiveMultiplier(1.25f, 0f), 1e-6f)
        assertEquals(1.25f, LineGeometry.effectiveMultiplier(1.25f, Float.NaN), 1e-6f)
        // 用户倍率无效时回退为 1，但仍然要乘上本书 CSS 行高（CSS 行高是这本书的排版语义，
        // 不能因为用户设置异常就被丢掉）。
        assertEquals(1.2f, LineGeometry.effectiveMultiplier(0f, 1.2f), 1e-6f)
        assertEquals(1.2f, LineGeometry.effectiveMultiplier(Float.NaN, 1.2f), 1e-6f)
        // 两者都无效时回到 1（不缩放）。
        assertEquals(1f, LineGeometry.effectiveMultiplier(0f, 0f), 1e-6f)
    }

    // ---- 5) 端到端：行距变化后"每行位置"正确 ------------------------------

    @Test
    fun `changing line spacing moves lines apart without changing their content`() {
        // 模拟一段 5 行文字：自然行顶 0/56/112/168/224。
        val naturalTops = (0..4).map { it * naturalLineBox }
        val baselines = naturalTops.map { it + 44 }

        val loose = naturalTops.map { LineGeometry.scaledLineTop(it, 1.45f) }
        val tight = naturalTops.map { LineGeometry.scaledLineTop(it, 0.85f) }

        // 更松的行距：行间距离按比例变大。
        assertEquals(56 * 1.45f, loose[1] - loose[0], 1e-3f)
        // 更紧的行距：行间距离按比例变小。
        assertEquals(56 * 0.85f, tight[1] - tight[0], 1e-3f)

        // 两种情况下行内 baseline 相对行顶的偏移都保持 44px（字的相对位置不变）。
        for (mult in listOf(1.45f, 0.85f)) {
            for (i in naturalTops.indices) {
                val b = LineGeometry.scaledBaseline(naturalTops[i], baselines[i], mult)
                val t = LineGeometry.scaledLineTop(naturalTops[i], mult)
                assertEquals(44f, b - t, 1e-3f)
            }
        }
    }

    @Test
    fun `segment height equals the scaled distance between first top and last bottom`() {
        // 一致性检查：段高 = 最后一行底 − 第一行顶（缩放后），这是滚动范围正确的前提。
        val naturalHeight = 280 // 5 行 × 56
        for (mult in listOf(0.85f, 1.0f, 1.45f)) {
            val scaled = LineGeometry.scaledHeight(naturalHeight, mult)
            val computed = LineGeometry.scaledLineTop(naturalHeight, mult)
            assertEquals(scaled.toFloat(), computed, 1f, "mult=$mult 段高与行顶换算不一致")
        }
    }

    // ---- 墨迹裁剪外扩（本轮"文字只显示一部分"的修复） -------------------------

    @Test
    fun `ink pad is larger the tighter the line spacing`() {
        // 越紧，相邻行墨迹越容易越界，需要的外扩越大。
        val tight = LineGeometry.inkPadFor(0.86f)
        val natural = LineGeometry.inkPadFor(1.0f)
        val loose = LineGeometry.inkPadFor(1.5f)
        assertTrue(tight > natural, "紧行距外扩($tight) 应大于自然行距($natural)")
        assertTrue(natural >= loose, "自然行距外扩($natural) 应不小于松行距($loose)")
    }

    @Test
    fun `ink pad is always positive so no glyph edge is ever shaved`() {
        for (mult in listOf(0.5f, 0.86f, 0.92f, 1f, 1.2f, 1.55f, 2f)) {
            assertTrue(LineGeometry.inkPadFor(mult) >= 1, "mult=$mult 的外扩必须 ≥1px")
        }
    }

    @Test
    fun `ink pad is defensive on degenerate multipliers`() {
        assertEquals(LineGeometry.inkPadFor(1f), LineGeometry.inkPadFor(0f))
        assertEquals(LineGeometry.inkPadFor(1f), LineGeometry.inkPadFor(Float.NaN))
    }

    // ---- 真实 overscan 行窗口（上下各约 2 行先绘制，再由屏幕边界自然裁剪） ------------

    @Test
    fun `overscan window draws two extra lines above and below the viewport`() {
        val range = LineGeometry.overscanLineRange(
            first = 10,
            last = 20,
            lineCount = 40,
            linesAbove = 2,
            linesBelow = 2,
        )
        assertEquals(8..22, range)
    }

    @Test
    fun `overscan window clamps at the first and last line of a layout`() {
        assertEquals(0..4, LineGeometry.overscanLineRange(0, 2, 10, 2, 2))
        assertEquals(6..9, LineGeometry.overscanLineRange(8, 9, 10, 2, 2))
        assertEquals(0..0, LineGeometry.overscanLineRange(0, 0, 1, 2, 2))
    }

    @Test
    fun `overscan window is empty for an empty layout or when disabled`() {
        assertEquals(IntRange.EMPTY, LineGeometry.overscanLineRange(0, 0, 0, 2, 2))
        assertEquals(5..8, LineGeometry.overscanLineRange(5, 8, 20, 0, 0))
    }

    @Test
    fun `overscan window never shrinks the visible lines it is given`() {
        // 视口本身可能跨很多行；窗口必须完整包含 first..last（夹在 layout 内）。
        val range = LineGeometry.overscanLineRange(first = 3, last = 12, lineCount = 15, linesAbove = 2, linesBelow = 2)
        assertTrue(range.first <= 3 && range.last >= 12)
        assertTrue(range.first >= 0 && range.last <= 14)
    }

    @Test
    fun `clip bounds enclose the whole line box plus padding`() {
        val top = 0
        val bottom = 80
        val mult = 1f
        val pad = LineGeometry.inkPadFor(mult).toFloat()
        val clipTop = LineGeometry.clipTopNatural(top, mult)
        val clipBottom = LineGeometry.clipBottomNatural(bottom, mult)
        assertEquals(top - pad, clipTop, 1e-3f)
        assertEquals(bottom + pad, clipBottom, 1e-3f)
        assertTrue(clipTop < top, "上边界必须在行顶之外")
        assertTrue(clipBottom > bottom, "下边界必须在行底之外")
    }

    @Test
    fun `tight line spacing still yields a clip taller than one line box`() {
        // 紧行距的可见高度 = mult × 行框 + 上下外扩，必须容得下一行完整墨迹（64px 实测）。
        val naturalLineBox = 80
        val inkHeight = 64f
        for (mult in listOf(0.86f, 0.9f, 1f, 1.55f)) {
            val visible = naturalLineBox * mult + 2 * LineGeometry.inkPadFor(mult)
            assertTrue(visible >= inkHeight, "mult=$mult 的可见高度 $visible 容不下墨迹 $inkHeight")
        }
    }

    @Test
    fun `pinyin band is inserted only between lines and leaves the first line untouched`() {
        val naturalHeight = 168 // 3 lines x 56
        val mult = 1.2f
        val band = 14f

        // 168 * 1.2 + 2 gaps * 14 = 229.6 -> 230. A single-line paragraph does not grow.
        assertEquals(230, LineGeometry.scaledHeight(naturalHeight, mult, band, 3))
        assertEquals(56, LineGeometry.scaledHeight(56, 1f, band, 1))
        assertEquals(0f, LineGeometry.scaledLineTop(0, 1f), 0.001f)
        assertEquals(0f, LineGeometry.scaledLineTop(0, 1f, band, 0), 0.001f)
        assertEquals(56f, LineGeometry.scaledLineTop(56, 1f, band, 0), 0.001f)
        assertEquals(56 + band, LineGeometry.scaledLineTop(56, 1f, band, 1), 0.001f)
        assertEquals(112 + 2 * band, LineGeometry.scaledLineTop(112, 1f, band, 2), 0.001f)
    }

    @Test
    fun `pinyin band preserves intra-line baseline offset`() {
        val mult = 1.15f
        val band = 12.5f
        val naturalTop = 56
        val naturalBaseline = 44
        val expected = naturalTop * mult + band + (naturalBaseline - naturalTop)
        assertEquals(
            expected,
            LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult, band, 1),
            0.001f,
        )
        // First line baseline is identical with and without the annotation band.
        assertEquals(
            LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult),
            LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult, band, 0),
            0.001f,
        )
    }
}
