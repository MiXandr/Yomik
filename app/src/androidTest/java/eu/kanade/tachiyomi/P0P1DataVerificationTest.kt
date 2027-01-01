package eu.kanade.tachiyomi

import android.database.sqlite.SQLiteDatabase
import androidx.core.content.FileProvider
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.SqliteJournalMode
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.NovelBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.NovelRestorer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.sink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.data.migration.DatabaseMigrations
import tachiyomi.data.migration.DatabaseSchemaPreflight
import tachiyomi.domain.category.repository.CategoryRepository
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

@RunWith(AndroidJUnit4::class)
class P0P1DataVerificationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // =========================================================================
    // F01 + F02: real .tachibk file round-trip and chapter-level reading state
    // =========================================================================

    @Test
    fun f01F02_backupFileRoundTripRestoresChapterStateAndKeepsNewerChapters(): Unit = runBlocking {
        val repo: NovelRepository = Injekt.get()
        val database: Database = Injekt.get()
        val ts = System.currentTimeMillis()
        val relativePath = "zz_f01_f02_${ts}/single.txt"
        val localState = Novel(
            id = 0,
            title = "F02测试书",
            author = null,
            type = NovelType.SINGLE_FILE,
            format = NovelFormat.TXT,
            relativePath = relativePath,
            coverPath = null,
            fileSize = 1024,
            chapterCount = 2,
            dateAdded = ts,
            dateModified = ts,
            lastReadAt = ts,
            currentChapterPath = "$relativePath#i/0",
            currentChapterPosition = 0.42,
            readingProgress = 0.5,
            favorite = false,
            readingStatus = ReadingStatus.READING,
            metadataStatus = MetadataStatus.PENDING,
            lastOpenedAt = ts,
            completedAt = null,
            totalReadingTime = 123_000L,
        )
        val chapters = listOf(
            chapterFixture(0, relativePath, "第一章"),
            chapterFixture(1, relativePath, "第二章"),
        )
        repo.upsertNovel(localState, chapters)
        val novelId = repo.getAllNovels().first { it.relativePath == relativePath }.id
        repo.restoreReadingState(
            novelId = novelId,
            author = null,
            favorite = false,
            readingStatus = ReadingStatus.READING,
            lastReadAt = ts,
            currentChapterPath = "$relativePath#i/0",
            currentChapterPosition = 0.42,
            readingProgress = 0.5,
            lastOpenedAt = ts,
            completedAt = null,
            totalReadingTime = 123_000L,
            onShelf = true,
            hidden = false,
        )
        repo.updateChapterReadState(novelId, relativePath, read = true, position = 0.42, sortIndex = 0)
        repo.updateChapterReadState(novelId, relativePath, read = true, position = 0.77, sortIndex = 1)

        val backupFile = File(context.cacheDir, "zz_f01_test_$ts.tachibk")
        try {
            // 1. Export real chapter state via production NovelBackupCreator.
            val exported = NovelBackupCreator()(BackupOptions(chapters = true))
                .filter { it.relativePath == relativePath }
            assertEquals(1, exported.size)
            assertTrue(exported.single().chapters.size == 2)

            // 2. Write a real gzip .tachibk file via production BackupWriter.
            val parser: ProtoBuf = Injekt.get()
            backupFile.outputStream().sink().gzip().buffer().use { sink ->
                val writer = BackupWriter(sink, parser)
                writer.writeMetadata(
                    Backup(
                        backupManga = emptyList(),
                        backupCategories = emptyList(),
                        backupSources = emptyList(),
                        backupPreferences = emptyList(),
                        backupSourcePreferences = emptyList(),
                        backupNovels = exported,
                        backupReadingSessions = emptyList(),
                    ),
                )
            }
            assertTrue("Backup file must exist and be non-empty", backupFile.exists() && backupFile.length() > 0)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", backupFile)

            // 3. Validator and decoder accept the app's own file and find chapter state.
            BackupFileValidator(context).validate(uri)
            val decoded = eu.kanade.tachiyomi.data.backup.BackupDecoder(context).decodeMetadata(uri).backup
            assertEquals(2, decoded.backupNovels.single().chapters.size)

            // 4. Mutate: reset progress and simulate a post-backup local chapter.
            repo.resetReadingProgress(novelId)
            repo.upsertNovel(
                localState,
                chapters + chapterFixture(2, relativePath, "备份后新增的第三章"),
            )

            // 5. Restore from the .tachibk via production BackupRestorer.
            BackupRestorer(context, BackupNotifier(context), isSync = true).restore(
                uri = uri,
                options = RestoreOptions(
                    libraryEntries = true,
                    categories = false,
                    appSettings = false,
                    sourceSettings = false,
                ),
            )

            val restoredNovel = repo.getAllNovels().single { it.relativePath == relativePath }
            val restoredChapters = database.novel_chaptersQueries
                .getChaptersByNovelId(restoredNovel.id, tachiyomi.data.novel.NovelMapper::mapChapter)
                .awaitAsList()
            assertEquals(3, restoredChapters.size)
            val ch0 = restoredChapters.first { it.title == "第一章" }
            val ch1 = restoredChapters.first { it.title == "第二章" }
            val ch2 = restoredChapters.first { it.title == "备份后新增的第三章" }
            assertTrue(ch0.read)
            assertTrue(kotlin.math.abs(ch0.position - 0.42) < 1e-6)
            assertTrue(ch1.read)
            assertTrue(kotlin.math.abs(ch1.position - 0.77) < 1e-6)
            assertFalse("Local chapter added after backup must not be deleted by old backup", ch2.id == 0L)
            assertTrue(ch2.title == "备份后新增的第三章")
            assertEquals(ReadingStatus.READING, restoredNovel.readingStatus)
            assertTrue(kotlin.math.abs(restoredNovel.readingProgress - exported.single().readingProgress) < 1e-6)

            // 6. Repeat restore: chapter ids and row count must not change.
            val idsBefore = restoredChapters.associate { it.title to it.id }
            NovelRestorer()(decoded.backupNovels, emptyMap())
            val again = database.novel_chaptersQueries
                .getChaptersByNovelId(restoredNovel.id, tachiyomi.data.novel.NovelMapper::mapChapter)
                .awaitAsList()
            assertEquals(3, again.size)
            assertEquals(idsBefore, again.associate { it.title to it.id })

            // 7. Invalid file is rejected by the validator (UI shows invalid backup error).
            val invalidFile = File(context.cacheDir, "zz_invalid_$ts.tachibk")
            invalidFile.writeBytes(ByteArray(128) { 0x5A })
            try {
                BackupFileValidator(context).validate(
                    FileProvider.getUriForFile(context, "${context.packageName}.provider", invalidFile),
                )
                fail("Invalid file must not pass BackupFileValidator")
            } catch (_: Exception) {
                // expected
            } finally {
                invalidFile.delete()
            }
        } finally {
            repo.deleteNovel(novelId)
            assertTrue(repo.getAllNovels().none { it.relativePath == relativePath })
            assertTrue(repo.getChaptersAsFlow(novelId).first().isEmpty())
            backupFile.delete()
        }
    }

    // =========================================================================
    // F04: historical schemas and interrupted migrations on real SQLite files
    // =========================================================================

    @Test
    fun f04_realHistoricalCopiesUpgradeWithoutDataLoss(): Unit = runBlocking {
        val fixtureDir = File(context.filesDir, "f04-fixtures")
        for (name in listOf("v17.db", "v19.db", "v22.db")) {
            val src = File(fixtureDir, name)
            assertTrue("Missing pushed historical fixture $src", src.isFile)

            val before = countsAndUserVersion(src)
            val target = context.getDatabasePath("zz_f04_$name")
            target.parentFile?.mkdirs()
            target.delete()
            src.copyTo(target, overwrite = true)
            val backupDir = File(context.filesDir, "zz_f04_preflight_backups")
            val preflight = DatabaseSchemaPreflight.repairIfNeeded(
                databaseFile = target,
                targetVersion = Database.Schema.version,
                backupDirectory = backupDir,
            )
            assertNullOrNullError(preflight.error)
            assertNotNull("Pre-migration backup must be created for v${before.first}", preflight.backupFile)
            assertTrue(preflight.backupFile!!.isFile && preflight.backupFile!!.length() > 0)

            val driver = openProductionDriver(target)
            try {
                val versionAfter = queryLong(driver, "PRAGMA user_version")
                assertEquals("Historical $name must reach current schema", Database.Schema.version, versionAfter)
                assertEquals("ok", queryString(driver, "PRAGMA integrity_check"))
                val after = tableCounts(driver)
                assertEquals("mangas rows changed for $name", before.second["mangas"], after["mangas"])
                assertEquals("novels rows changed for $name", before.second["novels"], after["novels"])
                assertEquals("chapters rows changed for $name", before.second["chapters"], after["chapters"])
                assertEquals(
                    "novel_chapters rows changed for $name",
                    before.second["novel_chapters"],
                    after["novel_chapters"],
                )
                assertTrue(objectExists(driver, "trigger", "system_category_rename_trigger"))
                assertTrue(viewSql(driver, "libraryView").contains("hidden"))
                assertTrue(viewSql(driver, "updatesView").contains("hidden"))
            } finally {
                driver.close()
            }
            cleanupDbFiles(target)
            preflight.backupFile?.delete()
        }
    }

    @Test
    fun f04_cleanSchema14And15MigrateThroughDriver(): Unit = runBlocking {
        // Clean user_version=14: 14.sqm creates novels tables and runs first.
        val v14File = context.getDatabasePath("zz_clean14.db")
        createMinimalPre14Base(v14File)
        migrateWithPreflightAndDriver(v14File)
        assertEquals(Database.Schema.version, readUserVersionOnDisk(v14File))

        // Clean user_version=15: novels tables already exist (14.sqm applied), 15.sqm runs next.
        val v15File = context.getDatabasePath("zz_clean15.db")
        createMinimalSchema15(v15File)
        migrateWithPreflightAndDriver(v15File)
        assertEquals(Database.Schema.version, readUserVersionOnDisk(v15File))

        // Simulated legacy non-transactional interruption mid-15.sqm:
        // all 11 ALTERs (including favorite / read columns) committed in autocommit before the
        // two CREATE INDEX statements, user_version still 15. Runs through real platform execSQL.
        val part15 = context.getDatabasePath("zz_partial15.db")
        createMinimalSchema15(part15)
        SQLiteDatabase.openDatabase(part15.absolutePath, null, 0).use { db ->
            DatabaseMigrations.schema15RepairSteps().flatMap { it.statements }.take(11)
                .forEach { db.execSQL(it) }
            db.version = 15
        }
        val vBefore = readUserVersionOnDisk(part15)
        assertEquals(15L, vBefore)
        val r15 = DatabaseSchemaPreflight.repairIfNeeded(part15, Database.Schema.version)
        assertEquals("Partial 15 repair must advance past 15 so SQLDelight skips 15.sqm", 16L, r15.versionAfter)
        assertEquals(Database.Schema.version, migrateOnlyDriver(part15))
        SQLiteDatabase.openDatabase(part15.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(1L, countRaw(db, "SELECT count(*) FROM novels WHERE title = '历史小说'"))
            assertEquals("ok", rawText(db, "PRAGMA integrity_check"))
            assertEquals(1L, countRaw(db, "SELECT count(*) FROM sqlite_master WHERE name = 'novels_favorite_index'"))
        }
        cleanupDbFiles(part15)
        cleanupDbFiles(v14File)
        cleanupDbFiles(v15File)
    }

    @Test
    fun f04_interruptedSchema18And19ConvergeWithTriggerAndViews(): Unit = runBlocking {
        // Interrupt 18.sqm after first ALTER (categories.kind added, user_version=18 means
        // 1..17.sqm finished and 18.sqm is next — verified against real user_version=17 DB).
        val part18 = context.getDatabasePath("zz_partial18.db")
        createMinimalSchema15(part18)
        SQLiteDatabase.openDatabase(part18.absolutePath, null, 0).use { db ->
            listOf(
                DatabaseMigrations.schema15RepairSteps(),
                DatabaseMigrations.schema16RepairSteps(),
                DatabaseMigrations.schema17RepairSteps(),
            ).forEach { steps -> executeStepsRaw(db, steps) }
            db.version = 18
            db.execSQL("ALTER TABLE categories ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")
        }
        val r18 = DatabaseSchemaPreflight.repairIfNeeded(part18, Database.Schema.version)
        assertEquals("18 must advance to 19 so SQLDelight skips 18.sqm", 19L, r18.versionAfter)
        assertEquals(Database.Schema.version, migrateOnlyDriver(part18))

        val check18 = SQLiteDatabase.openDatabase(part18.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        check18.use { db ->
            assertEquals(1L, countRaw(db, "SELECT count(*) FROM sqlite_master WHERE type='trigger' AND name='system_category_rename_trigger'"))
            assertEquals(2L, countRaw(db, "SELECT count(*) FROM categories WHERE _id IN (-10, -20)"))
            assertEquals("ok", rawText(db, "PRAGMA integrity_check"))
        }

        // Interrupt 19.sqm between hidden ALTER and view rebuild: user_version=18, views still old
        // (create a pre-19 libraryView without hidden filter so failure to rebuild is observable).
        val part19 = context.getDatabasePath("zz_partial19.db")
        createMinimalSchema15(part19)
        SQLiteDatabase.openDatabase(part19.absolutePath, null, 0).use { db ->
            listOf(
                DatabaseMigrations.schema15RepairSteps(),
                DatabaseMigrations.schema16RepairSteps(),
                DatabaseMigrations.schema17RepairSteps(),
                DatabaseMigrations.schema18RepairSteps(),
            ).forEach { steps -> executeStepsRaw(db, steps) }
            db.version = 19
            db.execSQL("CREATE VIEW libraryView AS SELECT _id FROM mangas")
            db.execSQL("ALTER TABLE mangas ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        }
        migrateWithPreflightAndDriver(part19)
        val check19 = SQLiteDatabase.openDatabase(part19.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        check19.use { db ->
            assertTrue(rawText(db, "SELECT sql FROM sqlite_master WHERE name='libraryView'").contains("hidden"))
            assertEquals("ok", rawText(db, "PRAGMA integrity_check"))
        }

        cleanupDbFiles(part18)
        cleanupDbFiles(part19)
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun chapterFixture(sort: Long, path: String, title: String) = NovelChapter(
        id = 0,
        novelId = 0,
        title = title,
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

    private suspend fun queryString(driver: app.cash.sqldelight.db.SqlDriver, sql: String): String =
        (driver.executeQuery(null, sql, { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getString(0) ?: "" else "")
        }, 0).await()) ?: ""

    private suspend fun tableCounts(driver: app.cash.sqldelight.db.SqlDriver): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        for (t in listOf("mangas", "novels", "chapters", "novel_chapters")) {
            map[t] = queryLong(driver, "SELECT count(*) FROM $t")
        }
        return map
    }

    private suspend fun objectExists(driver: app.cash.sqldelight.db.SqlDriver, type: String, name: String): Boolean =
        queryLong(driver, "SELECT count(*) FROM sqlite_master WHERE type = '$type' AND name = '$name'") > 0

    private suspend fun viewSql(driver: app.cash.sqldelight.db.SqlDriver, view: String): String =
        driver.executeQuery(null, "SELECT sql FROM sqlite_master WHERE name = '$view'", { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getString(0) ?: "" else "")
        }, 0).await()
        ?: ""

    private fun createMinimalPre14Base(file: File) {
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            execBaseTables(db, includeNovels = false)
            db.version = 14
        }
    }

    private fun createMinimalSchema15(file: File) {
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            execBaseTables(db, includeNovels = true)
            db.execSQL(
                "INSERT INTO novels(_id, title, type, format, relative_path, chapter_count, date_added) " +
                    "VALUES (1, '历史小说', 'SINGLE_FILE', 'TXT', 'history/book.txt', 2, 100)",
            )
            db.execSQL(
                "INSERT INTO novel_chapters(_id, novel_id, title, relative_path, sort_index, size_bytes, last_modified) " +
                    "VALUES (10, 1, '第一章', 'history/book.txt', 0, 100, 100)",
            )
            db.version = 15
        }
    }

    private fun execBaseTables(db: SQLiteDatabase, includeNovels: Boolean) {
        db.execSQL("CREATE TABLE categories(_id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, sort INTEGER NOT NULL, flags INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT INTO categories(_id, name, sort, flags) VALUES (1, '默认', 0, 0)")
        db.execSQL("CREATE TABLE mangas(_id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL, source INTEGER NOT NULL DEFAULT 0, favorite INTEGER NOT NULL DEFAULT 1, url TEXT NOT NULL DEFAULT '', thumbnail_url TEXT, cover_last_modified INTEGER NOT NULL DEFAULT 0, date_added INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT INTO mangas(_id, title) VALUES (1, '历史漫画')")
        db.execSQL("CREATE TABLE chapters(_id INTEGER NOT NULL PRIMARY KEY, manga_id INTEGER NOT NULL, name TEXT NOT NULL, url TEXT NOT NULL DEFAULT '', read INTEGER NOT NULL DEFAULT 0, bookmark INTEGER NOT NULL DEFAULT 0, last_page_read INTEGER NOT NULL DEFAULT 0, date_upload INTEGER NOT NULL DEFAULT 0, date_fetch INTEGER NOT NULL DEFAULT 0, scanlator TEXT)")
        db.execSQL("CREATE TABLE mangas_categories(_id INTEGER PRIMARY KEY, manga_id INTEGER NOT NULL, category_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE history(_id INTEGER PRIMARY KEY, chapter_id INTEGER NOT NULL, last_read INTEGER NOT NULL DEFAULT 0, time_read INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE excluded_scanlators(_id INTEGER PRIMARY KEY, manga_id INTEGER NOT NULL, scanlator TEXT NOT NULL)")
        db.execSQL("CREATE TABLE manga_sync(_id INTEGER PRIMARY KEY, manga_id INTEGER NOT NULL, sync_id INTEGER NOT NULL, remote_id INTEGER NOT NULL, remote_title TEXT)")
        db.execSQL("CREATE TABLE extension_store(_id INTEGER PRIMARY KEY, name TEXT)")
        if (includeNovels) {
            db.execSQL(
                "CREATE TABLE novels(_id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL, type TEXT NOT NULL, " +
                    "format TEXT NOT NULL, relative_path TEXT NOT NULL, chapter_count INTEGER NOT NULL DEFAULT 0, date_added INTEGER NOT NULL)",
            )
            db.execSQL("CREATE INDEX novels_relative_path_index ON novels(relative_path)")
            db.execSQL(
                "CREATE TABLE novel_chapters(_id INTEGER NOT NULL PRIMARY KEY, novel_id INTEGER NOT NULL, title TEXT NOT NULL, " +
                    "relative_path TEXT NOT NULL, sort_index INTEGER NOT NULL, size_bytes INTEGER NOT NULL, last_modified INTEGER NOT NULL, " +
                    "FOREIGN KEY(novel_id) REFERENCES novels (_id) ON DELETE CASCADE)",
            )
            db.execSQL("CREATE INDEX novel_chapters_novel_id_index ON novel_chapters(novel_id)")
            db.execSQL("CREATE INDEX novel_chapters_relative_path_index ON novel_chapters(relative_path)")
        }
    }

    private fun executeStepsRaw(db: SQLiteDatabase, steps: List<DatabaseMigrations.Step>) {
        steps.forEach { step -> step.statements.forEach { sql -> db.execSQL(sql) } }
    }

    private suspend fun migrateWithPreflightAndDriver(file: File) {
        DatabaseSchemaPreflight.repairIfNeeded(file, Database.Schema.version)
        val driver = openProductionDriver(file)
        try {
            queryLong(driver, "SELECT count(*) FROM sqlite_master")
        } finally {
            driver.close()
        }
        assertEquals(Database.Schema.version, readUserVersionOnDisk(file))
    }

    private suspend fun migrateOnlyDriver(file: File): Long {
        val driver = openProductionDriver(file)
        try {
            queryLong(driver, "SELECT count(*) FROM sqlite_master")
        } finally {
            driver.close()
        }
        return readUserVersionOnDisk(file)
    }

    private fun readUserVersionOnDisk(file: File): Long {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { return it.version.toLong() }
    }

    private fun countsAndUserVersion(file: File): Pair<Long, Map<String, Long>> {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            return db.version.toLong() to mapOf(
                "mangas" to countRaw(db, "SELECT count(*) FROM mangas"),
                "novels" to countRaw(db, "SELECT count(*) FROM novels"),
                "chapters" to countRaw(db, "SELECT count(*) FROM chapters"),
                "novel_chapters" to countRaw(db, "SELECT count(*) FROM novel_chapters"),
            )
        }
    }

    private fun scalarLong(file: File, sql: String): Long =
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        }

    private fun countRaw(db: SQLiteDatabase, sql: String): Long =
        db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    private fun rawText(db: SQLiteDatabase, sql: String): String =
        db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getString(0) ?: "" else "" }

    private fun cleanupDbFiles(file: File) {
        listOf("", "-wal", "-shm").forEach { suffix -> File(file.absolutePath + suffix).delete() }
    }

    private fun assertNullOrNullError(error: String?) {
        if (error != null) fail("Unexpected preflight error: $error")
    }

}
