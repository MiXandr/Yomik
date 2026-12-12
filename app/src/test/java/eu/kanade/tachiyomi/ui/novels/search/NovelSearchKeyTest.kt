package eu.kanade.tachiyomi.ui.novels.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression tests for the search-result `LazyColumn` key crash.
 *
 * Real incident (Redmi K60, 0.21.3.1/69): scrolling the search results killed the app with
 *
 * ```
 * java.lang.IllegalArgumentException: Key "35:53:63:33" was already used.
 * ```
 *
 * The key used to end with `highlightStart`, a **snippet-local** offset. Two different matches in
 * the same paragraph could therefore produce the same key (the snippet window trims the head, so
 * distinct paragraph offsets collapse onto one snippet offset), and matches in different chapters
 * could collide too. The key now ends with `occurrenceIndex`, the 1-based match order inside its
 * paragraph, which is unique per chapter by construction.
 *
 * These tests lock that invariant down so the crash cannot silently return.
 */
internal class NovelSearchKeyTest {

    private fun hit(
        novelId: Long = 35,
        chapterIndex: Int = 53,
        paragraphOrdinal: Int = 63,
        occurrenceIndex: Int = 1,
        highlightStart: Int = 33,
    ) = NovelSearchHit(
        novelId = novelId,
        novelTitle = "book",
        chapterIndex = chapterIndex,
        chapterTitle = "ch",
        paragraphOrdinal = paragraphOrdinal,
        paragraphText = "text",
        snippet = "text",
        highlightStart = highlightStart,
        highlightEnd = highlightStart + 1,
        withinChapterFraction = 0.5f,
        overallProgress = 0.5,
        chapterCount = 100,
        occurrenceIndex = occurrenceIndex,
    )

    @Test
    fun `key never contains the snippet-local highlight offset`() {
        // The two hits differ ONLY in highlightStart, which used to be part of the key.
        val a = hit(highlightStart = 33)
        val b = hit(highlightStart = 77)
        assertEquals(a.key, b.key)
        assertTrue(!a.key.endsWith(":33"), "key must not be derived from highlightStart: ${a.key}")
    }

    @Test
    fun `the exact historical crash key pair is now distinct`() {
        // Reproduces the reported collision: same book/chapter/paragraph, two matches whose snippets
        // both start at offset 33 -> both keys were "35:53:63:33".
        val first = hit(occurrenceIndex = 1, highlightStart = 33)
        val second = hit(occurrenceIndex = 2, highlightStart = 33)
        assertEquals("35:53:63:1", first.key)
        assertEquals("35:53:63:2", second.key)
        assertNotEquals(first.key, second.key)
    }

    @Test
    fun `several matches in one paragraph all get unique keys`() {
        val keys = (1..8).map { hit(occurrenceIndex = it, highlightStart = 33).key }
        assertEquals(keys.size, keys.toSet().size, "keys: $keys")
    }

    @Test
    fun `same paragraph ordinal in different chapters does not collide`() {
        val a = hit(chapterIndex = 53, paragraphOrdinal = 63, occurrenceIndex = 1)
        val b = hit(chapterIndex = 54, paragraphOrdinal = 63, occurrenceIndex = 1)
        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `same chapter ordinal in different novels does not collide`() {
        val a = hit(novelId = 35, chapterIndex = 53, paragraphOrdinal = 63)
        val b = hit(novelId = 36, chapterIndex = 53, paragraphOrdinal = 63)
        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `keys from a real multi-chapter scan are globally unique`() {
        // A book designed to maximise key pressure: repeated paragraphs, many occurrences,
        // and several chapters reusing the same paragraph ordinals.
        val paragraph = "剑来. " + "剑".repeat(40) + " 剑来"
        val chapters = (1..12).map { index ->
            NovelSearchMatcher.Chapter(
                title = "ch$index",
                blocks = (0..20).map { paragraph },
            )
        }
        val hits = NovelSearchMatcher.scanAll(
            novelId = 35,
            novelTitle = "book",
            chapters = chapters,
            query = "剑来",
            totalCap = 500,
        )
        assertTrue(hits.isNotEmpty())
        val keys = hits.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "duplicate keys: ${keys.size - keys.toSet().size}")
    }

    @Test
    fun `occurrenceIndex is 1-based and contiguous inside a paragraph`() {
        val blocks = listOf("甲乙剑来丙丁剑来戊己剑来")
        val scan = NovelSearchMatcher.scanChapter(
            novelId = 1,
            novelTitle = "b",
            chapterIndex = 0,
            chapterTitle = "c",
            blocks = blocks,
            query = "剑来",
            chapterCount = 1,
        )
        assertEquals(listOf(1, 2, 3), scan.hits.map { it.occurrenceIndex })
    }

    @Test
    fun `occurrenceIndex restarts per paragraph`() {
        val blocks = listOf("剑来剑来", "剑来剑来")
        val scan = NovelSearchMatcher.scanChapter(
            novelId = 1,
            novelTitle = "b",
            chapterIndex = 0,
            chapterTitle = "c",
            blocks = blocks,
            query = "剑来",
            chapterCount = 1,
        )
        assertEquals(4, scan.hits.size)
        // Two occurrences in each of the two paragraphs: (p0,1) (p0,2) (p1,1) (p1,2)
        assertEquals(listOf(1, 2, 1, 2), scan.hits.map { it.occurrenceIndex })
        assertEquals(scan.hits.size, scan.hits.map { it.key }.toSet().size)
    }
}
