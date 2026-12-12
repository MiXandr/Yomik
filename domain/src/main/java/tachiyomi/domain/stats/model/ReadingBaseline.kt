package tachiyomi.domain.stats.model

/**
 * A one-off snapshot of the lifetime reading time the app had accumulated **before** the
 * reading-session log existed.
 *
 * The session log is additive and cannot reconstruct past per-day history, so the pre-existing
 * lifetime counters are captured once and only added to the lifetime totals
 * ([ReadingStats.totalMs] / [ReadingStats.comicTotalMs] / [ReadingStats.novelTotalMs]); they are
 * never added to today/week/month buckets.
 *
 * Writing is atomic and one-shot (`INSERT OR IGNORE` on the primary key), so repeated or
 * concurrent captures cannot change [durationMs].
 */
data class ReadingBaseline(
    /** Storage key, one of [KEY_COMIC] / [KEY_NOVEL]. */
    val key: String,
    val durationMs: Long,
    /** Epoch millis at which the legacy counters were read. */
    val capturedAt: Long,
) {
    companion object {
        /** Legacy comic reading time, sourced from `history.time_read`. */
        const val KEY_COMIC = "comic"

        /** Legacy novel reading time, sourced from `novels.total_reading_time`. */
        const val KEY_NOVEL = "novel"
    }
}
