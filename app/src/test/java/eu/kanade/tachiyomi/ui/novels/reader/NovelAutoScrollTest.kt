package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * 自动滚动速度刻度的**行为测试**（需求 12）。
 *
 * ## 为什么必须有这些断言
 *
 * 需求原文：「将原有速度范围从 10～80 调整为 1～10。步进精度从原来的 5 调整为 0.1。
 * 即总计提供 91 个可调节档位。确保最低速度真正足够慢……**不能只修改滑块显示数值**。」
 *
 * 最后一句是关键：如果只改 `valueRange` 而不改**实际滚动像素**，界面会显示"1.0"却仍然按
 * 旧速度滚动 —— 那正是需要防止的"只改 UI 表面"。因此这里断言的是
 * [NovelAutoScroll.pixelsPerFrame] 的**物理速度**，而不只是档位数字：
 *
 *  - 最低档必须明显慢于旧版最慢档（旧版 10px/帧 ≈ 600px/s）；
 *  - 最高档必须仍能快速浏览（不能比旧版还慢，否则等于砍掉功能）；
 *  - 速度必须随档位**单调递增**（否则拖动滑块会出现"越拖越慢"的诡异手感）；
 *  - 91 个档位全部落在合理区间内（不能出现 0px/帧 = 完全不动）。
 *
 * 纯函数，无需 Android。全部断言用 `Double` 比较（Kotlin 浮点提升），避免引入
 * 项目里未使用的 float 专用 matcher。
 */
@Execution(ExecutionMode.CONCURRENT)
class NovelAutoScrollTest {

    /** 旧实现的最慢档：10px/帧，60fps ≈ 600px/s。 */
    private val legacySlowestPxPerSecond = 10.0 * 60.0

    private fun px(stored: Int): Double = NovelAutoScroll.pixelsPerFrame(stored).toDouble()

    @Test
    fun `the scale provides exactly 91 steps between 1_0 and 10_0`() {
        // 档位范围 1.0..10.0、步进 0.1 → 10 + 90 = 91 档。
        NovelAutoScroll.LEVEL_MIN shouldBe 1f
        NovelAutoScroll.LEVEL_MAX shouldBe 10f
        NovelAutoScroll.LEVEL_STEP shouldBe 0.1f

        val steps = ((NovelAutoScroll.LEVEL_MAX - NovelAutoScroll.LEVEL_MIN) / NovelAutoScroll.LEVEL_STEP).toInt() + 1
        steps shouldBe 91
    }

    @Test
    fun `slider position space is the level times ten`() {
        NovelAutoScroll.SLIDER_MIN shouldBe 10f
        NovelAutoScroll.SLIDER_MAX shouldBe 100f
        // 10..100 共 91 个整点 → 中间点 89 个。
        NovelAutoScroll.SLIDER_STEPS shouldBe 89
    }

    @Test
    fun `level and stored value round-trip`() {
        (1..10).forEach { level ->
            val stored = NovelAutoScroll.storedOfLevel(level.toFloat())
            stored shouldBe level * 10
            NovelAutoScroll.levelOf(stored) shouldBe level.toFloat()
        }
    }

    @Test
    fun `the slowest level is dramatically slower than the old slowest`() {
        val slowestPerSecond = px(NovelAutoScroll.SLIDER_MIN.toInt()) * 60.0

        // 必须严格慢于旧版最慢档（600px/s），且慢很多 —— 用户的抱怨正是"最慢档依旧过快"。
        slowestPerSecond shouldBeLessThan legacySlowestPxPerSecond
        // 至少慢 5 倍才算"真正足够慢"（实测约 16 倍：36px/s vs 600px/s）。
        (slowestPerSecond * 5.0) shouldBeLessThan legacySlowestPxPerSecond
        // 但也不能慢到看不出来：仍必须 > 0（否则"完全不动"等于坏了）。
        slowestPerSecond shouldBeGreaterThanOrEqual 1.0
    }

    @Test
    fun `the fastest level still allows quick browsing`() {
        val fastestPerSecond = px(NovelAutoScroll.SLIDER_MAX.toInt()) * 60.0

        // 旧版最快档是 80px/帧 ≈ 4800px/s。新版不要求那么快，但必须明显快于旧版**最慢**档，
        // 否则"快速浏览"能力就被这次调整砍掉了。
        fastestPerSecond shouldBeGreaterThanOrEqual legacySlowestPxPerSecond
    }

    @Test
    fun `pixels per frame is monotonically increasing across all 91 steps`() {
        var previous = 0.0
        (NovelAutoScroll.SLIDER_MIN.toInt()..NovelAutoScroll.SLIDER_MAX.toInt()).forEach { stored ->
            val current = px(stored)
            current shouldBeGreaterThanOrEqual previous
            previous = current
        }
        // 末端必须真的更大（防止实现把整段压成常数）。
        px(NovelAutoScroll.SLIDER_MAX.toInt()) shouldBeGreaterThanOrEqual px(NovelAutoScroll.SLIDER_MIN.toInt())
        (px(NovelAutoScroll.SLIDER_MAX.toInt()) - px(NovelAutoScroll.SLIDER_MIN.toInt())) shouldBeGreaterThanOrEqual 1.0
    }

