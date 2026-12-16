package eu.kanade.tachiyomi.data.stats

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord
import tachiyomi.domain.stats.repository.ReadingBaselineRepository
import tachiyomi.domain.stats.repository.ReadingSessionRepository
import tachiyomi.domain.stats.service.ReadingSessionSplitter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock

/**
 * Records **active foreground** reading time only.
 *
 * The tracker is a process-wide singleton (registered in `AppModule`). It keeps at most one open
 * interval describing "a reader has been in the foreground since [Interval.startedAt]" and turns
 * it into stored session rows every time the interval is settled.
 *
 * Rules implemented here (contract §2.1):
 *  1. Only foreground time counts: the interval starts in [onReaderEntered] and is settled by
 *     [onReaderLeft] / [flush].
 *  2. A single *settled* interval is capped at 5 minutes, so a frozen process or a missed lifecycle
 *     event can never fabricate hours of reading. The heartbeat below keeps a genuinely long
 *     reading session under that cap instead of losing its tail.
 *  3. Intervals that cross local midnight are split into one row per day.
 *  4. `durationMs <= 0` and `< 1s` segments are discarded.
 *  5. Settling is idempotent: the open interval is cleared (atomically) before the rows are handed
 *     to the repository, so a double settle cannot double count.
 *  6. Switching chapters settles the previous segment before opening the next one, so nothing is
 *     lost or counted twice.
 *  7. Timestamps are never used to infer duration beyond the measured delta.
 *  8. **Source flavour**: intervals for a source excluded by [ComicReadingStatsScope] (the PC /
 *     YACReader remote manga source) are never opened, so they never produce session rows and
 *     never contribute chapter completions. The parameter is optional and defaults to
 *     "not excluded", so novel reading and every other source keep their previous behaviour.
 *  9. **Heartbeat**: while an interval is open, a periodic tick closes the current segment and
 *     immediately reopens a continuation, so a continuous session longer than
 *     [ReadingSessionSplitter.MAX_INTERVAL_MS] is stored in full instead of being truncated by the
 *     cap at settle time. The cap stays as the guard for "the tracker was frozen / the device
 *     slept and no tick could run".
 *
 * Writes are fire-and-forget on an internal single-threaded scope: statistics must never block or
 * break the reader, and [onReaderLeft] / [flush] are called from lifecycle callbacks that cannot
 * suspend. The single thread also guarantees that the one-shot baseline capture (dispatched from
 * [init], before any interval can be settled) is **completely finished** before the first session
 * row is written, closing the race where the legacy counters could be sampled after reading had
 * already started.
 *
 * A heartbeat tick that had to be dropped is treated as a plausible freeze and does **not** invent
 * the missing time: a tick that observes a gap much larger than the heartbeat period stores only
 * the segment that was actually being measured (bounded by the period, and by
 * [ReadingSessionSplitter.MAX_INTERVAL_MS] as the last-resort guard) and reopens
 * from `now`. This is what keeps Doze / main-thread starvation from turning a 20 minute freeze into
 * recorded reading time.
 */
