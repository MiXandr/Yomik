package tachiyomi.domain.novel.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * Regression guard for the novel reader's symmetric "版心".
 *
 * The page geometry has always reserved the same horizontal padding on both sides. With LEFT
 * alignment, however, the unused width at each line end makes the right side look much wider than
 * the left. A new install therefore defaults to JUSTIFY; explicit user choices remain untouched.
 */
class NovelTextAlignmentDefaultTest {

    @Test
    fun `a fresh install justifies full lines to the same right edge`() {
        val prefs = NovelReaderPreferences(InMemoryPreferenceStore())

        assertEquals(NovelTextAlign.JUSTIFY, prefs.textAlign.get())
        assertFalse(prefs.textAlign.isSet())
    }

    @Test
    fun `horizontal padding remains the same preference for both sides`() {
        // There is one shared per-side value (not separate left/right paddings that can drift).
        val prefs = NovelReaderPreferences(InMemoryPreferenceStore())
        assertEquals(24, prefs.horizontalPadding.get())
    }
}
