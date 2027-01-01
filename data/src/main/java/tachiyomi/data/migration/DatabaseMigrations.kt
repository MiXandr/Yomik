package tachiyomi.data.migration

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.SuspendingTransacter

/**
 * P0-3c: idempotent, transactional schema upgrades.
 *
 * ## The problem
 *
 * Historical note: the current `AndroidxSqliteDriver` wraps the whole `Schema.migrate` call and
 * the `user_version` update in one SQLite transaction, so a crash during a normal migration rolls
 * back cleanly. Half-applied schemas can still arrive from legacy non-transactional migrations or
 * external database copies. Historically those left:
 *
 *  1. A failure halfway through leaves a **half-migrated database** on disk (e.g. `categories.kind`
 *     added, `novels.on_shelf` not) with `user_version` still old;
 *  2. Because `18.sqm` used bare `ALTER TABLE ... ADD COLUMN`, re-running the migration after such
 *     a failure throws `duplicate column name` — so the app can never finish the upgrade. The only
 *     escape for the user is clearing app data, i.e. losing the library.
 *
 * ## The fix
 *
 * Each upgrade step is expressed as [Step]s that are (a) guarded by a schema probe so they are
 * no-ops when already applied, and (b) executed inside one `BEGIN`/`COMMIT`. A failure rolls the
 * whole thing back, leaving the previous, consistent schema — so the next launch can retry.
 *
 * All calls are **suspending** because this project's driver is asynchronous
 * (`generateAsync = true`); calling `QueryResult.value` on it throws.
 */
object DatabaseMigrations {

    /** One idempotent upgrade step. */
    class Step(
        val description: String,
        val statements: List<String>,
    )

    // ============================================================================================
    // Migrations 15 / 16 / 17
    //
    // 审计发现（P0-1）：`15.sqm` / `16.sqm` / `17.sqm` 共含 18 条裸 `ALTER TABLE … ADD COLUMN`
    // 与 2 条裸 `CREATE TABLE` + 2 条裸 `CREATE INDEX`，而修复路径只覆盖 18 / 19。
    // 一旦升级在这三个文件中的任意一条语句之后被中断（进程被杀 / 磁盘满 / OOM），
    // `user_version` 仍是旧值，下次启动重跑同一条 `ALTER` 就会 `duplicate column name` 永久卡死，
    // 用户唯一出路是清除应用数据 = 整个书库丢失。
    //
    // 下面的步骤与三个 `.sqm` **逐条对应**（由 `MigrationRepairPlanTest` 解析源文件强制校验，
    // 防止日后修改 `.sqm` 却忘了同步修复计划）。列用 pragma 探测，表与索引改写成 `IF NOT EXISTS`。
    // ============================================================================================

    /**
     * Mirrors `15.sqm` (novel metadata + shelf columns, and the two indexes).
     *
     * The `.sqm` creates its indexes **without** `IF NOT EXISTS`, so the repair rewrites them; the
     * column list is kept verbatim (including the `INTEGER AS Boolean` affinity and every DEFAULT),
     * because the repair must converge on exactly the schema a clean install would have.
     */
    fun schema15RepairSteps(): List<Step> = listOf(
        Step(
            description = "ensure novels metadata columns (15)",
            statements = listOf(
                "ALTER TABLE novels ADD COLUMN author TEXT",
                "ALTER TABLE novels ADD COLUMN cover_path TEXT",
                "ALTER TABLE novels ADD COLUMN file_size INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE novels ADD COLUMN date_modified INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE novels ADD COLUMN last_read_at INTEGER",
                "ALTER TABLE novels ADD COLUMN current_chapter_path TEXT",
                "ALTER TABLE novels ADD COLUMN current_chapter_position REAL NOT NULL DEFAULT 0",
                "ALTER TABLE novels ADD COLUMN reading_progress REAL NOT NULL DEFAULT 0",
                // Raw SQLite cannot parse SQLDelight's `INTEGER AS Boolean` affinity syntax;
                // generated DatabaseImpl strips `AS Boolean` to `INTEGER` and so must repair.
                "ALTER TABLE novels ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE novels ADD COLUMN reading_status TEXT NOT NULL DEFAULT 'UNREAD'",
                "ALTER TABLE novels ADD COLUMN metadata_status TEXT NOT NULL DEFAULT 'PENDING'",
            ),
        ),
        Step(
            description = "ensure novel indexes (15)",
            statements = listOf(
                "CREATE INDEX IF NOT EXISTS novels_favorite_index ON novels(favorite) WHERE favorite = 1",
                "CREATE INDEX IF NOT EXISTS novels_last_read_index ON novels(last_read_at)",
            ),
        ),
        Step(
            description = "ensure novel_chapters volume/read columns (15)",
            statements = listOf(
                "ALTER TABLE novel_chapters ADD COLUMN volume TEXT",
                "ALTER TABLE novel_chapters ADD COLUMN volume_index INTEGER",
                "ALTER TABLE novel_chapters ADD COLUMN read INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE novel_chapters ADD COLUMN position REAL NOT NULL DEFAULT 0",
            ),
        ),
    )

