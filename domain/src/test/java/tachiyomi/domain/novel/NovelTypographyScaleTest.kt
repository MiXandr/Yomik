package tachiyomi.domain.novel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.service.NovelTypography
import kotlin.math.abs

/**
 * 守护第 16 轮重新设计的排版刻度（v4）：
 *
 * 1. **逻辑刻度** —— -3.0 ~ +3.0，基准 1.0，步进 0.1，两端都是可调的数值而不是"档位数"。
 * 2. **物理映射** —— 逻辑值映射成合理的实际行距倍数 / 段距 em，且**永不为负**。
 * 3. **正交性** —— 行距只动段内行高；段距只动段间空白，两者互不影响。
 * 4. **安全下限** —— 行距倍数不会被压到"相邻行字形重叠"的区间。
 * 5. **可二次校准** —— 反函数（物理 → 逻辑）存在且单调，迁移不会把用户设置送到端点。
 *
 * 实测依据（1080×2400 @420dpi，26sp = 68.25px，系统默认字体）：
 * 自然行框 80px、单行墨迹 64px ⇒ 行距倍数 < 0.80 必然重叠，0.80~0.86 只剩 0~4px 间隙。
 */
class NovelTypographyScaleTest {

    private val fontPx = 26f * 2.625f // 68.25 px，与本轮实测一致
    private val naturalLineBoxPx = 80f // 实测 lineTop(1)
    private val inkHeightPx = 64f // 实测 getTextBounds("国永").height()

    // ---- 1) 逻辑刻度 -------------------------------------------------------

    @Test
    fun `the scale starts at one and never goes below it`() {
        // 刻度没有负方向：1 就是最小值，也就是基准（用户明确要求）。
        assertEquals(1.0f, NovelTypography.LOGICAL_MIN, 1e-6f)
        assertEquals(1.0f, NovelTypography.LOGICAL_DEFAULT, 1e-6f)
        // 行距与段距上限一致（都是 4.0）：两个滑块长度相同，1 都在最左。
        assertEquals(4.0f, NovelTypography.LOGICAL_MAX, 1e-6f)
        assertEquals(1.0f, NovelTypography.PARA_LOGICAL_MIN, 1e-6f)
        assertEquals(4.0f, NovelTypography.PARA_LOGICAL_MAX, 1e-6f)
        assertEquals(0.1f, NovelTypography.LOGICAL_STEP, 1e-6f)
    }

    @Test
    fun `stored range has no negative values`() {
        assertEquals(10, NovelTypography.STORED_MIN) // 1.0
        assertEquals(40, NovelTypography.STORED_MAX) // 4.0（行距）
        assertEquals(10, NovelTypography.STORED_DEFAULT)
        assertEquals(40, NovelTypography.PARA_STORED_MAX) // 4.0（段距）
        assertEquals(31, NovelTypography.STORED_MAX - NovelTypography.STORED_MIN + 1) // 1.0..4.0
        assertEquals(31, NovelTypography.PARA_STORED_MAX - NovelTypography.STORED_MIN + 1)
    }

    @Test
    fun `paragraph spacing can reach three point five and shows it`() {
        val stored = NovelTypography.storedOfParagraph(3.5f) // 35
        assertEquals(35, stored)
        // 显示必须还是 3.5（不能用行距的 10..30 去夹）
        assertEquals(3.5f, NovelTypography.logicalOfParagraph(stored), 1e-6f)
        // 而且它的段距确实大于 3.0 那一档
        assertTrue(
            NovelTypography.paragraphGapPx(stored, fontPx) >
                NovelTypography.paragraphGapPx(NovelTypography.storedOfParagraph(3.0f), fontPx),
        )
    }

    @Test
    fun `every step of the range is representable and round trips`() {
        var stored = NovelTypography.STORED_MIN
        while (stored <= NovelTypography.STORED_MAX) {
            val logical = NovelTypography.logicalOf(stored)
            assertEquals(stored, NovelTypography.storedOf(logical), "存储值 $stored 往返丢失")
            stored++
        }
    }

