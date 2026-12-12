package tachiyomi.domain.stats.interactor

import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime
import tachiyomi.domain.stats.model.ReadingBaseline
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingDayMath
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingStats
import tachiyomi.domain.stats.repository.ReadingBaselineRepository
import tachiyomi.domain.stats.repository.ReadingSessionRepository
import tachiyomi.domain.stats.service.ReadingStatsCalculator
import kotlin.time.Instant

/**
 * Single source of truth for every number the dashboard shows.
 *
 * The UI must only depend on this interactor plus [ReadingStats]; it must not read SQLDelight or
 * re-derive day buckets itself.
 *
 * All calendar bucketing (today / local week starting Monday / local natural month / streaks) is
 * delegated to the pure [ReadingStatsCalculator], so the rules are unit-tested independently of
 * Android and of the database.
 */
class GetReadingStats(
    private val repository: ReadingSessionRepository,
    private val baselineRepository: ReadingBaselineRepository,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {

    /**
     * @param now epoch milliseconds used as "now"; overridable for tests and previews.
     * @param excludedNovelIds 小说隐藏空间里的小说 id；这些书的阅读会话不参与普通仪表盘统计。
     * @param excludedComicIds 漫画隐藏空间里的漫画 id；同理。
     *
     * 隐藏空间隔离在**数据查询层**完成（SQL 按 module + entry_id 双重限定排除），而不是在
     * 各 UI 组件里逐个过滤，避免遗漏。传入空集合时行为与改造前完全一致。
     */
    suspend fun await(
        now: Long = System.currentTimeMillis(),
        excludedNovelIds: Set<Long> = emptySet(),
        excludedComicIds: Set<Long> = emptySet(),
    ): ReadingStats {
        val timeZone = zone()
        val today = dayKeyOf(now, timeZone)

        val allDays = repository.getDayTotals(null, excludedNovelIds, excludedComicIds)
        val comicDays = repository.getDayTotals(ReadingModule.COMIC, excludedNovelIds, excludedComicIds)
        val novelDays = repository.getDayTotals(ReadingModule.NOVEL, excludedNovelIds, excludedComicIds)

        val isoDayOfWeek = Instant.fromEpochMilliseconds(now).toLocalDateTime(timeZone).dayOfWeek.isoDayNumber

        val comicBaseline = baselineRepository.getDurationMs(ReadingBaseline.KEY_COMIC)
        val novelBaseline = baselineRepository.getDurationMs(ReadingBaseline.KEY_NOVEL)

        // 会话日志自身的累计（不含历史基线）。它与 today/week/month 同源同口径，
        // 因此 recordedTotalMs >= todayMs 恒成立 —— 这是"今日与累计必须自洽"的结构保证。
        val recordedTotalMs = sumDuration(comicDays) + sumDuration(novelDays)
        val legacyBaselineMs = comicBaseline + novelBaseline

        // Recorded totals only; the legacy baseline is added to lifetime numbers below and is
        // deliberately never added to today/week/month.
        val comicTotalMs = sumDuration(comicDays) + comicBaseline
        val novelTotalMs = sumDuration(novelDays) + novelBaseline

        return ReadingStats(
            todayMs = ReadingStatsCalculator.todayDurationMs(today, allDays),
            weekMs = ReadingStatsCalculator.weekDurationMs(today, allDays, isoDayOfWeek),
            monthMs = ReadingStatsCalculator.monthDurationMs(today, allDays),
            totalMs = comicTotalMs + novelTotalMs,
            todayChapters = ReadingStatsCalculator.todayChapters(today, allDays),
            totalChapters = repository.getTotalChapters(null, excludedNovelIds, excludedComicIds),
            currentStreakDays = ReadingStatsCalculator.currentStreakDays(today, allDays),
            longestStreakDays = ReadingStatsCalculator.longestStreakDays(allDays),
            last7Days = ReadingStatsCalculator.buildDaySeries(
                today = today,
                totals = allDays,
                days = ReadingStatsCalculator.LAST_7_DAYS,
            ),
            last30Days = ReadingStatsCalculator.buildDaySeries(
                today = today,
                totals = allDays,
                days = ReadingStatsCalculator.LAST_30_DAYS,
            ),
            comicTodayMs = ReadingStatsCalculator.todayDurationMs(today, comicDays),
            novelTodayMs = ReadingStatsCalculator.todayDurationMs(today, novelDays),
            comicTotalMs = comicTotalMs,
            novelTotalMs = novelTotalMs,
            comicTotalChapters = repository.getTotalChapters(ReadingModule.COMIC, excludedNovelIds, excludedComicIds),
            novelTotalChapters = repository.getTotalChapters(ReadingModule.NOVEL, excludedNovelIds, excludedComicIds),
            firstRecordedDay = allDays.minOfOrNull { it.day },
            includesBaseline = legacyBaselineMs > 0,
            recordedTotalMs = recordedTotalMs,
            legacyBaselineMs = legacyBaselineMs,
        )
    }

    private fun sumDuration(days: List<ReadingDay>): Long = days.sumOf { it.durationMs }

    private fun dayKeyOf(epochMillis: Long, timeZone: TimeZone): Long {
        return ReadingDayMath.dayKeyOf(Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(timeZone).date)
    }
}
