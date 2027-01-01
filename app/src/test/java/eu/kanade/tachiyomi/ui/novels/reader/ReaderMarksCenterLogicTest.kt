package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.TextAnchorV1

class ReaderMarksCenterLogicTest {

    private fun anchor(
        chapterKey: String = "ch:1",
        title: String = "Chapter 1",
        quote: String = "quote",
        block: Int = 0,
        utf16: Int = 0,
        fraction: Float = 0.1f,
        hint: Int = 0,
    ) = TextAnchorV1(
        chapterKey = chapterKey,
        chapterIndexHint = hint,
        chapterTitleSnapshot = title,
        startBlock = block,
        startUtf16 = utf16,
        endBlock = block,
        endUtf16 = utf16 + quote.length,
        quoteText = quote,
        fallbackFraction = fraction,
    )

    private fun highlight(
        id: String,
        color: Int = 0xFFFFE066.toInt(),
        created: Long = 100L,
        updated: Long = 100L,
        chKey: String = "ch:1",
        chTitle: String = "Chapter 1",
        quote: String = "sunshine",
        block: Int = 0,
        utf16: Int = 0,
        hint: Int = 0,
    ) = NovelHighlight(
        id = id,
        novelId = 1L,
        anchor = anchor(chKey, chTitle, quote, block, utf16, hint = hint),
        colorArgb = color,
        createdAt = created,
        updatedAt = updated,
    )

    private fun note(
        id: String,
        text: String,
        color: Int? = null,
        created: Long = 100L,
        updated: Long = 100L,
        chKey: String = "ch:1",
        chTitle: String = "Chapter 1",
        quote: String = "quoted text",
        block: Int = 0,
        utf16: Int = 0,
        hint: Int = 0,
    ) = NovelNoteMark(
        id = id,
        novelId = 1L,
        anchor = anchor(chKey, chTitle, quote, block, utf16, hint = hint),
        noteText = text,
        colorArgb = color,
        createdAt = created,
        updatedAt = updated,
    )

    private fun bookmark(
        id: String,
        title: String = "",
        remark: String = "",
        color: Int = 0xFF74C0FC.toInt(),
        created: Long = 100L,
        updated: Long = 100L,
        chKey: String = "ch:1",
        chTitle: String = "Chapter 1",
        quote: String = "bookmarked quote",
        block: Int = 0,
        utf16: Int = 0,
        hint: Int = 0,
    ) = NovelBookmarkMark(
        id = id,
        novelId = 1L,
        anchor = anchor(chKey, chTitle, quote, block, utf16, hint = hint),
        title = title,
        remark = remark,
        createdAt = created,
        updatedAt = updated,
        colorArgb = color,
    )

    private val defaultNoteColor = 0xFF6750A4.toInt()
    private val resolver: (UnifiedMarkItem) -> Int = { it.chapterIndexHint.coerceAtLeast(0) }

    @Test
    fun buildItems_mapsAllFieldsAndDefaults() {
        val items = ReaderMarksCenterLogic.buildItems(
            highlights = listOf(highlight("h1", color = 0xFF112233.toInt(), chTitle = "")),
            notes = listOf(
                note("n1", "my note", color = null),
                note("n2", "colored", color = 0xFF445566.toInt()),
            ),
            bookmarks = listOf(
                bookmark("b1", title = "Chap mark", remark = "important"),
                bookmark("b2", title = "", remark = "only remark"),
                bookmark("b3", title = "", remark = ""),
            ),
            defaultNoteColorArgb = defaultNoteColor,
        )
        assertEquals(6, items.size)

        val h1 = items.first { it.id == "h1" }
        assertEquals(MarkKind.HIGHLIGHT, h1.kind)
        assertEquals("ch:1", h1.chapterKey) // fallback when chapterTitleSnapshot blank
        assertEquals("", h1.bodyText)
        assertEquals("sunshine", h1.excerpt)
        assertEquals(0xFF112233.toInt(), h1.colorArgb)
        assertTrue(h1.highlight != null && h1.note == null)

        val n1 = items.first { it.id == "n1" }
        assertEquals(defaultNoteColor, n1.colorArgb)
        assertEquals("my note", n1.bodyText)
        assertTrue(n1.note != null)

        val n2 = items.first { it.id == "n2" }
        assertEquals(0xFF445566.toInt(), n2.colorArgb)

        assertEquals("Chap mark · important", items.first { it.id == "b1" }.bodyText)
        assertEquals("only remark", items.first { it.id == "b2" }.bodyText)
        assertEquals("", items.first { it.id == "b3" }.bodyText)
        assertEquals(0xFF74C0FC.toInt(), items.first { it.id == "b1" }.colorArgb)
        assertEquals("ch:1", ReaderMarksCenterLogic.chapterKeyOf(h1))
    }

    @Test
    fun filterByCategoryAndBlankOrUnknownCategoryReturnsAll() {
        val items = ReaderMarksCenterLogic.buildItems(
            listOf(highlight("h1")),
            listOf(note("n1", "a")),
            listOf(bookmark("b1")),
        )
        fun filter(cat: String) = ReaderMarksCenterLogic.filterAndSort(
            items, cat, "", null, MarksSortMode.TIME_DESC, null, resolver,
        )
        assertEquals(3, filter("all").size)
        assertEquals(listOf("h1"), filter("highlights").map { it.id })
        assertEquals(listOf("n1"), filter("notes").map { it.id })
        assertEquals(listOf("b1"), filter("bookmarks").map { it.id })
        assertEquals(3, filter("").size)
        assertEquals(3, filter("unknown").size)
    }

