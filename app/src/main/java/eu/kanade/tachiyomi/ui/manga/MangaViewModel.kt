package eu.kanade.tachiyomi.ui.manga

import android.app.Application
import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.chaptersFiltered
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.chapter.getNextUnreadItem
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import eu.kanade.domain.chapter.model.toSChapter
import tachiyomi.domain.chapter.service.calculateChapterGap
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.floor

class MangaViewModel(
    private val context: Context,
    private val mangaId: Long,
    private val isFromSource: Boolean,
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    trackPreferences: TrackPreferences = Injekt.get(),
    readerPreferences: ReaderPreferences = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val getMangaAndChapters: GetMangaWithChapters = Injekt.get(),
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga = Injekt.get(),
    private val getAvailableScanlators: GetAvailableScanlators = Injekt.get(),
    private val getExcludedScanlators: GetExcludedScanlators = Injekt.get(),
    private val setExcludedScanlators: SetExcludedScanlators = Injekt.get(),
    private val setMangaChapterFlags: SetMangaChapterFlags = Injekt.get(),
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags = Injekt.get(),
    private val setReadStatus: SetReadStatus = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val addTracks: AddTracks = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
) : StateViewModel<MangaViewModel.State>(State.Loading) {

    companion object {
        val MANGA_ID_KEY = CreationExtras.Key<Long>()

        val IS_FROM_SOURCE_KEY = CreationExtras.Key<Boolean>()

        val Factory = viewModelFactory {
            initializer {
                MangaViewModel(
                    context = Injekt.get<Application>(),
                    mangaId = get(MANGA_ID_KEY)!!,
                    isFromSource = get(IS_FROM_SOURCE_KEY)!!,
                )
            }
        }
    }

    private val successState: State.Success?
        get() = state.value as? State.Success

    val manga: Manga?
        get() = successState?.manga

    val source: Source?
        get() = successState?.source

    private val isFavorited: Boolean
        get() = manga?.favorite ?: false

    private val allChapters: List<ChapterList.Item>?
        get() = successState?.chapters

    private val filteredChapters: List<ChapterList.Item>?
        get() = successState?.processedChapters

    val chapterSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val chapterSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkRead.get()

    private val skipFiltered by readerPreferences.skipFiltered.asState(viewModelScope)

    val isUpdateIntervalEnabled =
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateMangaRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val selectedChapterIds: HashSet<Long> = HashSet()

    /**
     * Helper function to update the UI state only if it's currently in success state
     */
    private inline fun updateSuccessState(func: (State.Success) -> State.Success) {
        mutableState.update {
            when (it) {
                State.Loading -> it
                is State.Success -> func(it)
            }
        }
    }

    /** 正在统计页数的本地章节 id（防止阅读进度等二次 emission 触发重复统计）。 */
    private val pageCountInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** 正在提取章节封面的本地章节 id（防止网格滚动重复触发提取）。 */
    private val chapterCoverInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /**
     * 首屏预取窗口是否已跑过。`combine` 会因 scanlator 过滤/阅读进度等多次 emission，
     * 预取只允许跑一次（其余章节靠 UI 可见性回调补统计）。
     */
    private var localPageCountPrefetched = false

    /**
     * 本地漫画章节实际可用页数统计。**只统计传入的这一批章节**（不再一次性统计全部章节）。
     *
     * 页数语义不变：仍由 [LocalSource.getChapterPageCount] 按与 Reader 页枚举同一套 Format 规则
     * 精确统计（不估、不截断）；结果写入 [State.Success.localChapterPageCounts]。
     * 触发方式见 [requestChapterPageCount]（UI 逐项可见性回调 → 小预取窗口）。
     *
     * 副作用/并发：`pageCountInFlight` 的加入是**同步**完成的（在调用线程上，即主线程），
     * 保证同一章节不会被并发重复统计；统计本身在 IO 线程完成，主线程不参与文件读取。
     */
    private fun countLocalChapterPages(manga: Manga, chapters: List<Chapter>) {
        // A-03: only LocalSource has page counts, and a library manga's source is always loaded,
        // so read it straight from the cache instead of going through the stub lookup on the
        // main thread.
        val localSource = Injekt.get<SourceManager>().get(manga.source) as? LocalSource ?: return
        val counted = successState?.localChapterPageCounts.orEmpty()
        val toCount = chapters.map { it.id }.filterNot { counted.containsKey(it) || pageCountInFlight.contains(it) }
        if (toCount.isEmpty()) return
        pageCountInFlight.addAll(toCount)
        val byId = chapters.associateBy { it.id }
        viewModelScope.launchIO {
            try {
                val counts = toCount.mapNotNull { id ->
                    val chapter = byId[id] ?: return@mapNotNull null
                    localSource.getChapterPageCount(chapter.toSChapter())?.let { id to it }
                }.toMap()
                if (counts.isNotEmpty()) {
                    updateSuccessState {
                        it.copy(localChapterPageCounts = it.localChapterPageCounts + counts)
                    }
                }
            } finally {
                pageCountInFlight.removeAll(toCount)
            }
        }
    }

    /**
     * 章节列表 / 网格里某一项被组合（= 进入可见范围）时调用：只统计**该章节 + 小预取窗口**，
     * 把首屏成本从 O(全部章节) 降到 O(可见章节 + 窗口内邻章)。
     *
     * 未滚动到的章节页数保持「未知」（[localChapterProgressText] 返回 null，行内不显示页数），
     * 滚动到时由同一条回调补统计——页数始终是精确值，不会出现估算值或 0 占位。
     *
     * 去重：已统计（`localChapterPageCounts`）与进行中（`pageCountInFlight`）的章节都不会重算。
     * 幂等：同一章节重复回调只会产生空计划，直接返回。
     */
    fun requestChapterPageCount(chapter: Chapter) {
        val state = successState ?: return
        if (!state.manga.isLocal()) return
        val plan = LocalChapterPageCountPlan.plan(
            orderedChapterIds = state.processedChapters.map { it.id },
            visibleChapterId = chapter.id,
            knownChapterIds = state.localChapterPageCounts.keys,
            inFlightChapterIds = pageCountInFlight,
        )
        if (plan.isEmpty()) return
        val byId = state.chapters.associateBy { it.chapter.id }
        val batch = plan.mapNotNull { byId[it]?.chapter }
        if (batch.isEmpty()) return
        countLocalChapterPages(state.manga, batch)
    }

    /**
     * 章节网格封面（网格模式按需调用）：本地章节首次进入网格时提取一次首图并缓存 URI，
     * 结果写入 [State.Success.localChapterCoverUris]。网格懒加载 → 只有可见章节会触发提取，
     * 不会整册重复解压；in-flight 去重防止滚动/重组重复请求。非本地漫画直接忽略。
     */
    fun requestChapterCover(chapter: Chapter) {
        val manga = successState?.manga ?: return
        if (!manga.isLocal()) return
        val current = successState?.localChapterCoverUris.orEmpty()
        if (current.containsKey(chapter.id) || chapterCoverInFlight.contains(chapter.id)) return
        chapterCoverInFlight.add(chapter.id)
        viewModelScope.launchIO {
            try {
                val localSource = Injekt.get<SourceManager>()
                    .getOrStubSuspend(manga.source) as? LocalSource ?: return@launchIO
                val uri = localSource.getChapterCoverUri(chapter.toSChapter()) ?: return@launchIO
                updateSuccessState {
                    it.copy(localChapterCoverUris = it.localChapterCoverUris + (chapter.id to uri))
                }
            } finally {
                chapterCoverInFlight.remove(chapter.id)
            }
        }
    }

    init {
        viewModelScope.launchIO {
            combine(
                getMangaAndChapters.subscribe(mangaId, applyScanlatorFilter = true).distinctUntilChanged(),
                getExcludedScanlators.subscribe(mangaId).distinctUntilChanged(),
                getAvailableScanlators.subscribe(mangaId).distinctUntilChanged(),
            ) { mangaAndChapters, excludedScanlators, availableScanlators ->
                Triple(mangaAndChapters, excludedScanlators, availableScanlators)
            }
                .collectLatest { (mangaAndChapters, excludedScanlators, availableScanlators) ->
                    updateSuccessState {
                        it.copy(
                            manga = mangaAndChapters.first,
                            chapters = mangaAndChapters.second.toChapterListItems(mangaAndChapters.first),
                            excludedScanlators = excludedScanlators,
                            availableScanlators = availableScanlators,
                        )
                    }
                    if (mangaAndChapters.first.isLocal()) {
                        // 首屏只统计**预取窗口**内的章节，其余章节等 UI 的可见性回调
                        // （[requestChapterPageCount]）再补统计。
                        //
                        // 顺序必须取**显示顺序**（`processedChapters`：已按 manga 的排序模式/
                        // 过滤条件加工过），不能取 `mangaAndChapters.second` 的 DB 顺序——
                        // 本地漫画默认是 ALPHABET+ASC，DB 顺序与显示顺序经常不同（甚至相反），
                        // 用 DB 顺序会把预取窗口浪费在屏幕外的章节上。
                        //
                        // 「只预取一次」：这个 combine 会因 scanlator 过滤/阅读进度等多次 emission
                        // （实测开页一次会来 2 次），若每次 emission 都跑一遍预取窗口，就会统计
                        // 2×PREFETCH_WINDOW 章（实测 24 章）而不是 12 章。用一次性标志收紧到 1 次；
                        // 之后的补统计全部走 UI 可见性回调，行为不变。
                        if (!localPageCountPrefetched) {
                            localPageCountPrefetched = true
                            val orderedIds = successState?.processedChapters.orEmpty().map { it.id }
                                .ifEmpty { mangaAndChapters.second.map { it.id } }
                            val prefetchIds = LocalChapterPageCountPlan.prefetchWindow(
                                orderedChapterIds = orderedIds,
                                knownChapterIds = successState?.localChapterPageCounts.orEmpty().keys,
                                inFlightChapterIds = pageCountInFlight,
                            )
                            if (prefetchIds.isNotEmpty()) {
                                val byId = mangaAndChapters.second.associateBy { it.id }
                                countLocalChapterPages(
                                    mangaAndChapters.first,
                                    prefetchIds.mapNotNull { byId[it] },
                                )
                            }
                        }
                    }
                }
        }

        viewModelScope.launchIO {
            val manga = getMangaAndChapters.awaitManga(mangaId)
            val chapters = getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = true)
                .toChapterListItems(manga)

            if (!manga.favorite) {
                setMangaDefaultChapterFlags.await(manga)
            }

            // 本地漫画默认章节正序：LocalSource 按文件名自然序【降序】返回章节
            // （Part3,Part2,Part1，Reader 依赖该顺序保证阅读序 Part1 在前），
            // sourceOrder=列表索引 → 选择器默认（sortDescending=true）按 sourceOrder 升序
            // 显示成 Part3→Part1。本地详情页唯一可达的排序模式是 ALPHABET，chapterFlags==0
            // 只可能由“从未设置过”产生（用户操作后该位域只会在 ALPHABET±方向间变化，不会回到 0），
            // 因此一次性把默认方向置为 ALPHABET+ASC，选择器即按名称自然正序显示 Part1→Part3。
            if (manga.isLocal() && manga.chapterFlags == 0L) {
                setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, Manga.CHAPTER_SORTING_ALPHABET)
            }

            val needRefreshInfo = !manga.initialized
            val needRefreshChapter = chapters.isEmpty()

            // Show what we have earlier
            mutableState.update {
                State.Success(
                    manga = manga,
                    source = Injekt.get<SourceManager>().getOrStubSuspend(manga.source),
                    isFromSource = isFromSource,
                    chapters = chapters,
                    availableScanlators = getAvailableScanlators.await(mangaId),
                    excludedScanlators = getExcludedScanlators.await(mangaId),
                    isRefreshingData = needRefreshInfo || needRefreshChapter,
                    dialog = null,
                    hideMissingChapters = libraryPreferences.hideMissingChapters.get(),
                )
            }

            // Start observe tracking since it only needs mangaId
            observeTrackers()

            // Fetch info-chapters when needed
            if ((needRefreshInfo || needRefreshChapter) && viewModelScope.isActive) {
                fetchAllFromSource(
                    manualFetch = false,
                    fetchDetails = needRefreshInfo,
                    fetchChapters = needRefreshChapter,
                )
            }

            // Initial loading finished
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true) {
        viewModelScope.launch {
            updateSuccessState { it.copy(isRefreshingData = true) }
            fetchAllFromSource(
                manualFetch = manualFetch,
                fetchDetails = true,
                fetchChapters = true,
            )
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    private suspend fun fetchAllFromSource(
        manualFetch: Boolean,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ) {
        val state = successState ?: return
        try {
            withUIContext {
                val update = updateMangaFromRemote(
                    source = state.source,
                    manga = state.manga,
                    fetchDetails = fetchDetails,
                    fetchChapters = fetchChapters,
                    manualFetch = manualFetch,
                )
                    .getOrThrow()

                if (manualFetch) {
                    // 手动刷新只更新数据（下载功能已移除）
                }
            }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: Exception) {
            val message = if (e is NoChaptersException) {
                context.stringResource(MR.strings.no_chapters_error)
            } else {
                logcat(LogPriority.ERROR, e)
                with(context) { e.formattedMessage }
            }

            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
        }
    }

    // Manga info - start

    fun toggleFavorite() {
        toggleFavorite(
            onRemoved = {},
        )
    }

    /**
     * Update favorite status of manga, (removes / adds) manga (to / from) library.
     */
    fun toggleFavorite(
        onRemoved: () -> Unit,
        checkDuplicate: Boolean = true,
    ) {
        val state = successState ?: return
        viewModelScope.launchIO {
            val manga = state.manga

            if (isFavorited) {
                // Remove from library
                if (updateManga.awaitUpdateFavorite(manga.id, false)) {
                    // Remove covers and update last modified in db
                    if (manga.removeCovers() != manga) {
                        updateManga.awaitUpdateCoverLastModified(manga.id)
                    }
                    withUIContext { onRemoved() }
                }
            } else {
                // Add to library
                // First, check if duplicate exists if callback is provided
                if (checkDuplicate) {
                    val duplicates = getDuplicateLibraryManga(manga)

                    if (duplicates.isNotEmpty()) {
                        updateSuccessState { it.copy(dialog = Dialog.DuplicateManga(manga, duplicates)) }
                        return@launchIO
                    }
                }

                // Now check if user previously set categories, when available
                val categories = getCategories()
                val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
                val defaultCategory = categories.find { it.id == defaultCategoryId }
                when {
                    // Default category set
                    defaultCategory != null -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        moveMangaToCategory(defaultCategory)
                    }

                    // Automatic 'Default' or no categories
                    defaultCategoryId == 0L || categories.isEmpty() -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launchIO
                        moveMangaToCategory(null)
                    }

                    // Choose a category
                    else -> showChangeCategoryDialog()
                }

                // Finally match with enhanced tracking when available
                addTracks.bindEnhancedTrackers(manga, state.source)
            }
        }
    }

    fun showChangeCategoryDialog() {
        val manga = successState?.manga ?: return
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getMangaCategoryIds(manga)
            updateSuccessState { successState ->
                successState.copy(
                    dialog = Dialog.ChangeCategory(
                        manga = manga,
                        initialSelection = categories.mapAsCheckboxState { it.id in selection },
                    ),
                )
            }
        }
    }

    fun showSetFetchIntervalDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState {
            it.copy(dialog = Dialog.SetFetchInterval(manga))
        }
    }

    fun setFetchInterval(manga: Manga, interval: Int) {
        viewModelScope.launchIO {
            if (
                updateManga.awaitUpdateFetchInterval(
                    // Custom intervals are negative
                    manga.copy(fetchInterval = -interval),
                )
            ) {
                val updatedManga = mangaRepository.getMangaById(manga.id)
                updateSuccessState { it.copy(manga = updatedManga) }
            }
        }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await(CategoryKind.COMIC).filterNot { it.isSystemCategory }
    }

    /**
     * Gets the category id's the manga is in, if the manga is not in a category, returns the default id.
     *
     * @param manga the manga to get categories from.
     * @return Array of category ids the manga is in, if none returns default id
     */
    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(categories)
        if (manga.favorite) return

        viewModelScope.launchIO {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    /**
     * Move the given manga to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveMangaToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveMangaToCategory(categoryIds)
    }

    private fun moveMangaToCategory(categoryIds: List<Long>) {
        viewModelScope.launchIO {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    /**
     * Move the given manga to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveMangaToCategory(category: Category?) {
        moveMangaToCategories(listOfNotNull(category))
    }

    // Manga info - end

    // Chapters list - start

    private fun List<Chapter>.toChapterListItems(manga: Manga): List<ChapterList.Item> {
        return map { chapter ->
            ChapterList.Item(
                chapter = chapter,
                selected = chapter.id in selectedChapterIds,
            )
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    fun chapterSwipe(chapterItem: ChapterList.Item, swipeAction: LibraryPreferences.ChapterSwipeAction) {
        viewModelScope.launch {
            executeChapterSwipeAction(chapterItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    private fun executeChapterSwipeAction(
        chapterItem: ChapterList.Item,
        swipeAction: LibraryPreferences.ChapterSwipeAction,
    ) {
        val chapter = chapterItem.chapter
        when (swipeAction) {
            LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                markChaptersRead(listOf(chapter), !chapter.read)
            }
            LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                bookmarkChapters(listOf(chapter), !chapter.bookmark)
            }
            LibraryPreferences.ChapterSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    /**
     * Returns the next unread chapter or null if everything is read.
     */
    fun getNextUnreadChapter(): Chapter? {
        val successState = successState ?: return null
        return successState.chapters.getNextUnreadItem(successState.manga)
    }

    fun markPreviousChapterRead(pointer: Chapter) {
        val manga = successState?.manga ?: return
        val chapters = filteredChapters.orEmpty().map { it.chapter }
        val prevChapters = if (manga.sortDescending()) chapters.asReversed() else chapters
        val pointerPos = prevChapters.indexOf(pointer)
        if (pointerPos != -1) markChaptersRead(prevChapters.take(pointerPos), true)
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param chapters the list of selected chapters.
     * @param read whether to mark chapters as read or unread.
     */
    fun markChaptersRead(chapters: List<Chapter>, read: Boolean) {
        toggleAllSelection(false)
        if (chapters.isEmpty()) return
        viewModelScope.launchIO {
            setReadStatus.await(
                read = read,
                chapters = chapters.toTypedArray(),
            )

            if (!read || successState?.hasLoggedInTrackers == false || autoTrackState == AutoTrackState.NEVER) {
                return@launchIO
            }

            refreshTrackers()

            val tracks = getTracks.await(mangaId)
            val maxChapterNumber = chapters.maxOf { it.chapterNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxChapterNumber > track.lastChapterRead }

            if (!shouldPromptTrackingUpdate) return@launchIO
            if (autoTrackState == AutoTrackState.ALWAYS) {
                trackChapter.await(context, mangaId, maxChapterNumber)
                withUIContext {
                    context.toast(context.stringResource(MR.strings.trackers_updated_summary, maxChapterNumber.toInt()))
                }
                return@launchIO
            }

            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.confirm_tracker_update, maxChapterNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                trackChapter.await(context, mangaId, maxChapterNumber)
            }
        }
    }

    private suspend fun refreshTrackers(
        refreshTracks: RefreshTracks = Injekt.get(),
    ) {
        refreshTracks.await(mangaId)
            .filter { it.first != null }
            .forEach { (track, e) ->
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data mangaId=$mangaId for service ${track!!.id}"
                }
                withUIContext {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track!!.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }

    /**
     * Bookmarks the given list of chapters.
     * @param chapters the list of chapters to bookmark.
     */
    fun bookmarkChapters(chapters: List<Chapter>, bookmarked: Boolean) {
        viewModelScope.launchIO {
            chapters
                .filterNot { it.bookmark == bookmarked }
                .map { ChapterUpdate(id = it.id, bookmark = bookmarked) }
                .let { updateChapter.awaitAll(it) }
        }
        toggleAllSelection(false)
    }

    /**
     * Sets the read filter and requests an UI update.
     * @param state whether to display only unread chapters or all chapters.
     */
    fun setUnreadFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_UNREAD
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_READ
        }
        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetUnreadFilter(manga, flag)
        }
    }

    /**
     * Sets the bookmark filter and requests an UI update.
     * @param state whether to display only bookmarked chapters or all chapters.
     */
    fun setBookmarkedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_BOOKMARKED
        }

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetBookmarkFilter(manga, flag)
        }
    }

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetDisplayMode(manga, mode)
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, sort)
        }
    }

    /**
     * 翻转当前章节排序方向（章节选择器「共 X 章」点击：正序 ↔ 倒序，不弹任何对话框）。
     * 排序模式保持当前模式不变，仅切换方向位。
     */
    fun flipChapterSortDirection() {
        val manga = successState?.manga ?: return

        viewModelScope.launchNonCancellable {
            setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, manga.sorting)
        }
    }

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            libraryPreferences.setChapterSettingsDefault(manga)
            if (applyToExisting) {
                setMangaDefaultChapterFlags.awaitAll()
            }
            snackbarHostState.showSnackbar(message = context.stringResource(MR.strings.chapter_settings_updated))
        }
    }

    fun resetToDefaultSettings() {
        val manga = successState?.manga ?: return
        viewModelScope.launchNonCancellable {
            setMangaDefaultChapterFlags.await(manga)
        }
    }

    fun toggleSelection(
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        updateSuccessState { successState ->
            val newChapters = successState.processedChapters.toMutableList().apply {
                val selectedIndex = successState.processedChapters.indexOfFirst { it.id == item.chapter.id }
                if (selectedIndex < 0) return@apply

                val selectedItem = get(selectedIndex)
                if ((selectedItem.selected && selected) || (!selectedItem.selected && !selected)) return@apply

                val firstSelection = none { it.selected }
                set(selectedIndex, selectedItem.copy(selected = selected))
                selectedChapterIds.addOrRemove(item.id, selected)

                if (selected && fromLongPress) {
                    if (firstSelection) {
                        selectedPositions[0] = selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else {
                        // Try to select the items in-between when possible
                        val range: IntRange
                        if (selectedIndex < selectedPositions[0]) {
                            range = selectedIndex + 1..<selectedPositions[0]
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            range = (selectedPositions[1] + 1)..<selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Just select itself
                            range = IntRange.EMPTY
                        }

                        range.forEach {
                            val inbetweenItem = get(it)
                            if (!inbetweenItem.selected) {
                                selectedChapterIds.add(inbetweenItem.id)
                                set(it, inbetweenItem.copy(selected = true))
                            }
                        }
                    }
                } else if (!fromLongPress) {
                    if (!selected) {
                        if (selectedIndex == selectedPositions[0]) {
                            selectedPositions[0] = indexOfFirst { it.selected }
                        } else if (selectedIndex == selectedPositions[1]) {
                            selectedPositions[1] = indexOfLast { it.selected }
                        }
                    } else {
                        if (selectedIndex < selectedPositions[0]) {
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            selectedPositions[1] = selectedIndex
                        }
                    }
                }
            }
            successState.copy(chapters = newChapters)
        }
    }

    fun toggleAllSelection(selected: Boolean) {
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map {
                selectedChapterIds.addOrRemove(it.id, selected)
                it.copy(selected = selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun invertSelection() {
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map {
                selectedChapterIds.addOrRemove(it.id, !it.selected)
                it.copy(selected = !it.selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    // Chapters list - end

    // Track sheet - start

    private fun observeTrackers() {
        val manga = successState?.manga ?: return

        viewModelScope.launchIO {
            combine(
                getTracks.subscribe(manga.id).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { mangaTracks, loggedInTrackers ->
                // Show only if the service supports this manga's source
                val supportedTrackers = loggedInTrackers.filter { (it as? EnhancedTracker)?.accept(source!!) ?: true }
                val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                val supportedTrackerTracks = mangaTracks.filter { it.trackerId in supportedTrackerIds }
                supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
            }
                .distinctUntilChanged()
                .collectLatest { (trackingCount, hasLoggedInTrackers) ->
                    updateSuccessState {
                        it.copy(
                            trackingCount = trackingCount,
                            hasLoggedInTrackers = hasLoggedInTrackers,
                        )
                    }
                }
        }
    }

    // Track sheet - end

    sealed interface Dialog {
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class SetFetchInterval(val manga: Manga) : Dialog
        data object SettingsSheet : Dialog
        data object TrackSheet : Dialog
        data object FullCover : Dialog
    }

    fun dismissDialog() {
        updateSuccessState { it.copy(dialog = null) }
    }

    fun showSettingsDialog() {
        updateSuccessState { it.copy(dialog = Dialog.SettingsSheet) }
    }

    fun showTrackDialog() {
        updateSuccessState { it.copy(dialog = Dialog.TrackSheet) }
    }

    fun showCoverDialog() {
        updateSuccessState { it.copy(dialog = Dialog.FullCover) }
    }

    fun showMigrateDialog(duplicate: Manga) {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.Migrate(target = manga, current = duplicate)) }
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        viewModelScope.launchIO {
            setExcludedScanlators.await(mangaId, excludedScanlators)
        }
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val manga: Manga,
            val source: Source,
            val isFromSource: Boolean,
            val chapters: List<ChapterList.Item>,
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            val isRefreshingData: Boolean = false,
            val dialog: Dialog? = null,
            val hideMissingChapters: Boolean = false,
            /** 本地漫画章节 → 实际可用页数（需求四/五第二行页数信息）。仅本地漫画填充；远程恒为空。 */
            val localChapterPageCounts: Map<Long, Int> = emptyMap(),
            /** 本地漫画章节 → 章节封面缓存 URI（网格模式按需提取一次）。仅本地漫画填充；远程恒为空。 */
            val localChapterCoverUris: Map<Long, String> = emptyMap(),
        ) : State {
            val processedChapters by lazy {
                chapters.applyFilters(manga).toList()
            }

            val isAnySelected by lazy {
                chapters.fastAny { it.selected }
            }

            val chapterListItems by lazy {
                if (hideMissingChapters) {
                    return@lazy processedChapters
                }

                processedChapters.insertSeparators { before, after ->
                    val (lowerChapter, higherChapter) = if (manga.sortDescending()) {
                        after to before
                    } else {
                        before to after
                    }
                    if (higherChapter == null) return@insertSeparators null

                    if (lowerChapter == null) {
                        floor(higherChapter.chapter.chapterNumber)
                            .toInt()
                            .minus(1)
                            .coerceAtLeast(0)
                    } else {
                        calculateChapterGap(higherChapter.chapter, lowerChapter.chapter)
                    }
                        .takeIf { it > 0 }
                        ?.let { missingCount ->
                            ChapterList.MissingCount(
                                id = "${lowerChapter?.id}-${higherChapter.id}",
                                count = missingCount,
                            )
                        }
                }
            }

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                get() = scanlatorFilterActive || manga.chaptersFiltered()

            /**
             * Applies the view filters to the list of chapters obtained from the database.
             * @return an observable of the list of chapters filtered and sorted.
             */
            private fun List<ChapterList.Item>.applyFilters(manga: Manga): Sequence<ChapterList.Item> {
                val unreadFilter = manga.unreadFilter
                val bookmarkedFilter = manga.bookmarkedFilter
                return asSequence()
                    .filter { (chapter) -> applyFilter(unreadFilter) { !chapter.read } }
                    .filter { (chapter) -> applyFilter(bookmarkedFilter) { chapter.bookmark } }
                    .sortedWith { (chapter1), (chapter2) -> getChapterSort(manga).invoke(chapter1, chapter2) }
            }
        }
    }
}

@Immutable
sealed class ChapterList {
    @Immutable
    data class MissingCount(
        val id: String,
        val count: Int,
    ) : ChapterList()

    @Immutable
    data class Item(
        val chapter: Chapter,
        val selected: Boolean = false,
    ) : ChapterList() {
        val id = chapter.id
    }
}

/**
 * 本地漫画章节页数统计的**纯函数调度器**（无 Android / IO 依赖，JVM 单测直接覆盖）。
 *
 * 背景：章节页数只有打开归档/目录后才能准确得到（`LocalSource.getChapterPageCount`，
 * 与 Reader 页枚举同一套 Format 规则）。旧实现进入详情页就把**全部章节**一次性丢进 IO，
 * 成本 = N 章 × 打开归档；而详情页列表是 `LazyColumn` / `LazyVerticalGrid`，只有可见项需要页数。
 *
 * 本对象只决定「该统计哪些章节」，不负责统计本身：
 * - [prefetchWindow]：首屏按列表显示顺序预取顶部一小段；
 * - [plan]：UI 报告某项可见时，返回「该章节 + 左右邻章小窗口」中尚未统计的部分。
 *
 * 硬约束：
 * - 绝不用估算值/0 占位冒充真实页数：没统计到 = 不进 Map = UI 显示「未知」（行内不显示页数）；
 * - 绝不重复统计：已统计（`known`）与统计中（`inFlight`）的章节一律跳过；
 * - 顺序稳定：结果按 `orderedChapterIds` 的显示顺序；
 * - 纯函数、幂等、无副作用。
 */
internal object LocalChapterPageCountPlan {

    /**
     * 首屏预取窗口：约等于列表首屏可见行数（行高约 72dp，主流手机首屏 ~10 行）+ 余量。
     * 这是**章节数**，与单章页数无关。
     */
    const val PREFETCH_WINDOW = 12

    /**
     * 单项可见时向两侧各预取的邻章数：滚动时用户通常连续看相邻章节，预取 1 个邻章即可覆盖
     * 「下一行马上可见」的场景，同时把单次成本限制成常数（≤3 章），不会又变成批量统计。
     */
    const val NEIGHBOR_RADIUS = 1

    /**
     * 首屏预取窗口：按显示顺序取前 [windowSize] 个尚未统计/未在统计中的章节。
     * 按 [orderedChapterIds]（列表显示顺序）而不是 DB 原顺序，因为首屏可见的一定是显示顺序靠前的项。
     */
    fun prefetchWindow(
        orderedChapterIds: List<Long>,
        knownChapterIds: Set<Long>,
        inFlightChapterIds: Set<Long>,
        windowSize: Int = PREFETCH_WINDOW,
    ): List<Long> {
        if (windowSize <= 0) return emptyList()
        return orderedChapterIds.asSequence()
            .filterNot { it in knownChapterIds || it in inFlightChapterIds }
            .take(windowSize)
            .toList()
    }

    /**
     * UI 报告 [visibleChapterId] 可见时的统计计划：「该章节 + 左右各 [radius] 个邻章」中
     * 尚未统计且不在统计中的章节，按显示顺序返回。
     *
     * [visibleChapterId] 不在 [orderedChapterIds] 中（被过滤掉 / 数据已替换）时返回空，不做猜测。
     */
    fun plan(
        orderedChapterIds: List<Long>,
        visibleChapterId: Long,
        knownChapterIds: Set<Long>,
        inFlightChapterIds: Set<Long>,
        radius: Int = NEIGHBOR_RADIUS,
    ): List<Long> {
        val position = orderedChapterIds.indexOf(visibleChapterId)
        if (position < 0) return emptyList()
        val safeRadius = radius.coerceAtLeast(0)
        val from = (position - safeRadius).coerceAtLeast(0)
        val to = (position + safeRadius).coerceAtMost(orderedChapterIds.lastIndex)
        if (to < from) return emptyList()
        return orderedChapterIds.subList(from, to + 1)
            .filterNot { it in knownChapterIds || it in inFlightChapterIds }
    }
}