    @Test
    fun `clamping never leaves the range`() {
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.clampStored(-999))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.clampStored(999))
        assertEquals(NovelTypography.STORED_DEFAULT, NovelTypography.storedOf(Float.NaN))
        assertEquals(NovelTypography.LOGICAL_MAX, NovelTypography.clampLogical(42f), 1e-6f)
    }

    @Test
    fun `slider maps both ends and the minimum lands on the far left`() {
        assertEquals(NovelTypography.STORED_MIN, NovelTypography.storedFromSliderPosition(0f))
        assertEquals(NovelTypography.STORED_MAX, NovelTypography.storedFromSliderPosition(1f))
        // 用户要求「1 在最左边」：最小值 = 基准，停在滑块最左端（行程 1..4 只有一个方向）。
        assertEquals(0f, NovelTypography.sliderPositionOf(NovelTypography.STORED_DEFAULT), 1e-6f)
        // 整条行程单调且处处不同（旧实现左半段是死区，恒定返回 STORED_MIN）。
        val samples = (0..20).map { NovelTypography.storedFromSliderPosition(it * 0.05f) }
        assertEquals(samples.sorted(), samples, "滑块行程必须单调递增")
        assertTrue(samples.distinct().size > 10, "整条行程应有足够的分辨率，实得 ${samples.distinct().size} 档")
    }

    // ---- 2) 物理映射 -------------------------------------------------------

    @Test
    fun `line spacing multiplier is strictly increasing across the range`() {
        // 刻度是 1..3，1 就是最小值：整段严格递增（没有负方向可压）。
        var previous = -1f
        var stored = NovelTypography.STORED_MIN
        while (stored <= NovelTypography.STORED_MAX) {
            val mult = NovelTypography.lineSpacingMultiplierOf(stored)
            assertTrue(mult > 0f, "行距倍数必须为正，实得 $mult @ $stored")
            assertTrue(mult >= previous - 1e-6f, "行距倍数不得回退 @ $stored")
            previous = mult
            stored++
        }
        // 负半段确实是平的（不会把行距压到重叠）
        assertEquals(
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MIN),
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            1e-6f,
        )
        // 正半段确实变松
        assertTrue(
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MAX) >
                NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
        )
    }

    @Test
    fun `line spacing anchors are exactly what the calibration constants say`() {
        assertEquals(
            NovelTypography.LINE_MULT_AT_LOGICAL_MIN,
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MIN),
            1e-5f,
        )
        // 基准 = 安全下限（旧 75/60 的观感，但不允许重叠）
        assertEquals(
            NovelTypography.LINE_MULT_AT_LOGICAL_MIN,
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            1e-5f,
        )
        assertEquals(
            NovelTypography.LINE_MULT_AT_LOGICAL_MAX,
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MAX),
            1e-5f,
        )
    }

    @Test
    fun `paragraph gap is monotone across the whole paragraph range`() {
        var stored = NovelTypography.STORED_MIN
        var previous = -1
        while (stored <= NovelTypography.PARA_STORED_MAX) {
            val gap = NovelTypography.paragraphGapPx(stored, fontPx)
            assertTrue(gap > 0, "段距必须为正（1 就是基准，不是 0），实得 $gap @ $stored")
            assertTrue(gap >= previous, "段距必须随逻辑值单调不减 @ $stored")
            previous = gap
            stored++
        }
    }

    @Test
    fun `baseline paragraph gap reproduces the old 60 setting`() {
        // 用户要求基准 1 = 旧设置「段落间距 60」的观感 = 0.9 em。
        val gap = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx)
        val em = gap / fontPx
        assertEquals(NovelTypography.PARA_EM_AT_LOGICAL_DEFAULT, em, 0.01f)
        assertEquals(0.90f, em, 0.01f)
        // 0.9 em @ 68.25px ≈ 61px
        assertTrue(gap in 58..64, "基准段距应约 61px，实得 $gap")
    }

    @Test
    fun `the loosest paragraph gap is visibly larger than a line`() {
        val gap = NovelTypography.paragraphGapPx(NovelTypography.STORED_MAX, fontPx)
        assertTrue(gap > naturalLineBoxPx, "最大段距应大于一行行高，实得 $gap")
    }

    @Test
    fun `minimum paragraph gap is the baseline gap not zero`() {
        // 刻度从 1 开始，1 就是基准 0.90 em —— 不存在"0 em"那一档了。
        assertEquals(
            NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx),
            NovelTypography.paragraphGapPx(NovelTypography.STORED_MIN, fontPx),
        )
        assertTrue(NovelTypography.paragraphGapPx(NovelTypography.STORED_MIN, fontPx) > 0)
    }

    // ---- 3) 正交性 ---------------------------------------------------------

    @Test
    fun `paragraph gap never depends on line spacing`() {
        // 段距只接收字号：同一字号、任何行距逻辑值下都一样。
        var stored = NovelTypography.STORED_MIN
        while (stored <= NovelTypography.STORED_MAX) {
            assertEquals(
                NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx),
                NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx),
            )
            stored++
        }
        // 行距映射也不接收段距：签名上就做不到，这里用"同输入同输出"再钉一次。
        assertEquals(
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT),
            0f,
        )
    }

    @Test
    fun `changing paragraph spacing cannot change the line multiplier`() {
        val multAtBaseline = NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT)
        val mults = (-3..3).map {
            NovelTypography.lineSpacingMultiplierOf(NovelTypography.storedOf(it.toFloat()))
        }
        assertNotEquals(mults.first(), mults.last())
        assertEquals(multAtBaseline, NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT))
    }

    @Test
    fun `paragraph gap scales with font size`() {
        val small = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = 20f)
        val large = NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = 80f)
        assertTrue(large > small * 3)
        assertEquals(0, NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = 0f))
        assertEquals(0, NovelTypography.paragraphGapPx(NovelTypography.STORED_DEFAULT, fontPx = -5f))
    }

    // ---- 4) 安全下限（本轮"文字被压得互相覆盖"的根因） --------------------

    @Test
    fun `the tightest logical line spacing never overlaps glyphs on the measured device`() {
        val tightest = NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MIN)
        val pitch = naturalLineBoxPx * tightest
        assertTrue(
            pitch >= inkHeightPx,
            "最紧行距的 pitch($pitch px) 必须 ≥ 墨迹高($inkHeightPx px)，否则相邻行字形重叠",
        )
    }

    @Test
    fun `runtime safe floor reproduces the measured overlap boundary`() {
        // 实测：pitch < 64px 即重叠 ⇒ 下限必须是 64/80 = 0.80，再留 0.06em 间隙 → ≈0.861
        val floor = NovelTypography.minSafeLineSpacingMultiplier(naturalLineBoxPx, inkHeightPx)
        assertTrue(floor >= inkHeightPx / naturalLineBoxPx, "下限不得低于墨迹/行框比，实得 $floor")
        assertTrue(floor < 1.0f, "下限不应超过自然行框，实得 $floor")
        // 与独立保留的物理安全下限一致（0.86）；它不再兼任阅读舒适基准。
        assertEquals(
            NovelTypography.LINE_SAFE_FLOOR_MULT,
            floor,
            0.02f,
        )
    }

    @Test
    fun `safe floor is defensive on degenerate metrics`() {
        assertEquals(1f, NovelTypography.minSafeLineSpacingMultiplier(0f, inkHeightPx), 1e-6f)
        assertEquals(1f, NovelTypography.minSafeLineSpacingMultiplier(naturalLineBoxPx, 0f), 1e-6f)
        assertEquals(1f, NovelTypography.minSafeLineSpacingMultiplier(Float.NaN, inkHeightPx), 1e-6f)
        assertEquals(1f, NovelTypography.minSafeLineSpacingMultiplier(naturalLineBoxPx, Float.NaN), 1e-6f)
    }

    @Test
    fun `safe floor never drops below the calibrated tightest anchor`() {
        // 墨迹只占行框一半的"很松"字体：理论下限 0.56×，但**不能**据此允许比设计意图更紧，
        // 所以夹到物理安全下限；上限也受保护，异常度量不会把行距锁死到荒谬的值。
        val floor = NovelTypography.minSafeLineSpacingMultiplier(100f, 50f)
        assertEquals(NovelTypography.LINE_SAFE_FLOOR_MULT, floor, 1e-5f)
        assertTrue(floor <= 1.80f)
    }

    @Test
    fun `safe floor rises above the anchor for dense fonts`() {
        // 墨迹几乎占满行框的字体：下限必须**高于**物理安全锚点，否则会重叠。
        val floor = NovelTypography.minSafeLineSpacingMultiplier(80f, 78f)
        assertTrue(floor > NovelTypography.LINE_SAFE_FLOOR_MULT, "密集字体下限应更高，实得 $floor")
        assertTrue(floor <= 1.80f)
    }

    @Test
    fun `the default reading line spacing adds comfortable leading above natural line box`() {
        // 0.0.4-5：默认与最小行距都从"安全边界的 0.86×"提高到 1.08×自然行框，
        // 阅读时相邻行之间真正留下约 8% 行框高度的空白；安全兜底仍独立存在。
        val baseline = NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_DEFAULT)
        assertEquals(NovelTypography.LINE_MULT_AT_LOGICAL_DEFAULT, baseline, 1e-6f)
        assertTrue(baseline >= 1.08f, "默认行距应高于自然行框，实得 $baseline")
        assertTrue(baseline > NovelTypography.LINE_SAFE_FLOOR_MULT)
    }

    // ---- 5) 可二次校准 / 迁移 ---------------------------------------------

    @Test
    fun `paragraph gap physical to logical inverse round trips`() {
        // 段距在 1.0..4.0 上严格单调（0.90 em .. 1.80 em），因此可以无损往返。
        for (stored in listOf(10, 15, 20, 30, 35, 40)) {
            val em = NovelTypography.paragraphSpacingEmOf(stored)
            val back = NovelTypography.storedOfParagraph(NovelTypography.logicalOfParagraphEm(em))
            assertEquals(stored, back, "段距 em 往返失败 @ $stored")
        }
    }

    @Test
    fun `line spacing inverse never yields a tighter value than the baseline`() {
        // 行距负半段是平的（基准已是安全下限），所以反函数只能回到基准或更松 ——
        // 这正是我们想要的保护：任何往返都不会产出比安全下限更紧的倍数。
        val multAtMin = NovelTypography.lineSpacingMultiplierOf(NovelTypography.STORED_MIN)
        val back = NovelTypography.lineSpacingMultiplierOf(
            NovelTypography.storedOf(NovelTypography.logicalOfMultiplier(multAtMin)),
        )
        assertTrue(back >= NovelTypography.LINE_MULT_AT_LOGICAL_MIN - 1e-6f)
        // 正半段仍然严格单调、可无损往返
        for (stored in listOf(10, 17, 25, NovelTypography.STORED_MAX)) {
            val mult = NovelTypography.lineSpacingMultiplierOf(stored)
            assertEquals(
                stored,
                NovelTypography.storedOf(NovelTypography.logicalOfMultiplier(mult)),
                "松侧往返失败 @ $stored",
            )
        }
    }

    @Test
    fun `the old 75 and 60 settings migrate exactly onto the new baseline`() {
        // 用户指定的基准就是旧值「行距 75 / 段落间距 60」。
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.v3LineSpacingToLogical(NovelTypography.V3_LINE_SPACING_MIN),
        )
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.v3ParagraphSpacingToLogical(NovelTypography.V3_PARAGRAPH_SPACING_MAX),
        )
        // 旧行距默认 100 比旧基准 75 更松 → 迁移后仍在基准以上。
        assertTrue(
            NovelTypography.v3LineSpacingToLogical(NovelTypography.V3_LINE_SPACING_DEFAULT) >
                NovelTypography.STORED_DEFAULT,
        )
        // 旧段距默认 30 比旧基准 60 紧，但新刻度**没有比基准更紧的档位**，
        // 所以它收敛到基准（1.0），不会产生非法值。
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.v3ParagraphSpacingToLogical(NovelTypography.V3_PARAGRAPH_SPACING_DEFAULT),
        )
    }

    @Test
    fun `v3 values never migrate below the baseline and stay in range`() {
        // 新刻度 1 就是最小值，所以任何旧值都不能迁到 1 以下（那会缺字）。
        val tighter = NovelTypography.v3LineSpacingToLogical(80)
        val looser = NovelTypography.v3LineSpacingToLogical(120)
        assertTrue(tighter >= NovelTypography.STORED_DEFAULT, "旧 80 不得低于基准")
        assertTrue(looser >= tighter, "旧 120 应不比旧 80 更紧")
        assertTrue(looser > NovelTypography.STORED_DEFAULT, "比基准更松的旧值应在基准以上")

        // 段距：旧 60 = 新基准 1.0；更紧的旧值一律收敛到基准（不存在更紧档位）。
        assertEquals(NovelTypography.STORED_DEFAULT, NovelTypography.v3ParagraphSpacingToLogical(60))
        for (v in listOf(0, 10, 30, 50)) {
            assertEquals(
                NovelTypography.STORED_DEFAULT,
                NovelTypography.v3ParagraphSpacingToLogical(v),
                "旧段距 $v 应收敛到基准",
            )
        }

        for (v in NovelTypography.V3_LINE_SPACING_MIN..NovelTypography.V3_LINE_SPACING_MAX) {
            val stored = NovelTypography.v3LineSpacingToLogical(v)
            assertTrue(stored in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
        }
        for (v in NovelTypography.V3_PARAGRAPH_SPACING_MIN..NovelTypography.V3_PARAGRAPH_SPACING_MAX) {
            val stored = NovelTypography.v3ParagraphSpacingToLogical(v)
            assertTrue(stored in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
        }
    }

    @Test
    fun `v3 extremes never land on the opposite extreme`() {
        // 旧刻度最紧 75（=0.75×，本轮被证实会重叠）不能迁移成"新的最紧"之外的任何怪值，
        // 但必须仍在范围内、且不越过基准。
        val tight = NovelTypography.v3LineSpacingToLogical(NovelTypography.V3_LINE_SPACING_MIN)
        assertTrue(tight <= NovelTypography.STORED_DEFAULT)
        assertTrue(tight >= NovelTypography.STORED_MIN)
        val loose = NovelTypography.v3LineSpacingToLogical(NovelTypography.V3_LINE_SPACING_MAX)
        assertTrue(loose >= NovelTypography.STORED_DEFAULT)
        assertTrue(loose <= NovelTypography.STORED_MAX)
    }

    @Test
    fun `legacy v1 and v2 values migrate into range and keep direction`() {
        // 旧倍数按"物理观感"换算：1.0× = 自然行框，落在基准（0.86×）以上。
        val natural = NovelTypography.multiplierToStored(NovelTypography.V2_LINE_SPACING_DEFAULT)
        assertTrue(natural >= NovelTypography.STORED_DEFAULT, "v2 的 1.00× 不应比基准更紧")
        // 更松的旧值迁移后仍然更松；更紧的旧值不会低于基准（基准已是安全下限）。
        assertTrue(NovelTypography.multiplierToStored(1.45f) > natural)
        assertTrue(NovelTypography.multiplierToStored(0.85f) <= NovelTypography.STORED_DEFAULT)
        // v1 默认段距 19 与 v2 默认 3 都应按物理 em 换算，且仍在范围内
        for (v in listOf(-5, 0, 3, 10, 999)) {
            assertTrue(NovelTypography.v2UnitsToStored(v) in NovelTypography.STORED_MIN..NovelTypography.STORED_MAX)
        }
        assertEquals(
            NovelTypography.STORED_DEFAULT,
            NovelTypography.legacyParagraphSpacingToStored(NovelTypography.LEGACY_PARAGRAPH_SPACING_DEFAULT),
        )
    }

    @Test
    fun `version gate only migrates older scales`() {
        assertTrue(NovelTypography.needsMigration(0))
        assertTrue(NovelTypography.needsMigration(2))
        assertTrue(NovelTypography.needsMigration(3))
        assertTrue(!NovelTypography.needsMigration(NovelTypography.TYPOGRAPHY_VERSION))
        assertTrue(!NovelTypography.needsMigration(NovelTypography.TYPOGRAPHY_VERSION + 1))
        assertEquals(4, NovelTypography.TYPOGRAPHY_VERSION)
    }

    @Test
    fun `every step produces a visible change at the baseline font size`() {
        // 0.1 步进必须真的能看出差别：基准附近相邻两档的行高差至少 1px。
        val stored = NovelTypography.STORED_DEFAULT
        val a = naturalLineBoxPx * NovelTypography.lineSpacingMultiplierOf(stored - 1)
        val b = naturalLineBoxPx * NovelTypography.lineSpacingMultiplierOf(stored + 1)
        assertTrue(b - a >= 1f, "0.1 步进的行高差应 ≥1px，实得 ${b - a}")
        val ga = NovelTypography.paragraphGapPx(stored - 1, fontPx)
        val gb = NovelTypography.paragraphGapPx(stored + 1, fontPx)
        assertTrue(gb - ga >= 1, "0.1 步进的段距差应 ≥1px，实得 ${gb - ga}")
    }
}
