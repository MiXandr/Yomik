package eu.kanade.tachiyomi.data.stats

import eu.kanade.tachiyomi.data.stats.ReadingTimeTrackerTest.FakeBaselineRepository
import eu.kanade.tachiyomi.data.stats.ReadingTimeTrackerTest.FakeSessionRepository
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord
import tachiyomi.domain.stats.repository.ReadingBaselineRepository
import tachiyomi.domain.stats.repository.ReadingSessionRepository
import tachiyomi.domain.stats.service.ReadingSessionSplitter
import tachiyomi.source.local.LocalSource
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * `ReadingTimeTracker` 的行为测试：前台计时 / 幂等结算 / 切章不丢不重 / 5 分钟上限 / baseline 只捕获一次。
 *
 * 时间与仓库都是注入的假实现，因此测试跑在纯 JVM 上，不依赖 Android、数据库或真实时钟。
 * 跨午夜与 5 分钟上限的**拆分规则**在 `domain` 模块的 `ReadingSessionSplitterTest` 里直接测，
 * 这里验证 tracker 是否正确地调用了那些规则（含幂等与竞态语义）。
 */
@Execution(ExecutionMode.CONCURRENT)
class ReadingTimeTrackerTest {

    private val zone = TimeZone.of("Asia/Shanghai")

    /** 2026-11-02 10:00:00 UTC+8 */
    private var fakeNow = 1_793_584_800_000L

    private val sessions = FakeSessionRepository()
    private val baselines = FakeBaselineRepository()

    private fun tracker(heartbeatIntervalMs: Long = 60_000L, hiddenNovelIds: (suspend () -> Set<Long>)? = null) =
        ReadingTimeTracker(
            sessionRepository = sessions,
            baselineRepository = baselines,
            zone = { zone },
            clock = { fakeNow },
            heartbeatIntervalMs = heartbeatIntervalMs,
            hiddenNovelIds = hiddenNovelIds,
        )

    @AfterEach
    fun tearDown() {
        sessions.clear()
        baselines.clear()
    }

    // --- 基本计时 ---------------------------------------------------------

