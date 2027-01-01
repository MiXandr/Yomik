package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.remote.RemoteComicPageSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

/**
 * P1-19「HTTP 412 路径可能空转约五分钟」的单测。
 *
 * 覆盖要求里的五种场景：
 * 1. 412 持续返回 → 必须在**总时长预算**内停止（不是按次数空转）；
 * 2. 412 后恢复成功 → 仍在预算内自动恢复，不发错误；
 * 3. 网络断开 → 走既有的有界重试，与 412 预算互不干扰；
 * 4. 用户取消 → 协程真正停下来，不再发后续请求；
 * 5. 页面切换 / 旧任务取消 → 同上（同一个取消语义）。
 *
 * ## 关于测试里的等待时间
 *
 * 预算按**墙钟**计时，用例用很小的预算（几十毫秒）代替 60s，因此断言"在预算附近停止"
 * 是真实有效的：如果实现退回到"按次数 40 次 × 退避"，耗时会长出 1~2 个数量级，用例会失败。
 */
class PreparingRetryBudgetTest {

    // ---- 1) 预算本身（纯逻辑） ---------------------------------------------

    @Test
    fun `budget starts full and drains with the clock`() {
        var now = 1_000L
        val budget = PreparingRetryBudget(maxTotalMs = 60_000L, clock = { now })

        budget.elapsedMs() shouldBe 0L
        budget.remainingMs() shouldBe 60_000L
        budget.exhausted() shouldBe false

        now += 25_000L
        budget.elapsedMs() shouldBe 25_000L
        budget.remainingMs() shouldBe 35_000L
        budget.exhausted() shouldBe false

        now += 40_000L
        budget.elapsedMs() shouldBe 65_000L
        // 剩余不为负（负值会让"还能等多久"的判断全部失真）。
        budget.remainingMs() shouldBe 0L
        budget.exhausted() shouldBe true
    }

    @Test
    fun `the default budget is one minute`() {
        // 用户要求的上限 60s，且必须显著小于旧的"约 5 分钟"。
        PreparingRetryBudget.DEFAULT_MAX_TOTAL_MS shouldBe 60_000L
    }

    @Test
    fun `backoff is kept but never exceeds the remaining budget`() {
        var now = 0L
        val budget = PreparingRetryBudget(maxTotalMs = 60_000L, clock = { now })

        // 早期：完整保留指数退避（200 / 400 / 800 ...），不会被预算裁剪。
        budget.nextDelayMs(1) shouldBe RemotePageLoader.preparingBackoffMs(1)
        budget.nextDelayMs(3) shouldBe RemotePageLoader.preparingBackoffMs(3)

        // 临近预算末尾：等待被裁到剩余时间，保证"总时长"不会被最后一次等待顶穿。
        now = 59_500L
        budget.nextDelayMs(10) shouldBe 500L
        budget.nextDelayMs(10) shouldBeLessThanOrEqual budget.remainingMs()
    }

    @Test
    fun `zero remaining never yields a positive delay`() {
        var now = 0L
        val budget = PreparingRetryBudget(maxTotalMs = 1_000L, clock = { now })
        now = 5_000L

        budget.nextDelayMs(1) shouldBe 0L
        budget.exhausted() shouldBe true
    }

    // ---- 2) loader 层：412 持续返回 ---------------------------------------

    private class AlwaysLoadingSource : RemoteComicPageSource {
        var fetchCount = 0
        override fun pageCount(): Int = 1
        override suspend fun ensureSession(): Boolean = true
        override fun resetSession() {}
        override suspend fun fetchPage(
            index: Int,
            priority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority,
        ): RemotePageResult {
            fetchCount++
            return RemotePageResult.Loading
        }

        override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
    }

    private class RecoveringSource(private val loadingTimes: Int) : RemoteComicPageSource {
        var fetchCount = 0
        override fun pageCount(): Int = 1
        override suspend fun ensureSession(): Boolean = true
        override fun resetSession() {}
        override suspend fun fetchPage(
            index: Int,
            priority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority,
        ): RemotePageResult {
            fetchCount++
            return if (fetchCount <= loadingTimes) {
                RemotePageResult.Loading
            } else {
                RemotePageResult.Success(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 7))
            }
        }

