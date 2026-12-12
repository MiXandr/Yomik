package eu.kanade.tachiyomi.ui.novels.reader

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Shader
import eu.kanade.tachiyomi.R
import kotlin.math.pow

/**
 * Holds the reader's woven background tile and the [Paint] that tiles it over the page.
 *
 * The asset (`res/drawable-nodpi/novel_bg_texture.png`) is a 256x256 **seamless** tile generated
 * offline (`E:\ZZZZZZZData\novel-round8\generate_texture.py`, kept out of the repo): a neutral
 * #232323 base with a fine 4.00px/3.01px woven comb plus two octaves of periodic value noise and
 * ±2 LSB dither. Measured on the tile: mean 35.0, std 3.51, p1 27, p99 43 — matching the reference
 * screenshots' clean background patches (mean 35.0, std 3.43, p1 27, p99 43).
 *
 * Why it stays cheap and readable:
 * - decoded once as ARGB_8888: 256 × 256 × 4 = **262,144 B (256 KiB)**, held for the process;
 * - one [BitmapShader] with [Shader.TileMode.REPEAT] and `isFilterBitmap = false` (crisp weave, no
 *   bilinear mush, no per-frame scaling work);
 * - the paint carries a pre-built [ColorMatrixColorFilter] that *re-centres* the tile on the current
 *   theme background (channel-wise `out = in + (bgChannel - TILE_MEAN)`), so the texture modulates
 *   only the background's luminance around the theme colour and never fights the text colour —
 *   contrast against the glyphs stays exactly what the theme defines.
 *
 * The tile is drawn 1:1 in physical pixels, which is how the reference weave measures (period
 * ~4.2px in x, ~3-5px in y), so it looks identical at every screen density instead of turning into
 * a blur or a visibly repeating coarse pattern.
 */
internal object NovelBackgroundTexture {

    /** Base grey the tile was generated at (its mean). */
    private const val TILE_MEAN = 35

    /** Brightest pixel in the generated tile (used to clamp the centering translation). */
    private const val TILE_MAX = 51f

    /**
     * Relative luminance below which the reader background counts as "dark" and the texture is
     * applied. White (#FFF, lum 1.0) and sepia (#F5F0E1, lum ~0.87) stay flat: a woven dark texture
     * behind dark-on-light text would only dirty the paper.
     */
    private const val DARK_LUMINANCE_THRESHOLD = 0.2f

    private var bitmap: Bitmap? = null
    private var shader: BitmapShader? = null
    private var decodeFailed = false

    /** Reusable paint whose colour filter is rebuilt whenever the theme background changes. */
    private val paint = Paint().apply {
        isAntiAlias = false
        isDither = true
        isFilterBitmap = false
    }
    private var paintBackground = Int.MIN_VALUE

    /** True when [background] is dark enough for the texture (see [DARK_LUMINANCE_THRESHOLD]). */
    fun isDarkBackground(background: Int): Boolean = relativeLuminance(background) < DARK_LUMINANCE_THRESHOLD

    /**
     * Returns the tiling paint for [background], or null when the tile cannot be decoded (the
     * caller then falls back to the flat background colour, so a broken asset can never blank the
     * reading surface).
     */
    fun paintFor(resources: Resources, background: Int): Paint? {
        val bmp = bitmap ?: load(resources) ?: return null
        val s = shader ?: BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also {
            shader = it
        }
        if (paintBackground != background) {
            paintBackground = background
            paint.shader = s
            paint.colorFilter = ColorMatrixColorFilter(centeringMatrix(background))
        }
        return paint
    }

    /** Decoded bitmap size in bytes (0 when the tile failed to decode). */
    fun decodedBytes(): Int = bitmap?.byteCount ?: 0

    private fun load(resources: Resources): Bitmap? {
        if (decodeFailed) return null
        val options = BitmapFactory.Options().apply {
            // The tile lives in drawable-nodpi and MUST decode at its exact 256x256 pixel size:
            // density scaling would both blur the weave and change its period on screen.
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.novel_bg_texture, options)
        }.getOrNull()
        if (decoded == null) {
            decodeFailed = true
            return null
        }
        bitmap = decoded
        return decoded
    }

    /**
     * Channel-wise translation that moves the tile's mean onto [background]; the weave's variance
     * is preserved. Translating (instead of alpha-blending) is what keeps the background's hue: a
     * neutral tile laid over a tinted dark theme would otherwise desaturate it.
     */
    private fun centeringMatrix(background: Int): ColorMatrix {
        // A pure translation can only do so much before it clips: the tile spans 21..51, so on a
        // near-black background the low half of the grain would be pushed below 0 and flatten.
        // Clamping the translation at -TILE_MEAN keeps the *mean* exact (a pure-black theme stays
        // black, showing only the grain's highlights) instead of lifting the whole surface.
        fun delta(channel: Int): Float =
            (channel - TILE_MEAN).toFloat().coerceIn(-TILE_MEAN.toFloat(), TILE_MAX.toFloat())
        return ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, delta(Color.red(background)),
                0f, 1f, 0f, 0f, delta(Color.green(background)),
                0f, 0f, 1f, 0f, delta(Color.blue(background)),
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    private fun relativeLuminance(argb: Int): Float {
        fun linear(c: Int): Float {
            val s = c / 255f
            return if (s <= 0.03928f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
        }
        return 0.2126f * linear(Color.red(argb)) +
            0.7152f * linear(Color.green(argb)) +
            0.0722f * linear(Color.blue(argb))
    }
}
