package tachiyomi.data.migration

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * P0-1: repairs a half-applied migration **before** SQLDelight is allowed to touch the database.
 *
 * ## Why this has to run before the driver
 *
 * `DatabaseMigrations.repairSchema18/19` already existed, but they ran *after* the driver had been
 * constructed and were reached through a normal query. This driver is lazy: the very first
 * interaction triggers `migrate()`, and if a column from an earlier `.sqm` is already present that
 * call throws `duplicate column name`. The repair therefore never executed in the one situation it
 * was written for — the wedge happened inside the probe itself.
 *
 * This class closes that hole by opening the raw file with `android.database.sqlite.SQLiteDatabase`
 * (no SQLDelight, no schema, no migration) and finishing only the *interrupted* migration, then
 * advancing `user_version` so the generated `migrate()` skips the block that would have thrown.
 *
 * ## What it deliberately does not do
 *
 * * It never creates a database that does not exist — a fresh install is left entirely to SQLDelight.
 * * It never degrades a database: a migration whose statements are all still absent is left alone, so
 *   normal migrations keep running exactly as before.
 * * It never deletes rows. Every repair statement is a column add, a `CREATE … IF NOT EXISTS`, or an
 *   `INSERT OR IGNORE` that the `.sqm` itself contains.
 * * It never advances a version it did not fully apply: the DDL and the `user_version` bump happen in
 *   one transaction, so a crash mid-repair rolls back to the previous consistent state and the next
 *   launch retries.
 */
object DatabaseSchemaPreflight {

    /** Outcome of a preflight pass, for logging and for tests. */
    data class Result(
        /** `user_version` read from the file before any repair. */
        val versionBefore: Long,
        /** `user_version` after the pass. Equal to [versionBefore] when nothing was done. */
        val versionAfter: Long,
        /** Human-readable description of each migration that was completed. */
        val completed: List<String>,
        /** Pre-migration snapshot kept for manual recovery, or null when no migration was pending. */
        val backupFile: File? = null,
        /** Non-null when preflight could not complete a repair; caller logs and falls back safely. */
        val error: String? = null,
    ) {
        val changed: Boolean get() = versionAfter != versionBefore
    }

    /** One migration the preflight decided to finish. */
    data class PlannedRepair(
        val fromVersion: Long,
        val toVersion: Long,
        val steps: List<DatabaseMigrations.Step>,
    )

    /**
     * Decides which migrations to finish, given how many of each migration's statements are already
     * reflected in the database.
     *
     * Pure on purpose: the scheduling rule is the part that can silently be wrong, and it is the part
     * that can be tested without a database.
     *
     * @param currentVersion `user_version` read from the file.
     * @param targetVersion the version this build expects.
     * @param appliedCount number of statements of migration `v` already present; only called for
     *   versions that have a repair plan.
     */
    fun plan(
        currentVersion: Long,
        targetVersion: Long,
        repairPlanFor: (Long) -> List<DatabaseMigrations.Step>?,
        appliedCount: (Long, List<DatabaseMigrations.Step>) -> Int,
    ): List<PlannedRepair> {
        if (currentVersion <= 0 || currentVersion >= targetVersion) return emptyList()

        val planned = mutableListOf<PlannedRepair>()
        var version = currentVersion
        while (version < targetVersion) {
            val steps = repairPlanFor(version) ?: break
            // Nothing of this migration has run yet: SQLDelight must run it normally, untouched.
            if (appliedCount(version, steps) == 0) break
            planned += PlannedRepair(fromVersion = version, toVersion = version + 1, steps = steps)
            version += 1
        }
        return planned
    }

