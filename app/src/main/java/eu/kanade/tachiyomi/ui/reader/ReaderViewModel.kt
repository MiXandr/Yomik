package eu.kanade.tachiyomi.ui.reader

import android.app.Application
import android.net.Uri
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.data.stats.ReadingTimeTracker
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.RebuildPagePin
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date
import kotlin.getValue
import kotlin.time.Clock

/**
 * Presenter used by the activity to perform background operations.
 */
class ReaderViewModel @JvmOverloads constructor(
    private val savedState: SavedStateHandle,
    private val sourceManager: SourceManager = Injekt.get(),
    private val imageSaver: ImageSaver = Injekt.get(),
    val readerPreferences: ReaderPreferences = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val upsertHistory: UpsertHistory = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val setMangaViewerFlags: SetMangaViewerFlags = Injekt.get(),
    private val getIncognitoState: GetIncognitoState = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val readingTimeTracker: ReadingTimeTracker = Injekt.get(),
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    /**
     * Ids of the manga and chapter the reader was launched with, taken from the activity intent.
     *
     * P2-24：两者都必须是 **可变** 的 —— `ReaderActivity` 是 `singleTask`，第二次打开漫画时
     * 不会重建 Activity，只会把新 Intent 送到 `onNewIntent`。那时必须把「当前在读哪本」整体
     * 切换到新漫画，否则会出现"点了新的却还在读旧的"。
     */
    var mangaId: Long = savedState.get<Long>("manga") ?: -1L
        private set
    private var initialChapterId = savedState.get<Long>("chapter") ?: -1L

    val hasValidArgs = mangaId != -1L && initialChapterId != -1L

    // Buffered so a preload completion cannot be dropped while the UI is busy or between
    // configuration changes (the old RENDEZVOUS trySend could fail permanently).
    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val eventFlow = eventChannel.receiveAsFlow()

    /** Monotonic identity of one reader session; bumped when the Activity opens another book. */
    private var sessionEpoch = 0L

    /** Monotonic identity of the latest chapter request; older tasks must not publish state. */
    private var loadGeneration = 0L

    /** The most recent viewer-driven or toolbar-driven chapter load, cancelled on switching. */
    private var activeChapterLoadJob: Job? = null

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The visible page index of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterPageIndex = savedState.get<Int>("page_index") ?: -1
        set(value) {
            savedState["page_index"] = value
            field = value
        }

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    /**
     * The time the chapter was started reading
     */
    private var chapterReadStartTime: Long? = null

    /**
     * P2-24：这些缓存**必须按当前漫画失效**，不能再用 `by lazy`。
     *
     * `by lazy` 一旦求值就永久固定：第二次通过 `onNewIntent` 打开**另一本**漫画时，
     * `chapterList` / `unfilteredChapterList` / `incognitoMode` 仍然是**上一本**漫画的结果 ——
     * 章节列表对不上 → `chapterList.first { chapterId == ... }` 抛 "Requested chapter not found"，
     * 或者更糟：拿旧书的章节列表去定位新书的 chapterId，串到别的书上去。
     * 改成「显式缓存 + [invalidateMangaScopedCaches]」后，换书时会一并清空。
     */
    private var unfilteredChapterListCache: List<tachiyomi.domain.chapter.model.Chapter>? = null

    private val unfilteredChapterList: List<tachiyomi.domain.chapter.model.Chapter>
        get() = unfilteredChapterListCache ?: run {
            val manga = manga!!
            runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = false) }
                .also { unfilteredChapterListCache = it }
        }

    /**
     * Chapter list for the active manga. It's retrieved lazily and should be accessed for the first
     * time in a background thread to avoid blocking the UI.
     */
    private var chapterListCache: List<ReaderChapter>? = null

    private val chapterList: List<ReaderChapter>
        get() = chapterListCache ?: buildChapterList().also { chapterListCache = it }

    private fun buildChapterList(): List<ReaderChapter> {
        val manga = manga!!
        val chapters = runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true) }

        val selectedChapter = chapters.find { it.id == chapterId }
            ?: error("Requested chapter of id $chapterId not found in chapter list")

        val chaptersForReader = when {
            (readerPreferences.skipRead.get() || readerPreferences.skipFiltered.get()) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        readerPreferences.skipRead.get() && it.read -> true
                        readerPreferences.skipFiltered.get() -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark)
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        return chaptersForReader
            .sortedWith(getChapterSort(manga, sortDescending = false))
            .run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(selectedChapter)
                } else {
                    this
                }
            }
            .map { it.toDbChapter() }
            .map(::ReaderChapter)
    }

    private var incognitoModeCache: Boolean? = null

    private val incognitoMode: Boolean
        get() = incognitoModeCache ?: getIncognitoState.await(manga?.source).also { incognitoModeCache = it }

    /**
     * P2-24：清空所有"按漫画"缓存。换书时必须调用，否则新漫画会读到旧漫画的章节列表/无痕状态。
     */
    private fun invalidateMangaScopedCaches() {
        unfilteredChapterListCache = null
        chapterListCache = null
        incognitoModeCache = null
    }

    /**
     * Whether the reader activity is currently in the foreground. Kept here so the reading-time
     * tracker is only armed once both the activity lifecycle *and* the chapter load are ready.
     */
    private var readerInForeground = false

    init {
        // To save state
        state.map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { currentChapter ->
                if (chapterPageIndex >= 0) {
                    // Restore from SavedState
                    currentChapter.requestedPage = chapterPageIndex
                } else if (!currentChapter.chapter.read) {
                    currentChapter.requestedPage = currentChapter.chapter.last_page_read
                }
                chapterId = currentChapter.chapter.id!!
            }
            .launchIn(viewModelScope)

        if (hasValidArgs) {
            viewModelScope.launch { init() }
        }
    }

    override fun onCleared() {
        // Final settle point: the activity lifecycle normally already settled the interval, and
        // the tracker's settle is idempotent, so this only covers teardown without onPause/onStop.
        readerInForeground = false
        readingTimeTracker.onReaderLeft()
        // Invalidate every task first: a preload / chapter continuation may still resume after
        // teardown and must never publish Loaded/Error or keep a newly-created loader alive.
        sessionEpoch++
        loadGeneration++
        activeChapterLoadJob?.cancel()
        activeChapterLoadJob = null

        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
        }
    }

    /**
     * Initializes this presenter with the [mangaId] and [initialChapterId] the reader was launched
     * with. This method will fetch the manga from the database and initialize the initial chapter.
     * Failures are reported through [State.initError].
     */
    private suspend fun init() {
        val expectedSession = sessionEpoch
        val expectedLoad = loadGeneration
        withIOContext {
            try {
                val manga = getManga.await(mangaId) ?: error("Requested manga of id $mangaId not found")
                sourceManager.isInitialized.first { it }
                if (expectedSession != sessionEpoch || expectedLoad != loadGeneration) {
                    return@withIOContext
                }
                mutableState.update { it.copy(manga = manga) }
                if (chapterId == -1L) chapterId = initialChapterId

                val context = Injekt.get<Application>()
                // A-03: suspending accessor - init() already runs on the IO context.
                val source = sourceManager.getOrStubSuspend(manga.source)
                loader = ChapterLoader(context, manga, source)

                loadChapter(
                    loader = loader!!,
                    chapter = chapterList.first { chapterId == it.chapter.id },
                    expectedSession = expectedSession,
                    expectedLoad = expectedLoad,
                    requireReference = false,
                )
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                if (expectedSession == sessionEpoch && expectedLoad == loadGeneration) {
                    mutableState.update { it.copy(initError = e) }
                }
            }
        }
    }

    /**
     * P2-24：切换漫画的**串行化闸门**。
     *
     * 快速连点不同漫画时，`onNewIntent` 可能被连续调用多次。若不加锁，两个 `init()` 会交错执行：
     * 后一次先写完 `manga`，前一次的 `loadChapter` 再把旧书的章节写进 state → 最终显示的书与
     * 用户最后一次点击不一致（"点了 B 却显示 A"）。用 Mutex（而不是丢弃后到请求）保证
     * **最后一次点击生效**：每次切换都在前一次完成后重新走一遍完整流程。
     */
    private val switchMutex = Mutex()

    /**
     * P2-24：`ReaderActivity` 是 `singleTask`，第二次打开漫画不会重建 Activity，而是走
     * `onNewIntent` → 这里。
     *
     * ## 必须做什么
     *
     * 1. **先结束旧的阅读会话**：旧书的阅读时长/历史必须在切换前落库，否则这段时长会记到新书上；
     * 2. **彻底丢弃旧书的一切状态**：章节列表缓存、无痕判定、旧 loader、旧 `ViewerChapters`
     *    （`unref()` 会回收旧 loader → 关闭归档句柄、取消远程 loader 的轮询协程、取消在途页请求）；
     * 3. **重置页/章游标**：`chapterPageIndex` 是"进程被杀后恢复到第几页"的存档位，换书后必须清掉，
     *    否则会拿旧书的页码去定位新书（旧书第 120 页 → 新书只有 5 页 → 越界/空页）；
     * 4. **重新走一遍与冷启动完全相同的 `init()`**：只有这样才能保证"第二次打开"和"第一次打开"
     *    是同一套流程（同一份代码路径），不会出现只在换书时才触发的分支。
     *
     * ## 相同漫画再次打开
     *
     * 点击同一本书的同一章（例如从通知/历史重复进入）也要重新加载：用户的心智模型是"我要看这一页"，
     * 而不是"忽略这次点击"。重载是幂等的，代价只是重新打开一次归档/重新读取页列表。
     *
     * @return true 表示已接受并开始切换；false 表示参数无效（调用方应直接 finish）。
     */
    fun loadNewIntent(newMangaId: Long?, newChapterId: Long?): Boolean {
        if (newMangaId == null || newChapterId == null) return false

        // Owned by ViewModel, not Activity.lifecycleScope: a rotation/destroy during the switch
        // must not leave the ViewModel half-cleared with no task left to finish initialization.
        viewModelScope.launch {
            switchMutex.withLock {
                switchToManga(newMangaId, newChapterId)
            }
        }
        return true
    }

    /** [loadNewIntent] 的实际切换体（调用方已持有 [switchMutex]）。 */
    private suspend fun switchToManga(newMangaId: Long, newChapterId: Long) {
        // Cancel and invalidate all old-book loads before releasing their loaders.
        sessionEpoch++
        loadGeneration++
        activeChapterLoadJob?.cancel()
        activeChapterLoadJob = null

        // 1. 旧会话收尾：阅读时长 + 历史写入（必须在清空 state 之前，否则 getCurrentChapter() 已为空）。
        onReaderLeft()
        runCatching { updateHistory() }

        // 2. 断开旧书的一切：先 unref 让 loader.recycle() 跑起来（关闭归档/取消在途请求），
        //    再丢弃引用。顺序不能反 —— unref 依赖 state 里仍然存在旧的 ViewerChapters。
        withUIContext {
            mutableState.value.viewerChapters?.unref()
            mutableState.update {
                it.copy(
                    manga = null,
                    initError = null,
                    viewerChapters = null,
                    bookmarked = false,
                    isLoadingAdjacentChapter = false,
                    currentPage = -1,
                    dialog = null,
                )
            }
        }
        // 旧 ChapterLoader 只是 record 持有者，真正的 PageLoader 已由上面的 unref().recycle() 释放；
        // 这里只清引用，绝不再 recycle 一次（recycle 虽幂等，但归档 reader 已关闭，语义上无必要）。
        loader = null

        // 3. 重置所有"按漫画"的游标与缓存。
        mangaId = newMangaId
        initialChapterId = newChapterId
        chapterId = newChapterId
        chapterPageIndex = -1
        chapterReadStartTime = null
        invalidateMangaScopedCaches()
        savedState["manga"] = newMangaId
        savedState["chapter"] = newChapterId
        savedState["chapter_id"] = newChapterId
        savedState["page_index"] = -1

        // 4. 与冷启动同一条路径（同一个 init()，不复制一份换书专用逻辑）。
        init()
    }

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        chapter: ReaderChapter,
        expectedSession: Long,
        expectedLoad: Long,
        requireReference: Boolean,
    ): ViewerChapters {
        loader.loadChapter(chapter, requireReference = requireReference)

        fun stale(): Boolean =
            expectedSession != sessionEpoch || expectedLoad != loadGeneration

        if (stale()) {
            chapter.discardIfUnreferenced()
            throw CancellationException("stale reader chapter load")
        }

        // Resolve the list only after confirming this task still belongs to the active book.
        val chapters = chapterList
        val chapterPos = chapters.indexOf(chapter)
        if (chapterPos < 0) {
            chapter.discardIfUnreferenced()
            throw CancellationException("chapter no longer belongs to the active book")
        }
        val newChapters = ViewerChapters(
            chapter,
            chapters.getOrNull(chapterPos - 1),
            chapters.getOrNull(chapterPos + 1),
        )

        var committed = false
        withUIContext {
            if (stale()) {
                chapter.discardIfUnreferenced()
                return@withUIContext
            }
            // ref/unref are side effects and must stay outside StateFlow.update (CAS retry would
            // otherwise run them more than once). Add new references before releasing the old set.
            newChapters.ref()
            val oldChapters = mutableState.value.viewerChapters
            mutableState.update {
                it.copy(
                    viewerChapters = newChapters,
                    bookmarked = newChapters.currChapter.chapter.bookmark,
                )
            }
            oldChapters?.unref()
            committed = true
        }
        if (!committed) throw CancellationException("stale reader chapter load")

        // The active chapter is only visible from here on. Starting/realigning the reading-stats
        // interval after the state update means it always tracks the chapter that is on screen,
        // covering the initial load, viewer-driven chapter changes and idle→next-chapter jumps.
        syncReadingStatsSession()

        return newChapters
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return

        activeChapterLoadJob?.cancel()
        val expectedSession = sessionEpoch
        val expectedLoad = ++loadGeneration
        activeChapterLoadJob = viewModelScope.launchIO {
            logcat { "Loading ${SensitiveLog.path(chapter.chapter.url)}" }

            updateHistory()

            try {
                loadChapter(
                    loader = loader,
                    chapter = chapter,
                    expectedSession = expectedSession,
                    expectedLoad = expectedLoad,
                    requireReference = true,
                )
                if (expectedSession == sessionEpoch && expectedLoad == loadGeneration) {
                    restartReadTimer()
                }
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Called when the user is going to load the prev/next chapter through the toolbar buttons.
     */
    private suspend fun loadAdjacent(chapter: ReaderChapter) {
        val loader = loader ?: return

        logcat { "Loading adjacent ${SensitiveLog.path(chapter.chapter.url)}" }

        activeChapterLoadJob?.cancel()
        val expectedSession = sessionEpoch
        val expectedLoad = ++loadGeneration
        val currentJob = currentCoroutineContext()[Job]
        activeChapterLoadJob = currentJob
        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        try {
            withIOContext {
                loadChapter(
                    loader = loader,
                    chapter = chapter,
                    expectedSession = expectedSession,
                    expectedLoad = expectedLoad,
                    requireReference = true,
                )
            }
            // Loading an adjacent chapter switches the active chapter, so the legacy history write
            // and the read timer restart here exactly as on a viewer-driven chapter change.
            if (expectedSession == sessionEpoch && expectedLoad == loadGeneration) {
                updateHistory()
                restartReadTimer()
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            logcat(LogPriority.ERROR, e)
        } finally {
            if (expectedSession == sessionEpoch && expectedLoad == loadGeneration) {
                mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
            }
            if (activeChapterLoadJob === currentJob) {
                activeChapterLoadJob = null
            }
        }
    }

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    suspend fun preload(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null) {
            // A viewer may have missed the first Reload event; make the wake-up idempotent.
            eventChannel.send(Event.ReloadViewerChapters)
            return
        }
        if (chapter.state == ReaderChapter.State.Loading) {
            return
        }

        val loader = loader ?: return
        val expectedSession = sessionEpoch
        val expectedLoad = loadGeneration

        // Only preload a chapter that still belongs to the active ViewerChapters (current/prev/next).
        // A preload continuing after a book switch must not reopen the old book's files.
        val active = state.value.viewerChapters ?: return
        if (chapter !== active.currChapter && chapter !== active.prevChapter && chapter !== active.nextChapter) {
            return
        }
        if (!chapter.isReferenced()) return

        try {
            logcat { "Preloading ${SensitiveLog.path(chapter.chapter.url)}" }
            loader.loadChapter(chapter, requireReference = true)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return
        }
        if (expectedSession != sessionEpoch || expectedLoad != loadGeneration || loader !== this.loader) {
            chapter.discardIfUnreferenced()
            return
        }
        val stillActive = state.value.viewerChapters
        if (stillActive == null ||
            (chapter !== stillActive.currChapter && chapter !== stillActive.prevChapter &&
                chapter !== stillActive.nextChapter)
        ) {
            chapter.discardIfUnreferenced()
            return
        }
        eventChannel.send(Event.ReloadViewerChapters)
    }

    fun onViewerLoaded(viewer: Viewer?) {
        mutableState.update {
            it.copy(viewer = viewer)
        }
    }

    /**
     * A-06: pins the in-memory reading position so a rebuilt viewer starts on the same page.
     *
     * Called before a viewer is destroyed (Activity teardown, configuration change, reading-mode
     * swap). Viewers apply [ReaderChapter.requestedPage] on their first layout while their
     * pager/recycler is still `GONE` — exactly the state a fresh viewer starts in. Without this the
     * new viewer would fall back to the chapter's persisted `last_page_read`, which the debounced
     * progress writer can leave behind, and the reader would appear to jump back a few pages after
     * a rotation or a dark-mode change.
     *
     * Idempotent, and a no-op when no page has been reported yet.
     */
    fun pinCurrentPageForRebuild() {
        val currentChapter = state.value.currentChapter ?: return
        val pageIndex = RebuildPagePin.pageIndex(state.value.currentPage) ?: return
        currentChapter.requestedPage = pageIndex
        chapterPageIndex = pageIndex
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     *
     * ## 落库节流（漫画阅读器性能审计发现 1）
     *
     * webtoon 惯性快滚时本方法每秒可触发十几次，旧实现每次都同步落一条 chapters UPDATE
     * （串行 IO 队列增长、WAL 膨胀，低端机拖住加载队列）。现在：
     *  - **内存状态立即更新**（页码指示器 / 恢复位 / `chapter.last_page_read`），零延迟；
     *  - DB 写合并为"停顿 [PROGRESS_SAVE_DEBOUNCE_MS] 后一次写"；
     *  - [flushPendingProgress] 在 ON_PAUSE 兜底立即落库 —— 退出/切后台不丢进度
     *    （与小说阅读器的 800ms 防抖同一取舍）。
     */
    fun onPageSelected(page: ReaderPage) {
        // InsertPage doesn't change page progress
        if (page is InsertPage) {
            return
        }

        val selectedChapter = page.chapter
        val pageIndex = page.index

        // 内存状态立即更新（不等 DB）：页码指示器跟手、进程重建恢复位正确。
        mutableState.update {
            it.copy(currentPage = pageIndex + 1)
        }
        selectedChapter.requestedPage = pageIndex
        chapterPageIndex = pageIndex
        selectedChapter.chapter.last_page_read = pageIndex

        if (!incognitoMode && page.status !is Page.State.Error) {
            pendingProgressSave = selectedChapter to pageIndex
            progressSaveJob?.cancel()
            progressSaveJob = viewModelScope.launchNonCancellable {
                delay(PROGRESS_SAVE_DEBOUNCE_MS)
                persistPendingProgress()
            }
        }

        if (selectedChapter != getCurrentChapter()) {
            logcat { "Setting ${SensitiveLog.path(selectedChapter.chapter.url)} as active" }
            loadNewChapter(selectedChapter)
        }

        eventChannel.trySend(Event.PageChanged)
    }

    /**
     * 立即把待写的章节进度落库（ON_PAUSE 兜底；幂等，无待写进度时是 no-op）。
     * 由 [ReaderActivity.onPause] 调用，保证节流不改变"退出时进度已保存"的既有保证。
     */
    fun flushPendingProgress() {
        progressSaveJob?.cancel()
        progressSaveJob = null
        val pending = pendingProgressSave ?: return
        pendingProgressSave = null
        viewModelScope.launchNonCancellable {
            persistChapterProgress(pending.first, pending.second)
        }
    }

    /** 待落库的（章节, 页码）；null = 没有未写入的进度。仅主线程读写。 */
    private var pendingProgressSave: Pair<ReaderChapter, Int>? = null
    private var progressSaveJob: Job? = null

    private suspend fun persistPendingProgress() {
        val pending = pendingProgressSave ?: return
        pendingProgressSave = null
        persistChapterProgress(pending.first, pending.second)
    }

    private suspend fun persistChapterProgress(readerChapter: ReaderChapter, pageIndex: Int) {
        if (readerChapter.pages?.lastIndex == pageIndex) {
            updateChapterProgressOnComplete(readerChapter)
        }
        updateChapter.await(
            ChapterUpdate(
                id = readerChapter.chapter.id!!,
                read = readerChapter.chapter.read,
                lastPageRead = readerChapter.chapter.last_page_read.toLong(),
            ),
        )
    }

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        // Capture the previous state first: only a real unread -> read transition may be counted,
        // re-opening an already-read chapter must not inflate the dashboard (contract §2.2).
        val wasRead = readerChapter.chapter.read

        readerChapter.chapter.read = true

        if (!wasRead && !incognitoMode) {
            readingTimeTracker.onChapterCompleted()
        }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        if (!markDuplicateAsRead) return

        val duplicateUnreadChapters = unfilteredChapterList
            .mapNotNull { chapter ->
                if (
                    !chapter.read &&
                    chapter.isRecognizedNumber &&
                    chapter.chapterNumber.toFloat() == readerChapter.chapter.chapter_number
                ) {
                    ChapterUpdate(id = chapter.id, read = true)
                } else {
                    null
                }
            }
        updateChapter.awaitAll(duplicateUnreadChapters)
    }

    fun restartReadTimer() {
        chapterReadStartTime = Clock.System.now().toEpochMilliseconds()

        readerInForeground = true
        syncReadingStatsSession()
    }

    /**
     * Keeps the reading-stats interval in sync with the chapter that is actually on screen.
     *
     * Deliberately separate from [restartReadTimer]'s `chapterReadStartTime` (which still feeds the
     * legacy `history.time_read`): the stats interval lives in the process-wide
     * [ReadingTimeTracker] because it must be capped, split across local midnight and settled by
     * the activity lifecycle rather than by chapter switches alone.
     *
     * `onReaderEntered` is idempotent for the same target and settles the previous interval before
     * opening a new one, so calling it again after a chapter switch both closes the old segment and
     * starts the new one without losing or double counting time (contract §2.1.6).
     *
     * Skipped entirely in incognito mode and while the reader is not in the foreground.
     */
    private fun syncReadingStatsSession() {
        if (!readerInForeground) return
        if (incognitoMode) return

        val current = getCurrentChapter() ?: return
        val currentManga = manga ?: return

        readingTimeTracker.onReaderEntered(
            module = ReadingModule.COMIC,
            entryId = currentManga.id,
            chapterId = current.chapter.id,
            // 来源判定：电脑漫画（YACReader 远程，source = RemoteMangaSource.ID）不得进入
            // 仪表盘统计；本地漫画与其它来源保持原口径。tracker 内部按同一份口径剔除。
            sourceId = currentManga.source,
        )
    }

    /**
     * Closes the reading-stats interval; safe to call repeatedly (settle is idempotent).
     */
    fun onReaderLeft() {
        readerInForeground = false
        readingTimeTracker.onReaderLeft()
    }

    /**
     * Saves the chapter last read history if incognito mode isn't on.
     */
    suspend fun updateHistory() {
        getCurrentChapter()?.let { readerChapter ->
            if (incognitoMode) return@let

            val chapterId = readerChapter.chapter.id!!
            val endTime = Date()
            val sessionReadDuration = chapterReadStartTime?.let { endTime.time - it } ?: 0

            upsertHistory.await(HistoryUpdate(chapterId, endTime, sessionReadDuration))
            chapterReadStartTime = null
        }
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     */
    suspend fun loadNextChapter() {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return
        loadAdjacent(nextChapter)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     */
    suspend fun loadPreviousChapter() {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return
        loadAdjacent(prevChapter)
    }

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    /**
     * Bookmarks the currently active chapter.
     */
    fun toggleChapterBookmark() {
        val chapter = getCurrentChapter()?.chapter ?: return
        val bookmarked = !chapter.bookmark
        chapter.bookmark = bookmarked

        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapter.id!!,
                    bookmark = bookmarked,
                ),
            )
        }

        mutableState.update {
            it.copy(
                bookmarked = bookmarked,
            )
        }
    }

    /**
     * 当前生效的阅读模式（解析后的 flag 值）。
     *
     * 旧数据中的 0（原「默认」）与 5（已删除的「条漫（页间有空隙）」）由
     * [ReadingMode.fromPreference] 统一归到条漫；未设置时跟随全局默认（新默认同样是条漫）。
     */
    fun getMangaReadingMode(): Int = ReadingMode.fromPreference(
        manga?.readingMode?.toInt() ?: readerPreferences.defaultReadingMode.get(),
    ).flagValue

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        val manga = manga ?: return
        // launchIO：原实现用 runBlocking(Dispatchers.IO) 在调用线程（主线程）同步等 DB 写+查完成，
        // 阻塞 UI 直到完成；这里与 setMangaOrientationType 一致改为后台协程。
        viewModelScope.launchIO {
            setMangaViewerFlags.awaitSetReadingMode(manga.id, readingMode.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultOrientationType.get()
        val orientation = ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt())
        return when {
            resolveDefault && orientation == ReaderOrientation.DEFAULT -> default
            else -> manga?.readerOrientation?.toInt() ?: default
        }
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        val manga = manga ?: return
        viewModelScope.launchIO {
            setMangaViewerFlags.awaitSetOrientation(manga.id, orientation.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    fun toggleCropBorders(): Boolean {
        val isPagerType = ReadingMode.isPagerType(getMangaReadingMode())
        return if (isPagerType) {
            readerPreferences.cropBorders.toggle()
        } else {
            readerPreferences.cropBordersWebtoon.toggle()
        }
    }

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            DiskUtil.MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openReadingModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.ReadingModeSelect) }
    }

    fun openOrientationModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.OrientationModeSelect) }
    }

    fun openPageDialog(page: ReaderPage) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page)) }
    }

    fun openSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.Settings) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga.get()) {
            DiskUtil.buildValidFilename(
                manga.title,
            )
        } else {
            ""
        }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(copyToClipboard: Boolean) {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                manga.editCover(Injekt.get(), stream())
                if (manga.isLocal() || manga.favorite) {
                    SetAsCoverResult.Success
                } else {
                    SetAsCoverResult.AddToLibraryFirst
                }
            } catch (e: Exception) {
                SetAsCoverResult.Error
            }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        val initError: Throwable? = null,
        val viewerChapters: ViewerChapters? = null,
        val bookmarked: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val currentPage: Int = -1,

        /**
         * Viewer used to display the pages (pager, webtoon, ...).
         */
        val viewer: Viewer? = null,
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        @IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object Settings : Dialog
        data object ReadingModeSelect : Dialog
        data object OrientationModeSelect : Dialog
        data class PageActions(val page: ReaderPage) : Dialog
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object PageChanged : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(val uri: Uri, val page: ReaderPage) : Event
        data class CopyImage(val uri: Uri) : Event
    }
}

/**
 * 章节进度落库的防抖窗口（见 [ReaderViewModel.onPageSelected]）：webtoon 快滚期间合并
 * 连续落库；ON_PAUSE 时由 [ReaderViewModel.flushPendingProgress] 立即兜底写入。
 */
private const val PROGRESS_SAVE_DEBOUNCE_MS = 500L
