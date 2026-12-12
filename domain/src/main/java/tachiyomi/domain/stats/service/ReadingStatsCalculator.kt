package tachiyomi.domain.stats.service

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import tachiyomi.domain.stats.model.READING_DAY_MIN_DURATION_MS
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingDayMath

/**
 * Pure aggregation rules for the reading dashboard.
 *
 * Kept free of Android/DI/DB access so every calendar and streak edge case can be unit-tested on
 * a plain JVM. The interactor (`GetReadingStats`) only feeds it data and maps the result.
 *
 * All day keys are `yyyyMMdd` local-day keys; all instants are epoch milliseconds.
 */
object ReadingStatsCalculator {

    const val LAST_7_DAYS = 7
    const val LAST_30_DAYS = 30

    /**
     * Builds a fixed-length, oldest -> newest day series ending at [today], zero-filled for days
     * without records.
     *
     * Days present in [totals] but older than the window are ignored; multiple entries for the
     * same day are summed, so the caller may pass either per-session rows or pre-grouped rows.
     */
    fun buildDaySeries(today: Long, totals: List<ReadingDay>, days: Int): List<ReadingDay> {
        if (days <= 0) return emptyList()

        val byDay = HashMap<Long, ReadingDay>(totals.size)
        totals.forEach { entry ->
            val existing = byDay[entry.day]
            byDay[entry.day] = if (existing == null) {
                entry
            } else {
                ReadingDay(
                    day = entry.day,
                    durationMs = existing.durationMs + entry.durationMs,
                    chaptersCompleted = existing.chaptersCompleted + entry.chaptersCompleted,
                )
            }
        }

        return (days - 1 downTo 0).map { offset ->
            val dayKey = shiftDay(today, -offset)
            byDay[dayKey] ?: ReadingDay(day = dayKey, durationMs = 0, chaptersCompleted = 0)
        }
    }

    /**
     * Sum of the recorded durations whose day key falls in the current local week
     * (Monday first, inclusive of today), matching the contract's "本地周（周一为首日）".
     *
     * @param isoDayOfWeek ISO day of week of [today], Monday = 1 ... Sunday = 7.
     */
    fun weekDurationMs(today: Long, totals: List<ReadingDay>, isoDayOfWeek: Int): Long {
        val monday = shiftDay(today, -(isoDayOfWeek.coerceIn(1, 7) - 1))
        return durationBetween(totals, monday, today)
    }

    /**
     * Sum of the recorded durations whose day key falls in the current local calendar month
     * (1st of the month through today).
     */
    fun monthDurationMs(today: Long, totals: List<ReadingDay>): Long {
        val firstOfMonth = ReadingDayMath.dayKey(
            ReadingDayMath.yearOf(today),
            ReadingDayMath.monthOf(today),
            1,
        )
        return durationBetween(totals, firstOfMonth, today)
    }

    /** Sum of the recorded duration of the single day [today]. */
    fun todayDurationMs(today: Long, totals: List<ReadingDay>): Long {
        return totals.asSequence()
            .filter { it.day == today }
            .sumOf { it.durationMs }
    }

    /** Chapters completed on the single day [today]. */
    fun todayChapters(today: Long, totals: List<ReadingDay>): Int {
        return totals.asSequence()
            .filter { it.day == today }
            .sumOf { it.chaptersCompleted }
    }

    /** Duration sum over the inclusive day-key range [[from], [to]]. */
    fun durationBetween(totals: List<ReadingDay>, from: Long, to: Long): Long {
        if (from > to) return 0
        return totals.asSequence()
            .filter { it.day in from..to }
            .sumOf { it.durationMs }
    }

    /**
     * A day only qualifies for a streak when it recorded at least
     * [READING_DAY_MIN_DURATION_MS] of active reading. Simply opening the app can never count.
     *
     * Returns the qualifying day keys, ascending.
     */
    fun qualifyingDays(
        totals: List<ReadingDay>,
        minDurationMs: Long = READING_DAY_MIN_DURATION_MS,
    ): List<Long> {
        val byDay = HashMap<Long, Long>()
        totals.forEach { entry ->
            byDay[entry.day] = (byDay[entry.day] ?: 0L) + entry.durationMs
        }
        return byDay.asSequence()
            .filter { it.value >= minDurationMs }
            .map { it.key }
            .sorted()
            .toList()
    }

    /**
     * Current consecutive-day streak as of [today].
     *
     * The window may start at [today] or, when today has not qualified yet, at the day before it,
     * so a streak that is still being accumulated today is not reported as broken.
     *
     * - today qualified  and yesterday qualified -> N (counting back through yesterday)
     * - today not qualified but yesterday qualified -> the streak ending yesterday
     * - today qualified but yesterday missing -> 1
     * - nothing qualified -> 0
     */
    fun currentStreakDays(
        today: Long,
        totals: List<ReadingDay>,
        minDurationMs: Long = READING_DAY_MIN_DURATION_MS,
    ): Int {
        val days = qualifyingDays(totals, minDurationMs).toHashSet()
        val anchor = when {
            days.contains(today) -> today
            // Today is still accumulating: the streak may legitimately end yesterday.
            days.contains(shiftDay(today, -1)) -> shiftDay(today, -1)
            else -> return 0
        }

        var streak = 0
        var cursor = anchor
        while (days.contains(cursor)) {
            streak++
            cursor = shiftDay(cursor, -1)
        }
        return streak
    }

    /**
     * Longest consecutive qualifying-day run anywhere in the log (history included).
     * Equal to [currentStreakDays] when that is the longest run.
     */
    fun longestStreakDays(
        totals: List<ReadingDay>,
        minDurationMs: Long = READING_DAY_MIN_DURATION_MS,
    ): Int {
        val days = qualifyingDays(totals, minDurationMs)
        if (days.isEmpty()) return 0

        var longest = 1
        var run = 1
        for (index in 1 until days.size) {
            run = if (ReadingDayMath.daysBetween(days[index - 1], days[index]) == 1) run + 1 else 1
            if (run > longest) longest = run
        }
        return longest
    }

    /** Shifts a `yyyyMMdd` day key by [days] calendar days (negative shifts into the past). */
    fun shiftDay(dayKey: Long, days: Int): Long {
        if (days == 0) return dayKey
        val shifted = ReadingDayMath.toLocalDate(dayKey).plus(days, DateTimeUnit.DAY)
        return ReadingDayMath.dayKeyOf(shifted)
    }
}
