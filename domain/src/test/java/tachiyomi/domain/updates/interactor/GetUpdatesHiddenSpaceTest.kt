package tachiyomi.domain.updates.interactor

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.repository.UpdatesRepository
import kotlin.time.Instant

/**
 * P0-1 regression tests for the desktop-widget / updates-screen data source.
 *
 * The widget leaks were fixed by filtering inside [GetUpdates] rather than in each widget, so these
 * tests pin the contract at that single point: whatever the repository returns, hidden comics are
 * gone before any consumer can render or click them.
 */
class GetUpdatesHiddenSpaceTest {

    private val repository = mockk<UpdatesRepository>()
    private val hiddenSpaceIds = mockk<GetHiddenSpaceIds>()

    private fun row(mangaId: Long, chapterId: Long = mangaId * 10) = UpdatesWithRelations(
        mangaId = mangaId,
        mangaTitle = "manga-$mangaId",
        chapterId = chapterId,
        chapterName = "chapter-$chapterId",
        scanlator = null,
        chapterUrl = "/manga/$mangaId/chapter/$chapterId",
        read = false,
        bookmark = false,
        lastPageRead = 0,
        sourceId = 1L,
        dateFetch = 1_000L,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = 1L,
            isMangaFavorite = true,
            url = "",
            lastModified = 0L,
        ),
    )

    @Test
    fun `await drops hidden comics`() = runTest {
        coEvery { repository.awaitWithRead(false, any(), any()) } returns
            listOf(row(1), row(2), row(3))
        coEvery { hiddenSpaceIds.comicIdsSnapshot() } returns setOf(2L)

        val result = GetUpdates(repository, hiddenSpaceIds).await(read = false, after = 0)

        result.map { it.mangaId } shouldContainExactly listOf(1L, 3L)
    }

    @Test
    fun `await with an empty hidden set returns the repository rows unchanged`() = runTest {
        coEvery { repository.awaitWithRead(false, any(), any()) } returns listOf(row(1), row(2))
        coEvery { hiddenSpaceIds.comicIdsSnapshot() } returns emptySet()

        GetUpdates(repository, hiddenSpaceIds).await(read = false, after = 0)
            .map { it.mangaId } shouldContainExactly listOf(1L, 2L)
    }

    @Test
    fun `await returns nothing when every row is hidden`() = runTest {
        coEvery { repository.awaitWithRead(false, any(), any()) } returns listOf(row(1), row(2))
        coEvery { hiddenSpaceIds.comicIdsSnapshot() } returns setOf(1L, 2L)

        GetUpdates(repository, hiddenSpaceIds).await(read = false, after = 0).shouldBeEmpty()
    }

    @Test
    fun `subscribe filters the widget feed`() = runTest {
        every { repository.subscribeWithRead(false, any(), any()) } returns
            flowOf(listOf(row(1), row(2), row(3)))
        every { hiddenSpaceIds.comicIds() } returns flowOf(setOf(2L))

        val emitted = mutableListOf<List<UpdatesWithRelations>>()
        GetUpdates(repository, hiddenSpaceIds)
            .subscribe(read = false, after = 0)
            .collect { emitted += it }

        emitted.single().map { it.mangaId } shouldContainExactly listOf(1L, 3L)
    }

    @Test
    fun `subscribe re-emits when a book moves into the hidden space`() = runTest {
        // Moving a book into the hidden space must take it off the widget immediately, even when
        // no new chapter arrives — this is why membership is combined with the row flow instead of
        // being snapshotted once per emission.
        every { repository.subscribeWithRead(false, any(), any()) } returns
            flowOf(listOf(row(1), row(2)))
        every { hiddenSpaceIds.comicIds() } returns flowOf(emptySet(), setOf(2L))

        val emitted = mutableListOf<List<UpdatesWithRelations>>()
        GetUpdates(repository, hiddenSpaceIds)
            .subscribe(read = false, after = 0)
            .collect { emitted += it }

        emitted.size shouldBe 2
        emitted[0].map { it.mangaId } shouldContainExactly listOf(1L, 2L)
        emitted[1].map { it.mangaId } shouldContainExactly listOf(1L)
    }

    @Test
    fun `subscribeAll filters the filtered updates feed too`() = runTest {
        every { hiddenSpaceIds.comicIds() } returns flowOf(setOf(1L))
        every {
            repository.subscribeAll(
                after = any(),
                limit = any(),
                unread = any(),
                started = any(),
                bookmarked = any(),
                hideExcludedScanlators = any(),
                includedCategories = any(),
                excludedCategories = any(),
            )
        } returns flowOf(listOf(row(1), row(2)))

        val emitted = mutableListOf<List<UpdatesWithRelations>>()
        GetUpdates(repository, hiddenSpaceIds).subscribe(
            instant = Instant.fromEpochMilliseconds(0),
            unread = null,
            started = null,
            bookmarked = null,
            hideExcludedScanlators = false,
            includedCategories = emptyList(),
            excludedCategories = emptyList(),
        ).collect { emitted += it }

        emitted.single().map { it.mangaId } shouldContainExactly listOf(2L)
    }
}
