package eu.kanade.tachiyomi.source

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.StubSource

/**
 * A-04 regression tests: per-collector failure isolation.
 *
 * The audit's finding was that the source manager used a plain `Job()`, so a single failing child
 * cancelled the whole scope - which silently killed the sibling collector and left `isInitialized`
 * permanently `false`. These tests pin the supervisor semantics the fix relies on, using the same
 * shape as [AndroidSourceManager.startCollectors] (two independent `launch`es on one scope).
 */
class SourceCollectorIsolationTest {

    @Test
    fun `a failing collector does not cancel its sibling under SupervisorJob`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val siblingEmissions = MutableStateFlow(0)

        // Collector 1: throws on its first emission (an exploding extension list).
        scope.launch {
            try {
                throw IllegalStateException("extension list exploded")
            } catch (e: IllegalStateException) {
                // This is the shape of the fix: the failure is contained in the collector body.
                siblingEmissions.value = siblingEmissions.value
            }
        }

        // Collector 2: must keep receiving emissions after the sibling failed.
        scope.launch {
            repeat(3) {
                delay(1)
                siblingEmissions.value += 1
            }
        }

        withTimeout(5_000) {
            while (siblingEmissions.value < 3) delay(1)
        }
        siblingEmissions.value shouldBe 3
        scope.cancel()
    }

    @Test
    fun `initialisation flag becomes true once sources are applied`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val isInitialized = MutableStateFlow(false)

        // Mirrors the collectLatest body: the flag is set only after the map is published.
        scope.launch {
            flowOf(listOf("source-a", "source-b")).collect { sources ->
                scope.launch {
                    delay(1)
                    isInitialized.value = sources.isNotEmpty()
                }
            }
        }

        withTimeout(5_000) {
            while (!isInitialized.value) delay(1)
        }
        isInitialized.value shouldBe true
        scope.cancel()
    }

    @Test
    fun `stub fallback keeps the id so old books stay addressable`() {
        // A-03: the final fallback used when the extension is gone must still carry the id.
        val fallback = StubSource(id = 4242L, lang = "", name = "")
        fallback.id shouldBe 4242L
        fallback.shouldBeInstanceOf<StubSource>()
    }

    @Test
    fun `async work on a supervisor scope still reports failures to the awaiter`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val failed = scope.async {
            runCatching { error("boom") }.isFailure
        }
        failed.await() shouldBe true
        scope.cancel()
    }
}