    @Test
    fun `foreground interval is recorded once on leave`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 30_000
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().durationMs shouldBe 30_000
        records.single().entryId shouldBe 1L
        records.single().chapterId shouldBe 10L
    }

    @Test
    fun `double settle does not double count`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 30_000
        tracker.onReaderLeft()
        // A second settle (onStop after onPause, or flush after onReaderLeft) must be a no-op.
        tracker.onReaderLeft()
        tracker.flush()

        sessions.awaitRecords().size shouldBe 1
    }

    @Test
    fun `flush settles without leaving`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.NOVEL, entryId = 5L, chapterId = null)

        fakeNow += 20_000
        tracker.flush()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().module shouldBe ReadingModule.NOVEL
        records.single().durationMs shouldBe 20_000

        // Nothing is left open, so a later leave records nothing.
        tracker.onReaderLeft()
        sessions.awaitRecords().size shouldBe 1
    }

    @Test
    fun `very short interval is dropped by debounce`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 400
        tracker.onReaderLeft()

        sessions.awaitRecords(expectedCount = 0).size shouldBe 0
    }

    /**
     * 5 分钟上限仍然存在，但它只在**没有心跳服务**的结算路径上生效（settle 时的最后护栏）。
     *
     * 旧版本这条测试叫 `interval longer than five minutes is capped` 并以此断言"一小时只记 5 分钟"，
     * 把一个**真实数据丢失缺陷**写成了期望行为：用户在同一章连续读 30 分钟（不切章不退出），
     * 结算时 delta=30min 被 cap 成 5min，25 分钟被静默丢弃。这里改用禁用心跳的 tracker 来断言
     * 护栏本身仍然有效（这是护栏的正确用途：settle 路径无法验证这段时间是否真的在前台）。
     */
    @Test
    fun `settle without heartbeat still applies the five minute guardrail`() {
        val tracker = tracker(heartbeatIntervalMs = 0L)
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        // No heartbeat served this interval: an hour of wall clock while the reader was "open".
        fakeNow += 60 * 60 * 1000L
        tracker.onReaderLeft()

        sessions.awaitRecords().single().durationMs shouldBe ReadingSessionSplitter.MAX_INTERVAL_MS
    }

    // --- 长时间连续阅读（心跳切分） ---------------------------------------

    @Test
    fun `thirty minutes of continuous reading is fully recorded`() {
        val tracker = tracker(heartbeatIntervalMs = 60_000L)
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        // 30 minutes of real reading in one chapter: no chapter switch, no pause.
        // The heartbeat would tick on its own; drive it explicitly so the test is deterministic
        // and does not depend on wall-clock scheduling.
        repeat(30) {
            fakeNow += 60_000L
            tracker.runHeartbeatTick(fakeNow)
        }
        // Final settle at the 30 minute mark picks up the last (already empty) segment.
        tracker.onReaderLeft()

        val records = sessions.awaitRecords(expectedCount = 30)
        // 30 full minutes are stored, not the 5 minutes the old cap allowed.
        records.sumOf { it.durationMs } shouldBe 30 * 60_000L
        // No single record may exceed the guardrail.
        records.forEach { it.durationMs shouldBe (it.durationMs).coerceAtMost(ReadingSessionSplitter.MAX_INTERVAL_MS) }
        records.all { it.durationMs <= ReadingSessionSplitter.MAX_INTERVAL_MS } shouldBe true
        // Every record belongs to the same book/chapter and day.
        records.all { it.entryId == 1L && it.chapterId == 10L } shouldBe true
    }

    @Test
    fun `heartbeat does not duplicate or lose time around a chapter change`() {
        val tracker = tracker(heartbeatIntervalMs = 60_000L)
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        repeat(5) {
            fakeNow += 60_000L
            tracker.runHeartbeatTick(fakeNow)
        }
        // Chapter switch after 5 minutes of reading.
        tracker.onChapterChanged(entryId = 1L, chapterId = 11L)
        repeat(5) {
            fakeNow += 60_000L
            tracker.runHeartbeatTick(fakeNow)
        }
        tracker.onReaderLeft()

        val records = sessions.awaitRecords(expectedCount = 6)
        records.sumOf { it.durationMs } shouldBe 10 * 60_000L
        // 5 minutes on chapter 10, 5 minutes on chapter 11 — nothing double counted.
        records.filter { it.chapterId == 10L }.sumOf { it.durationMs } shouldBe 5 * 60_000L
        records.filter { it.chapterId == 11L }.sumOf { it.durationMs } shouldBe 5 * 60_000L
    }

    /**
     * 冻结场景：进程被冻 20 分钟后心跳才醒一次。
     *
     * 期望行为是**不能把 20 分钟算成阅读**——连"cap 成 5 分钟"都不行，那仍然是凭空造出 5 分钟。
     * 实现只承认"计时器还活着"的那一个心跳周期，并从 `now` 重开新段。
     */
    @Test
    fun `a frozen process does not have its freeze time recorded as reading`() {
        val tracker = tracker(heartbeatIntervalMs = 60_000L)
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        // 20 minutes pass with no tick at all: the process was frozen / the device slept.
        fakeNow += 20 * 60_000L
        tracker.runHeartbeatTick(fakeNow)

        val records = sessions.awaitRecords()
        val total = records.sumOf { it.durationMs }
        // Not 20 minutes, and not a fabricated 5 minute slice either.
        total shouldBe 60_000L
        total shouldBe (total).coerceAtMost(ReadingSessionSplitter.MAX_INTERVAL_MS)
        (total != 20 * 60_000L) shouldBe true
    }

    @Test
    fun `a single late tick within tolerance is still counted in full`() {
        val tracker = tracker(heartbeatIntervalMs = 60_000L)
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        // One missed tick (e.g. a long GC): 2 periods, inside the 3x tolerance, is real reading.
        fakeNow += 120_000L
        tracker.runHeartbeatTick(fakeNow)
        tracker.onReaderLeft()

        sessions.awaitRecords().sumOf { it.durationMs } shouldBe 120_000L
    }

    // --- 幂等 / 重复进入 --------------------------------------------------

    @Test
    fun `entering the same target again does not split the interval`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 10_000
        // onResume after a transient onPause-less pause, rotation, or a duplicate callback.
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 10_000
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().durationMs shouldBe 20_000
    }

    @Test
    fun `entering a different target settles the previous interval`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 10_000
        // A different book without an intervening onReaderLeft (e.g. reader opened on top).
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 2L, chapterId = 20L)

        fakeNow += 10_000
        tracker.onReaderLeft()

        // The two writes are dispatched asynchronously, so assert by content rather than by order.
        val byEntry = sessions.awaitRecords(expectedCount = 2).associate { it.entryId to it }
        byEntry.keys shouldBe setOf(1L, 2L)
        byEntry.getValue(1L).durationMs shouldBe 10_000
        byEntry.getValue(2L).durationMs shouldBe 10_000
    }

    // --- 切章 -------------------------------------------------------------

    @Test
    fun `chapter change settles previous segment and opens a new one`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 12_000
        tracker.onChapterChanged(entryId = 1L, chapterId = 11L)

        fakeNow += 8_000
        tracker.onReaderLeft()

        // Writes are asynchronous: assert by chapter rather than by arrival order.
        val byChapter = sessions.awaitRecords(expectedCount = 2).associate { it.chapterId to it }
        byChapter.keys shouldBe setOf(10L, 11L)
        byChapter.getValue(10L).durationMs shouldBe 12_000
        byChapter.getValue(11L).durationMs shouldBe 8_000
        byChapter.values.sumOf { it.durationMs } shouldBe 20_000
    }

    @Test
    fun `chapter change to the same chapter is a no-op`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        fakeNow += 10_000
        tracker.onChapterChanged(entryId = 1L, chapterId = 10L)

        fakeNow += 10_000
        tracker.onReaderLeft()

        sessions.awaitRecords().single().durationMs shouldBe 20_000
    }

    @Test
    fun `chapter change before any reader entry is ignored`() {
        val tracker = tracker()
        tracker.onChapterChanged(entryId = 1L, chapterId = 11L)

        fakeNow += 10_000
        tracker.onReaderLeft()

        sessions.awaitRecords(expectedCount = 0).size shouldBe 0
    }
    // --- 章节完成计数 -----------------------------------------------------

    @Test
    fun `chapter completions are stored with the interval`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        tracker.onChapterCompleted()
        tracker.onChapterCompleted()

        fakeNow += 30_000
        tracker.onReaderLeft()

        sessions.awaitRecords().single().chaptersCompleted shouldBe 2
    }

    @Test
    fun `completion outside an interval is ignored`() {
        val tracker = tracker()
        tracker.onChapterCompleted()

        fakeNow += 10_000
        tracker.onReaderLeft()

        sessions.awaitRecords(expectedCount = 0).size shouldBe 0
    }

    @Test
    fun `completion survives a too-short segment`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        tracker.onChapterCompleted()
        fakeNow += 300 // below the 1s debounce: the interval itself is dropped
        tracker.onReaderLeft()

        fakeNow += 10_000
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 11L)
        fakeNow += 10_000
        tracker.onReaderLeft()

        // The completion is carried into the next interval instead of being lost.
        sessions.awaitRecords().single().chaptersCompleted shouldBe 1
    }

    @Test
    fun `completion carried across a chapter change is not duplicated`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)

        tracker.onChapterCompleted()
        fakeNow += 200 // segment too short -> completion carried over
        tracker.onChapterChanged(entryId = 1L, chapterId = 11L)

        fakeNow += 10_000
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().chaptersCompleted shouldBe 1
        records.single().chapterId shouldBe 11L
    }

    // --- 电脑端（PC）漫画数据隔离 -----------------------------------------

    @Test
    fun `pc remote comic reading produces no session rows`() {
        val tracker = tracker()
        tracker.onReaderEntered(
            module = ReadingModule.COMIC,
            entryId = 900L,
            chapterId = 9_000L,
            sourceId = RemoteMangaSource.ID,
        )

        tracker.onChapterCompleted()
        fakeNow += 10 * 60_000L
        tracker.runHeartbeatTick(fakeNow)
        tracker.onReaderLeft()

        // No interval was ever opened for the excluded source: no time, no chapters.
        sessions.awaitRecords(expectedCount = 0, timeoutMs = 300).size shouldBe 0
    }

    @Test
    fun `pc remote comic completions never leak into a following local interval`() {
        val tracker = tracker()
        // Excluded source: completion is ignored because no interval is open.
        tracker.onReaderEntered(
            ReadingModule.COMIC,
            entryId = 900L,
            chapterId = 9_000L,
            sourceId = RemoteMangaSource.ID,
        )
        tracker.onChapterCompleted()

        // Switching straight to a local comic must not inherit that completion.
        fakeNow += 1_000L
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L, sourceId = LocalSource.ID)
        fakeNow += 30_000L
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().entryId shouldBe 1L
        records.single().durationMs shouldBe 30_000L
        records.single().chaptersCompleted shouldBe 0
    }

    @Test
    fun `local comic reading is still recorded when isolation is active`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L, sourceId = LocalSource.ID)

        tracker.onChapterCompleted()
        fakeNow += 45_000L
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().durationMs shouldBe 45_000L
        records.single().chaptersCompleted shouldBe 1
    }

    @Test
    fun `novel reading is unaffected because it carries no source`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.NOVEL, entryId = 5L, chapterId = null)

        fakeNow += 30_000L
        tracker.onReaderLeft()

        sessions.awaitRecords().single().durationMs shouldBe 30_000L
    }

    @Test
    fun `switching from a local comic to an excluded one settles the local interval first`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L, sourceId = LocalSource.ID)
        fakeNow += 20_000L

        // Opening a PC comic without an intervening onReaderLeft must not lose the local reading.
        tracker.onReaderEntered(
            ReadingModule.COMIC,
            entryId = 900L,
            chapterId = 9_000L,
            sourceId = RemoteMangaSource.ID,
        )
        fakeNow += 20_000L
        tracker.onReaderLeft()

        val records = sessions.awaitRecords()
        records.size shouldBe 1
        records.single().entryId shouldBe 1L
        records.single().durationMs shouldBe 20_000L
    }

    // --- baseline ---------------------------------------------------------

    @Test
    fun `baseline is captured once even when entering the reader`() {
        val tracker = tracker()
        tracker.onReaderEntered(ReadingModule.COMIC, entryId = 1L, chapterId = 10L)
        fakeNow += 10_000
        tracker.onReaderLeft()

        // The capture runs on the tracker's own IO scope, so wait for it instead of racing it.
        baselines.awaitCalls(minimum = 1)
        // Give a would-be second capture a chance to land before asserting "exactly once".
        Thread.sleep(50)
        baselines.calls.get() shouldBe 1
    }

    @Test
    fun `baseline capture happens on construction`() {
        tracker()
        // The capture is dispatched on an IO scope; give it a moment to run.
        baselines.awaitCalls(minimum = 1)
        baselines.calls.get() shouldBe 1
    }

    /**
     * baseline 的口径过滤由 `app` 层注入（`data` 不能依赖 `app`）：tracker 必须把排除来源集合
     * 传给仓库，仓库再据此经 chapters -> mangas.source 反查过滤。
     */
    @Test
    fun `baseline capture receives the excluded comic sources`() {
        tracker()
        baselines.awaitCalls(minimum = 1)

        baselines.lastExcludedComicSourceIds shouldBe listOf(RemoteMangaSource.ID)
    }

    /**
     * P2-33：小说基线必须收到**隐藏空间**的小说 id，否则升级前就已隐藏的书的历史阅读时长
     * 会被永久固化进公开空间的累计时长（`INSERT OR IGNORE` 之后无法修正）。
     */
    @Test
    fun `baseline capture receives the hidden space novel ids`() {
        tracker(hiddenNovelIds = { setOf(41L, 7L) })
        baselines.awaitCalls(minimum = 1)

        baselines.lastExcludedNovelIds?.toSet() shouldBe setOf(41L, 7L)
    }

    @Test
    fun `without a hidden space the exclusion list is empty, keeping the old number`() {
        tracker()
        baselines.awaitCalls(minimum = 1)

        // 默认不传 = 与改造前完全一致（空集合 → 走未过滤查询）。
        baselines.lastExcludedNovelIds shouldBe emptyList()
    }

    @Test
    fun `an empty hidden space still captures with an empty exclusion`() {
        var invoked = 0
        tracker(hiddenNovelIds = {
            invoked++
            emptySet()
        })
        baselines.awaitCalls(minimum = 1)

        invoked shouldBe 1
        baselines.lastExcludedNovelIds shouldBe emptyList()
    }

    /**
     * 快照失败时**不能**写出一个「包含隐藏空间」的基线：那是一次性、不可修正的。
     * 捕获必须放弃本轮并把标志复位，让下次调用重试。
     */
    @Test
    fun `a failing hidden space snapshot aborts the capture instead of writing a wrong baseline`() {
        var calls = 0
        tracker(
            hiddenNovelIds = {
                calls++
                throw IllegalStateException("db not ready")
            },
        )

        // 让捕获协程跑过失败分支。
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline && calls == 0) {
            Thread.sleep(10)
        }
        Thread.sleep(100)

        calls shouldBe 1
        baselines.calls.get() shouldBe 0
    }

    // --- fakes ------------------------------------------------------------

    class FakeSessionRepository : ReadingSessionRepository {
        private val inserted = ConcurrentLinkedQueue<ReadingSessionRecord>()
        private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 8)

        fun clear() {
            inserted.clear()
        }

        /**
         * Polls for the fire-and-forget IO writes to land.
         *
         * Writes happen on the tracker's own IO scope, so tests must wait for them instead of
         * asserting immediately; [expectedCount] guards against returning before the last batch
         * of a multi-segment settle has arrived.
         */
        fun awaitRecords(expectedCount: Int = 1, timeoutMs: Long = 2_000): List<ReadingSessionRecord> {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && inserted.size < expectedCount) {
                Thread.sleep(10)
            }
            // Give a concurrent straggler a moment to land, then snapshot.
            Thread.sleep(20)
            return inserted.toList()
        }

        override suspend fun insertAll(sessions: List<ReadingSessionRecord>) {
            inserted.addAll(sessions)
            changes.tryEmit(Unit)
        }

        override suspend fun getDayTotals(
            module: ReadingModule?,
            excludedNovelIds: Set<Long>,
            excludedComicIds: Set<Long>,
        ): List<ReadingDay> = emptyList()

        override suspend fun getTotalDurationMs(module: ReadingModule?): Long = 0L

        override suspend fun getTotalChapters(
            module: ReadingModule?,
            excludedNovelIds: Set<Long>,
            excludedComicIds: Set<Long>,
        ): Int = 0

        override fun observeChanges(): Flow<Unit> = changes
    }

    class FakeBaselineRepository : ReadingBaselineRepository {
        val calls = AtomicInteger(0)

        @Volatile
        var lastExcludedComicSourceIds: List<Long>? = null

        @Volatile
        var lastExcludedNovelIds: List<Long>? = null

        fun clear() {
            calls.set(0)
            lastExcludedComicSourceIds = null
            lastExcludedNovelIds = null
        }

        fun awaitCalls(minimum: Int, timeoutMs: Long = 2_000) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && calls.get() < minimum) {
                Thread.sleep(10)
            }
        }

        override suspend fun ensureCaptured(
            capturedAt: Long,
            excludedComicSourceIds: List<Long>,
            excludedNovelIds: List<Long>,
        ): Boolean {
            lastExcludedComicSourceIds = excludedComicSourceIds
            lastExcludedNovelIds = excludedNovelIds
            calls.incrementAndGet()
            return true
        }

        override suspend fun getDurationMs(key: String): Long = 0L
    }
}
