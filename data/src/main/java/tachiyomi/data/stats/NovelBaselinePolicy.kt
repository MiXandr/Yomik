package tachiyomi.data.stats

/**
 * P2-33: the pure policy behind the novel reading baseline.
 *
 * ## The defect this encodes
 *
 * `reading_session_baseline` is a one-shot snapshot written with `INSERT OR IGNORE`. Once a row
 * exists it is **never** rewritten, so the value read on the first launch after an upgrade is
 * permanent. The comic half always filtered `history.time_read` by source, but the novel half read
 * `SELECT sum(total_reading_time) FROM novels` unfiltered — the filtered query
 * `getLegacyNovelTotalDurationExcluding` existed in `reading_sessions.sq` and had **no caller**.
 *
 * Consequence: a book that was already inside the hidden space at upgrade time had all of its
 * lifetime reading time frozen into the **public** baseline, and therefore into「公开空间」的
 * 累计时长 — forever, because the row is never recomputed.
 *
 * ## What the policy says
 *
 *  - The public baseline is the sum over novels that are **not** in the hidden space *at capture
 *    time*.
 *  - An empty exclusion set means "no exclusion", i.e. exactly the pre-P2-33 behaviour. This matters
 *    for callers that have no hidden-space knowledge (tests, alternative entry points) and for users
 *    who simply never used the hidden space: their number must not change.
 *  - The capture-time snapshot is the only honest input. The hidden space is a *current* category
 *    membership, not a persisted "was hidden when read" flag; per-session history from before the
 *    upgrade no longer exists, so there is nothing else to consult. Anything else would be guessing.
 *
 * ## Why it is not computed in Kotlin
 *
 * The actual summation happens in SQL (`getLegacyNovelTotalDurationExcluding`), so this object
 * deliberately does **not** re-add reading times — two implementations of the same arithmetic would
 * be a second source of truth. It only decides *which* numbers are in scope, which is the part that
 * was wrong and the part that is unit-testable without a database.
 */
object NovelBaselinePolicy {

    /**
     * The ids to pass to `getLegacyNovelTotalDurationExcluding`.
     *
     * Kept as a distinct step (rather than passing the set straight through) because the boundary is
     * where the two id namespaces meet: `novels._id` and `mangas._id` are independent sequences, so a
     * comic hidden-space id must never end up in this list — it would exclude an unrelated novel that
     * happens to share the number.
     *
     * @param novelHiddenSpaceIds novels currently in a hidden space (`GetHiddenSpaceIds.novelIdsSnapshot`).
     * @return de-duplicated, sorted ids; empty when nothing is hidden.
     */
    fun excludedNovelIds(novelHiddenSpaceIds: Collection<Long>): List<Long> {
        return novelHiddenSpaceIds.distinct().sorted()
    }

    /**
     * Whether the filtered query must be used.
     *
     * `false` only when nothing is excluded: then the unfiltered query returns the identical number
     * (a `NOT IN` over an empty set matches everything), and using it keeps the SQL identical to the
     * pre-P2-33 path for unaffected users.
     */
    fun requiresFiltering(novelHiddenSpaceIds: Collection<Long>): Boolean = novelHiddenSpaceIds.isNotEmpty()

    /**
     * The value the **public** novel baseline must have, given the per-novel legacy totals that the
     * database holds.
     *
     * This is the reference definition the SQL query has to agree with; it exists so the expected
     * number can be stated with explicit data in tests instead of being asserted as "whatever the
     * query returned".
     *
     * @param legacyTotals `novelId -> novels.total_reading_time`.
     * @param novelHiddenSpaceIds novels that belong to the hidden space at capture time.
     */
    fun publicTotal(legacyTotals: Map<Long, Long>, novelHiddenSpaceIds: Collection<Long>): Long {
        val hidden = novelHiddenSpaceIds.toSet()
        return legacyTotals.entries
            .filterNot { it.key in hidden }
            .sumOf { it.value }
    }
}
