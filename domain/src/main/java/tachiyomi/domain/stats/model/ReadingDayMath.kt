package tachiyomi.domain.stats.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number

/**
 * Pure local-day helpers shared by the recorder and the aggregator.
 *
 * Everything here is a pure function of its arguments: no `System.currentTimeMillis()`, no
 * Android `Context`, no global clock. That keeps the calendar rules (day keys, month/week
 * boundaries) unit-testable on a plain JVM.
 */
object ReadingDayMath {

    /**
     * Converts a local calendar date into the `yyyyMMdd` day key used by the session log.
     *
     * The key is a plain [Long] (e.g. `20261102`) so it stays comparable and cheap to store,
     * sort and group in SQLite.
     */
    fun dayKey(year: Int, month: Int, dayOfMonth: Int): Long {
        return year.toLong() * 10_000L + month.toLong() * 100L + dayOfMonth.toLong()
    }

    /** Day key of [date]. */
    fun dayKeyOf(date: LocalDate): Long = dayKey(date.year, date.month.number, date.day)

    /** Calendar year of a `yyyyMMdd` day key. */
    fun yearOf(dayKey: Long): Int = (dayKey / 10_000L).toInt()

    /** Calendar month (1-12) of a `yyyyMMdd` day key. */
    fun monthOf(dayKey: Long): Int = ((dayKey / 100L) % 100L).toInt()

    /** Calendar day of month of a `yyyyMMdd` day key. */
    fun dayOfMonthOf(dayKey: Long): Int = (dayKey % 100L).toInt()

    /**
     * Number of calendar days from [from] to [to]: `to - from`, negative when [to] is older.
     *
     * Delegates to `LocalDate.daysUntil` so month lengths, leap years and DST never have to be
     * re-implemented here.
     */
    fun daysBetween(from: Long, to: Long): Int = toLocalDate(from).daysUntil(toLocalDate(to))

    /** Converts a `yyyyMMdd` day key into a [LocalDate]. */
    fun toLocalDate(dayKey: Long): LocalDate =
        LocalDate(yearOf(dayKey), monthOf(dayKey), dayOfMonthOf(dayKey))
}
