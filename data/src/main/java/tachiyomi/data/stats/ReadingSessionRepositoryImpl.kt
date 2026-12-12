package tachiyomi.data.stats

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.stats.model.ReadingSessionRecord
import tachiyomi.domain.stats.repository.ReadingSessionRepository

/**
 * SQLDelight-backed session log.
 *
 * Purely additive: it only touches `reading_sessions`, so existing tables are untouched. Writes
 * are grouped in a single transaction per call so a partially written interval can never be
 * observed by the aggregator.
 */
class ReadingSessionRepositoryImpl(
    private val database: Database,
) : ReadingSessionRepository {

    /**
     * Emits after every successful write so the dashboard can refresh itself.
     *
     * A replay of 1 lets a subscriber that registers right after a write still learn that
     * something changed; `extraBufferCapacity` keeps `tryEmit` non-suspending.
     */
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 8)

    override suspend fun insertAll(sessions: List<ReadingSessionRecord>) {
        if (sessions.isEmpty()) return

        try {
            database.transaction {
                sessions.forEach { session ->
                    database.reading_sessionsQueries.insertSession(
                        module = session.module.name,
                        entry_id = session.entryId,
                        chapter_id = session.chapterId,
                        started_at = session.startedAt,
                        ended_at = session.endedAt,
                        duration_ms = session.durationMs,
                        day = session.day,
                        chapters_completed = session.chaptersCompleted.toLong(),
                    )
                }
            }
        } catch (e: Exception) {
            // Statistics must never break reading; drop the batch and keep the app usable.
            logcat(LogPriority.ERROR, e)
            return
        }

        changes.tryEmit(Unit)
    }

    override suspend fun getDayTotals(
        module: ReadingModule?,
        excludedNovelIds: Set<Long>,
        excludedComicIds: Set<Long>,
    ): List<ReadingDay> {
        return try {
            // 隐藏空间排除：两个 id 集合分属小说/漫画命名空间，必须与 module 一同限定。
            // 传空集合时走原查询，行为与改造前完全一致。
            if (excludedNovelIds.isEmpty() && excludedComicIds.isEmpty()) {
                getDayTotalsUnfiltered(module).awaitAsList()
            } else if (module != null) {
                getDayTotalsExcluding(module, excludedNovelIds, excludedComicIds).awaitAsList()
            } else {
                // 合并视图：两侧分别按各自命名空间排除后按 day 合并（绝不用一个集合套两个模块，
                // 否则小说 id 会误伤同 id 的漫画会话）。
                val novelDays = getDayTotalsExcluding(ReadingModule.NOVEL, excludedNovelIds, excludedComicIds)
                    .awaitAsList()
                val comicDays = getDayTotalsExcluding(ReadingModule.COMIC, excludedNovelIds, excludedComicIds)
                    .awaitAsList()
                mergeByDay(novelDays, comicDays)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    /** 按 day 键合并两组日聚合（同一天时长与章节数相加），保持 day 升序。 */
    private fun mergeByDay(a: List<ReadingDay>, b: List<ReadingDay>): List<ReadingDay> {
        val merged = LinkedHashMap<Long, ReadingDay>(a.size + b.size)
        (a + b).forEach { entry ->
            val existing = merged[entry.day]
            merged[entry.day] = if (existing == null) {
                entry
            } else {
                ReadingDay(
                    day = entry.day,
                    durationMs = existing.durationMs + entry.durationMs,
                    chaptersCompleted = existing.chaptersCompleted + entry.chaptersCompleted,
                )
            }
        }
        return merged.values.sortedBy { it.day }
    }

    private fun getDayTotalsUnfiltered(module: ReadingModule?) = if (module == null) {
        database.reading_sessionsQueries.getDayTotals { day, totalDurationMs, totalChapters ->
            ReadingDay(day = day, durationMs = totalDurationMs, chaptersCompleted = totalChapters.toInt())
        }
    } else {
        database.reading_sessionsQueries.getDayTotalsByModule(module.name) { day, totalDurationMs, totalChapters ->
            ReadingDay(day = day, durationMs = totalDurationMs, chaptersCompleted = totalChapters.toInt())
        }
    }

    private fun getDayTotalsExcluding(
        module: ReadingModule,
        excludedNovelIds: Set<Long>,
        excludedComicIds: Set<Long>,
    ) = run {
        // 只按该模块自己的命名空间排除；集合为空时**不走排除语句**（`NOT IN ()` 在部分
        // SQLite 版本上语义不确定，避免依赖它）。
        val excluded = if (module == ReadingModule.NOVEL) excludedNovelIds else excludedComicIds
        if (excluded.isEmpty()) {
            database.reading_sessionsQueries.getDayTotalsByModule(module.name) { day, totalDurationMs, totalChapters ->
                ReadingDay(day = day, durationMs = totalDurationMs, chaptersCompleted = totalChapters.toInt())
            }
        } else {
            database.reading_sessionsQueries.getDayTotalsExcluding(
                module = module.name,
                excludedEntryIds = excluded.toList(),
                mapper = { day, totalDurationMs, totalChapters ->
                    ReadingDay(day = day, durationMs = totalDurationMs, chaptersCompleted = totalChapters.toInt())
                },
            )
        }
    }

    override suspend fun getTotalDurationMs(module: ReadingModule?): Long {
        return try {
            if (module == null) {
                database.reading_sessionsQueries.getTotalDuration().awaitAsOne()
            } else {
                database.reading_sessionsQueries.getTotalDurationByModule(module.name).awaitAsOne()
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            0L
        }
    }

    override suspend fun getTotalChapters(
        module: ReadingModule?,
        excludedNovelIds: Set<Long>,
        excludedComicIds: Set<Long>,
    ): Int {
        return try {
            val chapters = if (excludedNovelIds.isEmpty() && excludedComicIds.isEmpty()) {
                if (module == null) {
                    database.reading_sessionsQueries.getTotalChapters().awaitAsOne()
                } else {
                    database.reading_sessionsQueries.getTotalChaptersByModule(module.name).awaitAsOne()
                }
            } else {
                // 合并/单模块视图下两侧分别按各自命名空间排除后求和
                // （绝不用一个集合套两个模块，否则小说 id 会误伤同 id 的漫画会话）。
                val modules = if (module == null) listOf(ReadingModule.NOVEL, ReadingModule.COMIC) else listOf(module)
                modules.sumOf { m ->
                    val excluded = if (m == ReadingModule.NOVEL) excludedNovelIds else excludedComicIds
                    if (excluded.isEmpty()) {
                        database.reading_sessionsQueries.getTotalChaptersByModule(m.name).awaitAsOne()
                    } else {
                        database.reading_sessionsQueries.getTotalChaptersExcluding(
                            module = m.name,
                            excludedEntryIds = excluded.toList(),
                        ).awaitAsOne()
                    }
                }
            }
            chapters.toInt()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            0
        }
    }

    override fun observeChanges(): Flow<Unit> = changes.asSharedFlow()
}
