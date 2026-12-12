package tachiyomi.domain.stats.service

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import tachiyomi.domain.stats.model.ReadingDayMath
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord
import kotlin.time.Instant

/**
 * Pure rules for turning one measured foreground interval into storable session rows.
 *
 * No clock, no Context, no DB: [split] only maps `(startedAt, endedAt, timeZone)` to records, so
 * the cap/midnight/debounce behaviour is fully unit-testable on a plain JVM.
 */
object ReadingSessionSplitter {

    /**
     * Upper bound for a single recorded interval (5 minutes).
     *
     * A longer measured delta means the process was frozen, backgrounded without an event, or the
     * device slept; counting it would fabricate reading time.
     */
    const val MAX_INTERVAL_MS: Long = 5L * 60L * 1000L

    /** Intervals shorter than this are discarded as debounce noise. */
    const val MIN_INTERVAL_MS: Long = 1_000L

    /** Local `yyyyMMdd` day key of an instant, in [timeZone]. */
    fun dayKeyOf(epochMillis: Long, timeZone: TimeZone): Long {
        return ReadingDayMath.dayKeyOf(dateOf(epochMillis, timeZone))
    }

    /** First instant of the local day after the one containing [epochMillis], in [timeZone]. */
    fun nextLocalMidnight(epochMillis: Long, timeZone: TimeZone): Long {
        return dateOf(epochMillis, timeZone).plus(1, DateTimeUnit.DAY).atStartOfDayIn(timeZone).toEpochMilliseconds()
    }

    private fun dateOf(epochMillis: Long, timeZone: TimeZone): LocalDate {
        return Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(timeZone).date
    }

    /**
     * Splits one measured interval into records that never span local midnight and never exceed
     * [MAX_INTERVAL_MS].
     *
     * Behaviour (contract §2.1):
     *  - the measured delta is capped at [MAX_INTERVAL_MS];
     *  - the capped range is split at every local midnight, so each record's [ReadingSessionRecord.day]
     *    identifies exactly one local day with its own duration;
     *  - a segment whose own duration is `<= 0` or `< MIN_INTERVAL_MS` is discarded;
     *  - [chaptersCompleted] belongs to the interval as a whole and is attached to its first
     *    surviving segment, so reopening a chapter never inflates any other day.
     *
     * @return records in chronological order, possibly empty.
     */
    fun split(
        module: ReadingModule,
        entryId: Long,
        chapterId: Long?,
        startedAt: Long,
        endedAt: Long,
        chaptersCompleted: Int,
        timeZone: TimeZone,
    ): List<ReadingSessionRecord> {
        if (endedAt <= startedAt) return emptyList()

        val cappedEnd = minOf(endedAt, startedAt + MAX_INTERVAL_MS)
        if (cappedEnd - startedAt < MIN_INTERVAL_MS) return emptyList()

        val records = mutableListOf<ReadingSessionRecord>()
        var cursor = startedAt
        var chaptersAttached = chaptersCompleted <= 0

        while (cursor < cappedEnd) {
            val midnight = nextLocalMidnight(cursor, timeZone)
            val segmentEnd = minOf(cappedEnd, midnight)
            val duration = segmentEnd - cursor

            if (duration >= MIN_INTERVAL_MS) {
                val pendingChapters = if (chaptersAttached) 0 else chaptersCompleted
                records += ReadingSessionRecord(
                    module = module,
                    entryId = entryId,
                    chapterId = chapterId,
                    startedAt = cursor,
                    endedAt = segmentEnd,
                    durationMs = duration,
                    day = dayKeyOf(cursor, timeZone),
                    chaptersCompleted = pendingChapters,
                )
                chaptersAttached = true
            }

            cursor = segmentEnd
        }

        return records
    }
}