class ReadingTimeTracker(
    private val sessionRepository: ReadingSessionRepository,
    private val baselineRepository: ReadingBaselineRepository,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /**
     * Heartbeat period, or `0` to disable the heartbeat (used by tests that assert the raw
     * settle-time cap). Kept well below [ReadingSessionSplitter.MAX_INTERVAL_MS] so the tail lost
     * by a settle is bounded by this value instead of by the cap.
     */
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
    /**
     * Comic source ids whose reading must not enter the statistics (the PC / YACReader remote
     * source). Supplied by the `app` layer so `data`/`domain` never need to know concrete ids.
     */
    private val excludedComicSourceIds: Set<Long> = ComicReadingStatsScope.EXCLUDED_SOURCE_IDS,
    /**
     * P2-33: snapshot of the novels that belong to the novel hidden space **at capture time**.
     *
     * Injected as a suspend supplier rather than a set so the snapshot is taken inside the capture
     * coroutine, off the main thread, right before the baseline is read. The reading-time tracker is
     * constructed during app warm-up, which can run before the database is fully ready; taking the
     * snapshot lazily keeps that path unchanged.
     *
     * Null means "no hidden-space awareness" and reproduces the pre-P2-33 behaviour, so a caller
     * that cannot reach the category repository (tests, alternative entry points) still works.
     */
    private val hiddenNovelIds: (suspend () -> Set<Long>)? = null,
) {

    /** One continuous foreground interval for a single (module, entry, chapter). */
    private data class Interval(
        val module: ReadingModule,
        val entryId: Long,
        val chapterId: Long?,
        val startedAt: Long,
        /** Chapters completed while this interval was open. */
        val chaptersCompleted: Int = 0,
    )

    /**
     * Single-threaded: it both captures the one-shot baseline and writes session rows, and the two
     * must be strictly ordered (the baseline must be read before the first session is stored, and
     * a legacy `history.time_read` write must not slip in between). A FIFO single thread gives
     * that ordering for free and also serialises SQLite writes.
     */
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "reading-stats").apply { isDaemon = true }
    }

    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())

    private val open = AtomicReference<Interval?>(null)

    /** Heartbeat coroutine, created when an interval opens and cancelled whenever none is open. */
    private val heartbeat = AtomicReference<Job?>(null)

    /** Generation of the currently running heartbeat, so a stale loop can never tick a new interval. */
    private val heartbeatGeneration = AtomicLong(0)

    /**
     * Chapter completions that could not be stored yet, because the interval they belonged to was
     * dropped by the 1s debounce. They are attached to the next interval so a fast page turn still
     * credits exactly one completion instead of being lost or counted twice.
     */
    private val pendingChapters = AtomicInteger(0)

    /** Guards the one-shot baseline capture so concurrent callers read the legacy totals once. */
    private val baselineCaptured = AtomicReference(false)

    init {
        // Capture the legacy lifetime counters as early as possible: the start-up warm-up block in
        // AppModule instantiates this singleton, which is before any reader session is recorded.
        ensureBaseline()
    }

    /**
     * Reader entered the foreground (`ReaderActivity.onResume` / Compose visible).
     *
     * Re-entering the same target is a no-op, so an `onResume` after a short `onPause` (dialog,
     * rotation) does not split or lose the interval that is already running.
     *
     * @param sourceId source id of the opened comic (`mangas.source`), or `null` for novels and
     *   callers that cannot supply it. Sources excluded by [ComicReadingStatsScope] are ignored:
     *   reading them neither records time nor inflates the chapter counter.
     */
    fun onReaderEntered(module: ReadingModule, entryId: Long, chapterId: Long?, sourceId: Long? = null) {
        ensureBaseline()

        val current = open.get()
        if (current != null && current.module == module && current.entryId == entryId &&
            current.chapterId == chapterId
        ) {
            return
        }

        val now = clock()
        // A different target means the previous interval was never settled; settle it first.
        // Settling *before* the exclusion check is what stops an excluded source's chapter
        // completions from being credited to the next (allowed) interval.
        settle(now)

        if (excludedComicSourceIds.contains(sourceId)) {
            // Excluded source (PC / YACReader remote manga): deliberately no interval and no heartbeat,
            // so this reading produces neither time nor chapter rows.
            //
            // `pendingChapters` is intentionally NOT cleared here: it can only ever hold completions
            // from an *included* source (an excluded one never opens an interval, so
            // [onChapterCompleted] is a no-op for it). Dropping it would silently lose a legitimate
            // local completion that was just debounced.
            return
        }

        open.set(
            Interval(
                module = module,
                entryId = entryId,
                chapterId = chapterId,
                startedAt = now,
                chaptersCompleted = pendingChapters.getAndSet(0),
            ),
        )
        startHeartbeat()
    }

    /**
     * Reader left the foreground (`onPause` / `onStop` / `onCleared`). Settles immediately so
     * nothing is lost if the process is killed afterwards.
     */
    fun onReaderLeft() {
        settle(clock())
    }

    /**
     * The reader switched chapters.
     *
     * Settles the previous segment and opens a new one, carrying over completions that could not be
     * stored with the old segment so a chapter is never dropped nor counted twice.
     */
    fun onChapterChanged(entryId: Long, chapterId: Long?) {
        val current = open.get() ?: return
        if (current.entryId == entryId && current.chapterId == chapterId) return

        val now = clock()
        settle(now)

        open.set(
            Interval(
                module = current.module,
                entryId = entryId,
                chapterId = chapterId,
                startedAt = now,
                chaptersCompleted = pendingChapters.getAndSet(0),
            ),
        )
        startHeartbeat()
    }

    /**
     * A chapter really finished (unread -> read). Attributed to the currently open interval so it is
     * stored together with that interval's day.
     *
     * Ignored when no interval is open: a completion can only be credited to foreground reading
     * of an included source.
     */
    fun onChapterCompleted() {
        val current = open.get() ?: return
        open.compareAndSet(current, current.copy(chaptersCompleted = current.chaptersCompleted + 1))
    }

    /** Last-resort settle for process backgrounding (`ProcessLifecycleOwner` ON_STOP). */
    fun flush() {
        settle(clock())
    }

    /**
     * Clears the open interval and persists it.
     *
     * Idempotent by construction: the interval is removed before the (asynchronous) write happens,
     * so a second settle in the same turn finds nothing to store.
     */
    private fun settle(now: Long) {
        stopHeartbeat()

        val interval = open.getAndSet(null) ?: return

        persist(
            interval = interval,
            endedAt = now,
            chaptersCompleted = interval.chaptersCompleted,
        )
    }

    /**
     * Heartbeat tick: close the currently measured segment and immediately open its continuation.
     *
     * The swap is a CAS, so a concurrent [settle] either wins (and the tick finds nothing to do) or
     * loses (and its newly opened continuation is preserved). Either way the time is counted
     * exactly once.
     *
     * **Freeze detection.** A healthy tick arrives roughly one [heartbeatIntervalMs] after the
     * segment opened. A tick that arrives much later means the coroutine did not get scheduled —
     * the process was frozen, the device slept, or Doze deferred the timer. That gap is *not*
     * evidence of reading, so it must not be recorded (not even partially, and not merely capped to
     * 5 minutes, which would still invent a full five minutes of reading out of a freeze). Such a
     * tick therefore credits at most one heartbeat period — the last interval we can justify as
     * "the tracker was alive" — and reopens the segment from `now`, so no time is counted twice.
     *
     * The 5 minute cap in [ReadingSessionSplitter] remains as the last-resort guard for the paths
     * that settle without a tick ([onReaderLeft] / [flush]).
     */
    private fun heartbeatTick(now: Long) {
        runHeartbeatTick(now)
    }

    /**
     * The heartbeat body, callable without waiting for the scheduler.
     *
     * Exposed to the unit tests so the freeze/long-session semantics can be asserted deterministically
     * instead of by sleeping for real minutes. Production code only reaches it through
     * [heartbeatTick].
     */
    internal fun runHeartbeatTick(now: Long) {
        while (true) {
            val current = open.get() ?: return

            val measured = now - current.startedAt
            val frozen = measured > watchdogLimitMs()
            val creditedEnd = if (frozen) current.startedAt + heartbeatIntervalMs else now

            val next = Interval(
                module = current.module,
                entryId = current.entryId,
                chapterId = current.chapterId,
                startedAt = now,
                // A new segment never inherits the completions already handed to the closed one.
                chaptersCompleted = 0,
            )
            if (open.compareAndSet(current, next)) {
                if (frozen) {
                    logcat(LogPriority.WARN) {
                        "ReadingTimeTracker: heartbeat starved (${measured}ms > ${watchdogLimitMs()}ms), " +
                            "crediting only ${heartbeatIntervalMs}ms and restarting the segment"
                    }
                }
                persist(
                    interval = current,
                    endedAt = creditedEnd,
                    chaptersCompleted = current.chaptersCompleted,
                )
                return
            }
            // Lost the race against settle/entry; re-read and retry (or bail out if nothing is open).
        }
    }

    /** Converts one closed segment into rows and hands them to the repository. */
    private fun persist(
        interval: Interval,
        endedAt: Long,
        chaptersCompleted: Int,
    ) {
        val records: List<ReadingSessionRecord> = ReadingSessionSplitter.split(
            module = interval.module,
            entryId = interval.entryId,
            chapterId = interval.chapterId,
            startedAt = interval.startedAt,
            endedAt = endedAt,
            chaptersCompleted = chaptersCompleted,
            timeZone = zone(),
        )

        if (records.isEmpty()) {
            // Debounce: the segment was too short to be meaningful, but keep the chapter count so a
            // fast page turn still credits the completion on the next interval.
            if (chaptersCompleted > 0) {
                pendingChapters.addAndGet(chaptersCompleted)
            }
            return
        }

        scope.launch {
            try {
                sessionRepository.insertAll(records)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    // --- 心跳 -------------------------------------------------------------

    /**
     * Starts the heartbeat loop for the currently open interval.
     *
     * A loop is bound to the interval it serves through its generation: when the interval is
     * settled or replaced, the generation advances and the old loop exits on its next iteration,
     * so a stale tick can never close a segment that belongs to a newer interval.
     */
    private fun startHeartbeat() {
        if (heartbeatIntervalMs <= 0L) return
        if (heartbeat.get() != null) return

        val generation = heartbeatGeneration.incrementAndGet()
        val job = scope.launch {
            while (isActive && heartbeatGeneration.get() == generation) {
                delay(heartbeatIntervalMs)
                if (heartbeatGeneration.get() != generation) return@launch
                heartbeatTick(clock())
            }
        }
        if (!heartbeat.compareAndSet(null, job)) {
            // Another start won the race; make sure the loser does not leak.
            job.cancel()
        }
    }

    /** Stops the heartbeat. Called from every settle path so nothing ticks in the background. */
    private fun stopHeartbeat() {
        heartbeatGeneration.incrementAndGet()
        heartbeat.getAndSet(null)?.cancel()
    }

    /**
     * Upper bound for a "healthy" heartbeat gap.
     *
     * A tick is expected after ~[heartbeatIntervalMs]; a late one is still fine up to this limit
     * (scheduler jitter, a busy main thread). Beyond it the gap is treated as a freeze, because
     * assuming "the user kept reading" would fabricate minutes of reading out of Doze/sleep.
     *
     * Chosen as `heartbeatIntervalMs * FREEZE_TOLERANCE` (3×): one missed tick (e.g. a long GC or a
     * slow page render) is tolerated, two consecutive misses start being suspicious. Clamped to
     * [ReadingSessionSplitter.MAX_INTERVAL_MS] so the tolerance can never exceed the guardrail that
     * bounds what a single settle may store.
     */
    private fun watchdogLimitMs(): Long {
        val tolerance = heartbeatIntervalMs * FREEZE_TOLERANCE
        return minOf(tolerance, ReadingSessionSplitter.MAX_INTERVAL_MS)
    }

    /**
     * Captures the pre-existing lifetime counters exactly once.
     *
     * Idempotent on two levels: this flag avoids repeated work in-process, and the repository's
     * `INSERT OR IGNORE` guarantees at most one row per key even across processes or restarts.
     *
     * The excluded comic sources and the hidden-space novel ids are passed down rather than
     * hardcoded in `data`, because the concrete ids live in this (`app`) module and `data` must not
     * depend on `app`.
     */
    private fun ensureBaseline() {
        if (!baselineCaptured.compareAndSet(false, true)) return

        val capturedAt = clock()
        val excluded = excludedComicSourceIds.toList()
        scope.launch {
            try {
                // P2-33: read the hidden-space membership here, immediately before the legacy totals,
                // so the baseline and the exclusion describe the same instant. A failure to read the
                // membership aborts the capture instead of writing a baseline that silently includes
                // the hidden space: the capture is retried on the next call, and a wrong baseline
                // would be permanent.
                val hiddenNovels = hiddenNovelIds?.invoke()?.toList().orEmpty()
                baselineRepository.ensureCaptured(capturedAt, excluded, hiddenNovels)
            } catch (e: Exception) {
                // Allow a later call to retry; the capture is cheap and one-shot on the DB side.
                baselineCaptured.set(false)
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    companion object {
        /**
         * Heartbeat period. Deliberately between 60s and the 5 minute cap: frequent enough that the
         * worst-case tail lost by a settle is ~1 minute instead of ~5, rare enough that a long
         * session writes a handful of rows rather than dozens.
         */
        const val DEFAULT_HEARTBEAT_INTERVAL_MS: Long = 60_000L

        /**
         * How many heartbeat periods a tick may be late before the gap is treated as a freeze.
         *
         * 3× tolerates one missed tick (long GC, slow render, brief main-thread block) while still
         * catching Doze/sleep: a 20 minute deferral is ~20 periods and is rejected outright.
         */
        const val FREEZE_TOLERANCE: Long = 3L
    }
}
