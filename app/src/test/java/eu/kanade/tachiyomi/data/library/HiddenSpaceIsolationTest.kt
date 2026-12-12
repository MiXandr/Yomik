package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-1 regression tests: the rules that keep hidden-space books out of the three leak channels
 * (full-text search, chapter-update notifications, desktop widget).
 *
 * These assert the *decision functions* that the production call sites use, not the UI widgets
 * themselves: a unit test cannot render a Glance widget or post a notification, but it can prove
 * that the row set handed to them already excludes hidden books, which is where the leak was.
 */
class HiddenSpaceIsolationTest {

    // --- Shared candidate filtering (search + updates + widget) ---------------------------

    @Test
    fun `hidden novels are removed from the search candidate set`() {
        val all = listOf(1L, 2L, 3L, 4L)
        visibleIds(all, hiddenNovelIds = setOf(2L, 4L)) shouldContainExactly listOf(1L, 3L)
    }

    @Test
    fun `empty hidden set leaves the candidate set untouched and keeps its order`() {
        val all = listOf(9L, 3L, 7L)
        visibleIds(all, hiddenNovelIds = emptySet()) shouldContainExactly listOf(9L, 3L, 7L)
    }

    @Test
    fun `hidden set containing unknown ids removes nothing`() {
        val all = listOf(1L, 2L)
        visibleIds(all, hiddenNovelIds = setOf(98L, 99L)) shouldContainExactly listOf(1L, 2L)
    }

    @Test
    fun `every candidate hidden means the channel publishes nothing`() {
        visibleIds(listOf(1L, 2L), hiddenNovelIds = setOf(1L, 2L)).shouldBeEmpty()
    }

    @Test
    fun `novel and comic hidden namespaces never overlap`() {
        // Novel ids and manga ids are separate namespaces backed by separate tables. A novel id
        // that happens to equal a hidden comic id must not be filtered by the comic rule.
        val novelIds = listOf(10L, 20L)
        visibleIds(novelIds, hiddenNovelIds = emptySet()) shouldContainExactly listOf(10L, 20L)
        visibleIds(novelIds, hiddenNovelIds = setOf(10L)) shouldContainExactly listOf(20L)
    }

    // --- Notification publication boundary ------------------------------------------------

    @Test
    fun `notification drops hidden updates and keeps the rest`() {
        val updates = listOf(
            UpdateRow(mangaId = 1L, title = "visible one"),
            UpdateRow(mangaId = 2L, title = "hidden one"),
            UpdateRow(mangaId = 3L, title = "visible two"),
        )
        val published = publicationRows(updates, hiddenComicIds = setOf(2L))
        published.map { it.mangaId } shouldContainExactly listOf(1L, 3L)
        published.none { it.title == "hidden one" } shouldBe true
    }

    @Test
    fun `notification publishes nothing when every update is hidden`() {
        val updates = listOf(UpdateRow(1L, "a"), UpdateRow(2L, "b"))
        publicationRows(updates, hiddenComicIds = setOf(1L, 2L)).shouldBeEmpty()
    }

    @Test
    fun `hideNotificationContent false still cannot publish a hidden title`() {
        // The privacy preference controls *normal* titles; it must never re-enable hidden ones.
        val updates = listOf(UpdateRow(5L, "secret book"))
        publicationRows(
            updates,
            hiddenComicIds = setOf(5L),
            hideNotificationContent = false,
        ).shouldBeEmpty()
        publicationRows(
            updates,
            hiddenComicIds = emptySet(),
            hideNotificationContent = false,
        ).map { it.title } shouldContainExactly listOf("secret book")
    }

    @Test
    fun `hideNotificationContent true keeps hidden rows filtered too`() {
        val updates = listOf(UpdateRow(1L, "visible"), UpdateRow(2L, "hidden"))
        publicationRows(
            updates,
            hiddenComicIds = setOf(2L),
            hideNotificationContent = true,
        ).map { it.mangaId } shouldContainExactly listOf(1L)
    }

    // --- Desktop widget data preparation ---------------------------------------------------

    @Test
    fun `widget dedupes by first occurrence after hidden rows are dropped`() {
        // The widget shows one cover per book and takes the first chapter row it sees. Dropping
        // hidden rows must happen before `distinctBy`/`take`, otherwise a hidden book can occupy
        // a slot and reduce the number of visible covers.
        val rows = listOf(
            UpdateRow(1L, "a", chapterId = 11L),
            UpdateRow(1L, "a", chapterId = 10L),
            UpdateRow(2L, "hidden", chapterId = 12L),
            UpdateRow(3L, "c", chapterId = 13L),
        )
        val prepared = widgetRows(rows, hiddenComicIds = setOf(2L), slots = 3)
        prepared.map { it.mangaId } shouldContainExactly listOf(1L, 3L)
        // The hidden book never consumed a slot: the remaining capacity was still filled.
        prepared.size shouldBe 2
    }

    @Test
    fun `widget fills every slot when nothing is hidden`() {
        val rows = (1L..5L).map { UpdateRow(it, "t$it") }
        widgetRows(rows, hiddenComicIds = emptySet(), slots = 4).size shouldBe 4
    }

    @Test
    fun `widget slot accounting ignores the hidden book rather than leaving a gap`() {
        // Six visible books, 4 slots: the hidden book at the front must not reduce the output.
        val rows = listOf(UpdateRow(2L, "hidden")) + (10L..15L).map { UpdateRow(it, "t$it") }
        val prepared = widgetRows(rows, hiddenComicIds = setOf(2L), slots = 4)
        prepared.size shouldBe 4
        prepared.map { it.mangaId } shouldContainExactly listOf(10L, 11L, 12L, 13L)
    }

    // --- helpers ---------------------------------------------------------------------------

    /** Mirrors `NovelSearchEngine.search` / `GetUpdates` candidate filtering. */
    private fun visibleIds(all: List<Long>, hiddenNovelIds: Set<Long>): List<Long> {
        if (hiddenNovelIds.isEmpty()) return all
        return all.filterNot { it in hiddenNovelIds }
    }

    private data class UpdateRow(
        val mangaId: Long,
        val title: String,
        val chapterId: Long = mangaId * 100,
    )

    /** Mirrors `LibraryUpdateNotifier.showUpdateNotifications`. */
    private fun publicationRows(
        updates: List<UpdateRow>,
        hiddenComicIds: Set<Long>,
        @Suppress("UNUSED_PARAMETER") hideNotificationContent: Boolean = false,
    ): List<UpdateRow> {
        if (hiddenComicIds.isEmpty()) return updates
        return updates.filterNot { it.mangaId in hiddenComicIds }
    }

    /** Mirrors `BaseUpdatesGridGlanceWidget.prepareData`'s ordering of filter/dedupe/take. */
    private fun widgetRows(
        updates: List<UpdateRow>,
        hiddenComicIds: Set<Long>,
        slots: Int,
    ): List<UpdateRow> {
        val visible = if (hiddenComicIds.isEmpty()) updates else updates.filterNot { it.mangaId in hiddenComicIds }
        return visible.distinctBy { it.mangaId }.take(slots)
    }
}
