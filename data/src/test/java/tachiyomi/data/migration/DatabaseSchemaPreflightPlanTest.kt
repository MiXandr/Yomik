package tachiyomi.data.migration

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P0-1: the rule that decides *whether* to finish an interrupted migration.
 *
 * This is the part that can silently be wrong, and it is pure, so it is tested without a database.
 * The three cases that matter:
 *
 *  1. **Nothing applied** — leave it alone. SQLDelight must run the migration normally; doing work
 *     here would duplicate it.
 *  2. **Partially applied** — finish it and advance the version, which is exactly the wedge that used
 *     to make the app unstartable.
 *  3. **Already at target / newer** — do nothing.
 */
class DatabaseSchemaPreflightPlanTest {

    private val plan15 = DatabaseMigrations.schema15RepairSteps()
    private val plan16 = DatabaseMigrations.schema16RepairSteps()

    private fun planner(applied: Map<Long, Int>) = { version: Long ->
        DatabaseMigrations.repairPlanForVersion(version)
    } to { version: Long, steps: List<DatabaseMigrations.Step> ->
        applied[version] ?: 0
    }

    @Test
    fun `untouched database is left entirely to sqldelight`() {
        val (plans, counts) = planner(emptyMap())
        val result = DatabaseSchemaPreflight.plan(15, 22, plans, counts)
        result.shouldBeEmpty()
    }

    @Test
    fun `half applied migration is planned for completion`() {
        val (plans, counts) = planner(mapOf(15L to 3))
        val result = DatabaseSchemaPreflight.plan(15, 22, plans, counts)
        result.size shouldBe 1
        result.single().fromVersion shouldBe 15
        result.single().toVersion shouldBe 16
        // Step has no value equality; compare content.
        result.single().steps.map { it.description to it.statements } shouldBe
            plan15.map { it.description to it.statements }
    }

    @Test
    fun `fully applied but unbumped migration is planned for completion`() {
        // Crash between the last DDL and the user_version write: the columns are there, the version
        // is not. Advancing is required, otherwise migrate() throws on the very same statements.
        val total = plan15.sumOf { it.statements.size }
        val (plans, counts) = planner(mapOf(15L to total))
        val result = DatabaseSchemaPreflight.plan(15, 22, plans, counts)
        result.size shouldBe 1
        result.single().toVersion shouldBe 16
    }

    @Test
    fun `consecutive interrupted migrations are completed in order`() {
        val (plans, counts) = planner(mapOf(15L to 2, 16L to 1))
        val result = DatabaseSchemaPreflight.plan(15, 22, plans, counts)
        result.size shouldBe 2
        result[0].toVersion shouldBe 16
        result[1].fromVersion shouldBe 16
        result[1].toVersion shouldBe 17
    }

    @Test
    fun `planner stops at the first migration it cannot prove was started`() {
        // 15 was interrupted, 16 was never started. Only 15 may be touched: advancing past 16 would
        // skip a migration that SQLDelight still has to run.
        val (plans, counts) = planner(mapOf(15L to 1, 16L to 0))
        val result = DatabaseSchemaPreflight.plan(15, 22, plans, counts)
        result.size shouldBe 1
        result.single().fromVersion shouldBe 15
    }

    @Test
    fun `database already at target is never touched`() {
        val (plans, counts) = planner(mapOf(22L to 5))
        DatabaseSchemaPreflight.plan(22, 22, plans, counts).shouldBeEmpty()
    }

    @Test
    fun `database newer than target is never downgraded`() {
        val (plans, counts) = planner(mapOf(30L to 5))
        DatabaseSchemaPreflight.plan(30, 22, plans, counts).shouldBeEmpty()
    }

    @Test
    fun `version zero means a fresh install and is left to sqldelight`() {
        val (plans, counts) = planner(mapOf(0L to 0))
        DatabaseSchemaPreflight.plan(0, 22, plans, counts).shouldBeEmpty()
    }

    @Test
    fun `idempotent migrations stop the walk instead of being advanced blindly`() {
        // 20 and 21 have no repair plan; the planner must not skip them by inventing a version bump.
        val (plans, counts) = planner(mapOf(20L to 1))
        DatabaseSchemaPreflight.plan(20, 22, plans, counts).shouldBeEmpty()
    }

    // --- statement recognition (shared with the repair executor) ---------------------------

    @Test
    fun `add column statements are recognised`() {
        DatabaseSchemaPreflight.addColumnTarget(
            "ALTER TABLE novels ADD COLUMN author TEXT",
        ) shouldBe ("novels" to "author")

        DatabaseSchemaPreflight.addColumnTarget(
            """ALTER TABLE "novels" ADD COLUMN "reading_progress" REAL NOT NULL DEFAULT 0""",
        ) shouldBe ("novels" to "reading_progress")
    }

    @Test
    fun `create statements are recognised with and without if not exists`() {
        DatabaseSchemaPreflight.createTarget(
            "CREATE TABLE reading_sessions(_id INTEGER NOT NULL PRIMARY KEY)",
        ) shouldBe ("table" to "reading_sessions")

        DatabaseSchemaPreflight.createTarget(
            "CREATE INDEX IF NOT EXISTS novels_last_read_index ON novels(last_read_at)",
        ) shouldBe ("index" to "novels_last_read_index")
    }

    @Test
    fun `unrecognised statements are reported as not applied`() {
        DatabaseSchemaPreflight.addColumnTarget("UPDATE mangas SET score = max(score, 0)") shouldBe null
        DatabaseSchemaPreflight.createTarget("INSERT INTO t VALUES (1)") shouldBe null
    }
}
