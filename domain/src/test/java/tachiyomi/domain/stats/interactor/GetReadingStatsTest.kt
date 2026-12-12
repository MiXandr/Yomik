package tachiyomi.domain.stats.interactor

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.stats.model.ReadingBaseline
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord
import tachiyomi.domain.stats.model.ReadingStats
import tachiyomi.domain.stats.repository.ReadingBaselineRepository
import tachiyomi.domain.stats.repository.ReadingSessionRepository

/**
 * `GetReadingStats` 的聚合契约测试（纯 JVM，仓库与时钟均为假实现）。
 *
 * 覆盖契约 §2.4/§2.5 的关键口径：
 *  - baseline 只进 totalMs / comicTotalMs / novelTotalMs，**不进** today/week/month；
 *  - includesBaseline 仅在确实有 baseline 时为 true；
 *  - last7Days / last30Days 定长、旧→新、补 0；
 *  - 漫画 / 小说分列 + 合计；
 *  - firstRecordedDay 取会话日志最早一天。
 */
@Execution(ExecutionMode.CONCURRENT)
class GetReadingStatsTest {

    private val zone = TimeZone.of("Asia/Shanghai")

    /** 2026-11-02 10:00:00 UTC+8 (a Monday). */
    private val now = epoch("2026-11-02T10:00:00")
    private val today = 20261102L

    private fun epoch(isoLocal: String): Long =
        LocalDateTime.parse(isoLocal).toInstant(zone).toEpochMilliseconds()

    private suspend fun stats(
        comicDays: List<ReadingDay> = emptyList(),
        novelDays: List<ReadingDay> = emptyList(),
        comicBaseline: Long = 0,
        novelBaseline: Long = 0,
        comicChapters: Int = 0,
        novelChapters: Int = 0,
        at: Long = now,
        excludedNovelIds: Set<Long> = emptySet(),
        excludedComicIds: Set<Long> = emptySet(),
        fakeExcludedComicDays: Set<Long> = emptySet(),
        fakeExcludedNovelDays: Set<Long> = emptySet(),
    ): ReadingStats = GetReadingStats(
        repository = FakeRepository(
            comicDays = comicDays,
            novelDays = novelDays,
            comicChapters = comicChapters,
            novelChapters = novelChapters,
            excludedComicDays = fakeExcludedComicDays,
            excludedNovelDays = fakeExcludedNovelDays,
        ),
        baselineRepository = FakeBaselineRepository(comicBaseline, novelBaseline),
        zone = { zone },
    ).await(
        now = at,
        excludedNovelIds = excludedNovelIds,
        excludedComicIds = excludedComicIds,
    )

    @Test
    fun `baseline is only added to lifetime totals`() {
        runTest {
            val result = stats(
                comicDays = listOf(ReadingDay(today, 60_000, 1)),
                comicBaseline = 5_000_000,
                novelBaseline = 1_000_000,
            )

            result.todayMs shouldBe 60_000
            result.weekMs shouldBe 60_000
            result.monthMs shouldBe 60_000
            // Baseline must never leak into today/week/month.
            result.comicTodayMs shouldBe 60_000
            result.novelTodayMs shouldBe 0

            result.comicTotalMs shouldBe 60_000 + 5_000_000
            result.novelTotalMs shouldBe 0 + 1_000_000
            result.totalMs shouldBe 60_000 + 5_000_000 + 1_000_000
            result.includesBaseline shouldBe true
        }
    }

    @Test
    fun `no baseline means includesBaseline is false`() {
        runTest {
            val result = stats(comicDays = listOf(ReadingDay(today, 60_000, 1)))

            result.includesBaseline shouldBe false
            result.totalMs shouldBe 60_000
        }
    }

    @Test
    fun `comic and novel are kept separate and also combined`() {
        runTest {
            val result = stats(
                comicDays = listOf(ReadingDay(today, 30_000, 2)),
                novelDays = listOf(ReadingDay(today, 20_000, 3)),
                comicChapters = 11,
                novelChapters = 7,
            )

            result.comicTodayMs shouldBe 30_000
            result.novelTodayMs shouldBe 20_000
            result.todayMs shouldBe 50_000
            result.todayChapters shouldBe 5
            result.comicTotalChapters shouldBe 11
            result.novelTotalChapters shouldBe 7
        }
    }

    @Test
    fun `last7 and last30 are fixed length and zero filled`() {
        runTest {
            val result = stats(comicDays = listOf(ReadingDay(today, 60_000, 1)))

            result.last7Days.size shouldBe 7
            result.last30Days.size shouldBe 30
            result.last7Days.last().day shouldBe today
            result.last7Days.last().durationMs shouldBe 60_000
            result.last30Days.first().day shouldBe 20261004L
            result.last7Days.dropLast(1).all { it.durationMs == 0L } shouldBe true
        }
    }

    @Test
    fun `firstRecordedDay is the oldest recorded day`() {
        runTest {
            val result = stats(
                comicDays = listOf(ReadingDay(20261020L, 60_000, 1), ReadingDay(today, 60_000, 1)),
            )
            result.firstRecordedDay shouldBe 20261020L
        }
    }

