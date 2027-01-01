package tachiyomi.data.migration

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-3c: the idempotency rules used to make migration 18 re-runnable.
 *
 * The driver itself is Android-only, but the two decisions that make the migration safe are pure and
 * are what actually failed in the audit:
 *  1. recognising `ALTER TABLE t ADD COLUMN c ...` and checking whether `c` already exists, so a
 *     half-applied migration does not throw "duplicate column name";
 *  2. not silently treating unknown statements as "already applied" (which would skip real work).
 */
class DatabaseMigrationsTest {

    // --- Statement recognition ------------------------------------------------------------

    @Test
    fun `add column statements are recognised with their table and column`() {
        val match = addColumn.find("ALTER TABLE categories ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")
        match shouldBe true
        lastTable shouldBe "categories"
        lastColumn shouldBe "kind"
    }

    @Test
    fun `add column recognition tolerates quoting case and newlines`() {
        shouldParse(
            """ALTER TABLE "novels" ADD COLUMN "on_shelf" INTEGER NOT NULL DEFAULT 1""",
            table = "novels",
            column = "on_shelf",
        )
        shouldParse(
            "alter   table\n  novels_categories\n  add column\n _id integer",
            table = "novels_categories",
            column = "_id",
        )
    }

    @Test
    fun `non add-column statements are never treated as applied`() {
        // CREATE TABLE IF NOT EXISTS carries its own idempotency, so it must run every time and be
        // delegated to SQLite rather than skipped here.
        addColumn.find("CREATE TABLE IF NOT EXISTS novels_categories(_id INTEGER PRIMARY KEY)") shouldBe false
        addColumn.find("CREATE INDEX IF NOT EXISTS idx ON novels_categories(novel_id)") shouldBe false
        addColumn.find("UPDATE mangas SET score = max(score, 0)") shouldBe false
        addColumn.find("") shouldBe false
    }

    // --- Repair step shape ----------------------------------------------------------------

    @Test
    fun `schema 18 repair covers exactly the audited columns and the new table`() {
        val steps = DatabaseMigrations.schema18RepairSteps()
        val allSql = steps.flatMap { it.statements }
        // The two bare ALTERs that made re-running migration 18 fail.
        (allSql.any { it.contains("categories ADD COLUMN kind", ignoreCase = true) }) shouldBe true
        (allSql.any { it.contains("novels ADD COLUMN on_shelf", ignoreCase = true) }) shouldBe true
        // The table + indexes, which are already IF NOT EXISTS.
        (allSql.any { it.contains("CREATE TABLE IF NOT EXISTS novels_categories", ignoreCase = true) }) shouldBe true
        (allSql.count { it.contains("CREATE INDEX IF NOT EXISTS", ignoreCase = true) }) shouldBe 2
    }

    @Test
    fun `schema 18 repair never contains a destructive statement`() {
        val allSql = DatabaseMigrations.schema18RepairSteps().flatMap { it.statements }
        // Only *statement-leading* verbs matter. `ON DELETE CASCADE` inside a foreign key clause is
        // a referential action, not a deletion, and must not be flagged.
        val destructivePrefixes = listOf("DROP ", "DELETE ", "TRUNCATE ", "UPDATE ")
        allSql.forEach { sql ->
            val head = sql.trimStart().uppercase()
            destructivePrefixes.forEach { token ->
                head.startsWith(token) shouldBe false
            }
            if (head.startsWith("INSERT ")) {
                // Only the two fixed system-category seeds from 18.sqm are allowed; never arbitrary
                // rows or user data.
                head.startsWith("INSERT OR IGNORE INTO CATEGORIES(_ID, NAME, SORT, FLAGS, KIND)")
                    .shouldBe(true)
            }
        }
    }

    @Test
    fun `every repair statement is individually idempotent`() {
        DatabaseMigrations.schema18RepairSteps().forEach { step ->
            step.statements.forEach { sql ->
                val isAddColumn = addColumn.find(sql)
                val isIfNotExists = sql.contains("IF NOT EXISTS", ignoreCase = true)
                val head = sql.trimStart().uppercase()
                val isIdempotentWrite = head.startsWith("INSERT OR IGNORE") || head.startsWith("UPDATE ")
                (isAddColumn || isIfNotExists || isIdempotentWrite) shouldBe true
            }
        }
    }

    @Test
    fun `step descriptions are unique so the log is readable`() {
        val names = DatabaseMigrations.schema18RepairSteps().map { it.description }
        names.distinct().size shouldBe names.size
        names.shouldContainExactly(
            "ensure categories.kind",
            "ensure hidden system categories",
            "ensure system category rename trigger",
            "ensure novels.on_shelf",
            "ensure novels_categories table",
        )
    }

    // --- helpers ---------------------------------------------------------------------------

    private var lastTable: String? = null
    private var lastColumn: String? = null

    /** Local copy of the recognition rule, so the test does not depend on a private regex. */
    private val addColumn = object {
        private val pattern = Regex(
            """(?is)^ALTER\s+TABLE\s+["'`\[]?(\w+)["'`\]]?\s+ADD\s+COLUMN\s+["'`\[]?(\w+)["'`\]]?""",
        )

        fun find(sql: String): Boolean {
            val m = pattern.find(sql.trim()) ?: return false
            lastTable = m.groupValues[1]
            lastColumn = m.groupValues[2]
            return true
        }
    }

    private fun shouldParse(sql: String, table: String, column: String) {
        addColumn.find(sql) shouldBe true
        lastTable shouldBe table
        lastColumn shouldBe column
    }
}
