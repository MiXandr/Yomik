package mihon.core.migration

import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1-10 回归测试：迁移不得阻塞主线程，且**任何情况下都会结束**。
 *
 * ## 覆盖的真实缺陷
 *
 * 旧实现 `Migrator.awaitAndRelease() = runBlocking { await() }` 被 `MainActivity.onCreate()`
 * 直接调用：主线程同步等待迁移链跑完（迁移体里有 WorkManager 注册、SharedPreferences 读写、
 * 数据库读取）。本测试锁定三条不变量：
 *
 *  1. **初始化不阻塞调用线程**：`initialize()` 立刻返回，即便迁移体要等一个永不完成的信号；
 *  2. **同一次启动只跑一次**：重复 `initialize()` 不重复执行迁移；
 *  3. **失败也会结束**：迁移抛异常时 `await()` 正常返回 `false`，`finished` 置位，
 *     不会让启动页永远等下去。
 */
class MigratorStartupTest {

    @AfterEach
    fun tearDown() {
        Migrator.resetForTest()
    }

    @Test
    fun `initialize returns without waiting for a hanging migration`() {
        val marker = LongMarker()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()

        Migrator.initialize(
            old = 0,
            new = 1,
            migrations = listOf(
                Migration.of(Migration.ALWAYS) {
                    started.complete(Unit)
                    // 模拟"用户/系统导致的长时间迁移"：只有测试放行才会完成。
                    gate.await()
                    true
                },
            ),
            onMigrationComplete = {},
        )

        // 主要判据（与机器负载无关）：initialize 返回时迁移**尚未完成**，
        // 说明它没有同步等待整条迁移链。旧实现的 runBlocking 会在这里永远卡住。
        Migrator.finished.value shouldBe false

        // 次要判据：返回耗时远小于"永远等不到"的量级。上限放得很宽（10s），
        // 只为抓住"完全阻塞"这一种回归，不参与毫秒级性能判定。
        marker.elapsedMs() shouldBeLessThan 10_000L

        runBlocking { started.await() }
        Migrator.finished.value shouldBe false

        gate.complete(Unit)
        runBlocking { Migrator.awaitSafely() } shouldBe true
        Migrator.finished.value shouldBe true
        Migrator.failure.value shouldBe null
    }

    @Test
    fun `migration chain runs only once per process`() {
        val runs = AtomicInteger(0)
        repeat(3) {
            Migrator.initialize(
                old = 0,
                new = 1,
                migrations = listOf(
                    Migration.of(Migration.ALWAYS) {
                        runs.incrementAndGet()
                        true
                    },
                ),
                onMigrationComplete = {},
            )
        }

        runBlocking { Migrator.awaitSafely() }

        // 三次 initialize 只应执行一次迁移体。
        runs.get() shouldBe 1
        Migrator.finished.value shouldBe true
    }

    @Test
    fun `failed migration still settles instead of hanging startup`() {
        Migrator.initialize(
            old = 0,
            new = 1,
            migrations = listOf(
                Migration.of(Migration.ALWAYS) { throw IllegalStateException("boom") },
            ),
            onMigrationComplete = {},
        )

        // 必须能返回（不抛、不挂），并报告未成功。
        runBlocking { Migrator.awaitSafely() } shouldBe false
        Migrator.finished.value shouldBe true
        Migrator.failure.value shouldBe "boom"
    }

    @Test
    fun `await before initialize returns false instead of blocking`(): Unit = runBlocking {
        // 理论路径：迁移根本没启动（例如异常退出）。必须立即返回，不能挂起。
        Migrator.awaitSafely() shouldBe false
        Migrator.finished.value shouldBe false
    }

    @Test
    fun `await waits for completion rather than returning early`() {
        val gate = CompletableDeferred<Unit>()
        Migrator.initialize(
            // old=1 → VersionRangeMigrationStrategy，version=2f 的迁移在 (2..2) 区间内会被执行。
            old = 1,
            new = 2,
            migrations = listOf(
                Migration.of(2f) {
                    gate.await()
                    true
                },
            ),
            onMigrationComplete = {},
        )

        val done = CompletableDeferred<Boolean>()
        Thread { done.complete(runBlocking { Migrator.awaitSafely() }) }.start()

        // 迁移未放行前，await 不应该返回。
        Thread.sleep(300)
        done.isCompleted shouldBe false

        gate.complete(Unit)
        runBlocking { done.await() } shouldBe true
        Migrator.finished.value shouldBe true
    }

    /** 简单计时器（避免在测试里依赖 `System.currentTimeMillis` 的调用位置）。 */
    private class LongMarker {
        private val start = System.currentTimeMillis()
        fun elapsedMs(): Long = System.currentTimeMillis() - start
    }
}
