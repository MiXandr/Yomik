package eu.kanade.tachiyomi.ui.novels.reader

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import eu.kanade.tachiyomi.R
import tachiyomi.domain.novel.service.NovelReaderTheme

/**
 * 用户提供的深色编织纹理背景（`NovelReaderTheme.TEXTURE`）的绘制支持。
 *
 * ## 为什么是「等比铺满 + 居中裁切」而不是平铺
 *
 * 实测原图 841×1870：左右接缝平均差 **3.8**、最大 **17.3**，而内部相邻像素平均差只有 **3.0**。
 * 也就是说它**不是无缝图**，直接 [Shader.TileMode.REPEAT] 会沿拼接处出现可见网格线
 * （上一轮圆点纹理已经踩过这个坑）。因此这里用 [Shader.TileMode.CLAMP] + 一个只缩放不
 * 错切的 [Matrix]：等比放大到**铺满**整个视口后居中，宽高比保持不变，纹理不会被拉伸变形。
 *
 * ## 内存与性能
 *
 * - 解码一次后进程内复用（[object] 单例），[Bitmap] 为 841×1870 → ARGB_8888 约 **6.0 MB**；
 *   只有用户真正选择该主题时才会触发解码。
 * - 着色器同样只构建一次；尺寸变化（旋转/分屏）时只重算 [Matrix]。
 * - 每帧绘制仍是**一次 `drawRect`**，没有逐帧分配、没有逐帧缩放。
 */
internal object NovelThemeBackdrop {

    /** 主题正文色：浅色文字压在暗背景上，对比度约 13:1（WCAG AA 要求 4.5:1）。 */
    const val TEXT_COLOR: Int = 0xFFEDEDED.toInt()

    /** 图片解码失败或尚未加载时的兜底色（与图片主色一致，避免闪白）。 */
    const val FALLBACK_BACKGROUND: Int = 0xFF1F1F1F.toInt()

    private var bitmap: Bitmap? = null
    private var decodeAttempted = false
    private var shader: BitmapShader? = null
    private var matrix: Matrix? = null
    private var coveredWidth = 0
    private var coveredHeight = 0

    /** 纹理不可用（资源缺失/解码失败）时为 true，调用方据此退回纯色。 */
    var unavailable: Boolean = false
        private set

    private val paint = Paint().apply {
        isAntiAlias = false
        isDither = true
        isFilterBitmap = true
    }

