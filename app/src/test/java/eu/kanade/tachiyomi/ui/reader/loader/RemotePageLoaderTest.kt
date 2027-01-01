package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.remotemanga.RemoteComicRecoveryPolicy
import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.remote.RemoteComicPageSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

/**
 * RemotePageLoader 纯逻辑测试（fake RemoteComicPageSource，不依赖 Android/网络）。
 *
 * 覆盖：页数→ReaderPage、ByteArray→InputStream、412 自动重试直到恢复（转圈→Ready）、
 * 一直失败→Error、retryPage、进度桥接 0-based → 1-based 换算（含末页 read=true）、
 * 412 与永久错误的重试分级（404 类硬错误有界重试快速失败）、424 会话丢失自动重开、
 * pageCount<=0 时先 ensureSession 再读（服务端 numpages 回写后恢复）。
 *
 * 注意：JUnit 要求 @Test 方法返回 void，因此所有方法体用 `runBlocking<Unit>`；
 * 任何非 Unit 结尾的表达式（如 shouldBeInstanceOf 返回泛型）后必须补 `Unit`，
 * 否则整个测试类会被 JUnit 判定为无有效测试（"No tests found"）。
 */
class RemotePageLoaderTest {

    /**
     * 构造一段**真正的图片字节**（JPEG 魔数 + 便于校验的载荷）。
     *
     * 为什么不再直接用任意字节当夹具：loader 现在会校验 200 响应体确实是图片
     * （用于识别认证页/错误页/空响应），任意字节会被正确拒绝。
     * 测试夹具必须反映真实输入，不能用放宽产品校验的方式让测试通过。
     */
    private fun jpegPayload(vararg payload: Byte): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + payload

    private class FakePageSource(
        var pages: Int = 0,
        var bytes: ByteArray? = null,
        var openOk: Boolean = true,
        var failFirstFetches: Int = 0, // 前 N 次返回 Loading（412）
        var noSessionFetches: Int = 0, // 前 N 次返回 NoSession（424，触发重开会话）
        var failPermanently: Boolean = false, // 始终 Failed（连接层/硬错误）
        var pagesAfterOpen: Int? = null, // open 成功后 pageCount 的刷新值（模拟 numpages 回写）
        var notFoundFetches: Int = 0, // 前 N 次返回 NotFound（404）
        var libraryRefreshOk: Boolean = true, // refreshLibraryIndex 的结果
        var pagesAfterRefresh: Int? = null, // 库刷新 + 重开之后的新页数（P2 越界判定）
    ) : RemoteComicPageSource {
        var fetchCount = 0
        var openCalls = 0
        var opened = false

        var resetCalls = 0
        var libraryRefreshCalls = 0
        var lastPriority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority? = null

        override fun pageCount(): Int {
            // 库刷新后若给了新页数，以新值为准（模拟"文件被替换，页数变少"）。
            if (libraryRefreshCalls > 0 && pagesAfterRefresh != null) return pagesAfterRefresh!!
            return if (opened && pagesAfterOpen != null) pagesAfterOpen!! else pages
        }

        override suspend fun ensureSession(): Boolean {
            openCalls++
            if (!openOk) return false
            opened = true
            return true
        }

        override fun resetSession() {
            resetCalls++
            opened = false
        }

        override suspend fun refreshLibraryIndex(): Boolean {
            libraryRefreshCalls++
            return libraryRefreshOk
        }

        override val sessionGeneration: Long
            get() = resetCalls.toLong()

        override suspend fun fetchPage(
            index: Int,
            priority: eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority,
        ): RemotePageResult {
            lastPriority = priority
            fetchCount++
            if (failPermanently) return RemotePageResult.Failed
            if (fetchCount <= noSessionFetches) return RemotePageResult.NoSession
            if (fetchCount <= notFoundFetches) return RemotePageResult.NotFound
            if (!opened) return RemotePageResult.NoSession
            if (fetchCount <= failFirstFetches) return RemotePageResult.Loading
            return bytes?.let { RemotePageResult.Success(it) } ?: RemotePageResult.Failed
        }

        override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {}
    }

