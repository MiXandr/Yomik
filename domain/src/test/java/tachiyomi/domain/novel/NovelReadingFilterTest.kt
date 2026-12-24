package tachiyomi.domain.novel

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryReadingFilter
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.model.toLibraryReadingFilter

class NovelReadingFilterTest {

    @Test
    fun `novel reading status maps one-to-one to the shared three filter states`() {
        ReadingStatus.UNREAD.toLibraryReadingFilter() shouldBe LibraryReadingFilter.UNREAD
        ReadingStatus.READING.toLibraryReadingFilter() shouldBe LibraryReadingFilter.READING
        ReadingStatus.COMPLETED.toLibraryReadingFilter() shouldBe LibraryReadingFilter.COMPLETED
    }

    @Test
    fun `three reading statuses cover the complete filter option set`() {
        ReadingStatus.entries.map { it.toLibraryReadingFilter() } shouldBe LibraryReadingFilter.entries
    }
}
