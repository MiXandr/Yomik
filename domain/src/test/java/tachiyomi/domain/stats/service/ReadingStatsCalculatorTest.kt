package tachiyomi.domain.stats.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.stats.model.ReadingDay

/**
 * 连续天数 / 周月日桶 / 7-30 天补 0 的纯逻辑测试（不依赖 Android）。
 *
 * 覆盖契约 §2.3：
 *  - 单日达标门槛 60s，打开应用不计天；
 *  - 今天未达标但昨天达标 → 连续天数仍以昨天结尾（允许今天还在累计）；
 *  - 今天达标且昨天达标 → N；今天达标但昨天断档 → 1；全空 → 0；
 *  - 历史最长连续 = 所有达标日的最长连续段；
 *  - last7Days/last30Days 定长、旧→新、空天补 0。
 */
@Execution(ExecutionMode.CONCURRENT)
class ReadingStatsCalculatorTest {

    private val today = 20261102L

    private fun day(durationMs: Long, dayKey: Long = today, chapters: Int = 0) =
        ReadingDay(day = dayKey, durationMs = durationMs, chaptersCompleted = chapters)

    // --- 连续天数 §2.3 ---------------------------------------------------

    @Test
    fun `today and yesterday both qualified gives N counting back`() {
        val days = listOf(
            day(60_000, 20261031L),
            day(60_000, 20261101L),
            day(60_000, today),
        )
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 3
    }

    @Test
    fun `today not qualified but yesterday qualified still returns the streak ending yesterday`() {
        val days = listOf(
            day(60_000, 20261031L),
            day(60_000, 20261101L),
            // Today only has 30s: below the 60s threshold, still accumulating.
            day(30_000, today),
        )
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 2
    }

    @Test
    fun `today qualified but yesterday missing gives 1`() {
        val days = listOf(day(60_000, today))
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 1
    }

    @Test
    fun `no qualifying day gives 0`() {
        ReadingStatsCalculator.currentStreakDays(today, emptyList()) shouldBe 0
        // Opening the app for a few seconds must never count as a reading day.
        ReadingStatsCalculator.currentStreakDays(today, listOf(day(5_000, today))) shouldBe 0
    }

    @Test
    fun `gap yesterday breaks the streak`() {
        val days = listOf(
            day(60_000, 20261030L),
            day(60_000, today),
        )
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 1
    }

    @Test
    fun `streak counts a stale tail that stopped earlier`() {
        // Streak ended two days ago: today and yesterday are both empty.
        val days = listOf(
            day(60_000, 20261029L),
            day(60_000, 20261030L),
            day(60_000, 20261031L),
        )
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 0
    }

    @Test
    fun `multiple rows on the same day are summed before applying the threshold`() {
        val days = listOf(
            day(40_000, today),
            day(25_000, today),
        )
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 1
        ReadingStatsCalculator.longestStreakDays(days) shouldBe 1
    }

    @Test
    fun `longest streak is the longest historical run`() {
        val days = listOf(
            day(60_000, 20261001L),
            day(60_000, 20261002L),
            day(60_000, 20261003L),
            day(60_000, 20261010L),
            day(60_000, today),
        )
        ReadingStatsCalculator.longestStreakDays(days) shouldBe 3
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 1
    }

    @Test
    fun `longest streak handles month boundary`() {
        val days = listOf(
            day(60_000, 20261030L),
            day(60_000, 20261031L),
            day(60_000, 20261101L),
            day(60_000, 20261102L),
        )
        ReadingStatsCalculator.longestStreakDays(days) shouldBe 4
        ReadingStatsCalculator.currentStreakDays(today, days) shouldBe 4
    }

    @Test
    fun `longest streak handles leap day`() {
        val days = listOf(
            day(60_000, 20280228L),
            day(60_000, 20280229L),
            day(60_000, 20280301L),
        )
        ReadingStatsCalculator.longestStreakDays(days) shouldBe 3
    }

    // --- 今日 / 周 / 月 ---------------------------------------------------

