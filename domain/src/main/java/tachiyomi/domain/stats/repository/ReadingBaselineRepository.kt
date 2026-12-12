package tachiyomi.domain.stats.repository

/**
 * One-shot storage for the pre-existing lifetime counters, so enabling the session log never
 * loses the reading time the user already had (see [tachiyomi.domain.stats.model.ReadingBaseline]).
 *
 * Implementations must be idempotent: capturing twice must keep the first captured value.
 */
interface ReadingBaselineRepository {

    /**
     * Reads the legacy lifetime totals and stores them if (and only if) no baseline row exists yet.
     *
     * Uses `INSERT OR IGNORE` on the unique key, so it is safe to call on every app start and
     * from several call sites.
     *
     * @param excludedComicSourceIds comic source ids whose legacy `history.time_read` must **not**
     *   be counted into the comic baseline (the PC / YACReader remote manga source, whose reading
     *   data must not mix into the phone's statistics).
     *
     *   Deliberately a call parameter rather than a constant baked into this layer: the concrete
     *   source ids live in the `app` module and `data` must not depend on `app`. The caller owns
     *   the policy; this layer stays a generic "read the legacy totals" implementation.
     *   An empty list means "no exclusion" (the historical, unfiltered behaviour).
     *
     *   Note: `history` has no source column, so implementations can only filter through
     *   `chapters` -> `mangas.source`.
     *
     * @param excludedNovelIds novel ids currently in a hidden space, whose legacy
     *   `novels.total_reading_time` must **not** be counted into the novel baseline.
     *
     *   P2-33: this parameter used to be missing. The filtered query
     *   (`getLegacyNovelTotalDurationExcluding`) existed in `reading_sessions.sq` but had **no
     *   caller**, so a book that was already hidden before the upgrade had its lifetime reading time
     *   baked into the public baseline — permanently, because the write is `INSERT OR IGNORE` and the
     *   row is never rewritten. The comic side had the equivalent filter from the start; the two
     *   halves now use the same policy.
     *
     *   Novel ids and comic ids are separate namespaces (`novels._id` vs `mangas._id`), so the caller
     *   must pass the **novel** hidden-space ids here and must not merge the two sets.
     *   An empty list means "no exclusion", i.e. exactly the pre-P2-33 behaviour.
     *
     * @return true when at least one baseline row was written by this call.
     */
    suspend fun ensureCaptured(
        capturedAt: Long,
        excludedComicSourceIds: List<Long> = emptyList(),
        excludedNovelIds: List<Long> = emptyList(),
    ): Boolean

    /**
     * Captured lifetime baseline for [key] (`ReadingBaseline.KEY_COMIC` / `KEY_NOVEL`).
     * Returns 0 when nothing has been captured yet.
     */
    suspend fun getDurationMs(key: String): Long
}
