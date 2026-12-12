package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-2b regression tests: EPUB chapter-image downsampling.
 *
 * The audit found the old rule used `&&`, i.e. sampled by the **short** edge, so tall images were
 * effectively decoded at full size (1200×2400 → sample 1 ≈ 11.5 MB; 3000×9000 → sample 2 ≈ 27 MB).
 * These tests assert the *resulting decoded dimensions and pixel counts*, not just the formula, so a
 * future change that reintroduces "short edge" behaviour fails here.
 */
class NovelImageSamplingTest {

    private val target = 1080 // phone view width used by the reader

    private fun pixels(w: Int, h: Int) = w.toLong() * h.toLong()

    @Test
    fun `1200x2400 is downsampled to the long edge target`() {
        // The exact case the audit reported as sample = 1 under the old AND rule.
        val sample = NovelImageSampling.compute(1200, 2400, target)
        (sample > 1) shouldBe true
        val (w, h) = NovelImageSampling.decodedSize(1200, 2400, sample)
        (maxOf(w, h) <= target) shouldBe true
        (pixels(w, h) <= NovelImageSampling.MAX_DECODE_PIXELS) shouldBe true
    }

    @Test
    fun `3000x9000 is downsampled to fit the pixel budget`() {
        val sample = NovelImageSampling.compute(3000, 9000, target)
        val (w, h) = NovelImageSampling.decodedSize(3000, 9000, sample)
        (maxOf(w, h) <= target) shouldBe true
        (pixels(w, h) <= NovelImageSampling.MAX_DECODE_PIXELS) shouldBe true
        // Old rule gave 2 (27 MP); the new rule must be strictly more aggressive.
        (sample > 2) shouldBe true
    }

    @Test
    fun `extremely tall webtoon-like page cannot exceed the budget`() {
        val sample = NovelImageSampling.compute(1080, 40_000, target)
        val (w, h) = NovelImageSampling.decodedSize(1080, 40_000, sample)
        (pixels(w, h) <= NovelImageSampling.MAX_DECODE_PIXELS) shouldBe true
        (h <= target) shouldBe true
    }

    @Test
    fun `extremely wide page cannot exceed the budget`() {
        val sample = NovelImageSampling.compute(20_000, 100, target)
        val (w, h) = NovelImageSampling.decodedSize(20_000, 100, sample)
        (w <= target) shouldBe true
        (pixels(w, h) <= NovelImageSampling.MAX_DECODE_PIXELS) shouldBe true
    }

    @Test
    fun `small images are not upscaled or downsampled`() {
        NovelImageSampling.compute(400, 600, target) shouldBe 1
        val (w, h) = NovelImageSampling.decodedSize(400, 600, 1)
        (w to h) shouldBe (400 to 600)
    }

    @Test
    fun `image exactly at the target is left alone`() {
        NovelImageSampling.compute(1080, 1080, target) shouldBe 1
    }

    @Test
    fun `one pixel over the target triggers one halving`() {
        val sample = NovelImageSampling.compute(2160, 100, target)
        sample shouldBe 2
    }

    @Test
    fun `result is always a power of two within bounds`() {
        val sizes = listOf(1, 2, 3, 100, 1080, 1081, 4000, 8000, 30000, 100000)
        for (w in sizes) {
            for (h in sizes) {
                val sample = NovelImageSampling.compute(w, h, target)
                (sample >= 1) shouldBe true
                (sample <= NovelImageSampling.MAX_SAMPLE) shouldBe true
                // Power of two.
                (sample and (sample - 1)) shouldBe 0
            }
        }
    }

    @Test
    fun `unreadable header yields no sampling instead of crashing`() {
        NovelImageSampling.compute(-1, -1, target) shouldBe 1
        NovelImageSampling.compute(0, 5000, target) shouldBe 1
        NovelImageSampling.decodedSize(-1, -1, 4) shouldBe (0 to 0)
    }

    @Test
    fun `absurd dimensions are clamped rather than overflowing`() {
        val sample = NovelImageSampling.compute(Int.MAX_VALUE, Int.MAX_VALUE, target)
        (sample <= NovelImageSampling.MAX_SAMPLE) shouldBe true
        val (w, h) = NovelImageSampling.decodedSize(Int.MAX_VALUE, Int.MAX_VALUE, sample)
        (w > 0 && h > 0) shouldBe true
    }

    @Test
    fun `decoded bitmap stays within a fixed memory ceiling for every tested size`() {
        // 4 bytes per pixel (ARGB_8888) — the real allocation, not just the pixel count.
        val cases = listOf(
            1200 to 2400,
            3000 to 9000,
            800 to 12_000,
            2000 to 30_000,
            1080 to 60_000,
            6000 to 6000,
            400 to 600,
        )
        for ((w, h) in cases) {
            val sample = NovelImageSampling.compute(w, h, target)
            val (dw, dh) = NovelImageSampling.decodedSize(w, h, sample)
            val bytes = pixels(dw, dh) * 4
            (bytes <= NovelImageSampling.MAX_DECODE_PIXELS * 4) shouldBe true
        }
    }
}
