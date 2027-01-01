package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import tachiyomi.domain.chapter.model.Chapter
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** F10: verifies chapter ownership and loader recycling without Android framework services. */
class ReaderChapterLifecycleTest {

    private class ProbeLoader : PageLoader() {
        var recycleCalls = 0
        override var isLocal: Boolean = true
        override suspend fun getPages(): List<ReaderPage> = emptyList()
        override fun recycle() {
            if (isRecycled) return
            super.recycle()
            recycleCalls++
        }
    }

    private fun chapter() = ReaderChapter(Chapter.create().copy(url = "manga/ch1", name = "Ch 1"))

    @Test
    fun `unref during load does not close loader mid-read and publish drops instead`() {
        val c = chapter()
        c.ref()
        c.beginLoad()
        c.state = ReaderChapter.State.Loading

        c.unref() // drops refs 1 -> 0 while getPages is still conceptually in flight
        c.isReferenced() shouldBe false

        val loader = ProbeLoader()
        val published = c.publishLoaded(loader, listOf(ReaderPage(0)))

        published shouldBe false
        loader.recycleCalls shouldBe 1
        c.pageLoader shouldBe null
        (c.state is ReaderChapter.State.Wait) shouldBe true
    }

    @Test
    fun `normal referenced load publishes pages and recycles once when released`() {
        val c = chapter()
        c.ref()
        c.beginLoad()
        val loader = ProbeLoader()
        val pages = listOf(ReaderPage(0), ReaderPage(1))

        c.publishLoaded(loader, pages) shouldBe true
        (c.state is ReaderChapter.State.Loaded) shouldBe true
        loader.recycleCalls shouldBe 0

        c.unref()
        loader.recycleCalls shouldBe 1
        c.pageLoader shouldBe null
        // A redundant unref must not drive ref count negative or double-recycle.
        c.unref()
        loader.recycleCalls shouldBe 1
    }

    @Test
    fun `re-referencing after invalidation cancels discard decision for new load`() {
        val c = chapter()
        c.ref()
        c.beginLoad()
        c.unref() // invalidates in-flight load

        // User navigates back to this chapter before the old load finishes: refs goes back to 1,
        // a fresh load begins and clears discardWhenLoaded via beginLoad().
        c.ref()
        c.beginLoad()
        val loader = ProbeLoader()
        c.publishLoaded(loader, listOf(ReaderPage(0))) shouldBe true
        loader.recycleCalls shouldBe 0
    }

    @Test
    fun `stale unreferenced loaded chapter discards its loader`() {
        val c = chapter()
        val loader = ProbeLoader()
        c.publishLoaded(loader, listOf(ReaderPage(0))) shouldBe true

        // A task loaded an unreferenced chapter without discarding yet (stale generation check).
        c.discardIfUnreferenced()
        loader.recycleCalls shouldBe 1
        c.pageLoader shouldBe null
        (c.state is ReaderChapter.State.Wait) shouldBe true
    }

    @Test
    fun `abortLoad recycles only the task's own loader and respects cancelled state`() {
        val c = chapter()
        c.beginLoad()
        val ownLoader = ProbeLoader()
        val failure = IllegalStateException("network failed")

        c.abortLoad(ownLoader, failure, cancelled = false)
        ownLoader.recycleCalls shouldBe 1
        (c.state as ReaderChapter.State.Error).error shouldBe failure

        // Cancelled task leaves chapter in Wait so retry/preload can run again.
        c.beginLoad()
        val second = ProbeLoader()
        c.abortLoad(second, RuntimeException("cancel"), cancelled = true)
        second.recycleCalls shouldBe 1
        (c.state is ReaderChapter.State.Wait) shouldBe true
    }

    @Test
    fun `abortLoad from an older task never detaches a newer loader on the same chapter`() {
        val c = chapter()
        val current = ProbeLoader()
        c.publishLoaded(current, listOf(ReaderPage(0))) shouldBe true

        val staleLoader = ProbeLoader()
        c.abortLoad(staleLoader, RuntimeException("stale failure"), cancelled = false)

        staleLoader.recycleCalls shouldBe 1
        current.recycleCalls shouldBe 0
        c.pageLoader shouldBe current
    }

    @Test
    fun `ReaderChapter page loader release path stays consistent`() {
        val source = java.io.File(
            "app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/ChapterLoader.kt",
        ).let { if (it.isFile) it else java.io.File("../$it") }
        val text = source.readText()
        // Single-flight lock, cancelled branch, identity-aware cleanup, and reference guard all present.
        text.contains("chapter.loadMutex.withLock") shouldBe true
        text.contains("chapter.publishLoaded(loader, pages)") shouldBe true
        text.contains("chapter.abortLoad(createdLoader") shouldBe true
        text.contains("requireReference && !chapter.isReferenced()") shouldBe true
    }
}