    @Test
    fun queryTrimsAndMatchesExcerptBodyAndChapterTitleIgnoringCase() {
        val items = ReaderMarksCenterLogic.buildItems(
            highlights = listOf(
                highlight("h1", quote = "The Quick Brown Fox", chTitle = "Alpha Chapter"),
                highlight("h2", quote = "unrelated", chTitle = "Beta"),
            ),
            notes = listOf(
                note("n1", text = "Remember this IDEA", quote = "plain body", chTitle = "Gamma"),
            ),
            bookmarks = listOf(
                bookmark("b1", title = "书签标题", remark = "混合 English 备注", quote = "摘录用中文", chTitle = "章节四"),
            ),
        )
        fun search(q: String) = ReaderMarksCenterLogic.filterAndSort(
            items, "all", q, null, MarksSortMode.TIME_DESC, null, resolver,
        ).map { it.id }.toSet()

        assertEquals(setOf("h1"), search("  quick  "))
        assertEquals(setOf("h1"), search("alpha"))
        assertEquals(setOf("n1"), search("idea"))
        assertEquals(setOf("b1"), search("English"))
        assertEquals(setOf("b1"), search("混合"))
        assertEquals(setOf("b1"), search("书签"))
        assertEquals(setOf("b1"), search("摘录"))
        assertEquals(setOf("b1"), search("章节"))
        assertTrue(search("no such text").isEmpty())
    }

    @Test
    fun chapterAndColorFiltersWorkTogetherWithAlphaInsensitiveColorComparison() {
        val yellow = 0xFFFFE066.toInt()
        val green = 0xFF8CE99A.toInt()
        val items = ReaderMarksCenterLogic.buildItems(
            highlights = listOf(
                highlight("h1", color = yellow, chKey = "ch:1", quote = "yellow ch1"),
                highlight("h2", color = green, chKey = "ch:2", quote = "green ch2"),
                highlight("h3", color = 0x66FFE066, chKey = "ch:1", quote = "semi yellow"),
            ),
            notes = listOf(note("n1", "note", color = yellow, chKey = "ch:1")),
            bookmarks = emptyList(),
        )
        val ch1Only = ReaderMarksCenterLogic.filterAndSort(
            items, "all", "", "ch:1", MarksSortMode.TIME_DESC, null, resolver,
        ).map { it.id }.toSet()
        assertEquals(setOf("h1", "h3", "n1"), ch1Only)

        val blankChapterIgnored = ReaderMarksCenterLogic.filterAndSort(
            items, "all", "", "  ", MarksSortMode.TIME_DESC, null, resolver,
        )
        assertEquals(4, blankChapterIgnored.size)

        val yellowRgbOnly = ReaderMarksCenterLogic.filterAndSort(
            items, "all", "", null, MarksSortMode.TIME_DESC, 0x00FFE066, resolver,
        ).map { it.id }.toSet()
        assertEquals(setOf("h1", "h3", "n1"), yellowRgbOnly)
    }

    @Test
    fun sortingUsesCreatedAtForTimeModesAndPositionForChapterOrder() {
        // i1 updated most recently but created earlier than i2; TIME_* must use createdAt.
        val items = ReaderMarksCenterLogic.buildItems(
            highlights = listOf(
                highlight("i1", created = 100L, updated = 999L, block = 5, utf16 = 0, hint = 1),
                highlight("i2", created = 200L, updated = 200L, block = 1, utf16 = 10, hint = 0),
                highlight("i3", created = 100L, updated = 500L, block = 1, utf16 = 2, hint = 0),
            ),
            notes = emptyList(),
            bookmarks = emptyList(),
        )
        assertEquals(
            listOf("i2", "i1", "i3"),
            ReaderMarksCenterLogic.filterAndSort(
                items, "all", "", null, MarksSortMode.TIME_DESC, null, resolver,
            ).map { it.id },
        )
        assertEquals(
            listOf("i3", "i1", "i2"),
            ReaderMarksCenterLogic.filterAndSort(
                items, "all", "", null, MarksSortMode.TIME_ASC, null, resolver,
            ).map { it.id },
        )
        // CHAPTER_ORDER uses resolver result, then startBlock, startUtf16
        val resolved = ReaderMarksCenterLogic.filterAndSort(
            items, "all", "", null, MarksSortMode.CHAPTER_ORDER, null,
        ) { item -> if (item.id == "i1") 0 else 1 }
        assertEquals(listOf("i1", "i3", "i2"), resolved.map { it.id })

        val byPosition = ReaderMarksCenterLogic.filterAndSort(
            items, "all", "", null, MarksSortMode.CHAPTER_ORDER, null, resolver,
        )
        assertEquals(listOf("i3", "i2", "i1"), byPosition.map { it.id })
    }

    @Test
    fun toggleSelectionAddsAndRemovesWithoutMutatingInput() {
        val initial = setOf("a")
        val added = ReaderMarksCenterLogic.toggleSelection(initial, "b")
        assertEquals(setOf("a", "b"), added)
        assertEquals(setOf("a"), initial)
        assertEquals(setOf("b"), ReaderMarksCenterLogic.toggleSelection(added, "a"))
    }
}