    /**
     * 取得铺满 `[width]×[height]` 视口的背景 paint；资源不可用时返回 `null`（调用方退回纯色）。
     *
     * 结果按视口尺寸缓存：滚动、翻页只做一次 `drawRect`，不会重复构建矩阵或着色器。
     */
    fun paintFor(resources: Resources, width: Int, height: Int): Paint? {
        if (width <= 0 || height <= 0) return null
        val bmp = bitmapOrNull(resources) ?: run {
            unavailable = true
            return null
        }
        if (shader == null) {
            shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                paint.shader = it
            }
        }
        if (coveredWidth != width || coveredHeight != height) {
            matrix = coverMatrix(bmp.width, bmp.height, width, height)
            shader?.setLocalMatrix(matrix)
            coveredWidth = width
            coveredHeight = height
        }
        return paint
    }

    /** 已解码位图的字节数（未加载时为 0），用于报告实际内存占用。 */
    fun decodedBytes(): Int = bitmap?.byteCount ?: 0

    private fun bitmapOrNull(resources: Resources): Bitmap? {
        bitmap?.let { return it }
        if (decodeAttempted) return null
        decodeAttempted = true
        val decoded = runCatching {
            BitmapFactory.decodeResource(
                resources,
                R.drawable.novel_theme_texture,
                BitmapFactory.Options().apply {
                    // 原图 841px 宽已小于主流竖屏视口宽度，不需要额外采样；这里保持 1:1
                    // 解码，纹理细节不会被 inSampleSize 抹平，也不会被二次放大而变糊。
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull()
        bitmap = decoded
        return decoded
    }

    /**
     * 等比缩放到**至少铺满** `[vw]×[vh]`，然后居中裁切多出来的部分。
     *
     * 取两个方向缩放比的较大者，保证短边也能盖住视口（`Crop` 语义），因此宽高比始终不变。
     */
    private fun coverMatrix(imageW: Int, imageH: Int, vw: Int, vh: Int): Matrix {
        val scale = maxOf(vw.toFloat() / imageW, vh.toFloat() / imageH)
        val dx = (vw - imageW * scale) / 2f
        val dy = (vh - imageH * scale) / 2f
        return Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
    }
}

/**
 * 主题 → (背景色, 文字色) 的**唯一**定义处。
 *
 * ## 为什么必须集中在一处
 *
 * 这两个颜色此前写死在 `NovelReaderContent()` 内部的 `when (theme)` 里，只有正文用得到。
 * 设置面板的「主题预览」需要**同样的**颜色，若在面板里再抄一份常量，两边一旦有人改一处，
 * 就会出现「预览是米黄、选中后正文是灰白」这种自相矛盾的状态 —— 而且不会有任何编译错误
 * 提醒。把定义挪到这个顶层函数后：
 *  - 正文：`val (bg, fg) = novelThemeColors(theme)`
 *  - 预览：`val (bg, fg) = novelThemeColors(option)`
 *  两处调用同一函数，结构上不可能不一致。
 *
 * ## 各主题的实际取值（与正文渲染完全一致）
 *
 * | 主题 | 背景 | 文字 |
 * |---|---|---|
 * | SYSTEM | 跟随系统深色 → `#121212` / 浅色 → `#FFFFFF` | `#E0E0E0` / `#1A1A1A` |
 * | WHITE | `#FFFFFF` | `#1A1A1A` |
 * | DARK | `#121212` | `#E0E0E0` |
 * | SEPIA | `#F5F0E1`（米黄） | `#4A4238`（深棕） |
 * | AMOLED | `#000000` | `#C8C8C8` |
 * | TEXTURE | 图片背景 + [NovelThemeBackdrop.FALLBACK_BACKGROUND] 兜底 | [NovelThemeBackdrop.TEXT_COLOR] |
 *
 * `darkSystemTheme` 由调用方传入（正文传 `isSystemInDarkTheme()`，预览传同一个值），
 * 因此 SYSTEM 主题的预览也会跟随当前系统深浅色 —— 与选中后看到的效果一致。
 */
@Composable
fun novelThemeColors(
    theme: NovelReaderTheme,
    darkSystemTheme: Boolean = isSystemInDarkTheme(),
): Pair<Int, Int> = when (theme) {
    NovelReaderTheme.SYSTEM -> if (darkSystemTheme) {
        0xFF121212.toInt() to 0xFFE0E0E0.toInt()
    } else {
        0xFFFFFFFF.toInt() to 0xFF1A1A1A.toInt()
    }
    NovelReaderTheme.WHITE -> 0xFFFFFFFF.toInt() to 0xFF1A1A1A.toInt()
    NovelReaderTheme.DARK -> 0xFF121212.toInt() to 0xFFE0E0E0.toInt()
    // 护眼：米黄底 + 深棕字
    NovelReaderTheme.SEPIA -> 0xFFF5F0E1.toInt() to 0xFF4A4238.toInt()
    // 纯黑
    NovelReaderTheme.AMOLED -> 0xFF000000.toInt() to 0xFFC8C8C8.toInt()
    // 用户自绘编织纹理：背景由图片绘制（见 NovelThemeBackdrop），这里的底色只是
    // 图片尚未解码完成时的兜底色；正文用浅色以保证在暗纹理上的可读性。
    NovelReaderTheme.TEXTURE ->
        NovelThemeBackdrop.FALLBACK_BACKGROUND to NovelThemeBackdrop.TEXT_COLOR
}

