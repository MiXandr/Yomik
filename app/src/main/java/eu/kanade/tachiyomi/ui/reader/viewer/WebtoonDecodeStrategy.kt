package eu.kanade.tachiyomi.ui.reader.viewer

/**
 * Chooses how a webtoon (long-strip) page should be decoded.
 *
 * ## The bug this replaces
 *
 * Webtoon pages were decoded by [eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder] with a size
 * request derived from the view's `WRAP_CONTENT` height, i.e. `Dimension.Undefined` folded to
 * `Int.MAX_VALUE`. Coil's `calculateInSampleSize` then produced `heightSample = 0`, so the sample
 * was driven **by width only** and an 800×12000 page was decoded full-height (~38 MB, over the
 * hardware-bitmap threshold, so it landed on the Java heap). That is the third deterministic OOM
 * path in the audit.
 *
 * ## The decision
 *
 * Long strips must not be decoded into one big bitmap at all. `SubsamplingScaleImageView` decodes
 * only the tiles it needs, so the strategy is:
 *
 *  - **long strip** (height/width beyond [WEBTOON_LONG_STRIP_RATIO], or pixel count over budget)
 *    → [Strategy.Tiled] (SSIV, stream/tile decoding);
 *  - **short page** → [Strategy.Bitmap] (Coil bitmap, exactly as before);
 *  - **undecodable header** → [Strategy.Bitmap] so the existing error path reports it.
 *
 * [Strategy.Tiled] is always safe; the previous behaviour was the opposite default and merely
 * offered a preference to opt into tiling. The preference is kept as an override for users who
 * explicitly want everything tiled, but it is no longer required for correctness.
 */
object WebtoonDecodeStrategy {

    /** Height:width ratio above which a page is treated as a long strip. */
    const val WEBTOON_LONG_STRIP_RATIO: Float = 4f

    /** Pixel count above which a single bitmap is never decoded, regardless of ratio. */
    const val MAX_SINGLE_BITMAP_PIXELS: Long = 8_000_000L

    enum class Strategy {
        /** Decode one bitmap through Coil (short pages). */
        Bitmap,

        /** Stream/tile through SubsamplingScaleImageView (long strips). */
        Tiled,
    }

    /**
     * @param width/height source pixel dimensions; values <= 0 mean "header unreadable".
     * @param alwaysTile preference `alwaysDecodeLongStripWithSSIV`: tiles every page.
     * @param memoryClassMb the app's `ActivityManager.memoryClass`; low-memory devices tile
     *   earlier because the Java heap cannot absorb a many-megapixel bitmap.
     */
    fun choose(
        width: Int,
        height: Int,
        alwaysTile: Boolean,
        memoryClassMb: Int = DEFAULT_MEMORY_CLASS_MB,
    ): Strategy {
        if (alwaysTile) return Strategy.Tiled
        if (width <= 0 || height <= 0) return Strategy.Bitmap

        val pixels = width.toLong() * height.toLong()
        // A low-memory device cannot hold a large page on the Java heap even when the ratio is
        // moderate, so the pixel budget is tightened for it rather than fixed globally.
        val budget = if (memoryClassMb <= LOW_MEMORY_CLASS_MB) {
            LOW_MEMORY_MAX_SINGLE_BITMAP_PIXELS
        } else {
            MAX_SINGLE_BITMAP_PIXELS
        }
        if (pixels > budget) return Strategy.Tiled

        val ratio = height.toFloat() / width.toFloat()
        return if (ratio >= WEBTOON_LONG_STRIP_RATIO) Strategy.Tiled else Strategy.Bitmap
    }

    const val DEFAULT_MEMORY_CLASS_MB: Int = 256

    /** Devices at or below this heap class get the stricter pixel budget. */
    const val LOW_MEMORY_CLASS_MB: Int = 192

    /** Stricter budget for low-memory devices (≈32 MB at ARGB_8888). */
    const val LOW_MEMORY_MAX_SINGLE_BITMAP_PIXELS: Long = 4_000_000L
}
