package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.pow

internal abstract class BaseColorScheme {

    abstract val darkScheme: ColorScheme
    abstract val lightScheme: ColorScheme

    // Cannot be pure black as there's content scrolling behind it
    // https://m3.material.io/components/navigation-bar/guidelines#90615a71-607e-485e-9e09-778bfc080563
    private val surfaceContainer = Color(0xFF0C0C0C)
    private val surfaceContainerHigh = Color(0xFF131313)
    private val surfaceContainerHighest = Color(0xFF1B1B1B)

    fun getColorScheme(
        isDark: Boolean,
        isAmoled: Boolean,
        overrideDarkSurfaceContainers: Boolean,
        transformLightScheme: (ColorScheme) -> ColorScheme = { it },
        transformDarkScheme: (ColorScheme) -> ColorScheme = { it },
    ): ColorScheme {
        // Legacy presets first receive their authored contrast floor. A supplied neutral
        // palette replaces those surfaces last, with its own explicit, tested day steps.
        if (!isDark) return transformLightScheme(lightScheme.withLightContrastFloor())

        val darkScheme = darkScheme.withNeutralSurfaces(transformDarkScheme)
        if (!isAmoled) return darkScheme

        val amoledScheme = darkScheme.copy(
            background = Color.Black,
            onBackground = Color.White,
            surface = Color.Black,
            onSurface = Color.White,
        )

        if (!overrideDarkSurfaceContainers) return amoledScheme

        return amoledScheme.copy(
            surfaceVariant = surfaceContainer, // Navigation bar background (ThemePrefWidget)
            surfaceContainerLowest = surfaceContainer,
            surfaceContainerLow = surfaceContainer,
            surfaceContainer = surfaceContainer, // Navigation bar background
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
        )
    }

    /**
     * 浅色主题对比度下限（**只作用于浅色方案，深色分支完全不经过这里**）。
     *
     * 问题（实测，不是估计）：多套浅色方案的 `surfaceContainerHigh`（卡片底色）与 `surface`
     * （页面底色）几乎同色 —— 默认主题 1.03:1、Lavender 1.05:1、Nord 1.04:1，肉眼等同"没有
     * 卡片"；`outlineVariant`（分割线/描边）对卡片只有 1.15–1.91:1，也基本看不见。
     *
     * 修法：**在配色系统层设下限**，不逐个组件改颜色，也不在组件里硬编码。判定不达标的色值
     * 沿 `onSurface`（该方案自身的深色极点）做线性混合，因此色调/色相跟随各主题原值，只是
     * "变深一点"，不会引入新的鲜艳颜色；已达标的方案原样不动（幂等）。
     *
     * 阈值取自 WCAG 相邻色差经验值：卡片与页面 1.12、卡片与分割线 1.75。远低于正文对比度
     * （`onSurfaceVariant` 原本就有 8–10:1），所以只是让"层级"可见，不改变阅读观感。
     */
    private fun ColorScheme.withLightContrastFloor(): ColorScheme {
        val page = surface
        val card = surfaceContainerHigh.ensureContrastWith(page, LIGHT_CARD_CONTRAST, onSurface)
        val highest = surfaceContainerHighest.ensureContrastWith(page, LIGHT_CARD_HIGHEST_CONTRAST, onSurface)
        val divider = outlineVariant.ensureContrastWith(card, LIGHT_DIVIDER_CONTRAST, onSurface)
        // 次要文字（说明文字 / 单位 / 时间戳）在浅色下必须仍然可读：个别方案（如 Tokyo Night
        // 浅色）对卡片只有 2.78:1，低于 WCAG AA 正文 4.5:1 的下限。
        val secondary = onSurfaceVariant.ensureContrastWith(card, LIGHT_ON_SURFACE_VARIANT_CONTRAST, onSurface)
        if (card == surfaceContainerHigh && highest == surfaceContainerHighest &&
            divider == outlineVariant && secondary == onSurfaceVariant
        ) {
            return this
        }
        return copy(
            surfaceContainerHigh = card,
            surfaceContainerHighest = highest,
            outlineVariant = divider,
            onSurfaceVariant = secondary,
        )
    }

    /**
     * 把 [this] 先朝 [pole]（当前方案的深色极点，通常是 `onSurface`）混合，直到与 [background]
     * 的对比度达到 [target]；达到即停止，避免把颜色改得比需要更深。
     *
     * 若朝 [pole] 混合到上限仍不达标（个别方案的 `onSurface` 本身也是中等亮度，例如
     * Tokyo Night 浅色的 `#3760BF`），再继续朝纯黑混合 —— 这是唯一能保证达到目标的兜底。
     */
    private fun Color.ensureContrastWith(
        background: Color,
        target: Float,
        pole: Color,
    ): Color {
        if (contrastRatio(background) >= target) return this
        for (step in 1..MAX_BLEND_STEPS) {
            val candidate = lerp(this, pole, step * BLEND_STEP)
            if (candidate.contrastRatio(background) >= target) return candidate
        }
        for (step in MAX_BLEND_STEPS + 1..MAX_BLEND_STEPS * 2) {
            val candidate = lerp(this, Color.Black, step * BLEND_STEP)
            if (candidate.contrastRatio(background) >= target) return candidate
        }
        return lerp(this, Color.Black, MAX_BLEND_STEPS * 2 * BLEND_STEP)
    }

    private companion object {
        /** 卡片（surfaceContainerHigh）与页面（surface）的最低对比度。 */
        const val LIGHT_CARD_CONTRAST = 1.12f

        /** 最高层卡片与页面的最低对比度。 */
        const val LIGHT_CARD_HIGHEST_CONTRAST = 1.20f

        /** 分割线 / 描边与卡片的最低对比度。 */
        const val LIGHT_DIVIDER_CONTRAST = 1.75f

        /** 次要文字（onSurfaceVariant）对卡片的最低对比度（WCAG AA 正文）。 */
        const val LIGHT_ON_SURFACE_VARIANT_CONTRAST = 4.5f

        /** 每次向深色极点混合的比例。 */
        const val BLEND_STEP = 0.02f

        /** 混合步数上限（0.02 × 40 = 最多混合到 80%）。 */
        const val MAX_BLEND_STEPS = 40
    }
}

/** WCAG 相对亮度。 */
private fun Color.relativeLuminance(): Float {
    fun channel(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    return 0.2126f * channel(red) + 0.7152f * channel(green) + 0.0722f * channel(blue)
}

/** WCAG 对比度（1..21）。 */
private fun Color.contrastRatio(other: Color): Float {
    val a = relativeLuminance()
    val b = other.relativeLuminance()
    val hi = maxOf(a, b)
    val lo = minOf(a, b)
    return (hi + 0.05f) / (lo + 0.05f)
}

/** 按比例在两色之间线性插值，保留 alpha。 */
private fun lerp(start: Color, stop: Color, fraction: Float): Color = Color(
    red = start.red + (stop.red - start.red) * fraction,
    green = start.green + (stop.green - start.green) * fraction,
    blue = start.blue + (stop.blue - start.blue) * fraction,
    alpha = start.alpha + (stop.alpha - start.alpha) * fraction,
)
