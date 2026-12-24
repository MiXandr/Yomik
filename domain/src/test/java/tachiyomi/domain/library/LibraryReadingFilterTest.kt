package tachiyomi.domain.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibraryReadingFilter
import tachiyomi.domain.library.model.accepts
import tachiyomi.domain.library.model.readingFilterState
import tachiyomi.domain.library.model.serializeForPreference
import tachiyomi.domain.library.model.toLibraryReadingFilter
import tachiyomi.domain.manga.model.Manga

class LibraryReadingFilterTest {

    private fun comic(total: Long, read: Long): LibraryManga = LibraryManga(
        manga = Manga.create(),
        categories = emptyList(),
        totalChapters = total,
        readCount = read,
        bookmarkCount = 0,
        latestUpload = 0,
        chapterFetchedAt = 0,
        lastRead = 0,
    )

    @Test
    fun `comic reading state covers 未读 阅读中 已完成 exactly once`() {
        comic(total = 0, read = 0).readingFilterState shouldBe LibraryReadingFilter.UNREAD
        comic(total = 10, read = 0).readingFilterState shouldBe LibraryReadingFilter.UNREAD
        comic(total = 10, read = 1).readingFilterState shouldBe LibraryReadingFilter.READING
        comic(total = 10, read = 9).readingFilterState shouldBe LibraryReadingFilter.READING
        comic(total = 10, read = 10).readingFilterState shouldBe LibraryReadingFilter.COMPLETED
        // 历史数据可能 readCount 大于 totalChapters，仍应归为已读完而不是产生负数/漏选。
        comic(total = 10, read = 11).readingFilterState shouldBe LibraryReadingFilter.COMPLETED
    }

    @Test
    fun `publication status never affects reading filter`() {
        // readingFilterState 完全由已读数量推导；Manga.create().status 可任意取值。
        val ongoing = comic(total = 5, read = 0).copy(manga = Manga.create().copy(status = 1))
        val finishedButUnread = comic(total = 5, read = 0).copy(manga = Manga.create().copy(status = 2))
        ongoing.readingFilterState shouldBe LibraryReadingFilter.UNREAD
        finishedButUnread.readingFilterState shouldBe LibraryReadingFilter.UNREAD
        comic(total = 5, read = 5).copy(manga = Manga.create().copy(status = 1)).readingFilterState shouldBe
            LibraryReadingFilter.COMPLETED
    }

    @Test
    fun `single filter accepts only its selected state and null accepts all`() {
        null.accepts(LibraryReadingFilter.UNREAD) shouldBe true
        null.accepts(LibraryReadingFilter.READING) shouldBe true
        null.accepts(LibraryReadingFilter.COMPLETED) shouldBe true
        LibraryReadingFilter.entries.forEach { selected ->
            LibraryReadingFilter.entries.forEach { state ->
                selected.accepts(state) shouldBe (selected == state)
            }
        }
    }

    @Test
    fun `only three filter options exist`() {
        LibraryReadingFilter.entries shouldBe listOf(
            LibraryReadingFilter.UNREAD,
            LibraryReadingFilter.READING,
            LibraryReadingFilter.COMPLETED,
        )
    }

    @Test
    fun `filter preference round trips and unknown old value clears safely`() {
        null.serializeForPreference() shouldBe ""
        LibraryReadingFilter.entries.forEach { filter ->
            filter.serializeForPreference().toLibraryReadingFilter() shouldBe filter
        }
        "".toLibraryReadingFilter() shouldBe null
        "UNKNOWN".toLibraryReadingFilter() shouldBe null
        "FAVORITES".toLibraryReadingFilter() shouldBe null
        // Kotlin enum parsing is exact; corrupted casing must not enable a wrong filter.
        "unread".toLibraryReadingFilter() shouldBe null
    }
}
