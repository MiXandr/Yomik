package eu.kanade.tachiyomi

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.SqliteJournalMode
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.NovelBackupCreator
import eu.kanade.tachiyomi.data.backup.restore.restorers.NovelRestorer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.domain.novel.annotation.AnchorResolutionStatus
import tachiyomi.domain.novel.annotation.AnchorResolver
import tachiyomi.domain.novel.annotation.NovelAnnotationRepository
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReadingMarksDataVerificationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun schema24UpgradeAddsThreeMarkTablesAndForeignKeys(): Unit = runBlocking {
        val file = context.getDatabasePath("zz_marks_v24_to_v25.db")
        cleanup(file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            // 24.sqm only depends on the novels table for FK references.
            db.execSQL("CREATE TABLE novels(_id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL DEFAULT 'x')")
            db.execSQL("INSERT INTO novels(_id, title) VALUES (7, 'existing')")
            db.version = 24
        }
        val driver = openProductionDriver(file)
        try {
            assertEquals(Database.Schema.version, queryLong(driver, "PRAGMA user_version"))
            assertTrue(queryLong(driver, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='novel_highlights'") == 1L)
            assertTrue(queryLong(driver, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='novel_notes'") == 1L)
            assertTrue(queryLong(driver, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='novel_bookmarks'") == 1L)
            assertEquals("existing", queryString(driver, "SELECT title FROM novels WHERE _id = 7"))
            assertEquals("ok", queryString(driver, "PRAGMA integrity_check"))
            assertEquals(0L, queryRowCount(driver, "PRAGMA foreign_key_check"))
        } finally {
            driver.close()
        }
        cleanup(file)

        // Fresh install path creates all three tables at current schema too.
        val fresh = context.getDatabasePath("zz_marks_fresh.db")
        cleanup(fresh)
        val freshDriver = openProductionDriver(fresh)
        try {
            assertEquals(Database.Schema.version, queryLong(freshDriver, "PRAGMA user_version"))
            assertTrue(queryLong(freshDriver, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='novel_notes'") == 1L)
            assertEquals(0L, queryLong(freshDriver, "PRAGMA foreign_key_check"))
        } finally {
            freshDriver.close()
        }
        cleanup(fresh)
    }

    @Test
    fun repositoryPersistenceCouplingCascadeAndRestoreAreCorrect(): Unit = runBlocking {
        val novelRepo: NovelRepository = Injekt.get()
        val markRepo: NovelAnnotationRepository = Injekt.get()
        val database: Database = Injekt.get()
        val ts = System.currentTimeMillis()
        val path = "zz_marks_test_$ts/book.txt"
        val novel = fixtureNovel(ts, path)
        novelRepo.upsertNovel(novel, listOf(chapterFixture(0, path)))
        val novelId = novelRepo.getAllNovels().first { it.relativePath == path }.id

        val anchor = TextAnchorV1(
            chapterKey = "txt-b:0",
            chapterIndexHint = 0,
            startBlock = 0,
            startUtf16 = 0,
            endBlock = 0,
            endUtf16 = 4,
            quoteText = "银行行长",
            quoteLength = 4,
            quoteHash = "testhash",
        )
        try {
            val savedH = markRepo.saveHighlight(
                NovelHighlight(UUID.randomUUID().toString(), novelId, anchor, 0xFFFFE066.toInt(), ts, ts),
            )
            val n1 = NovelNoteMark(UUID.randomUUID().toString(), novelId, anchor, "第一条批注：银行", null, ts, ts)
            val n2 = NovelNoteMark(UUID.randomUUID().toString(), novelId, anchor, "第二条批注：行长", null, ts, ts + 1)
            markRepo.upsertNote(n1)
            markRepo.upsertNote(n2)
            assertEquals(2, database.novel_notesQueries.getByNovelId(novelId).awaitAsList().size)

            // Same range saved again updates colour rather than duplicating exact rows.
            val recolored = markRepo.saveHighlight(savedH.copy(colorArgb = 0xFF74C0FC.toInt()))
            assertEquals(0xFF74C0FC.toInt(), recolored.colorArgb)
            assertTrue(database.novel_highlightsQueries.getByNovelId(novelId).awaitAsList().size <= 2)

            // Deleting highlight coverage must NOT delete either note.
            markRepo.deleteHighlightsIntersecting(novelId, anchor)
            assertEquals(0, database.novel_highlightsQueries.getByNovelId(novelId).awaitAsList().size)
            assertEquals(2, database.novel_notesQueries.getByNovelId(novelId).awaitAsList().size)

            val bm1 = markRepo.upsertBookmark(
                NovelBookmarkMark("bm-${UUID.randomUUID()}", novelId, anchor, "书签A", "备注", ts, ts),
            )
            val bm2 = markRepo.upsertBookmark(
                NovelBookmarkMark("bm-${UUID.randomUUID()}", novelId, anchor, "书签A更新", "", ts + 1, ts + 1),
            )
            assertEquals(bm1.id, bm2.id)
            assertEquals(1, database.novel_bookmarksQueries.getByNovelId(novelId).awaitAsList().size)

            // Non-destructive idempotent restore merge.
            val bmBackup = NovelBookmarkMark("bm-import-fixed", novelId, anchor.copy(startUtf16 = 10), "导入书签", "", ts, ts)
            assertEquals(1, markRepo.restoreBookmarks(listOf(bmBackup)))
            assertEquals(0, markRepo.restoreBookmarks(listOf(bmBackup)))
            assertEquals(2, database.novel_bookmarksQueries.getByNovelId(novelId).awaitAsList().size)

            // Pure AnchorResolver refuses to paint when quote cannot be found.
            val missing = AnchorResolver.resolve(
                anchor.copy(quoteHash = "not-matching", quoteLength = 99),
                listOf(tachiyomi.domain.novel.annotation.AnchorBlock(0, "完全无关的新文本", emptyList(), true)),
            )
            assertEquals(AnchorResolutionStatus.ORPHANED, missing.status)
            assertTrue(missing.ranges.isEmpty())

            // Real backup creator/restorer round-trip (incl. repeated restore idempotency and option gate).
            val settingsOnly = NovelBackupCreator()(BackupOptions(libraryEntries = false, chapters = true, appSettings = true))
            assertTrue(settingsOnly.isEmpty())

            val exported = NovelBackupCreator()(BackupOptions(libraryEntries = true, chapters = true))
                .filter { it.relativePath == path }
            assertEquals(1, exported.size)
            assertEquals(2, exported.single().notes.size)
            assertEquals(2, exported.single().bookmarks.size)

            novelRepo.deleteNovel(novelId)
            assertEquals(0, database.novel_notesQueries.getByNovelId(novelId).awaitAsList().size)
            assertEquals(0, database.novel_bookmarksQueries.getByNovelId(novelId).awaitAsList().size)

            NovelRestorer()(exported, emptyMap())
            val restoredNovelId = novelRepo.getAllNovels().first { it.relativePath == path }.id
            val restoredNotes = database.novel_notesQueries.getByNovelId(restoredNovelId).awaitAsList()
            assertEquals(2, restoredNotes.size)
            assertEquals(2, database.novel_bookmarksQueries.getByNovelId(restoredNovelId).awaitAsList().size)

            // Add a local note created AFTER first restore; a second restore must not wipe it or duplicate rows.
            val localAfterRestore = NovelNoteMark(
                UUID.randomUUID().toString(), restoredNovelId, anchor, "本机恢复后新增批注", null, ts + 50, ts + 50,
            )
            markRepo.upsertNote(localAfterRestore)
            NovelRestorer()(exported, emptyMap())
            val afterSecondRestore = database.novel_notesQueries.getByNovelId(restoredNovelId).awaitAsList()
            assertEquals(3, afterSecondRestore.size)
            assertTrue(afterSecondRestore.any { it.note_text == "本机恢复后新增批注" })
        } finally {
            val cleanupId = novelRepo.getAllNovels().firstOrNull { it.relativePath == path }?.id
            if (cleanupId != null) novelRepo.deleteNovel(cleanupId)
        }
    }

    private fun fixtureNovel(ts: Long, path: String) = Novel(
        id = 0,
        title = "标注测试书",
        author = null,
        type = NovelType.SINGLE_FILE,
        format = NovelFormat.TXT,
        relativePath = path,
        coverPath = null,
        fileSize = 100,
        chapterCount = 1,
        dateAdded = ts,
        dateModified = ts,
        lastReadAt = ts,
        currentChapterPath = "$path#i/0",
        currentChapterPosition = 0.0,
        readingProgress = 0.0,
        favorite = false,
        readingStatus = ReadingStatus.READING,
        metadataStatus = MetadataStatus.PENDING,
        lastOpenedAt = ts,
        completedAt = null,
        totalReadingTime = 0L,
    )

    private fun chapterFixture(sort: Long, path: String) = NovelChapter(
        id = 0,
        novelId = 0,
        title = "第一章",
        volume = null,
        volumeIndex = null,
        relativePath = path,
        sortIndex = sort,
        sizeBytes = 100,
        lastModified = 1L,
        read = false,
        position = 0.0,
    )

    private fun openProductionDriver(file: File): AndroidxSqliteDriver = AndroidxSqliteDriver(
        driver = BundledSQLiteDriver(),
        databaseType = AndroidxSqliteDatabaseType.FileProvider { file.absolutePath },
        schema = Database.Schema,
        configuration = AndroidxSqliteConfiguration(
            isForeignKeyConstraintsEnabled = true,
            journalMode = SqliteJournalMode.WAL,
        ),
    )

    private suspend fun queryLong(driver: app.cash.sqldelight.db.SqlDriver, sql: String): Long =
        (driver.executeQuery(null, sql, { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getLong(0) ?: 0L else 0L)
        }, 0).await()) ?: 0L

    private suspend fun queryRowCount(driver: app.cash.sqldelight.db.SqlDriver, sql: String): Long =
        (driver.executeQuery(null, sql, { c ->
            var count = 0L
            while (c.next().value) count++
            app.cash.sqldelight.db.QueryResult.Value(count)
        }, 0).await()) ?: 0L

    private suspend fun queryString(driver: app.cash.sqldelight.db.SqlDriver, sql: String): String =
        (driver.executeQuery(null, sql, { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getString(0) ?: "" else "")
        }, 0).await()) ?: ""

    private fun cleanup(file: File) {
        file.delete()
        File(file.path + "-wal").delete()
        File(file.path + "-shm").delete()
    }
}
