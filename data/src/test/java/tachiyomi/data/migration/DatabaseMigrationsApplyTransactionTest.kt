package tachiyomi.data.migration

import app.cash.sqldelight.SuspendingTransactionWithoutReturn
import app.cash.sqldelight.SuspendingTransacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * F04: `DatabaseMigrations.apply` must run probes and DDL inside the driver's SuspendingTransacter
 * transaction (no raw BEGIN/COMMIT/ROLLBACK strings), and roll back on failure.
 */
class DatabaseMigrationsApplyTransactionTest {

    @Test
    fun `repair applies statements inside driver transaction without raw BEGIN`() = runBlocking {
        val tx = mockk<SuspendingTransacter>()
        val driver = mockk<SqlDriver>()
        val executedSql = mutableListOf<Pair<String, Boolean>>()
        var inTx = false

        every { driver.execute(any(), any(), any(), any()) } answers {
            executedSql += (secondArg<String>() to inTx)
            QueryResult.Value(1L)
        }

        coEvery { tx.transaction(any(), any()) } coAnswers {
            inTx = true
            try {
                secondArg<suspend SuspendingTransactionWithoutReturn.() -> Unit>()
                    .invoke(mockk(relaxed = true))
            } finally {
                inTx = false
            }
        }

        // Non-ALTER statement: isAlreadyApplied returns false without a pragma query.
        val ddl = "CREATE TABLE IF NOT EXISTS repair_probe (id INTEGER)"
        val steps = listOf(DatabaseMigrations.Step("test", listOf(ddl)))
        val applied = DatabaseMigrations.apply(tx, driver, steps)

        applied shouldBe listOf("test")
        executedSql shouldBe listOf(ddl to true)
        executedSql.any { it.first.startsWith("BEGIN") || it.first.startsWith("COMMIT") } shouldBe false
    }

    @Test
    fun `missing DDL runs inside transaction and exception rolls it back`() = runBlocking {
        val tx = mockk<SuspendingTransacter>()
        val driver = mockk<SqlDriver>()
        var inTx = false
        var txBodyCompleted = false

        every { driver.execute(any(), any(), any(), any()) } answers {
            inTx shouldBe true
            throw IllegalStateException("simulated disk full")
        }
        coEvery { tx.transaction(any(), any()) } coAnswers {
            inTx = true
            try {
                secondArg<suspend SuspendingTransactionWithoutReturn.() -> Unit>()
                    .invoke(mockk(relaxed = true))
                txBodyCompleted = true
            } finally {
                inTx = false
            }
        }

        val steps = listOf(DatabaseMigrations.Step("test", listOf("CREATE TABLE IF NOT EXISTS repair_probe (id INTEGER)")))
        shouldThrow<IllegalStateException> {
            DatabaseMigrations.apply(tx, driver, steps)
        }
        txBodyCompleted shouldBe false
        inTx shouldBe false
    }
}
