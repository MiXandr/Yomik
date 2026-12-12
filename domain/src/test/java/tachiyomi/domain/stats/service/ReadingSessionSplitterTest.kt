package tachiyomi.domain.stats.service

import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.stats.model.ReadingModule

/**
 * 会话区间拆分纯逻辑测试（不依赖 Android）：5 分钟上限 / 跨本地午夜拆分 / 防抖丢弃 / 幂等语义。
 *
 * 覆盖契约 §2.1。
 */
@Execution(ExecutionMode.CONCURRENT)
class ReadingSessionSplitterTest {

    /** UTC+8, no DST: deterministic local midnight at 16:00 UTC of the previous day. */
    private val zone = TimeZone.of("Asia/Shanghai")

    private fun millis(isoLocal: String): Long =
        LocalDateTime.parse(isoLocal).toInstant(zone).toEpochMilliseconds()

    private fun split(
        startedAt: Long,
        endedAt: Long,
        chapters: Int = 0,
        chapterId: Long? = 1L,
    ) = ReadingSessionSplitter.split(
        module = ReadingModule.COMIC,
        entryId = 42L,
        chapterId = chapterId,
        startedAt = startedAt,
        endedAt = endedAt,
        chaptersCompleted = chapters,
        timeZone = zone,
    )

    @Test
    fun `short interval produces exactly one record with the measured duration`() {
        val start = millis("2026-11-02T10:00:00")
        val records = split(start, start + 30_000)

        records.size shouldBe 1
        records.single().durationMs shouldBe 30_000
        records.single().day shouldBe 20261102L
        records.single().startedAt shouldBe start
        records.single().endedAt shouldBe start + 30_000
        records.single().module shouldBe ReadingModule.COMIC
        records.single().entryId shouldBe 42L
        records.single().chapterId shouldBe 1L
    }

    @Test
    fun `interval longer than 5 minutes is capped`() {
        val start = millis("2026-11-02T10:00:00")
        val records = split(start, start + 60 * 60 * 1000)

        records.size shouldBe 1
        records.single().durationMs shouldBe ReadingSessionSplitter.MAX_INTERVAL_MS
        records.single().endedAt - records.single().startedAt shouldBe ReadingSessionSplitter.MAX_INTERVAL_MS
    }

    @Test
    fun `sub-second interval is discarded`() {
        val start = millis("2026-11-02T10:00:00")
        split(start, start + 999).size shouldBe 0
        split(start, start).size shouldBe 0
        split(start, start - 1_000).size shouldBe 0
    }

    @Test
    fun `interval spanning local midnight is split into one record per day`() {
        // 23:57 -> 00:01 next day (4 minutes) crosses local midnight at 00:00.
        // Kept under the 5 minute cap so the split itself is what is being asserted here.
        val start = millis("2026-11-02T23:57:00")
        val end = millis("2026-11-03T00:01:00")
        val records = split(start, end)

        records.size shouldBe 2
        records[0].day shouldBe 20261102L
        records[0].durationMs shouldBe 3 * 60 * 1000 // 23:57 -> 24:00
        records[1].day shouldBe 20261103L
        records[1].durationMs shouldBe 1 * 60 * 1000 // 00:00 -> 00:01
        records.sumOf { it.durationMs } shouldBe end - start
        // No record may span two days.
        records.forEach { record ->
            ReadingSessionSplitter.dayKeyOf(record.startedAt, zone) shouldBe record.day
        }
    }

    @Test
    fun `interval ending exactly at midnight yields a single record`() {
        // The 5 minute cap lands exactly on local midnight: only the first day has any duration,
        // and the zero-length remainder must not become an empty second record.
        val start = millis("2026-11-02T23:55:00")
        val end = millis("2026-11-03T00:03:00")
        val records = split(start, end)

        records.size shouldBe 1
        records.single().day shouldBe 20261102L
        records.single().durationMs shouldBe ReadingSessionSplitter.MAX_INTERVAL_MS
        records.single().endedAt shouldBe millis("2026-11-03T00:00:00")
    }

    @Test
    fun `midnight split never exceeds the 5 minute cap in total`() {
        // 6 minutes measured across midnight: capped to 5 minutes total, split at midnight.
        val start = millis("2026-11-02T23:58:00")
        val end = millis("2026-11-03T00:04:00")
        val records = split(start, end)

        records.sumOf { it.durationMs } shouldBe ReadingSessionSplitter.MAX_INTERVAL_MS
        records.size shouldBe 2
        records[0].day shouldBe 20261102L
        records[0].durationMs shouldBe 2 * 60 * 1000 // 23:58 -> 24:00
        records[1].day shouldBe 20261103L
        records[1].durationMs shouldBe 3 * 60 * 1000 // capped at 00:03
    }

    @Test
    fun `chapters completed are attributed once to the first surviving segment`() {
        val start = millis("2026-11-02T23:59:30")
        val end = millis("2026-11-03T00:00:30")
        val records = split(start, end, chapters = 2)

        records.size shouldBe 2
        records.sumOf { it.chaptersCompleted } shouldBe 2
        records[0].chaptersCompleted shouldBe 2
        records[1].chaptersCompleted shouldBe 0
    }

    @Test
    fun `day key follows the local time zone not UTC`() {
        // 00:30 local (UTC+8) is still the previous day in UTC; the local day must win.
        val start = millis("2026-11-02T00:30:00")
        val records = split(start, start + 10_000)

        records.single().day shouldBe 20261102L
        ReadingSessionSplitter.dayKeyOf(start, TimeZone.UTC) shouldBe 20261101L
    }

    @Test
    fun `record keeps null chapter id for chapterless readers`() {
        val start = millis("2026-11-02T10:00:00")
        val records = ReadingSessionSplitter.split(
            module = ReadingModule.NOVEL,
            entryId = 7L,
            chapterId = null,
            startedAt = start,
            endedAt = start + 10_000,
            chaptersCompleted = 0,
            timeZone = zone,
        )

        records.single().chapterId shouldBe null
        records.single().module shouldBe ReadingModule.NOVEL
    }

    @Test
    fun `splitting is deterministic so a double settle cannot drift`() {
        val start = millis("2026-11-02T23:55:00")
        val end = millis("2026-11-03T00:03:00")

        split(start, end, chapters = 1) shouldBe split(start, end, chapters = 1)
    }
}
