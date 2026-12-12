package tachiyomi.data.migration

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * P0-3d: database corruption classification and quarantine.
 *
 * The audit's failure mode was an infinite crash loop, so the two things that must be right are:
 *  - a corrupt file is **isolated, never deleted** (the user's data stays recoverable), and
 *  - ordinary errors ("database is locked", full disk, permissions) are **not** treated as
 *    corruption, because renaming the database for those would destroy data for no reason.
 */
class DatabaseHealthTest {

    // --- Classification -------------------------------------------------------------------

    @Test
    fun `structural corruption messages are recognised`() {
        DatabaseHealth.classify("database disk image is malformed") shouldBe DatabaseHealth.Verdict.Corrupt
        DatabaseHealth.classify("file is not a database") shouldBe DatabaseHealth.Verdict.Corrupt
        DatabaseHealth.classify("malformed database schema (categories)") shouldBe
            DatabaseHealth.Verdict.Corrupt
        DatabaseHealth.classify("unsupported file format") shouldBe DatabaseHealth.Verdict.Corrupt
    }

    @Test
    fun `structural result codes are decisive`() {
        // Even with a vague message, SQLITE_CORRUPT / SQLITE_NOTADB mean structural damage.
        DatabaseHealth.classify("something odd", DatabaseHealth.SQLITE_CORRUPT) shouldBe
            DatabaseHealth.Verdict.Corrupt
        DatabaseHealth.classify(null, DatabaseHealth.SQLITE_NOTADB) shouldBe
            DatabaseHealth.Verdict.Corrupt
    }

    @Test
    fun `ordinary errors are never classified as corruption`() {
        val ordinary = listOf(
            "database is locked",
            "database is busy",
            "disk I/O error",
            "disk is full",
            "attempt to write a readonly database",
            "out of memory",
            "no such table: novels",
            "no such column: on_shelf",
            "UNIQUE constraint failed: mangas._id",
            "FOREIGN KEY constraint failed",
            "interrupted",
        )
        ordinary.forEach { message ->
            DatabaseHealth.classify(message) shouldBe DatabaseHealth.Verdict.NotCorrupt
        }
    }

    @Test
    fun `ordinary error wins over a corruption substring`() {
        // A message that mentions both must NOT be treated as corruption: the recoverable
        // condition is the one to act on.
        DatabaseHealth.classify("database is locked (file is not a database)") shouldBe
            DatabaseHealth.Verdict.NotCorrupt
    }

    @Test
    fun `unknown message is unknown and therefore not auto-quarantined`() {
        DatabaseHealth.classify("something entirely unexpected") shouldBe DatabaseHealth.Verdict.Unknown
        DatabaseHealth.classify(null) shouldBe DatabaseHealth.Verdict.Unknown
    }

    @Test
    fun `classification is case insensitive`() {
        DatabaseHealth.classify("DATABASE DISK IMAGE IS MALFORMED") shouldBe
            DatabaseHealth.Verdict.Corrupt
        DatabaseHealth.classify("Database Is Locked") shouldBe DatabaseHealth.Verdict.NotCorrupt
    }

    // --- Quarantine -----------------------------------------------------------------------

    @Test
    fun `corrupt database is moved aside with a timestamp, never deleted`(@TempDir dir: File) {
        val db = File(dir, "tachiyomi.db").apply { writeText("corrupt bytes") }

        val quarantined = DatabaseHealth.quarantine(db, timestamp = 0L)

        quarantined shouldNotBe null
        db.exists() shouldBe false
        quarantined!!.exists() shouldBe true
        quarantined.name.startsWith("tachiyomi.db.corrupt.") shouldBe true
        // The original bytes are preserved, not wiped.
        quarantined.readText() shouldBe "corrupt bytes"
    }

    @Test
    fun `quarantine name carries the formatted timestamp`(@TempDir dir: File) {
        val db = File(dir, "tachiyomi.db").apply { writeText("x") }
        val quarantined = DatabaseHealth.quarantine(db, timestamp = 1_700_000_000_000L)!!
        // Format is asserted structurally, not against a literal: the format uses the default
        // timezone, so a hardcoded string would make the test machine-dependent.
        Regex("""^tachiyomi\.db\.corrupt\.\d{8}-\d{6}$""").matches(quarantined.name) shouldBe true
        // It reflects the requested instant (in whatever zone the host is in).
        val expected = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
            .format(java.util.Date(1_700_000_000_000L))
        quarantined.name shouldBe "tachiyomi.db.corrupt.$expected"
    }

    @Test
    fun `a second quarantine in the same second does not overwrite the first`(@TempDir dir: File) {
        val db = File(dir, "tachiyomi.db").apply { writeText("first") }
        val first = DatabaseHealth.quarantine(db, timestamp = 0L)!!
        db.writeText("second")
        val second = DatabaseHealth.quarantine(db, timestamp = 0L)!!

        first shouldNotBe second
        first.readText() shouldBe "first"
        second.readText() shouldBe "second"
    }

    @Test
    fun `quarantining a missing file is a no-op`(@TempDir dir: File) {
        DatabaseHealth.quarantine(File(dir, "absent.db")) shouldBe null
    }

    @Test
    fun `wal and shm sidecars are quarantined too`(@TempDir dir: File) {
        val db = File(dir, "tachiyomi.db").apply { writeText("db") }
        File(dir, "tachiyomi.db-wal").writeText("wal")
        File(dir, "tachiyomi.db-shm").writeText("shm")
        File(dir, "unrelated.txt").writeText("keep")

        DatabaseHealth.sidecarFiles(db).map { it.name } shouldContainExactlyInAnyOrder
            listOf("tachiyomi.db-wal", "tachiyomi.db-shm")

        val moved = DatabaseHealth.quarantineAll(db, timestamp = 0L)
        moved.shouldNotBeEmpty()
        // A stale WAL must not survive: a freshly recreated database would replay it.
        File(dir, "tachiyomi.db-wal").exists() shouldBe false
        File(dir, "tachiyomi.db-shm").exists() shouldBe false
        // Unrelated files are untouched.
        File(dir, "unrelated.txt").exists() shouldBe true
    }

    @Test
    fun `no sidecars means nothing extra is moved`(@TempDir dir: File) {
        val db = File(dir, "tachiyomi.db").apply { writeText("db") }
        DatabaseHealth.sidecarFiles(db).shouldBeEmpty()
        DatabaseHealth.quarantineAll(db, timestamp = 0L).size shouldBe 1
    }
}
