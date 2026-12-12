package eu.kanade.tachiyomi.ui.novels.reader

/**
 * Decode sampling for novel (EPUB) chapter images.
 *
 * ## The bug this replaces
 *
 * The previous rule was
 * `while (w / (sample*2) >= target && h / (sample*2) >= target) sample *= 2`,
 * which is "both sides must still be too big", i.e. sampling driven by the **short** edge. For a
 * 1200×2400 page with a 1080px target it produced `sample = 1` — no downsampling at all, ~11.5 MB
 * for one bitmap — and a 3000×9000 illustration only reached `sample = 2` (~27 MB). On a device
 * that keeps a few chapters' bitmaps cached, that is the OOM path the audit reported.
 *
 * ## The rule used instead
 *
 * [compute] takes the **longest edge** (and a total-pixel budget) as the constraint, so no side can
 * exceed the target and no image can exceed the budget:
 *
 *  - `byLongEdge`: smallest power of two that brings `max(w, h)` at or below [targetLongEdge];
 *  - `byBudget`: smallest power of two that brings `w*h` at or below [maxPixels];
 *  - the larger of the two wins, so both constraints hold;
 *  - the result is clamped to [MAX_SAMPLE] so an absurdly large (or maliciously crafted) header
 *    cannot overflow the loop or produce a zero-sized decode.
 *
 * Aspect ratio is preserved because `inSampleSize` is a power-of-two divisor applied to both axes,
 * so extreme ratios (a 1-pixel-wide strip, a 30 000px tall webtoon page) are bounded too.
 */
object NovelImageSampling {

    /** Absolute upper bound on `inSampleSize` (Android's BitmapFactory requirement is a power of 2). */
    const val MAX_SAMPLE: Int = 64

    /** Decode budget per image: 4 MP ≈ 16 MB at ARGB_8888, which is a safe single-image ceiling. */
    const val MAX_DECODE_PIXELS: Long = 4_000_000L

    /**
     * @param width source width in pixels (may be -1 when the header is unreadable).
     * @param height source height in pixels.
     * @param targetLongEdge the longest edge should end up at or below this many pixels.
     * @param maxPixels total-pixel budget for the decoded bitmap.
     * @return a power-of-two `inSampleSize` ≥ 1.
     */
    fun compute(
        width: Int,
        height: Int,
        targetLongEdge: Int,
        maxPixels: Long = MAX_DECODE_PIXELS,
    ): Int {
        if (width <= 0 || height <= 0) return 1
        val target = targetLongEdge.coerceAtLeast(1)
        val budget = maxPixels.coerceAtLeast(1)

        val longEdge = maxOf(width, height).toLong()
        val pixels = width.toLong() * height.toLong()

        // Sample 1 first: a small image must stay untouched. Then double until both the longest
        // edge and the pixel budget are satisfied.
        var sample = 1
        while (sample < MAX_SAMPLE) {
            val longEdgeFits = ceilDiv(longEdge, sample) <= target
            val pixelsFit = pixels / (sample.toLong() * sample) <= budget
            if (longEdgeFits && pixelsFit) break
            sample *= 2
        }
        return sample
    }

    /** Ceiling division that keeps `x / s` monotone even when `x` is not a multiple of `s`. */
    private fun ceilDiv(value: Long, divisor: Int): Long = (value + divisor - 1) / divisor

    /** Resulting decoded dimensions for a given sample, for tests and diagnostics. */
    fun decodedSize(width: Int, height: Int, sample: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val s = sample.coerceAtLeast(1)
        return (width / s).coerceAtLeast(1) to (height / s).coerceAtLeast(1)
    }
}
