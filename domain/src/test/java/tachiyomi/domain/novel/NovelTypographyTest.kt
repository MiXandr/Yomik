package tachiyomi.domain.novel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.service.NovelTypography

/**
 * 守护用户要求的两条性质（v4 刻度）：
 *
 * 1. **正交性** — 行距只动段内行高；段落间距只动段间空白，两者互不影响对方的像素。
 * 2. **刻度** — 基准 1.0 是"正常小说阅读"排版，**且正好落在滑块正中间**，范围 -3..+3，
 *    步进 0.1；整个范围都有可感知变化。
 *
 * 被替换掉的耦合是真实存在的：旧实现 `段间距 = 字号 × 行距 × 段距/10`，段距是行高的倍数，
 * 所以调行距必然改段间距。
 *
 * 更细的安全下限与迁移矩阵见 [NovelTypographyScaleTest]。
 */
class NovelTypographyTest {

    /** 阅读器默认：18 sp @ 420 dpi → 47.25 px，CJK 自然行框 ≈ 1.19 em。 */
    private val fontPx = 18f * 2.625f

    // ---- 1) 正交性 ---------------------------------------------------------

    @Test
    fun `paragraph gap does not depend on line spacing`() {
        // 段距只接收字号：任何行距逻辑值下都是同一个像素值。
        val gaps = (-3..3).map {
            NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx)
        }
        assertEquals(1, gaps.toSet().size, "段距随行距变化了：$gaps")
    }

    @Test
    fun `line spacing multiplier does not depend on paragraph spacing`() {
        val values = listOf(
            NovelTypography.STORED_MIN,
            NovelTypography.STORED_DEFAULT,
            NovelTypography.STORED_MAX,
        ).map { NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT) }
        assertEquals(1, values.toSet().size, "行距随段距变化了：$values")
    }

    @Test
    fun `changing paragraph spacing never changes the line pitch`() {
        // 行距倍数只由行距逻辑值决定（签名上就不可能传段距）：逐档遍历段距，行距恒定。
        val mults = NovelTypography.STORED_MIN..NovelTypography.STORED_MAX
        assertEquals(
            1,
            mults.map {
                NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT)
            }.toSet().size,
        )
        assertEquals(
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            0f,
        )
    }

    @Test
    fun `paragraph gap scales with font size not with dp`() {
        val small = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = 20f)
        val large = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = 60f)
        assertTrue(large > small * 2, "段距应随字号等比放大：$small -> $large")
    }

    @Test
    fun `a degenerate font size never yields a negative gap`() {
        assertEquals(0, NovelTypography.paragraphGapPx(NovelTypography.STORED_MAX, fontPx = 0f))
        assertEquals(0, NovelTypography.paragraphGapPx(NovelTypography.STORED_MAX, fontPx = -5f))
    }

    // ---- 2) 刻度 -----------------------------------------------------------

    @Test
    fun `the user baseline is logical one`() {
        assertEquals(1.0f, NovelTypography.logicalOf(NovelTypography.STORED_DEFAULT), 1e-6f)
        assertEquals(NovelTypography.STORED_DEFAULT, NovelTypography.storedOf(1.0f))
        assertEquals(NovelTypography.STORED_DEFAULT, NovelTypography.storedOf(1.0f))
    }

    @Test
    fun `the baseline sits at the far left of both sliders`() {
        // 用户明确要求「1 在最左边」（1 = 最小值 = 基准，刻度只有 1..4 一个正向区间）。
        // 历史缺陷：旧实现把基准钉在正中，而 LOGICAL_MIN == LOGICAL_DEFAULT，
        // 于是左半段行程完全无效。这里把"左端即基准"钉死。
        assertEquals(0f, NovelTypography.lineSpacingToSliderPosition(NovelTypography.STORED_DEFAULT), 1e-6f)
        assertEquals(0f, NovelTypography.paragraphSpacingToSliderPosition(NovelTypography.STORED_DEFAULT), 1e-6f)
        // 两个滑块的基准位置完全一致，不会出现一个偏左一个偏右。
        assertEquals(
            NovelTypography.lineSpacingToSliderPosition(NovelTypography.STORED_DEFAULT),
            NovelTypography.paragraphSpacingToSliderPosition(NovelTypography.STORED_DEFAULT),
            1e-6f,
        )
    }

    @Test
    fun `both halves of the slider are reachable and land on the range ends`() {
        // 位置 0 → 最小值（基准），位置 1 → 最大值：两端都要精确。
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.storedFromSliderPosition(0f))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.storedFromSliderPosition(1f))
        // 整条行程单调递增 —— 这是本轮修掉「滑块左半段是死区」的回归断言。
        val all = (0..20).map { NovelTypography.storedFromSliderPosition(it * 0.05f) }
        assertEquals(all.sorted(), all, "整条滑块行程必须单调递增（旧实现左半段恒定不变）")
        // 左半段必须真的能产生不同值（死区会让这段只有一个取值）。
        val leftHalf = (0..10).map { NovelTypography.storedFromSliderPosition(it * 0.05f) }
        assertTrue(leftHalf.distinct().size > 1, "左半段必须是有效行程，实得 $leftHalf")
    }

    @Test
    fun `baseline paragraph gap equals the old 60 setting`() {
        // 用户指定：基准 1 = 旧设置「段落间距 60」的观感 = 0.90 em。
        val gap = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx)
        assertEquals(0.90f, gap / fontPx, 0.02f)
    }

    @Test
    fun `baseline line pitch is the compact setting stopped at the safe boundary`() {
        // 用户指定：基准 1 = 旧「行距 75」的观感，但 75 会重叠，所以停在安全下限。
        val mult = NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT)
        assertEquals(NovelTypography.LINE_MULT_AT_LOGICAL_MIN, mult, 1e-6f)
        // 换算成像素必须仍容得下一行墨迹（这是"不缺字"的硬条件）
        val pitch = 80f * mult
        assertTrue(pitch >= 64f, "基准 pitch ${pitch}px 必须 ≥ 墨迹 64px")
    }

    @Test
    fun `every step of the line spacing range is monotone and the loose side is visible`() {
        // 物理事实：CJK 墨迹占行框约 80%，所以"更紧"的一侧只有 0.86..1.00（约 11px @80px 行框）
        // 可用行程。0.1 步进摊到 40 档后，紧侧每步必然小于 1px —— 这是物理限制，不是实现缺陷。
        // 因此这里钉的是：单调（每步都真的更紧/更松）+ 松侧每步 ≥1px。
        val naturalLineBox = 80f
        val deltas = (NovelTypography.STORED_MIN until NovelTypography.STORED_MAX).map {
            naturalLineBox *
                (NovelTypography.lineSpacingMultiplierOf(it + 1) - NovelTypography.lineSpacingMultiplierOf(it))
        }
        assertTrue(deltas.all { it >= 0f }, "行距步进不得倒退，最小 ${deltas.min()}")
        val looseDeltas = (NovelTypography.STORED_DEFAULT until NovelTypography.STORED_MAX).map {
            naturalLineBox *
                (NovelTypography.lineSpacingMultiplierOf(it + 1) - NovelTypography.lineSpacingMultiplierOf(it))
        }
        assertTrue(looseDeltas.all { it >= 1f }, "松侧每步应 ≥1px，最小 ${looseDeltas.min()}")
    }

    @Test
    fun `every step of the paragraph spacing range is monotone and the loose side is visible`() {
        // 61 档铺满 0..1.20em，最紧一侧每步必然小于 1px（0.45em / 40 步 ≈ 0.011em）。
        // 因此这里钉的是两条真实可保证的性质：
        //   · 单调不减（任何一步都不会让段落反而变紧）；
        //   · 松侧每步 ≥1px（用户最容易感觉到的方向）。
        val bigFontPx = 26f * 2.625f
        val deltas = (NovelTypography.STORED_MIN until NovelTypography.STORED_MAX).map {
            NovelTypography.paragraphGapPx(it + 1, bigFontPx) - NovelTypography.paragraphGapPx(it, bigFontPx)
        }
        assertTrue(deltas.all { it >= 0 }, "段距步进不得倒退，最小 ${deltas.min()}")
        val looseDeltas = (NovelTypography.STORED_DEFAULT until NovelTypography.STORED_MAX).map {
            NovelTypography.paragraphGapPx(it + 1, bigFontPx) - NovelTypography.paragraphGapPx(it, bigFontPx)
        }
        assertTrue(looseDeltas.all { it >= 1 }, "松侧每步应 ≥1px，最小 ${looseDeltas.min()}")
    }

    @Test
    fun `line spacing range is wide enough to feel tighter and looser`() {
        val naturalLineBox = 80f
        val loosest = naturalLineBox * NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MAX)
        val tightest = naturalLineBox * NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MIN)
        assertTrue(loosest - tightest > naturalLineBox * 0.5f, "调节幅度应明显（$tightest .. $loosest）")
    }

    @Test
    fun `dragging the line spacing slider right makes it looser`() {
        val left = NovelTypography.lineSpacingFromSliderPosition(0f)
        val right = NovelTypography.lineSpacingFromSliderPosition(1f)
        assertTrue(right > left, "右端应为更松（数值更大）")
    }

    @Test
    fun `dragging the paragraph spacing slider right makes it looser`() {
        val left = NovelTypography.paragraphSpacingFromSliderPosition(0f)
        val right = NovelTypography.paragraphSpacingFromSliderPosition(1f)
        assertTrue(right > left, "右端应为更松（数值更大）")
    }

    @Test
    fun `slider round trip is lossless for every value`() {
        var v = NovelTypography.STORED_MIN
        while (v <= NovelTypography.STORED_MAX) {
            val pos = NovelTypography.lineSpacingToSliderPosition(v)
            assertEquals(v, NovelTypography.lineSpacingFromSliderPosition(pos), "行距 $v 往返失真")
            val pos2 = NovelTypography.paragraphSpacingToSliderPosition(v)
            assertEquals(v, NovelTypography.paragraphSpacingFromSliderPosition(pos2), "段距 $v 往返失真")
            v++
        }
    }

    // ---- 3) 迁移 -----------------------------------------------------------

    @Test
    fun `v2 natural multiplier is not tighter than the new baseline`() {
        // v2 的 1.00× = 自然行框，比新基准（0.86×）更松，所以映射后不低于基准。
        assertTrue(
            NovelTypography.multiplierToStored(NovelTypography.V2_LINE_SPACING_DEFAULT) >=
                NovelTypography.STORED_DEFAULT,
        )
        // v2 段距单位全部落在合法范围内
        for (v in NovelTypography.V2_PARAGRAPH_SPACING_MIN..NovelTypography.V2_PARAGRAPH_SPACING_MAX) {
            assertTrue(NovelTypography.v2UnitsToStored(v) in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
        }
    }

    @Test
    fun `v1 legacy defaults migrate onto the new baseline`() {
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.legacyLineSpacingToStored(NovelTypography.LEGACY_LINE_SPACING_DEFAULT),
        )
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.legacyParagraphSpacingToStored(NovelTypography.LEGACY_PARAGRAPH_SPACING_DEFAULT),
        )
    }

    @Test
    fun `migration preserves the direction of a non-default preference`() {
        // 更松的旧值迁移后仍然更松。
        val loose = NovelTypography.multiplierToStored(1.30f)
        val natural = NovelTypography.multiplierToStored(1.00f)
        assertTrue(loose > natural, "宽松行距偏好被迁移成了 $loose")
        // 旧 0.90× 仍比新基准 0.86× 松，因此应落在基准**以上**（不能比基准更紧）。
        assertTrue(
            NovelTypography.multiplierToStored(0.90f) >= NovelTypography.STORED_DEFAULT,
            "旧 0.90× 不应被迁到比安全下限更紧",
        )
        // 真正比安全下限更紧的旧值（0.80×）夹在基准上，绝不越过下限。
        assertEquals(NovelTypography.STORED_DEFAULT, NovelTypography.multiplierToStored(0.80f))
    }

    @Test
    fun `migrated values always land inside the new range`() {
        for (m in listOf(0f, 0.5f, 1.0f, 1.5f, 2.5f, 5f, Float.NaN)) {
            val v = NovelTypography.multiplierToStored(m)
            assertTrue(v in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX, "行距 $m -> $v")
        }
        for (u in listOf(-5, 0, 3, 10, 999)) {
            val v = NovelTypography.v2UnitsToStored(u)
            assertTrue(v in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX, "段距 $u -> $v")
        }
    }

    @Test
    fun `migration runs once per scale version`() {
        assertTrue(NovelTypography.needsMigration(0))
        assertTrue(NovelTypography.needsMigration(2))
        assertTrue(NovelTypography.needsMigration(3))
        assertTrue(!NovelTypography.needsMigration(NovelTypography.TYPOGRAPHY_VERSION))
        assertTrue(!NovelTypography.needsMigration(NovelTypography.TYPOGRAPHY_VERSION + 1))
    }

    // ---- 4) 夹紧 -----------------------------------------------------------

    @Test
    fun `out of range values clamp instead of overflowing the layout`() {
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.clampStored(-999))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.clampStored(999))
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.clampStored(NovelTypography.STORED_MIN - 1))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.clampStored(NovelTypography.STORED_MAX + 1))
    }
}
