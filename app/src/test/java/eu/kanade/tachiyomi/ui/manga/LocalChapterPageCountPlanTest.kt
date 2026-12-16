package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.loader.recycleFailedPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

/**
 * 本地漫画详情页页数统计的**调度逻辑**单测（纯函数，无 Android / 文件 IO）。
 *
 * 覆盖的核心不变量：
 * 1. 首屏只统计「预取窗口」，绝不统计全部章节（旧实现是 O(N 章 × 打开归档)）；
 * 2. 已统计 / 统计中的章节**永不重算**（幂等）；
 * 3. 滚动到某章节时补统计「该章节 + 邻章小窗口」，窗口为常数上界；
 * 4. 未统计的章节保持「未知」（不进 Map），不用估算值或 0 占位；
 * 5. 边界（单章、首/尾项、被过滤掉不在列表中的章节）不越界、不猜测。
 */
class LocalChapterPageCountPlanTest {

    private val none: Set<Long> = emptySet()

    @Test
    fun `prefetch window is capped and never takes all chapters`() {
        // 真机参考：本地漫画最多 200 章。预取窗口必须是常数，不能退化成全量。
        val ordered = (1L..200L).toList()
        val window = LocalChapterPageCountPlan.prefetchWindow(ordered, none, none)

        window.size shouldBe LocalChapterPageCountPlan.PREFETCH_WINDOW
        window.size shouldBeLessThan ordered.size
        // 从显示顺序顶部开始
        window shouldContainExactly (1L..LocalChapterPageCountPlan.PREFETCH_WINDOW.toLong()).toList()
    }

    @Test
    fun `prefetch window skips already counted and in-flight chapters`() {
        val ordered = (1L..30L).toList()
        val known = setOf(1L, 2L, 3L)
        val inFlight = setOf(4L)

        val window = LocalChapterPageCountPlan.prefetchWindow(ordered, known, inFlight)

        // 前 4 个被跳过，窗口随后续补齐，仍是固定大小
        window.size shouldBe LocalChapterPageCountPlan.PREFETCH_WINDOW
        window.first() shouldBe 5L
        // 2 * PREFETCH_WINDOW + 1 = 25，因此 5..16
        window shouldContainExactly (5L..16L).toList()
    }

    @Test
    fun `prefetch window on short comics returns only what is left`() {
        val ordered = listOf(10L, 20L, 30L)
        LocalChapterPageCountPlan.prefetchWindow(ordered, none, none) shouldContainExactly ordered
        // 全部已知 → 空（不会重复统计）
        LocalChapterPageCountPlan.prefetchWindow(ordered, ordered.toSet(), none).shouldBeEmpty()
    }

    @Test
    fun `prefetch window with non positive size is empty`() {
        LocalChapterPageCountPlan.prefetchWindow(listOf(1L, 2L), none, none, windowSize = 0).shouldBeEmpty()
        LocalChapterPageCountPlan.prefetchWindow(listOf(1L, 2L), none, none, windowSize = -3).shouldBeEmpty()
    }

    @Test
    fun `visible chapter plans itself plus constant neighbours only`() {
        val ordered = (1L..200L).toList()
        val plan = LocalChapterPageCountPlan.plan(
            ordered,
            visibleChapterId = 100L,
            knownChapterIds = none,
            inFlightChapterIds = none,
        )

        // 常数上界：2 * radius + 1，与漫画总章节数无关
        plan.size shouldBe LocalChapterPageCountPlan.NEIGHBOR_RADIUS * 2 + 1
        plan shouldContainExactlyInAnyOrder listOf(99L, 100L, 101L)
    }

    @Test
    fun `visible chapter never replans counted or in-flight chapters`() {
        val ordered = (1L..10L).toList()
        val plan = LocalChapterPageCountPlan.plan(
            orderedChapterIds = ordered,
            visibleChapterId = 5L,
            knownChapterIds = setOf(4L, 5L),
            inFlightChapterIds = setOf(6L),
        )
        // 4/5 已统计、6 在统计中 → 本次无需统计任何章节（幂等）
        plan.shouldBeEmpty()
    }

    @Test
    fun `plan is ordered by display order and idempotent`() {
        val ordered = listOf(70L, 60L, 50L, 40L) // 例如倒序显示
        val first = LocalChapterPageCountPlan.plan(ordered, 60L, none, none)
        first shouldContainExactly listOf(70L, 60L, 50L)

        // 第二次调用（已全部统计）→ 空，不会再算
        LocalChapterPageCountPlan.plan(ordered, 60L, first.toSet(), none).shouldBeEmpty()
    }

    @Test
    fun `plan clamps at list boundaries`() {
        val ordered = listOf(1L, 2L, 3L)
        LocalChapterPageCountPlan.plan(ordered, 1L, none, none) shouldContainExactly listOf(1L, 2L)
        LocalChapterPageCountPlan.plan(ordered, 3L, none, none) shouldContainExactly listOf(2L, 3L)
        LocalChapterPageCountPlan.plan(listOf(7L), 7L, none, none) shouldContainExactly listOf(7L)
    }