    /** Mirrors `16.sqm` (novel open/completion timestamps and accumulated reading time). */
    fun schema16RepairSteps(): List<Step> = listOf(
        Step(
            description = "ensure novels activity columns (16)",
            statements = listOf(
                "ALTER TABLE novels ADD COLUMN last_opened_at INTEGER",
                "ALTER TABLE novels ADD COLUMN completed_at INTEGER",
                "ALTER TABLE novels ADD COLUMN total_reading_time INTEGER NOT NULL DEFAULT 0",
            ),
        ),
    )

    /** Mirrors `17.sqm` (reading session tables and their indexes). */
    fun schema17RepairSteps(): List<Step> = listOf(
        Step(
            description = "ensure reading_sessions table (17)",
            statements = listOf(
                "CREATE TABLE IF NOT EXISTS reading_sessions(" +
                    "_id INTEGER NOT NULL PRIMARY KEY, " +
                    "module TEXT NOT NULL, " +
                    "entry_id INTEGER NOT NULL, " +
                    "chapter_id INTEGER, " +
                    "started_at INTEGER NOT NULL, " +
                    "ended_at INTEGER NOT NULL, " +
                    "duration_ms INTEGER NOT NULL, " +
                    "day INTEGER NOT NULL, " +
                    "chapters_completed INTEGER NOT NULL DEFAULT 0)",
                "CREATE INDEX IF NOT EXISTS reading_sessions_day_index ON reading_sessions(day)",
                "CREATE INDEX IF NOT EXISTS reading_sessions_module_day_index " +
                    "ON reading_sessions(module, day)",
            ),
        ),
        Step(
            description = "ensure reading_session_baseline table (17)",
            statements = listOf(
                "CREATE TABLE IF NOT EXISTS reading_session_baseline(" +
                    "key TEXT NOT NULL PRIMARY KEY, " +
                    "duration_ms INTEGER NOT NULL, " +
                    "captured_at INTEGER NOT NULL)",
            ),
        ),
    )

    /**
     * The schema-18 additions, re-asserted idempotently.
     *
     * Mirrors `18.sqm` — same statements, but safe to run on a database that already has them,
     * which is exactly what an interrupted migration leaves behind. Tables and indexes use
     * `IF NOT EXISTS` (SQLite supports it there); columns are probed by [isAlreadyApplied].
     */
    fun schema18RepairSteps(): List<Step> = listOf(
        Step(
            description = "ensure categories.kind",
            statements = listOf(
                "ALTER TABLE categories ADD COLUMN kind INTEGER NOT NULL DEFAULT 0",
            ),
        ),
        Step(
            description = "ensure hidden system categories",
            statements = listOf(
                "INSERT OR IGNORE INTO categories(_id, name, sort, flags, kind) " +
                    "VALUES (-10, '', 1073741824, 0, 0)",
                "INSERT OR IGNORE INTO categories(_id, name, sort, flags, kind) " +
                    "VALUES (-20, '', 1073741825, 0, 1)",
            ),
        ),
        Step(
            description = "ensure system category rename trigger",
            statements = listOf(
                "CREATE TRIGGER IF NOT EXISTS system_category_rename_trigger BEFORE UPDATE OF name\n" +
                    "ON categories\n" +
                    "BEGIN SELECT CASE\n" +
                    "    WHEN old._id <= 0 AND old.name != new.name THEN\n" +
                    "        RAISE(ABORT, \"System category can't be renamed\")\n" +
                    "    END;\n" +
                    "END",
            ),
        ),
        Step(
            description = "ensure novels.on_shelf",
            statements = listOf(
                "ALTER TABLE novels ADD COLUMN on_shelf INTEGER NOT NULL DEFAULT 1",
            ),
        ),
        Step(
            description = "ensure novels_categories table",
            statements = listOf(
                "CREATE TABLE IF NOT EXISTS novels_categories(" +
                    "_id INTEGER NOT NULL PRIMARY KEY, " +
                    "novel_id INTEGER NOT NULL, " +
                    "category_id INTEGER NOT NULL, " +
                    "FOREIGN KEY(category_id) REFERENCES categories(_id) ON DELETE CASCADE, " +
                    "FOREIGN KEY(novel_id) REFERENCES novels(_id) ON DELETE CASCADE)",
                "CREATE INDEX IF NOT EXISTS idx_novels_categories_novel_id ON novels_categories(novel_id)",
                "CREATE INDEX IF NOT EXISTS idx_novels_categories_category_id ON novels_categories(category_id)",
            ),
        ),
    )