    @Test
    fun `firstRecordedDay is null when nothing is recorded`() {
        runTest {
            stats().firstRecordedDay shouldBe null
        }
    }

    @Test
    fun `streaks ignore days below the 60s threshold`() {
        runTest {
            val result = stats(
                comicDays = listOf(
                    ReadingDay(20261101L, 90_000, 1),
                    ReadingDay(today, 30_000, 1), // today still accumulating
                ),
            )
            // Yesterday qualified, today not yet -> streak ending yesterday is still alive.
            result.currentStreakDays shouldBe 1
            result.longestStreakDays shouldBe 1
        }
    }

    @Test
    fun `week window starts monday`() {
        runTest {
            val result = stats(
                comicDays = listOf(
                    ReadingDay(20261101L, 100_000, 1), // Sunday: previous week
                    ReadingDay(today, 50_000, 1),
                ),
            )
            // 2026-11-02 is a Monday, so only today is in this week.
            result.weekMs shouldBe 50_000
            result.monthMs shouldBe 150_000
        }
    }

    @Test
    fun `hasAnyRecord reflects totals`() {
        runTest {
            stats().hasAnyRecord shouldBe false
            stats(comicDays = listOf(ReadingDay(today, 1_000, 0))).hasAnyRecord shouldBe true
        }
    }

    // --- 隐藏空间隔离 -----------------------------------------------------

    @Test
    fun `hidden space entries are excluded from day aggregates`() {
        runTest {
            // 隐藏空间里的一本漫画在「今天」读了 90 秒；普通漫画读了 10 秒。
            // 隔离后：today/周/月/累计都只能看到那 10 秒。
            val result = stats(
                comicDays = listOf(ReadingDay(today, 100_000, 1)),
                excludedComicIds = setOf(42L),
                fakeExcludedComicDays = setOf(today),
            )

            result.todayMs shouldBe 0
            result.weekMs shouldBe 0
            result.comicTodayMs shouldBe 0
        }
    }

    @Test
    fun `hidden space novel entries are excluded from novel aggregates`() {
        runTest {
            val result = stats(
                novelDays = listOf(ReadingDay(today, 100_000, 2)),
                excludedNovelIds = setOf(7L),
                fakeExcludedNovelDays = setOf(today),
            )

            result.novelTodayMs shouldBe 0
            result.todayMs shouldBe 0
        }
    }

    @Test
    fun `without hidden space ids every entry still counts`() {
        runTest {
            // 回归护栏：默认空集合时行为必须与改造前完全一致。
            val result = stats(
                comicDays = listOf(ReadingDay(today, 100_000, 1)),
            )

            result.comicTodayMs shouldBe 100_000
            result.todayMs shouldBe 100_000
        }
    }

    // --- fakes ------------------------------------------------------------

    private class FakeRepository(
        private val comicDays: List<ReadingDay>,
        private val novelDays: List<ReadingDay>,
        private val comicChapters: Int,
        private val novelChapters: Int,
        private val excludedComicDays: Set<Long> = emptySet(),
        private val excludedNovelDays: Set<Long> = emptySet(),
    ) : ReadingSessionRepository {

        private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 8)

        override suspend fun insertAll(sessions: List<ReadingSessionRecord>) = Unit

        override suspend fun getDayTotals(
            module: ReadingModule?,
            excludedNovelIds: Set<Long>,
            excludedComicIds: Set<Long>,
        ): List<ReadingDay> = when (module) {
            ReadingModule.COMIC -> comicDays.filterNot { it.day in excludedComicDays }
            ReadingModule.NOVEL -> novelDays.filterNot { it.day in excludedNovelDays }
            null -> (comicDays + novelDays)
                .filterNot { it.day in (excludedComicDays + excludedNovelDays) }
        }

        override suspend fun getTotalDurationMs(module: ReadingModule?): Long = when (module) {
            ReadingModule.COMIC -> comicDays.sumOf { it.durationMs }
            ReadingModule.NOVEL -> novelDays.sumOf { it.durationMs }
            null -> (comicDays + novelDays).sumOf { it.durationMs }
        }

        override suspend fun getTotalChapters(
            module: ReadingModule?,
            excludedNovelIds: Set<Long>,
            excludedComicIds: Set<Long>,
        ): Int = when (module) {
            ReadingModule.COMIC -> comicChapters
            ReadingModule.NOVEL -> novelChapters
            null -> comicChapters + novelChapters
        }

        override fun observeChanges(): Flow<Unit> = changes
    }

    private class FakeBaselineRepository(
        private val comic: Long,
        private val novel: Long,
    ) : ReadingBaselineRepository {

        override suspend fun ensureCaptured(
            capturedAt: Long,
            excludedComicSourceIds: List<Long>,
            excludedNovelIds: List<Long>,
        ): Boolean = false

        override suspend fun getDurationMs(key: String): Long = when (key) {
            ReadingBaseline.KEY_COMIC -> comic
            ReadingBaseline.KEY_NOVEL -> novel
            else -> 0L
        }
    }
}
