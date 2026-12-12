package tachiyomi.domain.stats.repository

import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord

/**
 * Storage for the reading-session log (the only new persistent state added for the dashboard).
 *
 * Implemented over the existing SQLDelight database with a single additive table; no existing
 * table/column is modified, so it is compatible with pre-existing libraries.
 */
interface ReadingSessionRepository {

    /** Appends finished intervals. Implementations must be atomic per call. */
    suspend fun insertAll(sessions: List<ReadingSessionRecord>)

    /**
     * Per-day aggregates ordered by day ascending.
     *
     * @param module restrict to one reader, or null for both combined.
     * @param excludedNovelIds 小说隐藏空间里的小说 id：这些书的会话不计入任何聚合。
     * @param excludedComicIds 漫画隐藏空间里的漫画 id：同理。
     *
     * 两个集合分属不同命名空间，实现层必须用 `module` 一同限定，避免同 id 的另一侧条目被误伤。
     * 传空集合时行为与改造前完全一致。
     */
    suspend fun getDayTotals(
        module: ReadingModule? = null,
        excludedNovelIds: Set<Long> = emptySet(),
        excludedComicIds: Set<Long> = emptySet(),
    ): List<ReadingDay>

    /** Lifetime active reading time in milliseconds, optionally for a single module. */
    suspend fun getTotalDurationMs(module: ReadingModule? = null): Long

    /** Total chapters completed (recorded only) for [module], or both when null. */
    suspend fun getTotalChapters(
        module: ReadingModule? = null,
        excludedNovelIds: Set<Long> = emptySet(),
        excludedComicIds: Set<Long> = emptySet(),
    ): Int

    /** Emits whenever a new session row is written, so the dashboard can refresh itself. */
    fun observeChanges(): kotlinx.coroutines.flow.Flow<Unit>
}