    @Test
    fun `every step yields a positive speed so auto scroll never freezes`() {
        (NovelAutoScroll.SLIDER_MIN.toInt()..NovelAutoScroll.SLIDER_MAX.toInt()).forEach { stored ->
            px(stored) shouldBeGreaterThanOrEqual 0.5
        }
    }

    @Test
    fun `out of range stored values are clamped instead of misbehaving`() {
        // 老用户的旧值可能落在 10..80 之间的任意点；负数/超大值也不能产生异常速度。
        NovelAutoScroll.levelOf(-100) shouldBe NovelAutoScroll.LEVEL_MIN
        NovelAutoScroll.levelOf(9999) shouldBe NovelAutoScroll.LEVEL_MAX
        NovelAutoScroll.pixelsPerFrame(-100) shouldBe
            NovelAutoScroll.pixelsPerFrame(NovelAutoScroll.SLIDER_MIN.toInt())
        NovelAutoScroll.pixelsPerFrame(9999) shouldBe
            NovelAutoScroll.pixelsPerFrame(NovelAutoScroll.SLIDER_MAX.toInt())
    }

    @Test
    fun `legacy values map into the new scale without freezing or exploding`() {
        // 旧值域 10..80 与新值域 10..100 重叠，因此不做自动迁移。
        // 但每个旧值都必须落到一个"能用"的速度上：不静止、也不快到失控。
        val ceiling = px(NovelAutoScroll.SLIDER_MAX.toInt())
        listOf(10, 20, 40, 60, 80).forEach { legacy ->
            val speed = px(legacy)
            speed shouldBeGreaterThanOrEqual 0.5
            // 上限保护：任何输入都不应超过最高档的物理速度。
            speed shouldBeLessThanOrEqual ceiling
        }
    }

    @Test
    fun `the default speed is the 4_0 level`() {
        // 默认值 40 = 档位 4.0，约 3px/帧 ≈ 180px/s（一屏约 10 秒）。
        NovelAutoScroll.DEFAULT_STORED shouldBe 40
        NovelAutoScroll.levelOf(NovelAutoScroll.DEFAULT_STORED) shouldBe 4f
    }

    @Test
    fun `the label is fixed one decimal regardless of locale`() {
        // 必须用 Locale.US：系统语言若用逗号作小数点，标签会变成 "4,0" 并被误读。
        NovelAutoScroll.levelLabel(40) shouldBe "4.0"
        NovelAutoScroll.levelLabel(10) shouldBe "1.0"
        NovelAutoScroll.levelLabel(100) shouldBe "10.0"
        NovelAutoScroll.levelLabel(55) shouldBe "5.5"
    }

    @Test
    fun `speed has no discontinuity across the scale`() {
        // 分段映射在 4.0 与 7.0 处**数值必须连续**（不能出现"拖过某点速度突然翻倍"）。
        //
        // 注意这里断言的不是"斜率相同"，而是"没有跳变"。该映射刻意分三段线性：
        //   1.0..4.0 → 0.6..3.0 px/帧（斜率 0.08 每档）
        //   4.0..7.0 → 3.0..7.0 px/帧（斜率 ≈0.133 每档）
        //   7.0..10.0 → 7.0..16.0 px/帧（斜率 0.30 每档）
        // 因此 7.0 边界处相邻档的比值本来就是 ≈2.25，这是**设计使然**（低档要足够慢、
        // 高档要能快速浏览），不是缺陷。真正的缺陷是**不连续**——那会让相邻档的步进
        // 出现数十倍的突跳。所以上界取 3.0：足以捕捉跳变，又不会把分段设计判成回归。
        val minStored = NovelAutoScroll.SLIDER_MIN.toInt()
        val maxStored = NovelAutoScroll.SLIDER_MAX.toInt()

        // 先收集每两档之间的步进（长度 = 91 - 1 = 90）。
        val steps = (minStored until maxStored).map { stored -> px(stored + 1) - px(stored) }

        // 步进必须全为正（单调性的细化断言）。
        steps.forEach { it shouldBeGreaterThanOrEqual 0.0 }

        // 相邻步进的比值必须有上界：分段边界处最多 ≈2.25 倍，不应出现数十倍突跳。
        val maxAllowedAdjacentStepRatio = 3.0
        steps.zipWithNext { a, b ->
            if (a > 0.0 && b > 0.0) {
                maxOf(b / a, a / b) shouldBeLessThanOrEqual maxAllowedAdjacentStepRatio
            }
        }

        // 另外直接锁定两个分界点：跨过 4.0 与 7.0 时，单档的速度增量必须 < 1px，
        // 不能从"很慢"直接跳到"很快"（例如一步就从 1px 变成 8px）。
        (px(40) - px(39)) shouldBeLessThan 1.0
        (px(70) - px(69)) shouldBeLessThan 1.0
    }
}