    @Test
    fun `prefetch window follows display order not database order`() {
        // 本地漫画默认 ALPHABET+ASC：DB 顺序（sourceOrder 降序）与实际显示顺序经常相反。
        // 首屏预取必须取**显示顺序**的顶部，否则窗口会浪费在屏幕外的章节上。
        val displayOrder = (1L..50L).toList()
        val dbOrder = displayOrder.reversed()

        val fromDisplay = LocalChapterPageCountPlan.prefetchWindow(displayOrder, none, none)
        val fromDb = LocalChapterPageCountPlan.prefetchWindow(dbOrder, none, none)

        fromDisplay shouldContainExactly (1L..LocalChapterPageCountPlan.PREFETCH_WINDOW.toLong()).toList()
        // 用 DB 顺序会取到完全相反的那一段——这就是调用点必须传 processedChapters 的原因。
        fromDisplay.intersect(fromDb.toSet()).shouldBeEmpty()
    }

    @Test
    fun `plan for unknown visible chapter does nothing`() {
        // 章节被过滤掉 / 数据已替换：不做任何猜测，返回空
        LocalChapterPageCountPlan.plan(
            orderedChapterIds = listOf(1L, 2L),
            visibleChapterId = 999L,
            knownChapterIds = none,
            inFlightChapterIds = none,
        ).shouldBeEmpty()
        LocalChapterPageCountPlan.plan(emptyList(), 1L, none, none).shouldBeEmpty()
    }

    @Test
    fun `scrolling through whole comic counts every chapter exactly once`() {
        // 模拟真实滚动：首屏预取 + 逐项可见回调，统计的章节必须覆盖全部且**无重复**。
        val ordered = (1L..200L).toList()
        val known = linkedSetOf<Long>()
        val neverKnown = mutableListOf<Long>()

        LocalChapterPageCountPlan.prefetchWindow(ordered, known, none).forEach { known.add(it) }

        for (id in ordered) {
            val inFlight = emptySet<Long>()
            val plan = LocalChapterPageCountPlan.plan(ordered, id, known, inFlight)
            plan.forEach {
                if (!known.add(it)) neverKnown.add(it) // 重复统计即失败
            }
        }

        neverKnown.shouldBeEmpty()
        // 全部章节最终都有精确页数（未统计的不会进 Map，滚动到就补上）
        known shouldContainExactly ordered
    }
}

/**
 * 加载失败路径的 loader 回收单测（JVM，不依赖 Android 运行时）。
 *
 * 真实泄漏路径（见 task-4 问题 B）：`ChapterLoader.loadChapter()` 先 `chapter.pageLoader = loader`
 * 再 `loader.getPages()`；`getPages()` 抛异常后 `ReaderViewModel.init()` 的 catch 只设 `initError`，
 * `ViewerChapters` 从未创建 → 该 chapter 从未 `ref()` 过 → 永不 `unref()` → `recycle()` 永不调用
 * → `RemotePageLoader` 的 800ms 进度轮询协程存活到进程结束。
 */
class FailedPageLoaderRecycleTest {

    /** 记录 recycle 次数的假 loader（recycle 幂等语义：只记次数，不重复抛错）。 */
    private class FakeLoader : PageLoader() {
        override var isLocal: Boolean = true
        var recycleCount = 0

        override suspend fun getPages(): List<eu.kanade.tachiyomi.ui.reader.model.ReaderPage> =
            error("page list empty")

        override fun recycle() {
            super.recycle()
            recycleCount++
        }
    }

    private fun chapter(): ReaderChapter =
        ReaderChapter(Chapter.create().copy(url = "manga/chapter1", name = "chapter1"))

    @Test
    fun `recycleFailedPageLoader recycles and clears the loader`() {
        val loader = FakeLoader()
        val chapter = chapter()
        chapter.pageLoader = loader

        chapter.recycleFailedPageLoader()

        loader.isRecycled shouldBe true
        loader.recycleCount shouldBe 1
        chapter.pageLoader shouldBe null
    }

    @Test
    fun `recycleFailedPageLoader is a no-op when no loader was assigned`() {
        val chapter = chapter()
        chapter.pageLoader = null

        chapter.recycleFailedPageLoader() // 不得抛异常

        chapter.pageLoader shouldBe null
    }

    @Test
    fun `recycleFailedPageLoader swallows recycle failures but still clears the reference`() {
        // 回收本身失败（例如底层流已关闭）也不能掩盖 loadChapter 的原始异常，
        // 且引用必须清空，否则 loader 仍被认为存活。
        val chapter = chapter()
        chapter.pageLoader = object : PageLoader() {
            override var isLocal: Boolean = true
            override suspend fun getPages(): List<eu.kanade.tachiyomi.ui.reader.model.ReaderPage> = emptyList()
            override fun recycle() {
                super.recycle()
                error("recycle boom")
            }
        }

        chapter.recycleFailedPageLoader()

        chapter.pageLoader shouldBe null
    }

    @Test
    fun `recycleFailedPageLoader twice is idempotent`() {
        val loader = FakeLoader()
        val chapter = chapter()
        chapter.pageLoader = loader

        chapter.recycleFailedPageLoader()
        chapter.recycleFailedPageLoader() // 引用已空 → 无第二次回收

        loader.recycleCount shouldBe 1
    }
}
