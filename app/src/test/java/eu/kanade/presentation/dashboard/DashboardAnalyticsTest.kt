package eu.kanade.presentation.dashboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Drawing-only helpers: real durations keep their real proportions and zero is never filled. */
class DashboardAnalyticsTest {
    @Test
    fun `activity fractions stay bounded and zero data has zero height`() {
        assertEquals(0f, activityFraction(0L, 60_000L))
        assertEquals(0f, activityFraction(-1L, 60_000L))
        assertEquals(0f, activityFraction(500L, 0L))
        assertEquals(0.25f, activityFraction(15_000L, 60_000L), 0.0001f)
        assertEquals(1f, activityFraction(120_000L, 60_000L))
    }

    @Test
    fun `module widths preserve a mixed reading share`() {
        val mixed = moduleWidths(totalWidth = 100f, comicMs = 300_000L, novelMs = 100_000L)
        assertEquals(75f, mixed.comic, 0.001f)
        assertEquals(25f, mixed.novel, 0.001f)
        assertEquals(100f, mixed.comic + mixed.novel, 0.001f)

        val third = moduleWidths(totalWidth = 328f, comicMs = 1L, novelMs = 2L)
        assertEquals(328f, third.comic + third.novel, 0.001f)
        assertEquals(third.novel / 328f, 2f / 3f, 0.001f)
    }

    @Test
    fun `single type and no type never produce a false second fill`() {
        assertEquals(ModuleWidths(100f, 0f), moduleWidths(totalWidth = 100f, comicMs = 400_000L, novelMs = 0L))
        assertEquals(ModuleWidths(0f, 100f), moduleWidths(totalWidth = 100f, comicMs = 0L, novelMs = 400_000L))
        assertEquals(ModuleWidths(0f, 0f), moduleWidths(totalWidth = 100f, comicMs = 0L, novelMs = 0L))
    }
}
