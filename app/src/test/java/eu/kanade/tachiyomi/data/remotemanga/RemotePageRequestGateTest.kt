package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 取页并发闸门测试（P4）。
 *
 * 断言的是**真正的网络调用并发度**：`block` 里计数的就是"即将发出去的那次 HTTP 请求"，
 * 因此这里统计到的 `maxConcurrent` 就是实际网络请求的最大并发。
 */
class RemotePageRequestGateTest {

    @Test
    fun `never exceeds three concurrent page requests`() = runBlocking<Unit> {
        val gate = RemotePageRequestGate()
        val active = AtomicInteger(0)
        val maxSeen = AtomicInteger(0)
        val completed = AtomicInteger(0)

        val jobs = (0 until 24).map { page ->
            async(Dispatchers.Default) {
                gate.fetch("lib/comic", page, RemotePageRequestGate.Priority.PREFETCH) {
                    val now = active.incrementAndGet()
                    maxSeen.updateAndGet { current -> maxOf(current, now) }
                    delay(20)
                    active.decrementAndGet()
                    completed.incrementAndGet()
                    RemotePageResult.Failed
                }
            }
        }
        jobs.awaitAll()

        completed.get() shouldBe 24
        maxSeen.get() shouldBeLessThanOrEqual RemotePageRequestGate.MAX_CONCURRENT
        gate.maxObservedConcurrency shouldBeLessThanOrEqual RemotePageRequestGate.MAX_CONCURRENT
        Unit
    }

    @Test
    fun `prefetch alone can not occupy all slots so a visible page always runs immediately`() =
        runBlocking<Unit> {
            val gate = RemotePageRequestGate()
            val prefetchGate = CompletableDeferred<Unit>()
            val prefetchStarted = AtomicInteger(0)

            // 先塞满预取：它们会占住 MAX_LOW_PRIORITY 个槽位并阻塞。
            val prefetchJobs = (0 until 8).map { page ->
                launch(Dispatchers.Default) {
                    gate.fetch("lib/comic", page, RemotePageRequestGate.Priority.PREFETCH) {
                        prefetchStarted.incrementAndGet()
                        prefetchGate.await()
                        RemotePageResult.Failed
                    }
                }
            }
            // 等预取真正开跑，确保它们已占住配额。
            withTimeout(5_000) {
                while (prefetchStarted.get() < RemotePageRequestGate.MAX_LOW_PRIORITY) delay(5)
            }

            // 可见页必须能在预取全占的情况下立即完成（不被预取队列阻塞）。
            val visibleDone = CompletableDeferred<RemotePageResult>()
            launch(Dispatchers.Default) {
                val result = gate.fetch("lib/comic", 999, RemotePageRequestGate.Priority.VISIBLE) {
                    RemotePageResult.Success(byteArrayOf(1))
                }
                visibleDone.complete(result)
            }
            val visible = withTimeout(2_000) { visibleDone.await() }
            visible shouldBe RemotePageResult.Success(byteArrayOf(1))

            prefetchGate.complete(Unit)
            prefetchJobs.forEach { it.join() }
            Unit
        }

    @Test
    fun `duplicate requests for the same page share one network call`() = runBlocking<Unit> {
        val gate = RemotePageRequestGate()
        val calls = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()

        val first = async(Dispatchers.Default) {
            gate.fetch("lib/comic", 5, RemotePageRequestGate.Priority.VISIBLE) {
                calls.incrementAndGet()
                release.await()
                RemotePageResult.Success(byteArrayOf(7))
            }
        }
        // 让第一个真正进入网络阶段。
        withTimeout(5_000) { while (calls.get() == 0) delay(5) }

        val second = async(Dispatchers.Default) {
            gate.fetch("lib/comic", 5, RemotePageRequestGate.Priority.VISIBLE) {
                calls.incrementAndGet()
                RemotePageResult.Success(byteArrayOf(8))
            }
        }
        delay(50)
        release.complete(Unit)

        first.await() shouldBe RemotePageResult.Success(byteArrayOf(7))
        second.await() shouldBe RemotePageResult.Success(byteArrayOf(7))
        // 同页只发一次请求（去重生效）。
        calls.get() shouldBe 1
        Unit
    }

    @Test
    fun `different pages of the same comic are not deduplicated`() = runBlocking<Unit> {
        val gate = RemotePageRequestGate()
        val calls = AtomicInteger(0)
        listOf(1, 2, 3).map { page ->
            async(Dispatchers.Default) {
                gate.fetch("lib/comic", page, RemotePageRequestGate.Priority.VISIBLE) {
                    calls.incrementAndGet()
                    RemotePageResult.Success(byteArrayOf(page.toByte()))
                }
            }
        }.awaitAll()
        calls.get() shouldBe 3
        Unit
    }

    @Test
    fun `waiting request is cancelled when the user scrolls away`() = runBlocking<Unit> {
        val gate = RemotePageRequestGate()
        val blocker = CompletableDeferred<Unit>()
        val started = AtomicInteger(0)

        // 占满全部配额。
        val holders = (0 until RemotePageRequestGate.MAX_CONCURRENT).map { page ->
            launch(Dispatchers.Default) {
                gate.fetch("lib/comic", page, RemotePageRequestGate.Priority.VISIBLE) {
                    started.incrementAndGet()
                    blocker.await()
                    RemotePageResult.Failed
                }
            }
        }
        withTimeout(5_000) { while (started.get() < RemotePageRequestGate.MAX_CONCURRENT) delay(5) }

        val abandoned = AtomicInteger(0)
        val waiter = launch(Dispatchers.Default) {
            gate.fetch("lib/comic", 50, RemotePageRequestGate.Priority.PREFETCH) {
                abandoned.incrementAndGet()
                RemotePageResult.Failed
            }
        }
        delay(50)
        // 快速滚动：等待中的任务被取消，绝不会去发请求。
        waiter.cancel()
        waiter.join()

        blocker.complete(Unit)
        holders.forEach { it.join() }
        abandoned.get() shouldBe 0
        Unit
    }

    @Test
    fun `invalidateComic drops in-flight entries so a reopened session is not served stale data`() =
        runBlocking<Unit> {
            val gate = RemotePageRequestGate()
            val release = CompletableDeferred<Unit>()
            val started = AtomicInteger(0)

            val stale = async(Dispatchers.Default) {
                gate.fetch("3/2902", 0, RemotePageRequestGate.Priority.VISIBLE) {
                    started.incrementAndGet()
                    release.await()
                    RemotePageResult.NotFound
                }
            }
            withTimeout(5_000) { while (started.get() == 0) delay(5) }

            // 重开会话：旧的"同页在飞"登记必须作废，否则新会话会复用到旧结果。
            gate.invalidateComic("3/2902")

            val fresh = async(Dispatchers.Default) {
                gate.fetch("3/2902", 0, RemotePageRequestGate.Priority.VISIBLE) {
                    RemotePageResult.Success(byteArrayOf(1))
                }
            }
            fresh.await() shouldBe RemotePageResult.Success(byteArrayOf(1))

            release.complete(Unit)
            stale.await() shouldBe RemotePageResult.NotFound
            Unit
        }
}
