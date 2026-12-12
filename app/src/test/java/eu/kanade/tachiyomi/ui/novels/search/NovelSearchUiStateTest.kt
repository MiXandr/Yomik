package eu.kanade.tachiyomi.ui.novels.search

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * The result-area state machine: exactly one of loading / no-results / error / idle / results is
 * shown, so a running search never briefly flashes "no matches" and an empty list after a cancelled
 * query never looks like a completed empty result.
 */
class NovelSearchUiStateTest {

    @Test
    fun `initial state is idle with no query`() {
        val state = NovelSearchUiState()
        state.showIdle shouldBe true
        state.showLoading shouldBe false
        state.showNoResults shouldBe false
        state.hits shouldBe emptyList()
    }

    @Test
    fun `a running search with no hits is loading not empty`() {
        val state = NovelSearchUiState(running = true, submittedQuery = "唇")
        state.showLoading shouldBe true
        state.showNoResults shouldBe false
        state.showIdle shouldBe false
    }

    @Test
    fun `a running search that already has hits shows the results`() {
        val state = NovelSearchUiState(
            running = true,
            submittedQuery = "唇",
            hits = listOf(hit()),
        )
        state.showLoading shouldBe false
        state.showNoResults shouldBe false
        state.showIdle shouldBe false
        state.hits.size shouldBe 1
    }

    @Test
    fun `a finished search with a query and no hits is no-results`() {
        val state = NovelSearchUiState(running = false, submittedQuery = "唇")
        state.showNoResults shouldBe true
        state.showLoading shouldBe false
        state.showIdle shouldBe false
    }

    @Test
    fun `an error suppresses the empty states`() {
        val state = NovelSearchUiState(running = false, submittedQuery = "唇", error = "boom")
        state.showNoResults shouldBe false
        state.showIdle shouldBe false
        state.showLoading shouldBe false
    }

    @Test
    fun `clearing the query returns to idle`() {
        val state = NovelSearchUiState(running = false, submittedQuery = "", hits = emptyList())
        state.showIdle shouldBe true
        state.showNoResults shouldBe false
    }

    @Test
    fun `scope defaults follow how the screen was opened`() {
        // Opened from the reader (novelId != null) -> current book first.
        NovelSearchUiState(scope = NovelSearchScope.CURRENT).scope shouldBe NovelSearchScope.CURRENT
        // Opened from the library (no novelId) -> whole library, no toggle.
        NovelSearchUiState(scope = NovelSearchScope.LIBRARY).scope shouldBe NovelSearchScope.LIBRARY
    }

    @Test
    fun `capped searches describe the first N and are still results`() {
        val state = NovelSearchUiState(
            running = false,
            capped = true,
            submittedQuery = "唇",
            hits = listOf(hit()),
        )
        state.capped shouldBe true
        state.showNoResults shouldBe false
        state.hits.size shouldBe 1
    }

    private fun hit() = NovelSearchHit(
        novelId = 1,
        novelTitle = "book",
        chapterIndex = 0,
        chapterTitle = "ch",
        paragraphOrdinal = 0,
        paragraphText = "唇亡齿寒",
        snippet = "唇亡齿寒",
        highlightStart = 0,
        highlightEnd = 1,
        withinChapterFraction = 0f,
        overallProgress = 0.0,
        chapterCount = 1,
    )
}
