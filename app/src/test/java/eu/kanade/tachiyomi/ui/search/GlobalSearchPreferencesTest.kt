package eu.kanade.tachiyomi.ui.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlobalSearchPreferencesTest {

    @Test
    fun `decode trims drops blanks dedupes and caps the history`() {
        val raw = buildString {
            append("  三月  \n")
            append("\n")
            append("naruto\n")
            append("三月\n")
            append("sy\n")
        }
        assertEquals(listOf("三月", "naruto", "sy"), GlobalSearchPreferences.decode(raw))
    }

    @Test
    fun `decode caps to the maximum number of entries`() {
        val raw = (1..30).joinToString("\n") { "q$it" }
        val decoded = GlobalSearchPreferences.decode(raw)
        assertEquals(GlobalSearchPreferences.MAX_ENTRIES, decoded.size)
        assertEquals("q1", decoded.first())
    }

    @Test
    fun `encode and decode round trip`() {
        val entries = listOf("我的 123", "sanyue", "Naruto")
        assertEquals(entries, GlobalSearchPreferences.decode(GlobalSearchPreferences.encode(entries)))
    }

    @Test
    fun `empty raw decodes to empty history`() {
        assertTrue(GlobalSearchPreferences.decode("").isEmpty())
        assertTrue(GlobalSearchPreferences.decode("  \n \n").isEmpty())
    }
}
