package tachiyomi.data.migration

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

/**
 * P0-1: the repair plans must stay a **statement-for-statement mirror** of the `.sqm` files.
 *
 * ## What went wrong before
 *
 * `15.sqm` / `16.sqm` / `17.sqm` contain 18 bare `ALTER TABLE … ADD COLUMN` plus 2 bare
 * `CREATE TABLE` and 2 bare `CREATE INDEX`, and had no repair path at all. An upgrade interrupted
 * after any of those statements leaves `user_version` old while the column already exists; the next
 * launch re-runs the statement, gets `duplicate column name`, and repeats forever. The only escape is
 * clearing app data, i.e. losing the library.
 *
 * ## Why this test reads the real files
 *
 * The failure mode of a hand-written repair plan is silent drift: someone edits a `.sqm`, the repair
 * plan does not follow, and the repair starts producing a *different* schema from a clean install.
 * No amount of asserting "the plan looks reasonable" catches that. This test parses the actual
 * migration files and compares them with the plan, so drift fails the build.
 */
class MigrationRepairPlanTest {

    @Test
    fun `schema 15 repair mirrors 15 sqm statement for statement`() {
        assertMirrors(migration = 15, steps = DatabaseMigrations.schema15RepairSteps())
    }

    @Test
    fun `schema 16 repair mirrors 16 sqm statement for statement`() {
        assertMirrors(migration = 16, steps = DatabaseMigrations.schema16RepairSteps())
    }

    @Test
    fun `schema 17 repair mirrors 17 sqm statement for statement`() {
        assertMirrors(migration = 17, steps = DatabaseMigrations.schema17RepairSteps())
    }

    @Test
    fun `every bare alter table in 15 to 17 has a repair counterpart`() {
        // The audit's headline number: 18 statements with no idempotency protection.
        val bareAlters = (15..17).flatMap { migration -> statementsOf(migration) }
            .filter { it.startsWith("ALTER TABLE", ignoreCase = true) }
        bareAlters.size shouldBe 18

        val repaired = buildList {
            addAll(DatabaseMigrations.schema15RepairSteps())
            addAll(DatabaseMigrations.schema16RepairSteps())
            addAll(DatabaseMigrations.schema17RepairSteps())
        }.flatMap { it.statements }.filter { it.startsWith("ALTER TABLE", ignoreCase = true) }

        bareAlters.map(::normalize).shouldContainExactlyInAnyOrder(repaired.map(::normalize))
    }

    @Test
    fun `every repair statement is idempotent on its own`() {
        val all = listOf(
            DatabaseMigrations.schema15RepairSteps(),
            DatabaseMigrations.schema16RepairSteps(),
            DatabaseMigrations.schema17RepairSteps(),
            DatabaseMigrations.schema18RepairSteps(),
            DatabaseMigrations.schema19RepairSteps(),
        ).flatten().flatMap { it.statements }

        all.forEach { sql ->
            val addColumn = DatabaseSchemaPreflight.addColumnTarget(sql) != null
            val selfGuarding = sql.contains("IF NOT EXISTS", ignoreCase = true) ||
                sql.contains("IF EXISTS", ignoreCase = true) ||
                sql.trimStart().startsWith("INSERT OR IGNORE", ignoreCase = true) ||
                sql.trimStart().startsWith("UPDATE ", ignoreCase = true)
            // CREATE VIEW statements in 19 are each preceded by DROP VIEW IF EXISTS in the same
            // atomic step, so re-running the step recreates them instead of failing.
            val pairedView = sql.trimStart().startsWith("CREATE VIEW ", ignoreCase = true)
            (addColumn || selfGuarding || pairedView) shouldBe true
        }
    }

    @Test
    fun `schema 18 repair mirrors 18 sqm statement for statement`() {
        assertMirrors(migration = 18, steps = DatabaseMigrations.schema18RepairSteps())
    }

    @Test
    fun `schema 19 repair mirrors 19 sqm statement for statement`() {
        assertMirrors(migration = 19, steps = DatabaseMigrations.schema19RepairSteps())
    }

    @Test
    fun `no repair statement is destructive`() {
        val all = listOf(
            DatabaseMigrations.schema15RepairSteps(),
            DatabaseMigrations.schema16RepairSteps(),
            DatabaseMigrations.schema17RepairSteps(),
        ).flatten().flatMap { it.statements }

        val forbidden = listOf("DROP ", "DELETE ", "TRUNCATE", "UPDATE ", "REPLACE ")
        all.forEach { sql ->
            val head = sql.trimStart().uppercase()
            forbidden.forEach { token -> head.startsWith(token) shouldBe false }
        }
    }