    private fun loader(
        source: RemoteComicPageSource,
        autoRetryAttempts: Int = 3,
        initialRetryDelayMs: Long = 1,
    ): RemotePageLoader {
        val chapter = ReaderChapter(Chapter.create().copy(url = "comic:1"))
        return RemotePageLoader(chapter, source, autoRetryAttempts, initialRetryDelayMs)
    }

    @Test
    fun `getPages builds one page per numPages`() = runBlocking<Unit> {
        loader(FakePageSource(pages = 0)).getPages().size shouldBe 0
        loader(FakePageSource(pages = 3)).getPages().size shouldBe 3
        loader(FakePageSource(pages = 1)).getPages().size shouldBe 1
        Unit
    }

    @Test
    fun `getPages refreshes count via ensureSession when cached count is zero`() = runBlocking<Unit> {
        // num_pages 缓存为 0/缺失：getPages 先 ensureSession（openComic 回写 numpages），
        // 再用刷新后的 pageCount 建页列表，避免空页列表打不开。
        val source = FakePageSource(pages = 0, pagesAfterOpen = 3)
        loader(source).getPages().size shouldBe 3
        source.openCalls shouldBe 1
        Unit
    }

    @Test
    fun `loadPage makes page ready with readable byte stream`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 2, bytes = jpegPayload(1, 2, 3, 4))
        val l = loader(source)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        page.stream!!().readBytes() shouldBe jpegPayload(1, 2, 3, 4)
        Unit
    }

    @Test
    fun `loadPage auto-retries 412-like failures until ready without manual retry`() = runBlocking<Unit> {
        // 服务端仍在解压（5 次 412 → Loading），之后该页就绪：应自动转圈重试并最终 Ready，无需用户点重试。
        val source = FakePageSource(pages = 1, bytes = jpegPayload(9), failFirstFetches = 5)
        val l = loader(source, autoRetryAttempts = 6, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        page.stream!!().readBytes() shouldBe jpegPayload(9)
        Unit
    }

    @Test
    fun `loadPage stays on loading state while server is still unpacking`() = runBlocking<Unit> {
        // 探测期间页面处于转圈（LoadPage），不立刻进入 Error。
        val source = FakePageSource(pages = 1, bytes = jpegPayload(5), failFirstFetches = 2)
        val l = loader(source, autoRetryAttempts = 5, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        Unit
    }

    @Test
    fun `loadPage fails fast on permanent network errors`() = runBlocking<Unit> {
        // 连接层失败（Failed）：只重试 MAX_PERMANENT_RETRIES 次后 Error，不空转。
        val source = FakePageSource(pages = 1, failPermanently = true)
        val l = loader(source, autoRetryAttempts = 40, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.fetchCount shouldBe RemotePageLoader.MAX_PERMANENT_RETRIES
        Unit
    }

    // ---- P1：404 受控恢复 ----

    @Test
    fun `first 404 reopens the session and then succeeds`() = runBlocking<Unit> {
        // 服务端会话槽空（最常见的 404 成因）：重开一次 openComic 即可自愈。
        val source = FakePageSource(pages = 3, bytes = jpegPayload(1), notFoundFetches = 1)
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        page.stream!!().readBytes() shouldBe jpegPayload(1)
        source.resetCalls shouldBe 1 // 触发了一次 resetSession
        source.libraryRefreshCalls shouldBe 0 // 首次 404 不刷新整库
        Unit
    }

    @Test
    fun `two consecutive 404s refresh the library index then succeed`() = runBlocking<Unit> {
        // P3：同一漫画连续两次 404 → 进入书库索引恢复并按 UUID 重解析。
        val source = FakePageSource(pages = 3, bytes = jpegPayload(2), notFoundFetches = 2)
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        source.libraryRefreshCalls shouldBe 1
        Unit
    }

    @Test
    fun `persistent 404 stops after bounded attempts and reports not found`() = runBlocking<Unit> {
        // 恢复后仍然 404：必须在有限次数（3 次）后停止，不无限重试。
        val source = FakePageSource(pages = 3, bytes = jpegPayload(1), notFoundFetches = Int.MAX_VALUE)
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.fetchCount shouldBe RemoteComicRecoveryPolicy.MAX_NOT_FOUND_ATTEMPTS
        Unit
    }

    // ---- P2：重开后会按最新 numpages 判定越界 ----

    @Test
    fun `404 stops immediately when page exceeds the latest numpages`() = runBlocking<Unit> {
        // 重开漫画后服务端只说有 2 页，而请求的是第 10 页 → 立即停止，不再重试。
        val source = FakePageSource(
            pages = 10,
            bytes = jpegPayload(1),
            notFoundFetches = Int.MAX_VALUE,
            pagesAfterOpen = 2,
        )
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(9)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        // 只发了 1 次请求：第一次 404 → 重开 → 发现越界 → 停止。
        source.fetchCount shouldBe 1
        val error = page.status as Page.State.Error
        error.error.shouldBeInstanceOf<RemotePageException.PageOutOfRange>()
        Unit
    }

    @Test
    fun `page out of range error carries the latest page count`() = runBlocking<Unit> {
        val source = FakePageSource(
            pages = 100,
            bytes = jpegPayload(1),
            notFoundFetches = Int.MAX_VALUE,
            pagesAfterOpen = 5,
        )
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(50)
        l.loadPage(page)
        val error = (page.status as Page.State.Error).error as RemotePageException.PageOutOfRange
        error.numPages shouldBe 5
        Unit
    }

    // ---- P3：UUID 不存在 → 明确错误，不串库 ----

    @Test
    fun `library uuid gone reports a library-changed error`() = runBlocking<Unit> {
        val source = FakePageSource(
            pages = 3,
            bytes = jpegPayload(1),
            notFoundFetches = Int.MAX_VALUE,
            libraryRefreshOk = false,
        )
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        (page.status as Page.State.Error).error.shouldBeInstanceOf<RemotePageException.LibraryChanged>()
        source.libraryRefreshCalls shouldBe 1
        Unit
    }

    // ---- P5：412 不当会话失效处理 ----

    @Test
    fun `412 retries keep the same session and never reset it`() = runBlocking<Unit> {
        // 412 = 文件正在打开/页正在解压，**不代表会话失效**：
        // 不应 resetSession、不应重新 openComic，只做快速退避重试。
        val source = FakePageSource(pages = 1, bytes = jpegPayload(3), failFirstFetches = 4)
        val l = loader(source, autoRetryAttempts = 8, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        source.resetCalls shouldBe 0
        source.openCalls shouldBe 1 // 只有最初那一次 ensureSession
        Unit
    }

    @Test
    fun `412 gives up after the bounded budget without touching the session`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 1, bytes = null, failFirstFetches = Int.MAX_VALUE)
        val l = loader(source, autoRetryAttempts = 5, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.resetCalls shouldBe 0
        source.fetchCount shouldBe 5
        (page.status as Page.State.Error).error.shouldBeInstanceOf<RemotePageException.StillPreparing>()
        Unit
    }

    @Test
    fun `412 backoff is fast at first and capped`() {
        RemotePageLoader.preparingBackoffMs(1) shouldBe 200L
        RemotePageLoader.preparingBackoffMs(2) shouldBe 400L
        RemotePageLoader.preparingBackoffMs(3) shouldBe 800L
        RemotePageLoader.preparingBackoffMs(4) shouldBe 1_600L
        RemotePageLoader.preparingBackoffMs(5) shouldBe 2_000L
        RemotePageLoader.preparingBackoffMs(40) shouldBe 2_000L
    }

    // ---- P4：优先级 ----

    @Test
    fun `page near the current one is requested with visible priority`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 50, bytes = jpegPayload(1))
        val chapter = ReaderChapter(Chapter.create().copy(url = "comic:1"))
        val l = RemotePageLoader(chapter, source, autoRetryAttempts = 3, initialRetryDelayMs = 1)
        chapter.requestedPage = 10
        l.loadPage(ReaderPage(9))
        source.lastPriority shouldBe eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority.VISIBLE
        Unit
    }

    @Test
    fun `distant page is requested with prefetch priority`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 200, bytes = jpegPayload(1))
        val chapter = ReaderChapter(Chapter.create().copy(url = "comic:1"))
        val l = RemotePageLoader(chapter, source, autoRetryAttempts = 3, initialRetryDelayMs = 1)
        chapter.requestedPage = 10
        l.loadPage(ReaderPage(120))
        source.lastPriority shouldBe eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate.Priority.PREFETCH
        Unit
    }

    @Test
    fun `loadPage reopens session after 424 no-session and succeeds`() = runBlocking<Unit> {
        // 424（会话丢失）：重置 opened 并重新 ensureSession，随后取页成功。
        val source = FakePageSource(pages = 1, bytes = jpegPayload(3), noSessionFetches = 2)
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        page.stream!!().readBytes() shouldBe jpegPayload(3)
        // 首次 ensureSession + 两次 424 后的重开 = 3 次 openComic
        source.openCalls shouldBe 3
        Unit
    }

    @Test
    fun `loadPage gives up after too many session reopen attempts`() = runBlocking<Unit> {
        // 服务端会话持续 424（重开后仍无会话）：达到 MAX_SESSION_REOPEN_ATTEMPTS 后 Error。
        val source = FakePageSource(pages = 1, noSessionFetches = Int.MAX_VALUE)
        val l = loader(source, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.openCalls shouldBe RemotePageLoader.MAX_SESSION_REOPEN_ATTEMPTS + 1
        Unit
    }

    @Test
    fun `loadPage reports error when session can not open`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 1, openOk = false)
        val l = loader(source)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        Unit
    }

    @Test
    fun `retryPage reloads an errored page after recovery`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 1, bytes = null)
        val l = loader(source, autoRetryAttempts = 3, initialRetryDelayMs = 1)
        val page = ReaderPage(0)
        l.loadPage(page)
        page.status.shouldBeInstanceOf<Page.State.Error>()
        source.bytes = jpegPayload(5)
        l.retryPage(page)
        delay(300)
        page.status.shouldBeInstanceOf<Page.State.Ready>()
        page.stream!!().readBytes() shouldBe jpegPayload(5)
        Unit
    }

    @Test
    fun `retry delay grows exponentially and is capped`() {
        RemotePageLoader.retryDelayMs(0) shouldBe 500L
        RemotePageLoader.retryDelayMs(1) shouldBe 1_000L
        RemotePageLoader.retryDelayMs(2) shouldBe 2_000L
        RemotePageLoader.retryDelayMs(3) shouldBe 4_000L
        RemotePageLoader.retryDelayMs(4) shouldBe 8_000L
        RemotePageLoader.retryDelayMs(10) shouldBe 8_000L
    }

    @Test
    fun `progress bridge converts 0-based page to 1-based remote page`() {
        // 0-based 0 → 1-based 1，未读完
        RemotePageLoader.remoteProgress(0, 3) shouldBe Pair(1, false)
        RemotePageLoader.remoteProgress(1, 3) shouldBe Pair(2, false)
        // 末页（0-based 2 = 3 页中的最后一页）→ 1-based 3 且 read = true
        RemotePageLoader.remoteProgress(2, 3) shouldBe Pair(3, true)
        // 2 页章节
        RemotePageLoader.remoteProgress(1, 2) shouldBe Pair(2, true)
        // 防御：numPages 小于 pageIndex 时按 pageIndex+1 兜底
        RemotePageLoader.remoteProgress(3, 2) shouldBe Pair(4, true)
        RemotePageLoader.remoteProgress(0, 1) shouldBe Pair(1, true)
    }

    @Test
    fun `loadPage does not crash when a page is loaded after recycle guard`() = runBlocking<Unit> {
        val source = FakePageSource(pages = 1)
        val l = loader(source)
        l.loadPage(ReaderPage(0))
        val fetchesBeforeRecycle = source.fetchCount
        l.recycle()
        // A page-holder coroutine can still call the old loader after recycle. That must be a
        // silent no-op, never IllegalStateException("Check failed.").
        l.loadPage(ReaderPage(0))
        source.fetchCount shouldBe fetchesBeforeRecycle
        Unit
    }
}
