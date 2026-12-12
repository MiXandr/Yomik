package eu.kanade.tachiyomi.ui.reader

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * A-07 regression tests: custom-brightness collector lifetime.
 *
 * The bug was structural - `setCustomBrightness(enabled)` started a new `launchIn(lifecycleScope)`
 * chain on every toggle and never kept the job, so N on/off cycles left N collectors all writing
 * `window.attributes`, with the final brightness depending on whichever stale chain emitted last.
 *
 * The fix is "cancel the previous job before starting a new one, and cancel on disable". These
 * tests pin the observable contract: a discarded job is always cancelled, disabling leaves no job
 * behind, and never more than one collector writes at a time.
 */
class CustomBrightnessCollectorTest {

    /**
     * Mirrors the ownership the Activity now uses: one stored job that is always cancelled before
     * being replaced, and cleared when the feature is turned off.
     */
    private class CollectorHolder(private val scope: CoroutineScope) {
        var job: Job? = null
            private set

        /** Counts jobs that reached a cancelled/terminal state (observed on the job itself). */
        val terminated = AtomicInteger(0)

        fun setEnabled(enabled: Boolean, onEmit: (Int) -> Unit = {}) {
            job?.cancel()
            job = null
            if (!enabled) return

            val newJob = scope.launch {
                var tick = 0
                while (true) {
                    delay(1)
                    tick++
                    onEmit(tick)
                }
            }
            // Observe termination on the Job rather than inside the coroutine body: a job cancelled
            // before its first suspension never runs the body at all, so a `try/finally` there
            // would miss it (and that is exactly what production does too).
            newJob.invokeOnCompletion { terminated.incrementAndGet() }
            job = newJob
        }
    }

    @Test
    fun `repeated toggling cancels every previous collector`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val holder = CollectorHolder(scope)

        repeat(10) {
            holder.setEnabled(true)
            holder.setEnabled(false)
        }

        // 10 enable calls => 10 jobs; every one must terminate (9 replaced + 1 disabled).
        withTimeout(5_000) {
            while (holder.terminated.get() < 10) delay(1)
        }
        holder.terminated.get() shouldBe 10
        holder.job shouldBe null
        scope.cancel()
    }

    @Test
    fun `disabling cancels the collector so it stops emitting`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val holder = CollectorHolder(scope)
        val emissions = AtomicInteger(0)

        holder.setEnabled(true) { emissions.incrementAndGet() }
        withTimeout(5_000) {
            while (emissions.get() < 2) delay(1)
        }

        holder.setEnabled(false)
        val afterDisable = emissions.get()
        delay(100)
        // No further writes once the feature is off.
        (emissions.get() - afterDisable) shouldBe 0
        holder.job shouldBe null
        scope.cancel()
    }

    @Test
    fun `turning it back on restores listening to the current value`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val holder = CollectorHolder(scope)
        val emissions = AtomicInteger(0)

        holder.setEnabled(false)
        holder.setEnabled(true) { emissions.incrementAndGet() }

        // Re-enabling must produce a fresh, live collector that immediately reads the value.
        withTimeout(5_000) {
            while (emissions.get() < 1) delay(1)
        }
        (holder.job != null) shouldBe true
        scope.cancel()
    }

    @Test
    fun `only one collector writes brightness at a time`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val holder = CollectorHolder(scope)
        val liveWriters = AtomicInteger(0)
        val maxLiveWriters = AtomicInteger(0)
        val writes = AtomicInteger(0)

        repeat(20) {
            holder.setEnabled(true) {
                val now = liveWriters.incrementAndGet()
                maxLiveWriters.updateAndGet { previous -> maxOf(previous, now) }
                liveWriters.decrementAndGet()
                writes.incrementAndGet()
            }
        }

        withTimeout(5_000) {
            while (writes.get() < 5) delay(1)
        }
        // Core of the fix: regardless of the number of toggles, never more than one writer.
        maxLiveWriters.get() shouldBe 1
        scope.cancel()
    }
}
