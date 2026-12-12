package tachiyomi.data.stats

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.stats.model.ReadingBaseline
import tachiyomi.domain.stats.repository.ReadingBaselineRepository

/**
 * One-shot capture of the pre-existing lifetime counters into `reading_session_baseline`.
 *
 * Sources (read-only, no schema change):
 *  - `ReadingBaseline.KEY_COMIC` -> `SELECT coalesce(sum(time_read), 0) FROM history`,
 *    restricted to manga whose source is **not** in [ReadingBaselineRepository.ensureCaptured]'s
 *    `excludedComicSourceIds`
 *  - `ReadingBaseline.KEY_NOVEL` -> `SELECT coalesce(sum(total_reading_time), 0) FROM novels`,
 *    restricted to novels that are **not** in `excludedNovelIds` (the hidden space, P2-33)
 *
 * The exclusion lists arrive from the caller (`app` module) rather than being hardcoded here:
 * concrete source ids and hidden-space membership live in `app`, and `data` must not depend on
 * `app`. That keeps this class a generic "read the legacy totals" implementation while still
 * letting the policy owner decide what is out of scope. `history` has no source column, so the comic
 * filter has to go through `chapters` -> `mangas.source` (never through title/url heuristics); the
 * novel filter is a plain id list because `novels` is the id namespace in question.
 *
 * Writes use `INSERT OR IGNORE` on the `key` primary key, so repeated calls (app start, reader
 * entry, process restart) all keep the value captured the first time. Existing rows are therefore
 * never rewritten, even by a device that captured a baseline before these filters existed —
 * **which is exactly why the filters must be correct before the first write**. A wrong baseline is
 * permanent, so every filter is applied on the first capture of a device, not retrofitted.
 */
class ReadingBaselineRepositoryImpl(
    private val database: Database,
) : ReadingBaselineRepository {

    override suspend fun ensureCaptured(
        capturedAt: Long,
        excludedComicSourceIds: List<Long>,
        excludedNovelIds: List<Long>,
    ): Boolean {
        return try {
            val comicTotal = getLegacyComicTotal(excludedComicSourceIds)
            val novelTotal = getLegacyNovelTotal(excludedNovelIds)

            val existing = getStoredKeys()
            var written = false

            database.transaction {
                if (ReadingBaseline.KEY_COMIC !in existing) {
                    database.reading_sessionsQueries.insertBaselineOrIgnore(
                        key = ReadingBaseline.KEY_COMIC,
                        duration_ms = comicTotal,
                        captured_at = capturedAt,
                    )
                    written = true
                }
                if (ReadingBaseline.KEY_NOVEL !in existing) {
                    database.reading_sessionsQueries.insertBaselineOrIgnore(
                        key = ReadingBaseline.KEY_NOVEL,
                        duration_ms = novelTotal,
                        captured_at = capturedAt,
                    )
                    written = true
                }
            }

            written
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    /**
     * Legacy comic lifetime total, excluding the given sources.
     *
     * Falls back to the unfiltered query when nothing is excluded, so an unfiltered caller keeps
     * exactly the previous behaviour.
     */
    private suspend fun getLegacyComicTotal(excludedComicSourceIds: List<Long>): Long {
        return if (excludedComicSourceIds.isEmpty()) {
            database.reading_sessionsQueries.getLegacyComicTotalDuration().awaitAsOne()
        } else {
            database.reading_sessionsQueries
                .getLegacyComicTotalDurationExcludingSources(excludedComicSourceIds)
                .awaitAsOne()
        }
    }

    /**
     * Legacy novel lifetime total, excluding the hidden-space novels (P2-33).
     *
     * The filtered query is the **only** correct source for `KEY_NOVEL`: the unfiltered
     * `getLegacyNovelTotalDuration` would bake the hidden space's lifetime time into the public
     * baseline permanently. Falls back to the unfiltered query only when nothing is excluded, which
     * is exactly the old behaviour and keeps a caller that has no hidden space identical.
     */
    private suspend fun getLegacyNovelTotal(excludedNovelIds: List<Long>): Long {
        return if (!NovelBaselinePolicy.requiresFiltering(excludedNovelIds)) {
            database.reading_sessionsQueries.getLegacyNovelTotalDuration().awaitAsOne()
        } else {
            database.reading_sessionsQueries
                .getLegacyNovelTotalDurationExcluding(
                    NovelBaselinePolicy.excludedNovelIds(excludedNovelIds),
                )
                .awaitAsOne()
        }
    }

    override suspend fun getDurationMs(key: String): Long {
        return try {
            database.reading_sessionsQueries
                .getBaselines()
                .awaitAsList()
                .firstOrNull { it.key == key }
                ?.duration_ms
                ?: 0L
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            0L
        }
    }

    private suspend fun getStoredKeys(): Set<String> {
        return database.reading_sessionsQueries
            .getBaselines()
            .awaitAsList()
            .mapTo(mutableSetOf()) { it.key }
    }
}
