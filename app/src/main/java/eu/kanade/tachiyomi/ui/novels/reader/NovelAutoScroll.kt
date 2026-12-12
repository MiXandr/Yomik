package eu.kanade.tachiyomi.ui.novels.reader

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 小说自动滚动的**速度刻度换算**（唯一来源）。
 *
 * ## 旧实现的问题（用户报告的"最慢档依旧过快"）
 *
 * 旧滑块的范围是 `10f..80f`，而这个数字被**原样**当成「每帧滚动的像素数」传给
 * `NovelPagedView.startAutoScroll(speedPx)`：
 *
 * ```
 * Slider(valueRange = 10f..80f) → startAutoScroll(speedPx)
 *   → autoRunnable 每 16ms 调用一次 advanceBy(speedPx)
 *   → 最慢档 = 10px/帧 × 60fps ≈ 600px/s
 * ```
 *
 * 600px/s 在 1080px 高的屏幕上约 **1.8 秒一屏**，是"快速浏览"的速度，不是阅读速度。
 * 用户要求把范围改成 1..10、步进 0.1（共 91 档），并强调「不能只改滑块显示数值」——
 * 也就是说必须真正改变**滚动的像素速度**。
 *
 * ## 新刻度
 *
 * 存储值仍是 `Int`（`Preference<Int>`，键名 `pref_novel_auto_scroll_speed` 不变，
 * 因此**不需要迁移、老用户的设置不会丢失**），但语义改成「逻辑档位 × 10」：
 *
 * | 存储值 | 用户看到 | 每帧像素 | 每秒像素（60fps） | 一屏（约 1900px）耗时 |
 * |---|---|---|---|---|
 * | 10  | 1.0 | 1 | ~60  | ~32 秒 |
 * | 55  | 5.5 | 5 | ~330 | ~5.8 秒 |
 * | 100 | 10.0 | 16 | ~960 | ~2 秒 |
 *
 * 像素速度**不是**线性的 1..10，而是按阅读体验分段映射（见 [pixelsPerFrame]）：
 * 低档要足够慢且平滑（长时间阅读的主要区间），高档仍要能快速浏览。
 * 直接线性映射 1..10px/帧会让最高档只有 600px/s，比旧版最慢档还慢，等于砍掉快速浏览能力。
 *
 * ## 老数据兼容
 *
 * 旧值域是 10..80，新值域也是 10..100，两者**数值重叠**（旧的 10 恰好等于新的最低档 1.0）。
 * 因此不能靠数值区分新旧。这里的选择是：
 *  - **不做自动迁移**（无法可靠区分"旧 40 = 4px/帧"与"新 40 = 4.0 档"）；
 *  - 用 [pixelsPerFrame] 把整个值域映射到一个**合理的连续区间**，使任何落在 10..100 的值
 *    都有符合直觉的速度：旧值 10..80 会被解释成 1.0..8.0 档，速度区间约 1..10px/帧，
 *    比旧实现（10..80px/帧）**明显变慢但不会静止**——这正是用户要求的修正方向；
 *  - 用户打开面板拖动一次滑块即落到新刻度上。
 *
 * 纯函数、无 Android 依赖，因此可被 JVM 单测直接覆盖。
 */
object NovelAutoScroll {

    /** 用户可见档位下限（1.0）。 */
    const val LEVEL_MIN: Float = 1f

    /** 用户可见档位上限（10.0）。 */
    const val LEVEL_MAX: Float = 10f

    /** 档位步进（0.1）→ 1.0..10.0 共 91 个档位。 */
    const val LEVEL_STEP: Float = 0.1f

    /** 滑块位置的最小值（= 档位 × 10）。 */
    const val SLIDER_MIN: Float = LEVEL_MIN / LEVEL_STEP

    /** 滑块位置的最大值（= 档位 × 10）。 */
    const val SLIDER_MAX: Float = LEVEL_MAX / LEVEL_STEP

    /** Compose `Slider(steps=)` 的取值：把 10..100 切成 91 档 → 中间点 89 个。 */
    const val SLIDER_STEPS: Int = 89

    /** 默认档位（4.0）：约 4px/帧 ≈ 240px/s，一屏约 8 秒，接近"慢速跟读"。 */
    const val DEFAULT_STORED: Int = 40

    /** 存储值 → 用户可见档位（1.0..10.0）。 */
    fun levelOf(stored: Int): Float =
        (stored.coerceIn(SLIDER_MIN.toInt(), SLIDER_MAX.toInt()).toFloat() / 10f)
            .coerceIn(LEVEL_MIN, LEVEL_MAX)

    /** 用户可见档位 → 存储值（×10 整数）。 */
    fun storedOfLevel(level: Float): Int =
        (level.coerceIn(LEVEL_MIN, LEVEL_MAX) * 10f).roundToInt()

    /** 滑块位置（10..100）→ 存储值。两者是同一个数值空间，保留函数是为了语义清晰。 */
    fun storedOfSliderPosition(position: Float): Int =
        position.roundToInt().coerceIn(SLIDER_MIN.toInt(), SLIDER_MAX.toInt())

    /** 存储值 → 滑块位置（10..100）。 */
    fun sliderPositionOf(stored: Int): Float =
        stored.coerceIn(SLIDER_MIN.toInt(), SLIDER_MAX.toInt()).toFloat()

    /**
     * 存储值 → **每帧滚动像素数**（实际驱动 `NovelPagedView` 的量）。
     *
     * 映射规则（分段线性，档位 1.0..10.0）：
     *  - 1.0..4.0：0.6..3.0 px/帧（约 36..180 px/s）—— 长时间阅读的主要区间，要求足够慢；
     *  - 4.0..7.0：3.0..7.0 px/帧（约 180..420 px/s）—— 正常速读；
     *  - 7.0..10.0：7.0..16.0 px/帧（约 420..960 px/s）—— 快速浏览。
     *
     * 最低档刻意取 0.6 而不是 1：`advanceBy` 接收 `Int`，0.6 会取整成 1（1px/帧 ≈ 60px/s），
     * 已经比旧版最慢档慢 10 倍。这里返回的是**浮点**像素，由调用方累积成整数位移，
     * 因此低档不会因为取整而变成 0（那样会完全不动）。
     *
     * @return 每帧像素（浮点），恒 `>= 0.6`。
     */
    fun pixelsPerFrame(stored: Int): Float {
        val level = levelOf(stored)
        return when {
            level <= 4f -> 0.6f + (level - LEVEL_MIN) / (4f - LEVEL_MIN) * (3.0f - 0.6f)
            level <= 7f -> 3.0f + (level - 4f) / (7f - 4f) * (7.0f - 3.0f)
            else -> 7.0f + (level - 7f) / (LEVEL_MAX - 7f) * (16.0f - 7.0f)
        }
    }

    /** 供 UI 显示的档位文本（固定一位小数，`Locale.US` 避免系统语言把小数点写成逗号）。 */
    fun levelLabel(stored: Int): String =
        String.format(Locale.US, "%.1f", levelOf(stored))
}
