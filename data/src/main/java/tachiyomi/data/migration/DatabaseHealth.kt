package tachiyomi.data.migration

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P0-3d: distinguishes a **corrupt** database from an ordinary SQLite failure.
 *
 * ## Why this matters
 *
 * The audit found no corruption handling at all: a corrupt `tachiyomi.db` threw from driver
 * construction, which surfaced as a crash, and the crash handler's "restart" button re-opened the
 * same file — an infinite crash loop whose only escape was clearing app data (losing the library).
 *
 * But treating *every* `SQLiteException` as corruption would be worse: "database is locked",
 * "disk I/O error", "attempt to write a readonly database" and a full disk are all recoverable or
 * environmental, and silently renaming the database for those would destroy user data for no reason.
 *
 * So classification is explicit and conservative — only errors that SQLite itself reports as
 * structural corruption (plus integrity-check failures) qualify. Everything else is reported to the
 * caller unchanged so the normal error path handles it.
 */
object DatabaseHealth {

    /** What the caller should do about a failure. */
    enum class Verdict {
        /** Healthy, or the failure is not corruption: handle normally, never move the file. */
        NotCorrupt,

        /** Structurally corrupt: isolate the file and recover. */
        Corrupt,

        /**
         * Cannot open the file at all and it exists: treated as corruption **only** when an
         * integrity probe also fails, otherwise [NotCorrupt].
         */
        Unknown,
    }

    /**
     * SQLite messages that specifically mean "the file structure is broken".
     *
     * Deliberately narrow. `SQLITE_CORRUPT` (11) and `SQLITE_NOTADB` (26) are the structural ones;
     * the rest are the phrasings the bundled driver and the platform driver emit for them.
     */
    private val CORRUPTION_MARKERS = listOf(
        "database disk image is malformed",
        "file is not a database",
        "file is encrypted or is not a database",
        "database corruption",
        "unsupported file format",
        "malformed database schema",
    )

    /**
     * Messages that look like errors but are **not** corruption. Listed explicitly so a future
     * broad substring check cannot silently start isolating healthy databases.
     */
    private val NON_CORRUPTION_MARKERS = listOf(
        "database is locked",
        "database is busy",
        "disk i/o error",
        "disk is full",
        "readonly database",
        "read-only database",
        "out of memory",
        "no such table",
        "no such column",
        "constraint failed",
        "unique constraint",
        "foreign key constraint",
        "interrupted",
    )

    /**
     * Classifies an exception from opening or querying the database.
     *
     * @param message the exception's message (or `toString()` when it has none).
     * @param sqliteResultCode optional `SQLiteException` result code where the platform exposes one.
     */
    fun classify(message: String?, sqliteResultCode: Int? = null): Verdict {
        // A structural result code is decisive when available.
        if (sqliteResultCode == SQLITE_CORRUPT || sqliteResultCode == SQLITE_NOTADB) {
            return Verdict.Corrupt
        }
        val text = message?.lowercase(Locale.ROOT) ?: return Verdict.Unknown
        if (NON_CORRUPTION_MARKERS.any { it in text }) return Verdict.NotCorrupt
        if (CORRUPTION_MARKERS.any { it in text }) return Verdict.Corrupt
        return Verdict.Unknown
    }

    /** SQLite result code for a structurally corrupt database. */
    const val SQLITE_CORRUPT: Int = 11

    /** SQLite result code for "the file is not a database". */
    const val SQLITE_NOTADB: Int = 26

    /**
     * Moves a corrupt database aside instead of deleting it.
     *
     * The file is renamed to `<name>.corrupt.<timestamp>` so a user (or a future recovery feature)
     * can still extract data from it. Never deletes, never overwrites an existing quarantine file.
     *
     * @return the quarantine file, or `null` when the database file did not exist.
     */
    fun quarantine(databaseFile: File, timestamp: Long = System.currentTimeMillis()): File? {
        if (!databaseFile.exists()) return null
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(timestamp))
        var target = File(databaseFile.parentFile, "${databaseFile.name}.corrupt.$stamp")
        // Never clobber a previous quarantine: add a suffix if two happen in the same second.
        var suffix = 1
        while (target.exists()) {
            target = File(databaseFile.parentFile, "${databaseFile.name}.corrupt.$stamp-$suffix")
            suffix++
        }
        val moved = databaseFile.renameTo(target)
        return if (moved) target else null
    }

    /**
     * Returns the sidecar files SQLite may keep next to the database (`-wal`, `-shm`, `-journal`).
     *
     * They belong to the quarantined database; leaving them behind would make a freshly recreated
     * database replay a stale WAL from the corrupt one.
     */
    fun sidecarFiles(databaseFile: File): List<File> =
        listOf("-wal", "-shm", "-journal")
            .map { File(databaseFile.parentFile, databaseFile.name + it) }
            .filter { it.exists() }

    /**
     * Quarantines the database and its sidecars together.
     *
     * @return the quarantined paths, or an empty list when there was nothing to move.
     */
    fun quarantineAll(databaseFile: File, timestamp: Long = System.currentTimeMillis()): List<File> {
        val moved = mutableListOf<File>()
        quarantine(databaseFile, timestamp)?.let { moved += it }
        sidecarFiles(databaseFile).forEach { sidecar ->
            val target = File(sidecar.parentFile, "${sidecar.name}.corrupt.$timestamp")
            if (sidecar.renameTo(target)) moved += target
        }
        return moved
    }
}

/**
 * F04: explicit, non-destructive failure for a database that cannot be upgraded automatically.
 * Never triggers deletion/re-initialization; the original database and any pre-migration `.bak`
 * snapshot remain intact and their locations are stated in the message for recovery.
 */
class DatabaseMigrationFailureException(
    message: String,
    cause: Throwable,
) : RuntimeException(message, cause)