    /**
     * The schema-19 additions, re-asserted idempotently.
     *
     * 审计 R2-D3（P1，会导致"每次启动都起不来"）：`19.sqm` 用裸 `ALTER TABLE … ADD COLUMN`
     * 加了 `mangas.hidden` 与 `novels.hidden`，而上面的 [repairSchema18] 只覆盖到 schema 18。
     * 因此 schema 19 是**唯一**"非幂等 DDL 且没有修复路径"的迁移：
     * 若迁移在两条 ALTER 之间被打断（进程被杀 / 磁盘满），下次启动 `user_version` 仍是 18 →
     * 重跑 19 → `duplicate column name: hidden` → 每次启动都失败。
     * 用户唯一的"出路"是清除应用数据 = 整个书库丢失，这正是 P0-3c 当初要消除的失败模式。
     * 与 18 一样：列用 pragma 探测，索引用 IF NOT EXISTS，全部在事务里执行。
     */
    fun schema19RepairSteps(): List<Step> = listOf(
        Step(
            description = "ensure mangas.hidden",
            statements = listOf(
                "ALTER TABLE mangas ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
            ),
        ),
        Step(
            description = "ensure novels.hidden",
            statements = listOf(
                "ALTER TABLE novels ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
            ),
        ),
        Step(
            description = "ensure schema-19 indexes",
            statements = listOf(
                "CREATE INDEX IF NOT EXISTS idx_mangas_hidden ON mangas(hidden) WHERE hidden = 1",
                "CREATE INDEX IF NOT EXISTS idx_novels_hidden ON novels(hidden) WHERE hidden = 1",
            ),
        ),
        Step(
            description = "backfill schema-19 hidden membership",
            statements = listOf(
                "UPDATE mangas SET hidden = 1 WHERE _id IN " +
                    "(SELECT manga_id FROM mangas_categories WHERE category_id = -10)",
                "UPDATE novels SET hidden = 1 WHERE _id IN " +
                    "(SELECT novel_id FROM novels_categories WHERE category_id = -20)",
            ),
        ),
        Step(
            description = "rebuild schema-19 views",
            statements = listOf(
                "DROP VIEW IF EXISTS libraryView",
                "CREATE VIEW libraryView AS " +
                    "SELECT M.*, " +
                    "coalesce(C.total, 0) AS totalCount, " +
                    "coalesce(C.readCount, 0) AS readCount, " +
                    "coalesce(C.latestUpload, 0) AS latestUpload, " +
                    "coalesce(C.fetchedAt, 0) AS chapterFetchedAt, " +
                    "coalesce(C.lastRead, 0) AS lastRead, " +
                    "coalesce(C.bookmarkCount, 0) AS bookmarkCount, " +
                    "coalesce(MC.categories, '0') AS categories " +
                    "FROM mangas M " +
                    "LEFT JOIN (" +
                    "SELECT chapters.manga_id, count(*) AS total, sum(read) AS readCount, " +
                    "coalesce(max(chapters.date_upload), 0) AS latestUpload, " +
                    "coalesce(max(history.last_read), 0) AS lastRead, " +
                    "coalesce(max(chapters.date_fetch), 0) AS fetchedAt, " +
                    "sum(chapters.bookmark) AS bookmarkCount " +
                    "FROM chapters " +
                    "LEFT JOIN excluded_scanlators " +
                    "ON chapters.manga_id = excluded_scanlators.manga_id " +
                    "AND chapters.scanlator = excluded_scanlators.scanlator " +
                    "LEFT JOIN history ON chapters._id = history.chapter_id " +
                    "WHERE excluded_scanlators.scanlator IS NULL " +
                    "GROUP BY chapters.manga_id" +
                    ") AS C ON M._id = C.manga_id " +
                    "LEFT JOIN (" +
                    "SELECT manga_id, group_concat(category_id) AS categories " +
                    "FROM mangas_categories GROUP BY manga_id" +
                    ") AS MC ON MC.manga_id = M._id " +
                    "WHERE M.favorite = 1 AND M.hidden = 0",
                "DROP VIEW IF EXISTS updatesView",
                "CREATE VIEW updatesView AS " +
                    "SELECT mangas._id AS mangaId, mangas.title AS mangaTitle, " +
                    "chapters._id AS chapterId, chapters.name AS chapterName, " +
                    "chapters.scanlator, chapters.url AS chapterUrl, chapters.read, " +
                    "chapters.bookmark, chapters.last_page_read, mangas.source, " +
                    "mangas.favorite, mangas.thumbnail_url AS thumbnailUrl, " +
                    "mangas.cover_last_modified AS coverLastModified, " +
                    "chapters.date_upload AS dateUpload, chapters.date_fetch AS datefetch, " +
                    "excluded_scanlators.scanlator AS excludedScanlator " +
                    "FROM mangas JOIN chapters ON mangas._id = chapters.manga_id " +
                    "LEFT JOIN excluded_scanlators ON mangas._id = excluded_scanlators.manga_id " +
                    "AND chapters.scanlator = excluded_scanlators.scanlator " +
                    "WHERE favorite = 1 AND mangas.hidden = 0 " +
                    "AND date_fetch > date_added ORDER BY date_fetch DESC",
            ),
        ),
    )