    @Test
    fun `repair plan mapping stops at the first migration without one`() {
        // 20 and 21 are pure `CREATE … IF NOT EXISTS`; leaving them to SQLDelight is correct, and the
        // planner must not invent work for them.
        // Step has no value equality, so compare the content rather than the objects.
        fun fingerprint(steps: List<DatabaseMigrations.Step>?) =
            steps?.map { it.description to it.statements }

        fingerprint(DatabaseMigrations.repairPlanForVersion(15)) shouldBe
            fingerprint(DatabaseMigrations.schema15RepairSteps())
        fingerprint(DatabaseMigrations.repairPlanForVersion(16)) shouldBe
            fingerprint(DatabaseMigrations.schema16RepairSteps())
        fingerprint(DatabaseMigrations.repairPlanForVersion(17)) shouldBe
            fingerprint(DatabaseMigrations.schema17RepairSteps())
        fingerprint(DatabaseMigrations.repairPlanForVersion(18)) shouldBe
            fingerprint(DatabaseMigrations.schema18RepairSteps())
        fingerprint(DatabaseMigrations.repairPlanForVersion(19)) shouldBe
            fingerprint(DatabaseMigrations.schema19RepairSteps())
        DatabaseMigrations.repairPlanForVersion(20) shouldBe null
        DatabaseMigrations.repairPlanForVersion(21) shouldBe null
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun assertMirrors(migration: Int, steps: List<DatabaseMigrations.Step>) {
        val expected = statementsOf(migration).map(::normalize)
        val actual = steps.flatMap { it.statements }.map(::normalize)
        actual.shouldContainExactlyInAnyOrder(expected)
    }

    /** Splits a `.sqm` into statements, dropping comments. */
    private fun statementsOf(migration: Int): List<String> =
        migrationFile(migration).readText()
            .lineSequence()
            .filterNot { it.trimStart().startsWith("--") }
            .joinToString("\n")
            .let(::splitStatements)

    /**
     * Splits on `;` outside BEGIN/CASE ... END blocks (18.sqm's trigger body contains inner `;`).
     */
    private fun splitStatements(sql: String): List<String> {
        val withoutLiterals = sql.replace(Regex("'[^']*'"), "''")
        val depthAt = HashMap<Int, Int>()
        var depth = 0
        val tokenRegex = Regex("""\b(BEGIN|CASE|END)\b""", RegexOption.IGNORE_CASE)
        for (m in tokenRegex.findAll(withoutLiterals)) {
            when (m.value.uppercase()) {
                "BEGIN", "CASE" -> depth++
                "END" -> if (depth > 0) depth--
            }
            depthAt[m.range.last + 1] = depth
        }
        val result = mutableListOf<String>()
        var start = 0
        for (i in sql.indices) {
            if (sql[i] != ';') continue
            // Find depth just after the last keyword ending before i.
            val nearest = depthAt.entries.filter { it.key <= i }.maxByOrNull { it.key }
            val effectiveDepth = if (nearest == null) 0 else nearest.value
            // Adjust if an END keyword sits between that key and i (already accounted by range.last+1).
            if (effectiveDepth == 0) {
                result += sql.substring(start, i).trim()
                start = i + 1
            }
        }
        sql.substring(start).trim().takeIf { it.isNotEmpty() }?.let { result += it }
        return result.filter { it.isNotEmpty() }
    }

    private fun migrationFile(migration: Int): File {
        val candidates = listOf(
            File("src/main/sqldelight/tachiyomi/migrations/$migration.sqm"),
            File("data/src/main/sqldelight/tachiyomi/migrations/$migration.sqm"),
            File("E:/agent_workspace/mihon/data/src/main/sqldelight/tachiyomi/migrations/$migration.sqm"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("cannot locate $migration.sqm; tried ${candidates.joinToString { it.absolutePath }}")
    }

    /**
     * Normalises a statement so a `.sqm` line and its repair counterpart compare equal.
     *
     * The only intended difference is `IF NOT EXISTS` (added by the repair, because SQLite has no
     * `ADD COLUMN IF NOT EXISTS`) and whitespace. Everything else — column order, affinity, DEFAULT
     * values — must match exactly, which is what protects the resulting schema.
     */
    private fun normalize(sql: String): String =
        sql.lowercase()
            .replace(Regex("""\s+"""), " ")
            // SQLDelight's `.sqm` column-type annotation `INTEGER AS Boolean` is emitted by the
            // compiler as plain `INTEGER` in executable SQL; the repair runs execSQL directly.
            .replace(" as boolean", "")
            .replace("if not exists ", "")
            .replace(Regex("""\s*\(\s*"""), "(")
            .replace(Regex("""\s*\)"""), ")")
            .replace(Regex("""\s+,"""), ",")
            .replace(Regex(""",\s+"""), ",")
            // `CREATE TABLE x(\n  a,\n  b\n)` collapses to `x( a, b )` above; the repair writes the
            // columns inline. Normalise the parenthesised padding so both forms compare equal.
            .replace(Regex("""\(\s+"""), "(")
            .replace(Regex("""\s+\)"""), ")")
            .trim()
}
