package tachiyomi.domain.updates.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.repository.UpdatesRepository
import kotlin.time.Instant

/**
 * Recent chapter updates for the Updates screen and the desktop widgets.
 *
 * Hidden space isolation is applied **here**, on the rows the repository returns, and not in the
 * consumers: the updates list is rendered in several places (Updates tab, grid/list widgets,
 * summary widgets), and every one of them would otherwise have to remember to drop hidden manga.
 * Filtering in this single interactor means a new widget is safe by default.
 *
 * The filter excludes hidden comics only. Novel updates are not part of this feed at all (it is
 * built from `mangas`/`chapters`), so the novel hidden space cannot appear here by construction.
 */
class GetUpdates(
    private val repository: UpdatesRepository,
    private val getHiddenSpaceIds: GetHiddenSpaceIds,
) {

    suspend fun await(read: Boolean, after: Long): List<UpdatesWithRelations> {
        val updates = repository.awaitWithRead(read, after, limit = 500)
        return excludeHidden(updates, getHiddenSpaceIds.comicIdsSnapshot())
    }

    fun subscribe(
        instant: Instant,
        unread: Boolean?,
        started: Boolean?,
        bookmarked: Boolean?,
        hideExcludedScanlators: Boolean,
        includedCategories: List<Long>,
        excludedCategories: List<Long>,
    ): Flow<List<UpdatesWithRelations>> {
        return combine(
            repository.subscribeAll(
                instant.toEpochMilliseconds(),
                limit = 500,
                unread = unread,
                started = started,
                bookmarked = bookmarked,
                hideExcludedScanlators = hideExcludedScanlators,
                includedCategories = includedCategories,
                excludedCategories = excludedCategories,
            ),
            // Combined (not snapshotted per emission) so that moving a book into or out of the
            // hidden space re-emits the filtered list immediately, even when no new chapter exists.
            getHiddenSpaceIds.comicIds(),
        ) { updates, hiddenComicIds ->
            excludeHidden(updates, hiddenComicIds)
        }
    }

    fun subscribe(read: Boolean, after: Long): Flow<List<UpdatesWithRelations>> {
        return combine(
            repository.subscribeWithRead(read, after, limit = 500),
            getHiddenSpaceIds.comicIds(),
        ) { updates, hiddenComicIds ->
            excludeHidden(updates, hiddenComicIds)
        }
    }

    private fun excludeHidden(
        updates: List<UpdatesWithRelations>,
        hiddenComicIds: Set<Long>,
    ): List<UpdatesWithRelations> {
        if (hiddenComicIds.isEmpty()) return updates
        return updates.filterNot { it.mangaId in hiddenComicIds }
    }
}
