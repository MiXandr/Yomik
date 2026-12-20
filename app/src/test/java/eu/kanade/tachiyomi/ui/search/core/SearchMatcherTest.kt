package eu.kanade.tachiyomi.ui.search.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchMatcherTest {

    private fun file(kind: SearchKind, id: String, title: String): PreparedDoc =
        PreparedDoc(
            SearchDoc(kind = kind, id = id, title = title, parentId = id.hashCode().toLong()),
            PreparedText(title),
        )

    private fun chapter(
        kind: SearchKind,
        parentId: Long,
        index: Int,
        title: String,
        parentTitle: String = "某书",
    ): PreparedDoc = PreparedDoc(
        SearchDoc(
            kind = kind,
            id = "${kind.name.lowercase()}:$parentId:$index",
            title = title,
            parentTitle = parentTitle,
            parentId = parentId,
            ordinal = index + 1,
            total = 10,
            chapterIndex = if (kind == SearchKind.NOVEL_CHAPTER) index else null,
            chapterId = if (kind == SearchKind.MANGA_CHAPTER) (1000L + index) else null,
        ),
        PreparedText(title),
    )

    private fun setting(id: String, title: String, keywords: List<String> = emptyList()): PreparedDoc =
        PreparedDoc(
            doc = SearchDoc(
                kind = SearchKind.SETTING,
                id = "setting:$id",
                title = title,
                keywords = keywords,
                settingId = id,
            ),
            title = PreparedText(title),
            keywords = keywords.map { PreparedText(it) },
        )

    private fun indexOf(vararg docs: PreparedDoc): SearchIndex = SearchIndex(
        novels = docs.filter { it.doc.kind == SearchKind.NOVEL },
        mangas = docs.filter { it.doc.kind == SearchKind.MANGA },
        novelChapters = docs.filter { it.doc.kind == SearchKind.NOVEL_CHAPTER },
        mangaChapters = docs.filter { it.doc.kind == SearchKind.MANGA_CHAPTER },
        settings = docs.filter { it.doc.kind == SearchKind.SETTING },
    )

    private fun ranges(hit: SearchHit): List<Pair<Int, Int>> = hit.highlights.map { it.start to it.end }

    @Test
    fun `direct exact prefix and contains are ranked in order`() {
        val index = indexOf(
            file(SearchKind.NOVEL, "n-contains", "我的三月"),
            file(SearchKind.NOVEL, "n-prefix", "三月外传"),
            file(SearchKind.NOVEL, "n-exact", "三月"),
        )
        val hits = SearchMatcher.search(index, "三月")
        assertEquals(listOf("n-exact", "n-prefix", "n-contains"), hits.map { it.doc.id })
        assertEquals(
            listOf(SearchMatchType.FILE_EXACT, SearchMatchType.FILE_PREFIX, SearchMatchType.FILE_CONTAINS),
            hits.map { it.matchType },
        )
        assertEquals(listOf(0 to 2), ranges(hits[0]))
        assertEquals(listOf(0 to 2), ranges(hits[1]))
        assertEquals(listOf(2 to 4), ranges(hits[2]))
    }

    @Test
    fun `file matches rank before chapter matches`() {
        val index = indexOf(
            chapter(SearchKind.NOVEL_CHAPTER, 1, 0, "三月"),
            file(SearchKind.NOVEL, "n-prefix", "三月外传"),
            file(SearchKind.NOVEL, "n-exact", "三月"),
        )
        val hits = SearchMatcher.search(index, "三月")
        assertEquals(
            listOf(SearchKind.NOVEL, SearchKind.NOVEL, SearchKind.NOVEL_CHAPTER),
            hits.map { it.doc.kind },
        )
        assertEquals(SearchMatchType.CHAPTER_EXACT, hits.last().matchType)
    }

    @Test
    fun `chapter direct tiers sit between file direct and file pinyin`() {
        val index = indexOf(
            file(SearchKind.NOVEL, "n-pinyin", "三月"),
            chapter(SearchKind.NOVEL_CHAPTER, 1, 0, "三月"),
            chapter(SearchKind.NOVEL_CHAPTER, 1, 1, "三月外传"),
            chapter(SearchKind.NOVEL_CHAPTER, 1, 2, "我的三月"),
        )
        val hits = SearchMatcher.search(index, "三月")
        assertEquals(
            listOf(
                SearchMatchType.FILE_EXACT,
                SearchMatchType.CHAPTER_EXACT,
                SearchMatchType.CHAPTER_PREFIX,
                SearchMatchType.CHAPTER_CONTAINS,
            ),
            hits.map { it.matchType },
        )
    }

    @Test
    fun `full pinyin with and without spaces matches and highlights the chinese characters`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "三月"), file(SearchKind.NOVEL, "n2", "我的三月"))
        for (query in listOf("san yue", "sanyue", "SAN YUE", "Sanyue", "san   yue")) {
            val hits = SearchMatcher.search(index, query)
            assertEquals(2, hits.size, query)
            assertTrue(hits.all { it.matchType == SearchMatchType.FILE_PINYIN_FULL }, query)
            assertEquals(listOf(0 to 2), ranges(hits[0]), query)
            assertEquals(listOf(2 to 4), ranges(hits[1]), query)
        }
    }

    @Test
    fun `pinyin initials match and highlight the covered characters`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "三月"), file(SearchKind.NOVEL, "n2", "我的三月"))
        val hits = SearchMatcher.search(index, "sy")
        assertEquals(listOf("n1", "n2"), hits.map { it.doc.id })
        assertTrue(hits.all { it.matchType == SearchMatchType.FILE_PINYIN_INITIALS })
        assertEquals(listOf(0 to 2), ranges(hits[0]))
        assertEquals(listOf(2 to 4), ranges(hits[1]))
    }

    @Test
    fun `partial syllables do not match pinyin`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "三月"))
        assertTrue(SearchMatcher.search(index, "any").isEmpty())
        assertTrue(SearchMatcher.search(index, "sany").isEmpty())
        // A complete syllable substring is fine.
        assertEquals(SearchMatchType.FILE_PINYIN_FULL, SearchMatcher.search(index, "yue").single().matchType)
        assertEquals(listOf(1 to 2), ranges(SearchMatcher.search(index, "yue").single()))
    }

    @Test
    fun `direct chinese always beats pinyin`() {
        val index = indexOf(
            file(SearchKind.NOVEL, "n-pinyin", "三月"),
            file(SearchKind.NOVEL, "n-direct", "sanyue"),
        )
        val hits = SearchMatcher.search(index, "sanyue")
        assertEquals(listOf("n-direct", "n-pinyin"), hits.map { it.doc.id })
        assertEquals(SearchMatchType.FILE_EXACT, hits[0].matchType)
        assertEquals(SearchMatchType.FILE_PINYIN_FULL, hits[1].matchType)
    }

    @Test
    fun `mixed chinese english and digits match directly and via pinyin`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "3月的约定"), file(SearchKind.NOVEL, "n2", "第123号实验室"))
        assertEquals(SearchMatchType.FILE_PREFIX, SearchMatcher.search(index, "3月").single().matchType)
        assertEquals(listOf(1 to 4), ranges(SearchMatcher.search(index, "123").single()))
        assertEquals(listOf(0 to 4), ranges(SearchMatcher.search(index, "第123").single()))
        // "3yue" is pinyin (digit kept literally) -> covers "3月".
        val pinyinHit = SearchMatcher.search(index, "3yue").single()
        assertEquals(SearchMatchType.FILE_PINYIN_FULL, pinyinHit.matchType)
        assertEquals(listOf(0 to 2), ranges(pinyinHit))
    }

    @Test
    fun `multiple occurrences are all highlighted`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "123我的123次冒险123"))
        val hit = SearchMatcher.search(index, "123").single()
        assertEquals(listOf(0 to 3, 5 to 8, 11 to 14), ranges(hit))
    }

    @Test
    fun `multi keyword query requires every keyword and highlights each`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "我的123次冒险"), file(SearchKind.NOVEL, "n2", "我的冒险"))
        val hits = SearchMatcher.search(index, "我的 冒险")
        // n2 has the higher coverage (4/4 vs 4/8) so it ranks first inside the same tier.
        assertEquals(listOf("n2", "n1"), hits.map { it.doc.id })
        assertEquals(SearchMatchType.FILE_CONTAINS, hits[0].matchType)
        // n2's two keywords are adjacent and merge into one range ...
        assertEquals(listOf(0 to 4), ranges(hits[0]))
        // ... while n1 highlights each of its two matches separately.
        assertEquals(listOf(0 to 2, 6 to 8), ranges(hits.first { it.doc.id == "n1" }))
        assertTrue(SearchMatcher.search(index, "我的 999").isEmpty())
    }

    @Test
    fun `chapter name matches never highlight or report the file name`() {
        val index = indexOf(chapter(SearchKind.NOVEL_CHAPTER, 7, 0, "第123章 归来", parentTitle = "123外传"))
        val hit = SearchMatcher.search(index, "123").single()
        assertEquals(SearchKind.NOVEL_CHAPTER, hit.doc.kind)
        assertEquals("第123章 归来", hit.doc.title)
        assertEquals("123外传", hit.doc.parentTitle)
        assertEquals(listOf(1 to 4), ranges(hit))
        assertEquals(SearchMatchType.CHAPTER_CONTAINS, hit.matchType)
    }

    @Test
    fun `polyphonic characters match any reading including initials`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "长月"))
        // 长 has both "chang" and "zhang" readings; the primary reading alone would fail.
        assertEquals(SearchMatchType.FILE_PINYIN_FULL, SearchMatcher.search(index, "zhang").single().matchType)
        assertEquals(listOf(0 to 1), ranges(SearchMatcher.search(index, "zhang").single()))
        assertEquals(listOf(0 to 2), ranges(SearchMatcher.search(index, "zy").single()))
        assertEquals(SearchMatchType.FILE_PINYIN_INITIALS, SearchMatcher.search(index, "zy").single().matchType)
    }

    @Test
    fun `fuzzy matching is bounded and never applies to chapters`() {
        val index = indexOf(
            file(SearchKind.NOVEL, "n1", "Naruto"),
            chapter(SearchKind.MANGA_CHAPTER, 3, 0, "Naruto"),
        )
        val hits = SearchMatcher.search(index, "narutp")
        assertEquals(listOf("n1"), hits.map { it.doc.id })
        assertEquals(SearchMatchType.FUZZY, hits.single().matchType)
        assertEquals(listOf(0 to 6), ranges(hits.single()))

        // Short queries never fuzzy match.
        assertTrue(SearchMatcher.search(indexOf(file(SearchKind.NOVEL, "x", "三月")), "三日").isEmpty())
        // Completely unrelated titles are not pulled in.
        assertTrue(SearchMatcher.search(indexOf(file(SearchKind.NOVEL, "x", "完全无关的名字")), "narutp").isEmpty())
    }

    @Test
    fun `fuzzy result budget is capped`() {
        val docs = (1..20).map { file(SearchKind.NOVEL, "n$it", "Naruto$it") }
        val hits = SearchMatcher.search(indexOf(*docs.toTypedArray()), "narutp")
        assertEquals(SearchMatcher.MAX_FUZZY_RESULTS, hits.size)
    }

    @Test
    fun `chapters of one file are merged and the best one reports the hidden count`() {
        val docs = (0 until 6).map { chapter(SearchKind.NOVEL_CHAPTER, 42, it, "第${it + 1}章 归来的三月") }
        val hits = SearchMatcher.search(indexOf(*docs.toTypedArray()), "三月")
        assertEquals(SearchMatcher.MAX_CHAPTERS_PER_FILE, hits.size)
        assertEquals(3, hits.first().extraMatchCount)
        assertEquals(listOf(0, 1, 2), hits.map { it.doc.chapterIndex })
    }

    @Test
    fun `ordering is stable regardless of input order`() {
        val docs = arrayOf(
            file(SearchKind.NOVEL, "a", "三月"),
            file(SearchKind.NOVEL, "b", "三月外传"),
            file(SearchKind.NOVEL, "c", "我的三月"),
            file(SearchKind.NOVEL, "d", "sy"),
            chapter(SearchKind.NOVEL_CHAPTER, 1, 0, "三月"),
        )
        val first = SearchMatcher.search(indexOf(*docs), "sy").map { it.doc.id }
        val reversed = SearchMatcher.search(indexOf(*docs.reversedArray()), "sy").map { it.doc.id }
        assertEquals(first, reversed)
        assertEquals("d", first.first())
    }

    @Test
    fun `full width and case differences are folded`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "Naruto 外传"))
        assertEquals(SearchMatchType.FILE_PREFIX, SearchMatcher.search(index, "ＮＡＲＵＴＯ").single().matchType)
        assertEquals(SearchMatchType.FILE_PREFIX, SearchMatcher.search(index, "naruto").single().matchType)
    }

    @Test
    fun `settings match titles and aliases separately`() {
        val index = indexOf(
            setting("appearance.theme", "主题", listOf("深色模式", "夜间模式", "外观")),
            setting("security.biometric", "生物识别锁定"),
        )
        val titleHit = SearchMatcher.search(index, "主题").single()
        assertEquals(SearchMatchType.SETTING_EXACT, titleHit.matchType)
        assertEquals(listOf(0 to 2), ranges(titleHit))

        val aliasHit = SearchMatcher.search(index, "夜间").single()
        assertEquals(SearchMatchType.SETTING_KEYWORD, aliasHit.matchType)
        assertEquals("夜间模式", aliasHit.keywordText)
        assertTrue(aliasHit.highlights.isEmpty())
        assertEquals(listOf(0 to 2), aliasHit.keywordHighlights.map { it.start to it.end })

        // The title keeps priority over an alias hit.
        val both = SearchMatcher.search(index, "外观").single()
        assertEquals(SearchMatchType.SETTING_KEYWORD, both.matchType)
    }

    @Test
    fun `blank query returns nothing`() {
        val index = indexOf(file(SearchKind.NOVEL, "n1", "三月"))
        assertTrue(SearchMatcher.search(index, "").isEmpty())
        assertTrue(SearchMatcher.search(index, "   ").isEmpty())
    }

    @Test
    fun `pinyin initials for settings title are supported`() {
        val index = indexOf(setting("appearance.theme", "主题"))
        val hit = SearchMatcher.search(index, "zt").single()
        assertEquals(SearchMatchType.FILE_PINYIN_INITIALS, hit.matchType)
        assertEquals(listOf(0 to 2), ranges(hit))
    }

    @Test
    fun `chapters rank after file pinyin and before file initials`() {
        val index = indexOf(
            file(SearchKind.NOVEL, "n", "三月"),
            chapter(SearchKind.NOVEL_CHAPTER, 1, 0, "三月"),
        )
        // san yue: file full pinyin (P6) before chapter full pinyin (P7).
        val full = SearchMatcher.search(index, "sanyue")
        assertEquals(listOf(SearchKind.NOVEL, SearchKind.NOVEL_CHAPTER), full.map { it.doc.kind })
        // sy: file initials (P8) before chapter initials (P9).
        val initials = SearchMatcher.search(index, "sy")
        assertEquals(listOf(SearchKind.NOVEL, SearchKind.NOVEL_CHAPTER), initials.map { it.doc.kind })
        assertNotNull(initials.firstOrNull { it.matchType == SearchMatchType.FILE_PINYIN_INITIALS })
        assertNotNull(initials.firstOrNull { it.matchType == SearchMatchType.CHAPTER_PINYIN_INITIALS })
    }

    @Test
    fun `pinyin match highlights every occurrence`() {
        val index = indexOf(file(SearchKind.NOVEL, "n", "三月外传之三月"))
        val hit = SearchMatcher.search(index, "sanyue").single()
        assertEquals(listOf(0 to 2, 5 to 7), ranges(hit))
    }

    @Test
    fun `pinyin index maps owner characters correctly with punctuation and ascii`() {
        val t = PreparedText("第3章 · 三月")
        assertTrue(t.pinyin.startsWith("di3zhang"))
        assertTrue(t.pinyin.contains("di3zhang"))
        val hit = SearchMatcher.search(indexOf(file(SearchKind.NOVEL, "n", "第3章 · 三月")), "sanyue").single()
        assertEquals(listOf(6 to 8), ranges(hit))
    }

    @Test
    fun `no false positive pinyin from ascii only title`() {
        val index = indexOf(file(SearchKind.NOVEL, "n", "Sanyue Story"))
        // direct prefix handles it; pinyin paths must not invent extra hits
        val hits = SearchMatcher.search(index, "sanyue")
        assertEquals(1, hits.size)
        assertEquals(SearchMatchType.FILE_PREFIX, hits.single().matchType)
        assertNull(SearchMatcher.search(index, "sy").firstOrNull())
    }
}