    /**
     * Repairs [databaseFile] in place if an earlier migration was interrupted half-way.
     *
     * @param databaseFile the SQLite file; must already exist.
     * @param targetVersion the schema version this build expects (`Database.Schema.version`).
     * @return what was done. Never throws: a failure here must not stop the app from starting, and
     *   the caller still has the ordinary migration path.
     */
    fun repairIfNeeded(
        databaseFile: File,
        targetVersion: Long,
        backupDirectory: File? = null,
        log: (String) -> Unit = {},
    ): Result {
        val none = Result(versionBefore = -1, versionAfter = -1, completed = emptyList())
        if (!databaseFile.exists()) return none

        return try {
            repairOpenDatabase(databaseFile, targetVersion, backupDirectory, log, none)
        } catch (e: Throwable) {
            log("preflight: unexpected failure (${e.javaClass.simpleName}: ${e.message})")
            none.copy(error = "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun repairOpenDatabase(
        databaseFile: File,
        targetVersion: Long,
        backupDirectory: File?,
        log: (String) -> Unit,
        none: Result,
    ): Result {
        val db = try {
            SQLiteDatabase.openDatabase(databaseFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        } catch (e: Throwable) {
            // Corrupt / unreadable / locked: leave it to the existing corruption-recovery path.
            log("preflight: cannot open database (${e.javaClass.simpleName}: ${e.message})")
            return none
        }

        return db.use {
            val before = it.version.toLong()
            val backup = if (before > 0 && before < targetVersion) {
                createBackupIfNeeded(it, databaseFile, before, backupDirectory)
                    ?.also { file -> log("preflight: pre-migration backup at ${file.absolutePath}") }
            } else {
                null
            }
            val planned = plan(
                currentVersion = before,
                targetVersion = targetVersion,
                repairPlanFor = DatabaseMigrations::repairPlanForVersion,
                appliedCount = { _, steps -> countAppliedStatements(it, steps) },
            )

            val completed = mutableListOf<String>()
            var failure: String? = null
            var version = before
            for (repair in planned) {
                val ok = try {
                    completeMigration(it, repair.steps, repair.toVersion)
                    true
                } catch (e: Throwable) {
                    log("preflight: completing v${repair.fromVersion}->v${repair.toVersion} failed: ${e.message}")
                    failure = "v${repair.fromVersion}->v${repair.toVersion}: ${e.message}"
                    false
                }
                if (!ok) break
                completed += "v${repair.fromVersion}->v${repair.toVersion}"
                version = repair.toVersion
            }

            Result(
                versionBefore = before,
                versionAfter = version,
                completed = completed,
                backupFile = backup,
                error = failure,
            )
        }
    }

    /**
     * F04: keeps one consistent snapshot of the pre-upgrade database next to it. WAL is
     * checkpointed first so copying the main file does not lose committed pages. The snapshot is
     * never overwritten; if a previous attempt already left one for the same version it is reused.
     */
    private fun createBackupIfNeeded(
        db: SQLiteDatabase,
        databaseFile: File,
        version: Long,
        backupDirectory: File?,
    ): File? {
        val prefix = "${databaseFile.name}.pre-migration-v$version-"
        val destinationDir = backupDirectory?.also { runCatching { it.mkdirs() } }
            ?: databaseFile.parentFile
        val existing = destinationDir
            ?.listFiles { file -> file.name.startsWith(prefix) && file.name.endsWith(".bak") }
            ?.maxByOrNull { it.lastModified() }
        if (existing != null && existing.length() > 0L) return existing

        val target = File(destinationDir, "$prefix${System.currentTimeMillis()}.bak")
        return try {
            runCatching {
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                    cursor.moveToFirst()
                }
            }
            databaseFile.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            if (target.length() <= 0L) {
                target.delete()
                null
            } else {
                target
            }
        } catch (_: Throwable) {
            runCatching { target.delete() }
            null
        }
    }

    /**
     * How many of [steps]' statements are already reflected in the database.
     *
     * A statement counts as applied when its effect is observable: for `ALTER TABLE t ADD COLUMN c`
     * the column exists; for `CREATE TABLE`/`CREATE INDEX` the object exists. Anything else is
     * treated as not applied, which keeps the decision conservative.
     */
    private fun countAppliedStatements(db: SQLiteDatabase, steps: List<DatabaseMigrations.Step>): Int =
        steps.sumOf { step -> step.statements.count { isApplied(db, it) } }

    /** Applies every statement of [steps] and advances `user_version` to [newVersion], atomically. */
    private fun completeMigration(db: SQLiteDatabase, steps: List<DatabaseMigrations.Step>, newVersion: Long) {
        db.beginTransaction()
        try {
            steps.forEach { step ->
                step.statements.forEach { sql ->
                    if (!isApplied(db, sql)) {
                        db.execSQL(sql)
                    }
                }
            }
            db.version = newVersion.toInt()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * True when [sql]'s effect is present.
     *
     * Deliberately narrow, mirroring [DatabaseMigrations.isAlreadyApplied]: unknown shapes are
     * reported as "not applied" so a statement is never skipped on a guess.
     */
    internal fun isApplied(db: SQLiteDatabase, sql: String): Boolean {
        val trimmed = sql.trim()
        addColumnTarget(trimmed)?.let { (table, column) -> return columnExists(db, table, column) }
        createTarget(trimmed)?.let { (type, name) -> return objectExists(db, type, name) }
        return false
    }

    /** `ALTER TABLE <t> ADD COLUMN <c> …` → (table, column). */
    internal fun addColumnTarget(sql: String): Pair<String, String>? {
        val m = ADD_COLUMN.find(sql) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    /** `CREATE [UNIQUE] TABLE|INDEX [IF NOT EXISTS] <name> …` → (type, name). */
    internal fun createTarget(sql: String): Pair<String, String>? {
        val m = CREATE.find(sql) ?: return null
        return m.groupValues[1].lowercase() to m.groupValues[2]
    }

    private fun columnExists(db: SQLiteDatabase, table: String, column: String): Boolean {
        db.rawQuery("SELECT name FROM pragma_table_info('$table') WHERE name = ?", arrayOf(column)).use {
            return it.moveToFirst()
        }
    }

    private fun objectExists(db: SQLiteDatabase, type: String, name: String): Boolean {
        val sqliteType = when (type) {
            "table", "index", "trigger", "view" -> type
            else -> return false
        }
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = ? AND name = ?",
            arrayOf(sqliteType, name),
        ).use {
            return it.moveToFirst()
        }
    }

    private val ADD_COLUMN = Regex(
        """(?is)^ALTER\s+TABLE\s+["'`\[]?(\w+)["'`\]]?\s+ADD\s+COLUMN\s+["'`\[]?(\w+)["'`\]]?""",
    )

    private val CREATE = Regex(
        """(?is)^CREATE\s+(?:UNIQUE\s+)?(TABLE|INDEX|TRIGGER|VIEW)\s+(?:IF\s+NOT\s+EXISTS\s+)?""" +
            """["'`\[]?(\w+)["'`\]]?""",
    )

    /**
     * Lowest schema version for which interrupted-migration repair plans exist.
     * Clean databases from older versions can still migrate normally because the current
     * driver runs the entire migration chain in one transaction; only half-applied DDL below
     * this version from external/non-transactional tools is outside automatic repair.
     */
    const val MIN_INTERRUPTION_REPAIR_VERSION: Long = 15L

    /** Lowest `user_version` shipped by an official Yomik release (0.0.1 had schema 22). */
    const val MIN_OFFICIAL_UPGRADE_VERSION: Long = 22L
}
