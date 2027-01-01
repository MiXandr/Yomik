package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.remotemanga.RemoteComicRecoveryPolicy
import eu.kanade.tachiyomi.data.remotemanga.RemoteComicRecoveryPolicy.RecoveryStep
import eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate
import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.remote.RemoteComicPageSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/**
 * 电脑漫画（YACReader）页加载器 —— 与本地 PageLoader 完全一致的接口，接入 内置阅读器。
 *
 * - [getPages]：按 [RemoteComicPageSource.pageCount] 构建 ReaderPage 列表，**不下载图片**；
 *   若本地页数缓存 <=0（扫描中间态/过期），先 [RemoteComicPageSource.ensureSession]
 *   （openComic 会回写服务端 numpages）再读一次，避免空页列表打不开；
 * - [loadPage]：[RemoteComicPageSource.ensureSession]（openComic 建会话）→ [fetchPage]
 *   返回**可区分结果**（[RemotePageResult]），按语义分流：
 *   - [RemotePageResult.Loading]（412，服务端解压中）→ 在 `Page.State.LoadPage`（转圈）状态下
 *     快速退避自动重试，上限 [AUTO_RETRY_ATTEMPTS]；**不重置会话、不重新 openComic**（P5）；
 *   - [RemotePageResult.NoSession]（424，会话被清）→ 重置 opened 并重新 ensureSession（
 *     上限 [MAX_SESSION_REOPEN_ATTEMPTS]），自动自愈；
 *   - [RemotePageResult.NotFound]（404 语义见下）→ **受控恢复流程**（P1/P2/P3）；
 *   - [RemotePageResult.Failed]（连接层/其它非 200）→ 有界退避重试；
 * - **响应体校验**：`200` 但内容不是图片（认证页 HTML / 错误页文本 / 空字节）→ 抛
 *   [RemotePageException.NotAnImage] / [RemotePageException.EmptyPage]，不再把错误页喂给解码器
 *   （这是"部分文件夹图片打不开"最常见的伪装形态）；
 * - 网络错误 → `Page.State.Error`（Mihon Viewer 显示错误页并允许 Retry），不在主线程等待网络；
 * - **阅读进度上传**：loadPage 为页面钩子 → 800ms debounce → `uploadProgress`
 *   （RemoteIndexDb 1-based + /v2/sync）；recycle 时强制补刷最后一次。
 *   应用数据库 的 `chapters.read/last_page_read` 由 内置阅读器 原生写入（权威），本桥接只做镜像同步。
 *
 * ## 404 恢复流程（本类核心，对应任务 P1/P2/P3）
 *
 * 修复前：404 被直接判定为"页/漫画在服务器已失效"，同会话重试 2 次即报错，文案是
 * "找不到这一页，书库可能被重组过"。但按服务端源码与实测，404 至少有 4 种成因
 * （会话槽空 / 旧 libraryId / 页号越界 / 确实不存在），其中最最常见的是"会话槽空"
 * —— 客户端带了 `x-request-id`，服务端顺手建了个**空会话**，取页时 `comicFile == nullptr` → 404。
 *
 * 现在的分级恢复（全部有界）：
 *
 * ```
 * 第 1 次 404 → resetSession() + ensureSession()（重开漫画，服务端同会话重开仅 ~32ms）
 *                └─ 重读最新 numpages：若 目标页 >= numpages → 立即停止（P2）
 * 第 2 次 404 → refreshLibraryIndex()（GET /v2/libraries，按 UUID 重解析 libraryId，P3）
 *                └─ UUID 不存在 → 明确错误（绝不按名称兜底，防串库）
 * 第 3 次 404 → 停止重试，进入错误判定
 * ```
 *
 * 恢复期间页面保持转圈（`LoadPage`），不弹整页遮挡、不阻塞用户操作；
 * 失败时静默触发一次文件夹同步由上层（[RemoteComicPageSource] 的调用方）负责。
 */
