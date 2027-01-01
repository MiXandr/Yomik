package eu.kanade.tachiyomi

import android.database.sqlite.SQLiteDatabase
import android.icu.text.BreakIterator
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.async.coroutines.await
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.SqliteJournalMode
import eu.kanade.tachiyomi.ui.novels.reader.NovelSelection
import eu.kanade.tachiyomi.ui.novels.reader.ThreeLevelSelectionLogic
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Database
import tachiyomi.domain.novel.annotation.DEFAULT_BOOKMARK_COLOR_ARGB
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import tachiyomi.domain.novel.annotation.NoteUnderlineResolver
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SelectionAndBookmarkUpgradeVerificationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun realAndroidIcuChineseEnglishWordSegmentationFeedsThreeLevelState() {
        val raw = "今天的天气非常晴朗。银行行长说 Hello world。"
        val it = BreakIterator.getWordInstance(Locale.getDefault())
        it.setText(raw)
        val list = ArrayList<Int>()
        var b = it.first()
        while (b != BreakIterator.DONE) {
            list.add(b)
            b = it.next()
        }
        val bounds = list.toIntArray()

        fun wordAt(charIdx: Int): NovelSelection =
            ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, charIdx, bounds)!!

        val todayA = wordAt(raw.indexOf('今'))
        val todayB = wordAt(raw.indexOf('天'))
        val wTodayA = raw.substring(todayA.startOffset, todayA.endOffset)
        val wTodayB = raw.substring(todayB.startOffset, todayB.endOffset)
        assertEquals(wTodayA, wTodayB)
        assertTrue("Expected multi-char Chinese word, got $wTodayA", wTodayA.length >= 2)

        val hello = wordAt(raw.indexOf('H'))
        assertEquals("Hello", raw.substring(hello.startOffset, hello.endOffset))
    }

    @Test
    fun schema25To26BookmarkColorMigrationPreservesOldRowsAndDefaults(): Unit = runBlocking {
        assertEquals(26L, Database.Schema.version)
        val file = context.getDatabasePath("zz_v25_v26_bookmark_color.db")
        cleanup(file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE novels(_id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL DEFAULT 'x')")
            db.execSQL(
                """CREATE TABLE novel_bookmarks(
                    id TEXT NOT NULL PRIMARY KEY,
                    novel_id INTEGER NOT NULL,
                    chapter_key TEXT NOT NULL,
                    content_ref TEXT,
                    chapter_index_hint INTEGER NOT NULL DEFAULT -1,
                    chapter_title_snapshot TEXT NOT NULL DEFAULT '',
                    start_block INTEGER NOT NULL,
                    start_utf16 INTEGER NOT NULL,
                    end_block INTEGER NOT NULL,
                    end_utf16 INTEGER NOT NULL,
                    quote_text TEXT NOT NULL DEFAULT '',
                    quote_tail TEXT NOT NULL DEFAULT '',
                    quote_length INTEGER NOT NULL DEFAULT 0,
                    quote_hash TEXT NOT NULL DEFAULT '',
                    context_before TEXT NOT NULL DEFAULT '',
                    context_after TEXT NOT NULL DEFAULT '',
                    start_element_id TEXT,
                    end_element_id TEXT,
                    fallback_fraction REAL NOT NULL DEFAULT 0,
                    source_size INTEGER NOT NULL DEFAULT 0,
                    source_mtime INTEGER NOT NULL DEFAULT 0,
                    anchor_version INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    remark TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY(novel_id) REFERENCES novels (_id) ON DELETE CASCADE
                )""".trimIndent(),
            )
            db.execSQL("INSERT INTO novels(_id, title) VALUES (9, 'keep')")
            db.execSQL(
                "INSERT INTO novel_bookmarks(id, novel_id, chapter_key, start_block, start_utf16, end_block, end_utf16, created_at, updated_at) " +
                    "VALUES ('old-bm', 9, 'txt-b:0', 0, 3, 0, 3, 100, 100)",
            )
            db.version = 25
        }
        val driver = AndroidxSqliteDriver(
            driver = BundledSQLiteDriver(),
            databaseType = AndroidxSqliteDatabaseType.FileProvider { file.absolutePath },
            schema = Database.Schema,
            configuration = AndroidxSqliteConfiguration(
                isForeignKeyConstraintsEnabled = true,
                journalMode = SqliteJournalMode.WAL,
            ),
        )
        try {
            assertEquals(Database.Schema.version, queryLong(driver, "PRAGMA user_version"))
            assertEquals("keep", queryString(driver, "SELECT title FROM novels WHERE _id = 9"))
            assertEquals(1L, queryLong(driver, "SELECT COUNT(*) FROM novel_bookmarks WHERE id = 'old-bm'"))
            assertEquals(
                DEFAULT_BOOKMARK_COLOR_ARGB.toLong(),
                queryLong(driver, "SELECT color_argb FROM novel_bookmarks WHERE id = 'old-bm'"),
            )
            assertEquals("ok", queryString(driver, "PRAGMA integrity_check"))
        } finally {
            driver.close()
        }
        cleanup(file)

        // 纯 JVM 解析器在 Android 上也可直接跑，抽样验证四种全局样式覆盖规则
        val note = listOf(NoteUnderlineResolver.NoteSpan(2, 4, 0xFF00FF00.toInt()))
        for (gs in listOf(NovelUnderlineStyle.SINGLE, NovelUnderlineStyle.DOUBLE, NovelUnderlineStyle.DASHED, NovelUnderlineStyle.DOUBLE_DASHED)) {
            val segs = NoteUnderlineResolver.splitRunUnderline(0, 6, gs, 0xFF111111.toInt(), note)
            val noteSeg = segs.first { it.startUtf16 == 2 }
            assertEquals(gs, noteSeg.style)
            assertEquals(0xFF00FF00.toInt(), noteSeg.colorArgb)
        }
    }

    private suspend fun queryLong(driver: app.cash.sqldelight.db.SqlDriver, sql: String): Long =
        (driver.executeQuery(null, sql, { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getLong(0) ?: 0L else 0L)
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
