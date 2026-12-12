package eu.kanade.tachiyomi.ui.reader.viewer

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-2c regression tests: webtoon (long-strip) decode strategy.
 *
 * The audit's third OOM path was an 800×12000 page decoded full-height (~38 MB, landing on the Java
 * heap because it exceeded the hardware-bitmap threshold). These tests pin the *decision* that
 * prevents it: long strips and anything above the memory budget must go through tiled decoding.
 */
class WebtoonDecodeStrategyTest {

    private val phoneMemoryClass = 256
    private val lowMemoryClass = 192

    @Test
    fun `800x12000 long strip is tiled`() {
        WebtoonDecodeStrategy.choose(800, 12_000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `2000x30000 long strip is tiled`() {
        WebtoonDecodeStrategy.choose(2000, 30_000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `normal paged comic page is decoded as a bitmap`() {
        // 800x1200 is a typical page: ratio 1.5, 0.96 MP — must not regress to tiling.
        WebtoonDecodeStrategy.choose(800, 1200, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
    }

    @Test
    fun `double page spread stays a bitmap`() {
        WebtoonDecodeStrategy.choose(1600, 1200, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
    }

    @Test
    fun `ratio just below the threshold is still a bitmap`() {
        WebtoonDecodeStrategy.choose(1000, 3999, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
    }

    @Test
    fun `ratio at the threshold is tiled`() {
        WebtoonDecodeStrategy.choose(1000, 4000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `large pixel count tiles even when the ratio is moderate`() {
        // 3000x2600: ratio 0.87 (wide-ish) but 7.8 MP — still must not become one Java-heap bitmap.
        WebtoonDecodeStrategy.choose(3000, 2600, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
        // 4000x3000 = 12 MP exceeds the budget.
        WebtoonDecodeStrategy.choose(4000, 3000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `low memory devices tile earlier`() {
        // 5 MP: acceptable on a 256MB device, over the stricter 4 MP budget on a 192MB one.
        WebtoonDecodeStrategy.choose(2000, 2500, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
        WebtoonDecodeStrategy.choose(2000, 2500, alwaysTile = false, memoryClassMb = lowMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `always tile preference overrides every size`() {
        WebtoonDecodeStrategy.choose(400, 600, alwaysTile = true, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `unreadable header falls back to the bitmap path so the error surface still works`() {
        WebtoonDecodeStrategy.choose(-1, -1, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
        WebtoonDecodeStrategy.choose(0, 5000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
    }

    @Test
    fun `extreme portrait ratio is tiled`() {
        WebtoonDecodeStrategy.choose(1080, 60_000, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Tiled
    }

    @Test
    fun `extreme landscape ratio within budget is not forced to tile`() {
        WebtoonDecodeStrategy.choose(20_000, 200, alwaysTile = false, memoryClassMb = phoneMemoryClass) shouldBe
            WebtoonDecodeStrategy.Strategy.Bitmap
    }
}
