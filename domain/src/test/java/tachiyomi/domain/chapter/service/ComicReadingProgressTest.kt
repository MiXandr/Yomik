package tachiyomi.domain.chapter.service

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ComicReadingProgressTest {

    private fun chapter(
        read: Boolean = false,
        lastPageRead: Long = 0,
        pageCount: Int? = 6,
    ) = ComicProgressChapter(read, lastPageRead, pageCount)

    @Test
    fun `empty comic is zero without inventing a value`() {
        comicReadingProgress(emptyList()) shouldBe 0.0
    }

    @Test
    fun `unread comic is zero`() {
        comicReadingProgress(List(3) { chapter() }) shouldBe 0.0
    }

    @Test
    fun `an unopened first page is still zero`() {
        comicReadingProgress(listOf(chapter(lastPageRead = 0))) shouldBe 0.0
    }

    @Test
    fun `pages read in an unread chapter advance the bar`() {
        // Three chapters, chapter 1 is on page 4 of 6 (stored index 3).
        comicReadingProgress(
            listOf(
                chapter(lastPageRead = 3, pageCount = 6),
                chapter(),
                chapter(),
            ),
        ) shouldBe (4.0 / 6.0 / 3.0) plusOrMinus 1e-12
    }

    @Test
    fun `completed chapters and an in-progress chapter are combined`() {
        comicReadingProgress(
            listOf(
                chapter(read = true, lastPageRead = 5),
                chapter(lastPageRead = 2, pageCount = 6),
                chapter(),
            ),
        ) shouldBe (1.0 + 3.0 / 6.0) / 3.0 plusOrMinus 1e-12
    }

    @Test
    fun `unknown page count contributes no invented fraction`() {
        comicReadingProgress(
            listOf(
                chapter(read = true, lastPageRead = 5, pageCount = null),
                chapter(lastPageRead = 3, pageCount = null),
                chapter(pageCount = null),
            ),
        ) shouldBe 1.0 / 3.0 plusOrMinus 1e-12
    }

    @Test
    fun `unread final page never claims one hundred percent`() {
        comicReadingProgress(
            listOf(
                chapter(lastPageRead = 5, pageCount = 6),
            ),
        ) shouldBe 0.999 plusOrMinus 1e-12
    }

    @Test
    fun `all chapters read is exactly one`() {
        comicReadingProgress(
            listOf(
                chapter(read = true, lastPageRead = 5),
                chapter(read = true, lastPageRead = 4),
            ),
        ) shouldBe 1.0
    }

    @Test
    fun `invalid page count and negative page are ignored`() {
        comicReadingProgress(
            listOf(
                chapter(lastPageRead = 3, pageCount = 0),
                chapter(lastPageRead = -1, pageCount = 6),
                chapter(read = true),
            ),
        ) shouldBe 1.0 / 3.0 plusOrMinus 1e-12
    }
}