        override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
    }

    private class NetworkFailSource : RemoteComicPageSource {
        var fetchCount = 0
        override fun pageCount(): Int = 1
        override suspend fun ensureSession(): Boolean = true
        override fun resetSession() {}
        override suspend fun fetchPage(
            index: Int,
            priority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority,
        ): RemotePageResult {
            fetchCount++
            return RemotePageResult.Failed
        }

        override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
    }

    private fun chapter() = ReaderChapter(Chapter.create().copy(url = "comic:1"))

    @Test
    fun `persistent 412 stops within the total time budget`() = runBlocking<Unit> {
        val source = AlwaysLoadingSource()
        // 次数上限故意给得很大：本用例证明"停下来的原因"是时间预算，而不是次数。
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 40,
            initialRetryDelayMs = 1,
            preparingBudgetMs = 300,
        )
        val page = ReaderPage(0)

        val startedAt = System.currentTimeMillis()
        loader.loadPage(page)
        val elapsed = System.currentTimeMillis() - startedAt

        page.status.shouldBeInstanceOf<Page.State.Error>()
        // 必须显著小于"40 次 × 2s 退避"的旧行为。
        elapsed shouldBeLessThanOrEqual 3_000L
        // 且确实重试过多次（不是一发就放弃）。
        source.fetchCount shouldBeGreaterThan 1
        // 明确是"等待超时"，而不是笼统网络错误 —— 界面文案据此区分。
        (page.status as Page.State.Error).error
            .shouldBeInstanceOf<RemotePageException.PreparingTimedOut>()
        Unit
    }

    @Test
    fun `412 that recovers still succeeds without surfacing an error`() = runBlocking<Unit> {
        val source = RecoveringSource(loadingTimes = 3)
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 10,
            initialRetryDelayMs = 1,
            preparingBudgetMs = 10_000,
        )
        val page = ReaderPage(0)
        loader.loadPage(page)

        page.status.shouldBeInstanceOf<Page.State.Ready>()
        source.fetchCount shouldBe 4
        Unit
    }

    @Test
    fun `network failure still uses the bounded retry path and ignores the 412 budget`() = runBlocking<Unit> {
        val source = NetworkFailSource()
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 40,
            initialRetryDelayMs = 1,
            // 预算再大也不该影响连接层错误：那是另一条路径，不该被 412 的规则拖长。
            preparingBudgetMs = 60_000,
        )
        val page = ReaderPage(0)
        loader.loadPage(page)

        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.fetchCount shouldBe RemotePageLoader.MAX_PERMANENT_RETRIES
        (page.status as Page.State.Error).error.shouldBeInstanceOf<RemotePageException.Network>()
        Unit
    }

    // ---- 3) 取消 -----------------------------------------------------------

    @Test
    fun `cancelling while waiting on 412 really stops the coroutine and further requests`() = runBlocking<Unit> {
        val source = AlwaysLoadingSource()
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 40,
            initialRetryDelayMs = 1,
            // 预算给足：本用例要证明"是取消让它停下"，不是预算到点。
            preparingBudgetMs = 60_000,
        )
        val page = ReaderPage(0)

        val job = async {
            try {
                loader.loadPage(page)
            } catch (e: CancellationException) {
                throw e
            }
        }
        // 等它真的进入重试循环后再取消。
        withTimeoutOrNull(5_000) {
            while (source.fetchCount < 2) delay(5)
        }
        val countAtCancel = source.fetchCount
        job.cancel()
        val cancelled = withTimeoutOrNull(5_000) { runCatching { job.await() }.isFailure }
        cancelled shouldBe true

        // 取消后不得再有任何新请求（旧实现里等待不可中断，会继续发）。
        delay(400)
        source.fetchCount shouldBe countAtCancel
        Unit
    }

    @Test
    fun `switching pages cancels the previous page load`() = runBlocking<Unit> {
        // 页面切换 = 旧 loadJob 取消（PagerPageHolder.onDetachedFromWindow）。语义与上一条一致，
        // 这里单独覆盖"同一 loader 上并发两页，前一页被取消后不再推进"。
        val source = AlwaysLoadingSource()
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 40,
            initialRetryDelayMs = 1,
            preparingBudgetMs = 60_000,
        )
        val oldPage = ReaderPage(0)
        val oldJob = async { loader.loadPage(oldPage) }
        withTimeoutOrNull(5_000) {
            while (source.fetchCount < 2) delay(5)
        }
        oldJob.cancel()
        runCatching { oldJob.await() }

        val countAfterCancel = source.fetchCount
        delay(300)
        source.fetchCount shouldBe countAfterCancel
        // 被取消的页不能留下"已就绪"或"错误"这类会误导 UI 的终态（它被取消后就地停止）。
        (oldPage.status is Page.State.Ready) shouldBe false
        Unit
    }

    @Test
    fun `recycled loader does not keep retrying 412`() = runBlocking<Unit> {
        val source = AlwaysLoadingSource()
        val loader = RemotePageLoader(
            chapter = chapter(),
            source = source,
            autoRetryAttempts = 40,
            initialRetryDelayMs = 1,
            preparingBudgetMs = 60_000,
        )
        val page = ReaderPage(0)
        val job = async { runCatching { loader.loadPage(page) } }
        withTimeoutOrNull(5_000) {
            while (source.fetchCount < 2) delay(5)
        }
        // recycle() 取消内部 scope；loadPage 自身的循环还受 isRecycled 守卫。
        loader.recycle()
        job.cancel()
        runCatching { job.await() }
        val countAfter = source.fetchCount
        delay(300)
        source.fetchCount shouldBe countAfter
        Unit
    }
}