    /**
     * Runs the schema-18 repair against the live database, if any part is missing.
     *
     * Called once at startup (see `App`). Safe on every launch: each step is probed before running,
     * so a healthy database only performs three cheap `pragma_table_info` lookups and does no DDL.
     *
     * @return descriptions of the steps that did work; empty when nothing was needed.
     */
    suspend fun repairSchema18(transacter: SuspendingTransacter, driver: SqlDriver): List<String> =
        apply(transacter, driver, schema18RepairSteps())

    /**
     * Runs the schema-19 repair. Same contract as [repairSchema18]; see [schema19RepairSteps] for why
     * schema 19 needs its own idempotent path.
     */
    suspend fun repairSchema19(transacter: SuspendingTransacter, driver: SqlDriver): List<String> =
        apply(transacter, driver, schema19RepairSteps())

    /**
     * Repair plan for the migration that SQLDelight will run **first** when the database reports
     * `userVersion`.
     *
     * SQLDelight guards each `.sqm` with `if (oldVersion <= N && newVersion > N)`, so with
     * `userVersion = N` the first block executed is `N.sqm`. That is why the key here is the
     * *current* version, not the file number of a future migration.
     *
     * Returns `null` for migrations that are already idempotent (`20.sqm`, `21.sqm` are pure
     * `CREATE … IF NOT EXISTS`) — those need no repair and must simply be left to SQLDelight.
     */
    fun repairPlanForVersion(userVersion: Long): List<Step>? = when (userVersion) {
        15L -> schema15RepairSteps()
        16L -> schema16RepairSteps()
        17L -> schema17RepairSteps()
        18L -> schema18RepairSteps()
        19L -> schema19RepairSteps()
        else -> null
    }

    /**
     * Runs [steps] atomically in a driver-managed SQLDelight transaction, skipping statements whose
     * effect is already present. Both probing and DDL run inside the transaction, and any failure
     * rolls the whole batch back through the driver's own transaction machinery (never raw
     * `BEGIN`/`COMMIT` statements that could capture unrelated coroutine writes).
     */
    suspend fun apply(
        transacter: SuspendingTransacter,
        driver: SqlDriver,
        steps: List<Step>,
    ): List<String> {
        val applied = mutableListOf<String>()
        transacter.transaction {
            for (step in steps) {
                val pending = step.statements.filterNot { isAlreadyApplied(driver, it) }
                for (sql in pending) {
                    driver.execute(null, sql, 0).await()
                }
                if (pending.isNotEmpty()) applied += step.description
            }
        }
        return applied
    }

    /**
     * Returns true when [sql]'s effect is already present.
     *
     * Only the `ALTER TABLE ... ADD COLUMN` shape is recognised; anything else is treated as "not
     * applied" so an unknown statement is never silently skipped (the `IF NOT EXISTS` DDL is
     * self-guarding and must always run).
     */
    suspend fun isAlreadyApplied(driver: SqlDriver, sql: String): Boolean {
        val addColumn = ADD_COLUMN_PATTERN.find(sql.trim()) ?: return false
        val (table, column) = addColumn.destructured
        return columnExists(driver, table, column)
    }

    /** `ALTER TABLE <t> ADD COLUMN <c> ...` — group 1 = table, group 2 = column. */
    private val ADD_COLUMN_PATTERN = Regex(
        """(?is)^ALTER\s+TABLE\s+["'`\[]?(\w+)["'`\]]?\s+ADD\s+COLUMN\s+["'`\[]?(\w+)["'`\]]?""",
    )

    /** True when [table] has [column]. */
    suspend fun columnExists(driver: SqlDriver, table: String, column: String): Boolean {
        val result = driver.executeQuery(
            identifier = null,
            sql = "SELECT name FROM pragma_table_info('$table') WHERE name = ?",
            mapper = { cursor ->
                QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null)
            },
            parameters = 1,
            binders = { bindString(0, column) },
        ).await()
        return result != null
    }

    /** True when [table] exists. */
    suspend fun tableExists(driver: SqlDriver, table: String): Boolean {
        val result = driver.executeQuery(
            identifier = null,
            sql = "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor ->
                QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null)
            },
            parameters = 1,
            binders = { bindString(0, table) },
        ).await()
        return result != null
    }
}
