package eu.kanade.tachiyomi.ui.reader.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * A-06: the page pinned for a viewer rebuild.
 *
 * Regression guard for the off-by-one between `ReaderViewModel.State.currentPage` (1-based, `-1`
 * meaning "no page reported yet") and `ReaderChapter.requestedPage` (0-based). Getting this wrong
 * is precisely what makes a rebuilt reader land on the wrong page after a configuration change.
 */
class RebuildPagePinTest {

    @Test
    fun `no page reported yet pins nothing`() {
        // State.currentPage defaults to -1 and is reset to -1 when switching manga.
        RebuildPagePin.pageIndex(-1) shouldBe null
    }

    @Test
    fun `first page maps to index zero`() {
        RebuildPagePin.pageIndex(1) shouldBe 0
    }

    @Test
    fun `page is converted from 1-based to 0-based`() {
        RebuildPagePin.pageIndex(42) shouldBe 41
    }

    @Test
    fun `later pages are preserved exactly`() {
        RebuildPagePin.pageIndex(200) shouldBe 199
    }
}
