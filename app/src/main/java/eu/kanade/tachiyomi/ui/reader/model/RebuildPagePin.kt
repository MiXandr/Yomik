package eu.kanade.tachiyomi.ui.reader.model

/**
 * A-06: the page index a rebuilt viewer should start on.
 *
 * Extracted from [eu.kanade.tachiyomi.ui.reader.ReaderViewModel.pinCurrentPageForRebuild] so the
 * arithmetic can be unit tested without an Activity.
 *
 * [ReaderViewModel.State.currentPage] is **1-based** (`onPageSelected` stores `pageIndex + 1`, and
 * `-1` means "no page reported yet"), while `ReaderChapter.requestedPage` is **0-based**. Getting
 * this off by one is exactly what made a rebuilt reader land on the wrong page, so the conversion
 * lives in one place.
 */
internal object RebuildPagePin {

    /**
     * Returns the 0-based page index to restore, or `null` when there is nothing to restore
     * (no page has been reported yet).
     */
    fun pageIndex(currentPage: Int): Int? {
        val index = currentPage - 1
        return if (index < 0) null else index
    }
}