    @Test
    fun `today duration only counts today rows`() {
        val days = listOf(day(30_000, today), day(90_000, 20261101L))
        ReadingStatsCalculator.todayDurationMs(today, days) shouldBe 30_000
        ReadingStatsCalculator.todayChapters(today, days) shouldBe 0
    }

    @Test
    fun `week starts monday and includes today`() {
        // 2026-11-02 is a Monday.
        val monday = 20261102L
        val days = listOf(
            day(1_000, 20261101L), // Sunday, previous week
            day(2_000, monday),
            day(4_000, 20261103L), // future day in same week, should not exist but must not break
        )
        ReadingStatsCalculator.weekDurationMs(
            today = monday,
            totals = days,
            isoDayOfWeek = 1,
        ) shouldBe 2_000
    }

    @Test
    fun `week includes the days already passed in this week`() {
        // 2026-11-05 is a Thursday: week = Mon 11-02 .. Thu 11-05.
        val thursday = 20261105L
        val days = listOf(
            day(1_000, 20261101L), // Sunday before
            day(2_000, 20261102L),
            day(3_000, 20261104L),
            day(4_000, thursday),
        )
        ReadingStatsCalculator.weekDurationMs(thursday, days, isoDayOfWeek = 4) shouldBe 9_000
    }

    @Test
    fun `month counts from the first of the same month`() {
        val days = listOf(
            day(1_000, 20261031L), // previous month
            day(2_000, 20261101L),
            day(3_000, today),
        )
        ReadingStatsCalculator.monthDurationMs(today, days) shouldBe 5_000
    }

    // --- 7/30 天定长补 0 --------------------------------------------------

    @Test
    fun `last 7 days is fixed length oldest to newest zero filled`() {
        val days = listOf(day(1_000, today), day(2_000, 20261031L))
        val series = ReadingStatsCalculator.buildDaySeries(today, days, ReadingStatsCalculator.LAST_7_DAYS)

        series.size shouldBe 7
        series.map { it.day } shouldBe listOf(
            20261027L,
            20261028L,
            20261029L,
            20261030L,
            20261031L,
            20261101L,
            today,
        )
        series.first().durationMs shouldBe 0
        series.last().durationMs shouldBe 1_000
        series[4].durationMs shouldBe 2_000
    }

    @Test
    fun `last 30 days is fixed length zero filled across a month boundary`() {
        val series = ReadingStatsCalculator.buildDaySeries(today, emptyList(), ReadingStatsCalculator.LAST_30_DAYS)

        series.size shouldBe 30
        series.last().day shouldBe today
        series.first().day shouldBe 20261004L
        series.all { it.durationMs == 0L && it.chaptersCompleted == 0 } shouldBe true
    }

    @Test
    fun `day series ignores rows older than the window and sums duplicates`() {
        val days = listOf(
            day(9_999, 20200101L), // far in the past, outside the window
            day(1_000, today),
            day(2_000, today),
        )
        val series = ReadingStatsCalculator.buildDaySeries(today, days, ReadingStatsCalculator.LAST_7_DAYS)

        series.size shouldBe 7
        series.last().durationMs shouldBe 3_000
        series.sumOf { it.durationMs } shouldBe 3_000
    }

    @Test
    fun `day series carries chapters per day`() {
        val days = listOf(day(1_000, today, chapters = 2), day(1_000, 20261101L, chapters = 1))
        val series = ReadingStatsCalculator.buildDaySeries(today, days, ReadingStatsCalculator.LAST_7_DAYS)

        series.last().chaptersCompleted shouldBe 2
        series[5].chaptersCompleted shouldBe 1
    }

    @Test
    fun `shift day crosses month and year boundaries correctly`() {
        ReadingStatsCalculator.shiftDay(20261101L, -1) shouldBe 20261031L
        ReadingStatsCalculator.shiftDay(20260101L, -1) shouldBe 20251231L
        ReadingStatsCalculator.shiftDay(20280228L, 1) shouldBe 20280229L
        ReadingStatsCalculator.shiftDay(20270228L, 1) shouldBe 20270301L
    }
}
