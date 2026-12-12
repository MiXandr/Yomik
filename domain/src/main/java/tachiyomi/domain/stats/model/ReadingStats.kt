package tachiyomi.domain.stats.model

/**
 * Which reader a reading record belongs to. Comic and novel stats are always kept separate
 * (never mixed into one bucket) and only combined on explicit request.
 */
enum class ReadingModule {
    COMIC,
    NOVEL,
}

/**
 * One recorded active-reading interval.
 *
 * Invariants enforced by the recorder (see `ReadingTimeTracker`):
 *  - [durationMs] is **active** time only; the recorder is stopped when the reader leaves the
 *    foreground, so background/screen-off time is never counted;
 *  - an interval never spans local midnight (it is split before being stored), therefore
 *    [day] always identifies exactly one local day;
 *  - [chaptersCompleted] counts chapters that transitioned unread -> read during this interval,
 *    so re-opening the same chapter never increases the day's chapter count.
 */
data class ReadingSessionRecord(
    val module: ReadingModule,
    val entryId: Long,
    val chapterId: Long?,
    val startedAt: Long,
    val endedAt: Long,
    val durationMs: Long,
    /** Local-day key, `yyyyMMdd` (e.g. 20261102), device time zone. */
    val day: Long,
    val chaptersCompleted: Int,
)

/** Aggregated active reading within a single local day. */
data class ReadingDay(
    val day: Long,
    val durationMs: Long,
    val chaptersCompleted: Int,
)

/**
 * Everything the dashboard needs from the reading-session log.
 *
 * ## 口径（本轮修正后必须保持）
 *
 * 所有按天分桶的数字（[todayMs] / [weekMs] / [monthMs] / 连续天数 / 图表）与
 * [recordedTotalMs] **全部来自同一份会话日志**（`reading_sessions`），
 * 因此它们之间的加减关系必然成立：
 *
 * ```
 * recordedTotalMs >= todayMs   （今天一定包含在累计里）
 * recordedTotalMs >= weekMs    （本周一定包含在今天/本周其它天里）
 * recordedTotalMs >= monthMs
 * ```
 *
 * [totalMs] 在 [recordedTotalMs] 之上再加 [legacyBaselineMs]（升级前就已存在、
 * 无法按天还原的历史时长）。它只影响 lifetime 总量，**绝不**加进今天/本周/本月 ——
 * 否则"今日"会凭空多出一段不属于今天的时长。
 *
 * 这就是"今日与累计不一致"的修复要点：两个数字现在出自**同一套时钟**，
 * 累计 = 同一日志的总和 + 明确标注的历史余量，而不是各自取不同数据源。
 */
data class ReadingStats(
    val todayMs: Long = 0,
    val weekMs: Long = 0,
    val monthMs: Long = 0,
    val totalMs: Long = 0,
    val todayChapters: Int = 0,
    /** Chapters completed on the days covered by [todayMs]..[totalMs]; recorded-only. */
    val totalChapters: Int = 0,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    /** Oldest -> newest, exactly 7 entries, zero-filled. */
    val last7Days: List<ReadingDay> = emptyList(),
    /** Oldest -> newest, exactly 30 entries, zero-filled. */
    val last30Days: List<ReadingDay> = emptyList(),
    val comicTodayMs: Long = 0,
    val novelTodayMs: Long = 0,
    /** Lifetime per module: legacy baseline (if any) + recorded sessions. */
    val comicTotalMs: Long = 0,
    val novelTotalMs: Long = 0,
    val comicTotalChapters: Int = 0,
    val novelTotalChapters: Int = 0,
    /** Oldest recorded day key, or null when nothing has been recorded yet. */
    val firstRecordedDay: Long? = null,
    /** True when lifetime totals contain a pre-existing (pre-recording) baseline. */
    val includesBaseline: Boolean = false,
    /**
     * 会话日志本身的累计时长（**不含**历史基线）。
     *
     * 它与 [todayMs] / [weekMs] / [monthMs] 同源，因此满足
     * `recordedTotalMs >= todayMs`。把它单独暴露出来，是为了让 UI 能诚实地说明
     * "累计里有多少是本次改造后真实记录到的、有多少是历史余量"，
     * 而不是把两者混成一个无法解释的数字。
     */
    val recordedTotalMs: Long = 0,
    /**
     * 升级前就已存在的历史累计时长（`history.time_read` / `novels.total_reading_time`
     * 的一次性快照）。无法按天还原，因此只计入 lifetime。
     */
    val legacyBaselineMs: Long = 0,
) {
    val hasAnyRecord: Boolean get() = totalMs > 0 || totalChapters > 0
}

/** A day only counts toward streaks when it has at least this much active reading. */
const val READING_DAY_MIN_DURATION_MS: Long = 60_000L