class RemotePageLoader(
    private val chapter: ReaderChapter,
    private val source: RemoteComicPageSource,
    private val autoRetryAttempts: Int = AUTO_RETRY_ATTEMPTS,
    private val initialRetryDelayMs: Long = INITIAL_RETRY_DELAY_MS,
    /**
     * 412 重试的**总时长预算**（P1-19）。
     *
     * 次数上限只能约束"客户端发了几次请求"，约束不了"用户等了多久"：40 次 × 2s 退避 ≈ 80s
     * 纯等待。因此这里再加一道按墙钟时间的硬上限，先到者停。
     */
    private val preparingBudgetMs: Long = PreparingRetryBudget.DEFAULT_MAX_TOTAL_MS,
    /**
     * 页字节落盘用的磁盘缓存（P1-18）。默认注入进程级 [ChapterCache]（100MB DiskLruCache，
     * 与在线源共用同一套容量/淘汰策略，不新增第二份磁盘缓存）；null 时退化为纯内存行为。
     */
    private val pageCache: ChapterCache? = runCatching { Injekt.get<ChapterCache>() }.getOrNull(),
) : PageLoader() {

    override var isLocal: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 页字节落盘目标（P1-18）；null = 纯内存（旧行为）。 */
    private val pageDisk: RemotePageStore.Disk? = RemotePageStore.diskOf(pageCache)

    /** 最近一次成功加载的页 index（仅用于 recycle 判断是否曾加载过）。 */
    private var lastLoadedIndex = -1

    init {
        // 进度上传：**轮询 应用的 last_page_read**（仅在真实当前页变化——onPageSelected——
        // 时更新），Pager/Webtoon 通用，且不受 ViewPager 预载页复用影响。
        // debounce 语义：检测到变化后等待 POLL_MS 再上传（等价 ~800ms 防抖）。
        scope.launch {
            var last = chapter.chapter.last_page_read.toInt()
            while (true) {
                delay(PROGRESS_POLL_MS)
                val current = chapter.chapter.last_page_read.toInt()
                if (current != last) {
                    last = current
                    uploadLatestProgress()
                }
            }
        }
    }

    override suspend fun getPages(): List<ReaderPage> {
        var count = source.pageCount()
        if (count <= 0) {
            // num_pages 缓存缺失/过期（0/旧值）：先建会话（openComic 回写最新 numpages）再读。
            if (source.ensureSession()) count = source.pageCount()
        }
        return buildPages(count)
    }

    override suspend fun loadPage(page: ReaderPage) {
        // WebtoonPageHolder launches loadPage from its own coroutine; recycling the loader
        // (closing the reader / switching chapters) can race with that coroutine. A stale load
        // is simply dropped instead of throwing IllegalStateException("Check failed.") and
        // crashing the app.
        if (isRecycled) return
        try {
            if (!source.ensureSession()) {
                // 打开失败（openComic 404=漫画在电脑端已失效 / 连接失败）：错误页文案由
                // ExceptionFormatter 映射为 i18n 中文提示，不再直接暴露英文技术异常文本。
                page.status = Page.State.Error(
                    RemotePageException.NotFound("remote open failed: server offline or comic removed"),
                )
                return
            }
            // 进入"转圈等待"状态：服务端（YACReader）对大漫画是懒解压的，翻到尚未解压好的页
            // （412 → Loading）时，不要立刻报错让用户手动重试，而是像网络小说一样
            // 保持加载动画并自动重试；服务端解压到该页后自动返回图片并显示。
            page.status = Page.State.LoadPage
            var bytes: ByteArray? = null
            var loadingAttempts = 0
            var networkAttempts = 0
            var reopenAttempts = 0
            var recovery: RemoteComicRecoveryPolicy? = null
            // 记录最后一次失败，用于给出可区分的错误（而不是笼统的 "Failed to load page N"）。
            var lastFailure: RemotePageException? = null
            // 记录发起请求时的会话代次：返回时若代次已变（漫画被重开/切换），结果作废（P7）。
            var issuedGeneration = source.sessionGeneration
            // 412 的总时长预算：从**第一次真正开始等**就计时，含每次请求本身的耗时。
            val budget = PreparingRetryBudget(preparingBudgetMs)
            while (bytes == null && !isRecycled) {
                val priority = pagePriority(page)
                val result = source.fetchPage(page.index, priority)
                // P7：请求所属会话已切换 → 丢弃过期结果，不写入页面缓存。
                if (source.sessionGeneration != issuedGeneration) {
                    issuedGeneration = source.sessionGeneration
                    continue
                }
                when (result) {
                    is RemotePageResult.Success -> {
                        // 200 也要校验内容：认证页/错误页/空响应会以 200 返回，
                        // 直接交给解码器只会得到无法归因的解码失败。
                        try {
                            bytes = requireImagePayload(result.bytes)
                        } catch (e: RemotePageException) {
                            lastFailure = e
                            // 非图片/空响应属于硬失败：重试同一页不会变好，立即报错。
                            break
                        }
                    }
                    RemotePageResult.Loading -> {
                        // 仅 412 计入 AUTO_RETRY_ATTEMPTS 上限（服务端解压中，值得等待）。
                        // P5：412 是"文件正在打开/页正在解压"的状态问题，**不代表会话失效** ——
                        // 绝不能 resetSession() 或重新 openComic（重开只会重新排队开档，更慢）。
                        loadingAttempts++
                        lastFailure =
                            RemotePageException.StillPreparing("server still preparing page ${page.index + 1}")
                        // P1-19：两道闸门，先到者停 —— 次数上限 + 总时长预算。
                        if (loadingAttempts >= autoRetryAttempts) break
                        if (budget.exhausted()) break
                        // 等待时长取 min(指数退避, 剩余预算)：既保留退避，又绝不让等待本身
                        // 把总时长顶过预算。delay 可被取消，因此页面回收/切页时会立刻退出，
                        // 不会留下继续发请求的循环（取消后根本走不到下一次 fetchPage）。
                        delay(budget.nextDelayMs(loadingAttempts))
                    }
                    RemotePageResult.NoSession -> {
                        // 424：token 会话不存在（服务端重启/会话超时被清），重置后重新 openComic。
                        reopenAttempts++
                        lastFailure = RemotePageException.SessionLost("remote session lost for page ${page.index + 1}")
                        if (reopenAttempts > MAX_SESSION_REOPEN_ATTEMPTS) break
                        source.resetSession()
                        if (!source.ensureSession()) break
                        issuedGeneration = source.sessionGeneration
                    }
                    RemotePageResult.NotFound -> {
                        // 404：**不直接判定"页/漫画不存在"**，先按服务端行为做受控恢复（P1/P2/P3）。
                        val policy = recovery ?: RemoteComicRecoveryPolicy().also { recovery = it }
                        when (val step = policy.onNotFound(page.index)) {
                            RecoveryStep.ReopenSession -> {
                                // 第 1 次 404 → 受控重开会话（服务端会话槽空是最常见成因）。
                                lastFailure = RemotePageException.NotFound("page ${page.index + 1} not found on server")
                                logNotFoundRecovery(page, "reopen-session")
                                source.resetSession()
                                if (!source.ensureSession()) {
                                    lastFailure =
                                        RemotePageException.SessionLost("reopen failed for page ${page.index + 1}")
                                    break
                                }
                                issuedGeneration = source.sessionGeneration
                                // P2：用**最新** numpages 判定目标页是否还存在；越界立即停手。
                                policy.onOpened(source.pageCount())
                                if (isOutOfRange(page.index, source.pageCount())) {
                                    lastFailure = RemotePageException.PageOutOfRange(
                                        page = page.index + 1,
                                        numPages = source.pageCount(),
                                    )
                                    logNotFoundRecovery(page, "page-out-of-range-after-reopen")
                                    break
                                }
                                delay(NOT_FOUND_RECOVERY_DELAY_MS)
                            }
                            RecoveryStep.RefreshLibrary -> {
                                // 第 2 次连续 404 → 刷新书库索引并按 UUID 重解析 libraryId（P3）。
                                logNotFoundRecovery(page, "refresh-library")
                                val refreshed = source.refreshLibraryIndex()
                                if (!refreshed) {
                                    lastFailure = RemotePageException.LibraryChanged(
                                        "library uuid no longer matches for comic page ${page.index + 1}",
                                    )
                                    logNotFoundRecovery(page, "library-uuid-gone")
                                    break
                                }
                                if (!source.ensureSession()) {
                                    lastFailure = RemotePageException.SessionLost(
                                        "reopen after library refresh failed for page ${page.index + 1}",
                                    )
                                    break
                                }
                                issuedGeneration = source.sessionGeneration
                                policy.onOpened(source.pageCount())
                                // P2：重开之后页数可能变化，越界就不再重试。
                                if (isOutOfRange(page.index, source.pageCount())) {
                                    lastFailure = RemotePageException.PageOutOfRange(
                                        page = page.index + 1,
                                        numPages = source.pageCount(),
                                    )
                                    logNotFoundRecovery(page, "page-out-of-range-after-library-refresh")
                                    break
                                }
                                delay(NOT_FOUND_RECOVERY_DELAY_MS)
                            }
                            is RecoveryStep.PageOutOfRange -> {
                                // P2：目标页超出最新 numpages → 停止无意义重试。
                                lastFailure = RemotePageException.PageOutOfRange(step.requestedPage + 1, step.numPages)
                                logNotFoundRecovery(page, "page-out-of-range")
                                break
                            }
                            RecoveryStep.LibraryGone -> {
                                lastFailure = RemotePageException.LibraryChanged(
                                    "library uuid no longer exists for page ${page.index + 1}",
                                )
                                logNotFoundRecovery(page, "library-gone")
                                break
                            }
                            RecoveryStep.GiveUp -> {
                                lastFailure = lastFailure
                                    ?: RemotePageException.NotFound("page ${page.index + 1} not found on server")
                                logNotFoundRecovery(page, "give-up")
                                break
                            }
                            RecoveryStep.None -> break
                        }
                    }
                    RemotePageResult.Failed -> {
                        // 连接层失败/其它非 200：可能是瞬时网络抖动，有界退避重试。
                        networkAttempts++
                        lastFailure = RemotePageException.Network("network failure for page ${page.index + 1}")
                        if (networkAttempts >= MAX_PERMANENT_RETRIES) break
                        delay(retryDelayMs(networkAttempts - 1, initialRetryDelayMs))
                    }
                }
            }
            if (bytes == null || bytes.isEmpty()) {
                // P1-19：412 预算耗尽时给出**明确**的错误种类，而不是笼统的网络失败。
                // 界面据此显示"已停止等待，可点重试"，用户能主动重试而不用干等
                // （旧文案写"准备好后会自动显示"，但自动等待此时已经停了）。
                val failure = if (lastFailure is RemotePageException.StillPreparing && budget.exhausted()) {
                    RemotePageException.PreparingTimedOut(budget.elapsedMs())
                } else {
                    lastFailure
                }
                page.status = Page.State.Error(
                    failure ?: RemotePageException.Network("Failed to load page ${page.index + 1}"),
                )
                return
            }
            readyPage(page, bytes, pageDisk, pageCacheKey(page))
            if (page.index > lastLoadedIndex) lastLoadedIndex = page.index
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            page.status = Page.State.Error(e)
        }
    }

    /**
     * 页优先级（P4）：**当前正在显示的页面优先于远处预取页面**。
     *
     * 判据用 [ReaderChapter.requestedPage]：应用的 `ReaderViewModel.onPageSelected` →
     * `updateChapterProgress` 会把它写成当前可见页的 index，因此它是"用户此刻在看的页"
     * 的权威来源。与它相距不超过 [VISIBLE_WINDOW] 的页算可见页（对应 Pager 的
     * `offscreenPageLimit=1` 两侧页，必须立即加载才能顺滑翻页），其余一律按预取处理。
     *
     * 这样即便条漫一次性组合出很多页，远处页也只会占用预取配额（≤2），
     * 永远不会把可见页饿死。
     */
    private fun pagePriority(page: ReaderPage): RemotePageRequestGate.Priority {
        val current = chapter.requestedPage
        val distance = if (current >= 0) kotlin.math.abs(page.index - current) else 0
        return if (distance <= visibleWindow) {
            RemotePageRequestGate.Priority.VISIBLE
        } else {
            RemotePageRequestGate.Priority.PREFETCH
        }
    }

    /** 判断目标页是否超出最新页数（纯逻辑，供本类与单测共用）。 */
    internal fun isOutOfRange(pageIndex: Int, numPages: Int): Boolean =
        numPages > 0 && pageIndex >= numPages

    private fun logNotFoundRecovery(page: ReaderPage, action: String) {
        logcat(LogPriority.WARN) {
            "Remote: 404 recovery action=$action page=${page.index + 1} comic=${chapter.chapter.url}"
        }
    }

    /**
     * 页字节的缓存键（P1-18）。
     *
     * 必须**唯一且稳定**：
     *  - 稳定 → 回看同一页时能命中，不必重新下载/解压（这也是"缓存命中"的一半来源）；
     *  - 唯一 → 不同漫画/不同章（同名的 `page 0`）绝不能共用同一个 key，否则会显示别的页。
     *
     * 因此把「漫画+章节身份」和页 index 一起编码：`chapter.url` 在远程模型里是
     * `comic:{comicId}`，配合 mihon 侧 mangaId 足以区分不同漫画的同名章节。
     */
    private fun pageCacheKey(page: ReaderPage): String =
        "remote:${chapter.chapter.manga_id}:${chapter.chapter.url}#p${page.index}"

    /** 供 JVM 单测断言缓存键的唯一性（生产路径只用 [pageCacheKey]）。 */
    internal fun cacheKeyForTest(page: ReaderPage): String = pageCacheKey(page)

    override fun retryPage(page: ReaderPage) {
        if (page.status is Page.State.Error) {
            scope.launch { loadPage(page) }
        }
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        // 最后一次强刷（fire-and-forget，不阻塞调用线程；scope 取消前先补刷）。
        if (lastLoadedIndex >= 0) {
            CoroutineScope(Dispatchers.IO).launch { uploadLatestProgress() }
        }
        scope.cancel()
    }

    // ---- 阅读进度上传（内置阅读器 → RemoteIndexDb → /v2/sync） ----
    //
    // "当前页"以 应用的 `chapter.last_page_read` 为准（0-based，onPageSelected 精确更新），
    // 不用 loadPage 的页 index（预载页会偏大）。

    private suspend fun uploadLatestProgress() {
        val pageIndex = chapter.chapter.last_page_read.toInt()
        if (pageIndex < 0) return
        val numPages = source.pageCount().coerceAtLeast(pageIndex + 1)
        val (remotePage, read) = remoteProgress(pageIndex, numPages)
        source.uploadProgress(remotePage, read, numPages)
    }

    /**
     * "可见页"窗口半径：与当前页相距 ≤ 该值的页按可见页处理。
     *
     * 取 1 是为了对齐 Pager 的 `offscreenPageLimit = 1`（当前页 ±1 都需要立刻可用，
     * 否则翻页会卡）。更远的页只走预取配额（≤2），不会挤占可见页。
     */
    private val visibleWindow: Int = VISIBLE_WINDOW

    companion object {
        private const val PROGRESS_POLL_MS = 800L

        /** 可见页窗口半径（见 [visibleWindow]）。 */
        const val VISIBLE_WINDOW = 1

        /**
         * 页重试策略分级：
         * - [AUTO_RETRY_ATTEMPTS]：**仅 412（服务端解压中）**的最多自动探测次数（含首次），
         *   指数退避持续等待，解压完成自动恢复；
         * - [MAX_PERMANENT_RETRIES]：**连接层失败**的有界重试次数（404 走恢复流程，不在此列）；
         * - [MAX_SESSION_REOPEN_ATTEMPTS]：424（会话丢失）的重新 openComic 次数；
         * - 退避从 [INITIAL_RETRY_DELAY_MS] 指数增长，封顶 [MAX_RETRY_DELAY_MS]。
         */
        const val AUTO_RETRY_ATTEMPTS = 40
        const val MAX_PERMANENT_RETRIES = 2
        const val MAX_SESSION_REOPEN_ATTEMPTS = 3
        const val INITIAL_RETRY_DELAY_MS = 500L
        const val MAX_RETRY_DELAY_MS = 8_000L

        /**
         * 412（服务端准备中）的快速退避：200ms 起、指数增长、封顶 [PREPARING_MAX_DELAY_MS]。
         *
         * 为什么比通用退避快得多：412 是**短时**状态（开档/解压一页），客户端应尽快重试；
         * 通用退避 500ms→8s 会让"解压好了却还要干等 8 秒"显得非常慢。
         */
        const val PREPARING_INITIAL_DELAY_MS = 200L
        const val PREPARING_MAX_DELAY_MS = 2_000L

        /** 404 恢复动作之间的短等待（避免同页在恢复瞬间高频重发）。 */
        const val NOT_FOUND_RECOVERY_DELAY_MS = 250L

        /** 第 [attempt]（0-based）次探测失败后的等待时长（指数退避，封顶）。 */
        internal fun retryDelayMs(attempt: Int, initial: Long = INITIAL_RETRY_DELAY_MS): Long {
            if (attempt <= 0) return initial
            val shift = (attempt).coerceAtMost(4) // initial -> 2x -> 4x -> 8x -> 16x cap
            return (initial shl shift).coerceAtMost(MAX_RETRY_DELAY_MS)
        }

        /**
         * 412 的快速退避时长（[attempt] 从 1 开始）。
         *
         * 200ms → 400 → 800 → 1600 → 2000（封顶）。40 次累计约 60s，足够大包开档，
         * 又不会像 8s 退避那样让用户干等。
         */
        internal fun preparingBackoffMs(attempt: Int): Long {
            if (attempt <= 0) return PREPARING_INITIAL_DELAY_MS
            val shift = (attempt - 1).coerceAtMost(4)
            return (PREPARING_INITIAL_DELAY_MS shl shift).coerceAtMost(PREPARING_MAX_DELAY_MS)
        }

        /** 按页数构建 ReaderPage 列表（纯函数，可 JVM 测）。 */
        internal fun buildPages(numPages: Int): List<ReaderPage> {
            if (numPages <= 0) return emptyList()
            return List(numPages) { ReaderPage(it) }
        }

        /**
         * 把页字节挂到 page 上并置 Ready（纯函数，可 JVM 测）。
         *
         * P1-18：**不再**让 stream 闭包捕获整页字节数组。字节先尝试落盘到 [disk]，
         * 闭包只捕获缓存键（磁盘命中时每次现读文件）或——落盘失败时——内存字节（安全回退）。
         * 用返回值而非直接改 page，是为了让测试能断言"字节有没有被释放/落盘"。
         */
        internal fun readyPage(
            page: ReaderPage,
            bytes: ByteArray,
            disk: RemotePageStore.Disk? = null,
            cacheKey: String? = null,
        ): RemotePageStore.Stored {
            val stored = if (cacheKey != null) {
                RemotePageStore.store(disk, cacheKey, bytes)
            } else {
                RemotePageStore.Stored.InMemory(bytes)
            }
            page.stream = RemotePageStore.factory(disk, stored)
            page.status = Page.State.Ready
            return stored
        }

        /**
         * 进度换算（纯函数，可 JVM 测）：0-based 页 → RemoteIndexDb/YACReader 的 1-based 页码，
         * 并判断是否为末页（read）。`remotePage = mihonPage + 1`，不允许 off-by-one。
         */
        internal fun remoteProgress(pageIndex: Int, numPages: Int): Pair<Int, Boolean> {
            val safePages = numPages.coerceAtLeast(pageIndex + 1)
            return (pageIndex + 1) to (pageIndex >= safePages - 1)
        }
    }
}

/**
 * 远程漫画加载错误的**保留类型**（历史兼容）。
 *
 * 新代码请使用 [RemotePageException] 的具体子类（Network/NotFound/SessionLost/StillPreparing/
 * NotAnImage/EmptyPage/PageOutOfRange/LibraryChanged），以便界面与日志区分网络、权限、路径、格式与解码失败。
 * 该类型保留是因为既有调用点与 i18n 映射仍引用它。
 */
class RemoteSourceException(message: String) : IOException(message)
