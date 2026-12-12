package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.viewModelScope
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.core.preference.asState
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.library.components.LibraryToolbarTitle
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.library.HiddenSpaceSession
import eu.kanade.tachiyomi.data.library.LocalFileRemover
import eu.kanade.tachiyomi.data.library.BookshelfTarget
import eu.kanade.tachiyomi.data.library.UnifiedBookActionHandler
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import logcat.LogPriority
import mihon.core.common.utils.mutate
import mihon.core.viewmodel.StateViewModel
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.matches
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class LibraryViewModel(
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracksPerManga: GetTracksPerManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val setReadStatus: SetReadStatus = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val localFileRemover: LocalFileRemover = Injekt.get(),
    /** 统一的移除/删除业务入口（与小说端共用同一份规则）。 */
    private val bookActions: UnifiedBookActionHandler = Injekt.get(),
    private val getHiddenSpaceIds: GetHiddenSpaceIds = Injekt.get(),
    val hiddenSpaceSession: HiddenSpaceSession = Injekt.get(),
) : StateViewModel<LibraryViewModel.State>(State()) {

    /**
     * P1-8：当前在跑的数据/分组加载任务。
     *
     * 只在重试时用来"先取消旧的再起新的"，保证**任何时刻最多一条加载链**，
     * 连续点重试不会叠加并发查询。
     */
    private var dataJob: Job? = null
    private var groupingJob: Job? = null

    init {
        mutableState.update { state ->
            state.copy(activeCategoryIndex = libraryPreferences.lastUsedCategory.get())
        }
        startLibraryDataCollection()
        startGroupingCollection()

        // 隐藏空间模式标记：进入/退出隐藏空间时同步到 UI 状态（决定是否显示页签行、
        // 以及标题/返回键行为）。不修改任何书籍数据，只是界面模式切换。
        hiddenSpaceSession.comicUnlocked
            .onEach { unlocked ->
                mutableState.update { state -> state.copy(hiddenSpaceMode = unlocked) }
            }
            .launchIn(viewModelScope)

        combine(
            libraryPreferences.categoryTabs.changes(),
            libraryPreferences.categoryNumberOfItems.changes(),
            libraryPreferences.showContinueReadingButton.changes(),
        ) { a, b, c -> arrayOf(a, b, c) }
            .onEach { (showCategoryTabs, showMangaCount, showMangaContinueButton) ->
                mutableState.update { state ->
                    state.copy(
                        showCategoryTabs = showCategoryTabs,
                        showMangaCount = showMangaCount,
                        showMangaContinueButton = showMangaContinueButton,
                    )
                }
            }
            .launchIn(viewModelScope)

        combine(
            getLibraryItemPreferencesFlow(),
            getTrackingFiltersFlow(),
        ) { prefs, trackFilters ->
            listOf(
                prefs.filterUnread,
                prefs.filterStarted,
                prefs.filterBookmarked,
                prefs.filterCompleted,
                prefs.filterIntervalCustom,
                *trackFilters.values.toTypedArray(),
            )
                .any { it != TriState.DISABLED }
        }
            .distinctUntilChanged()
            .onEach {
                mutableState.update { state ->
                    state.copy(hasActiveFilters = it)
                }
            }
            .launchIn(viewModelScope)
    }

    /**
     * P1-8：书架数据加载链。
     *
     * ## 修复的真实缺陷
     *
     * 旧实现把所有数据库/IO 访问直接写在 `launchIO { combine { ... }.collectLatest { ... } }` 里，
     * **没有任何异常处理**：
     *  - 数据库查询抛异常（损坏、磁盘只读、权限丢失）→ 协程以异常结束，
     *    `isLoading` 永远是初始值 `true` → 书架**永久转圈**，且没有任何提示；
     *  - 折叠/排序阶段抛异常 → 同样卡在 loading。
     *
     * 现在：异常被转换成 [LibraryLoadError] 状态（`isLoading=false`），UI 必须显示错误说明
     * 和重试入口；**绝不**把异常当成"空书架"。
     */
    private fun startLibraryDataCollection() {
        // 重试/重启只保留一条加载链：先取消旧任务，避免并发跑多个 combine 订阅
        // （重复订阅会造成重复查询与状态互相覆盖）。
        dataJob?.cancel()
        dataJob = viewModelScope.launchIO {
            combine(
                state.map { it.searchQuery }.distinctUntilChanged().debounce(0.25.seconds),
                // 只订阅**漫画**分类：小说分类与漫画分类已彻底分开（categories.kind），
                // 若这里订阅全部，小说分类会错误地出现在漫画书架页签里。
                getCategories.subscribe(CategoryKind.COMIC),
                getFavoritesFlow(),
                combine(getTracksPerManga.subscribe(), getTrackingFiltersFlow(), ::Pair),
                getLibraryItemPreferencesFlow(),
            ) { searchQuery, categories, favorites, (tracksMap, trackingFilters), itemPreferences ->
                val showSystemCategory = favorites.any { it.libraryManga.categories.contains(0) }
                val filteredFavorites = favorites
                    .applyFilters(tracksMap, trackingFilters, itemPreferences)
                    .let { libraryItems ->
                        if (searchQuery.isNullOrEmpty()) {
                            libraryItems
                        } else {
                            val queryNode = QueryNode.from(searchQuery)
                            libraryItems.filter { queryNode.matches(it) }
                        }
                    }

                LibraryData(
                    isInitialized = true,
                    showSystemCategory = showSystemCategory,
                    categories = categories,
                    favorites = filteredFavorites,
                    tracksMap = tracksMap,
                    loggedInTrackerIds = trackingFilters.keys,
                )
            }
                // 隐藏空间书架的数据：**必须**单独取（见 getHiddenFavoritesFlow 的说明）。
                //
                // 刻意**不**在这里套用普通书架的筛选/搜索条件：隐藏空间是"查看并移出隐藏书"
                // 的管理界面，用户需要看到**全部**隐藏书才能把它们放回去；若某本书被普通书架的
                // 筛选条件（如"仅未读"）挡掉，用户会以为它丢了。
                .combine(getHiddenFavoritesFlow()) { data, hiddenFavorites ->
                    data.copy(hiddenFavorites = hiddenFavorites)
                }
                .distinctUntilChanged()
                .catch { e ->
                    // 结构化取消不是错误：页面销毁/重试取消必须向上传播。
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Library data load failed" }
                    mutableState.update { state ->
                        state.copy(isLoading = false, loadError = LibraryLoadError.from(e))
                    }
                }
                .collectLatest { libraryData ->
                    mutableState.update { state ->
                        state.copy(
                            libraryData = libraryData,
                            // 数据已经到达：结束 loading，并清掉上一次的错误（重试成功）。
                            isLoading = false,
                            loadError = null,
                        )
                    }
                }
        }
    }

    /**
     * P1-8：分组/排序链。
     *
     * 与数据链分开是因为它依赖于 `libraryData.isInitialized`。旧实现同样无异常处理：
     * 若 `applySort`/`applyGrouping` 抛异常，`isLoading` 同样永远停在 true。
     */
    private fun startGroupingCollection() {
        groupingJob?.cancel()
        groupingJob = viewModelScope.launchIO {
            state
                .dropWhile { !it.libraryData.isInitialized }
                .map { it.libraryData }
                .distinctUntilChanged()
                // 隐藏空间是否已解锁：只由**本会话是否已通过六连击解锁**决定。
                .combine(hiddenSpaceSession.comicUnlocked) { data, unlocked -> data to unlocked }
                .map { (data, unlocked) ->
                    if (unlocked) {
                        // 已解锁 → 进入**独立隐藏空间界面**（与小说端同一设计理念）。
                        //
                        // 关键：这里不再把隐藏空间当成"多出来的一个分类页签"参与普通书架，
                        // 而是整体替换书架的数据集 —— 只有一个条目（隐藏空间本身），
                        // 因此：
                        //  - 不出现分类合集/页签行；
                        //  - 不显示默认分类、用户分类、隐藏空间分类标签；
                        //  - 不显示普通书架的任何内容。
                        //
                        // ## 数据来源必须是 `hiddenFavorites`（本轮修复）
                        //
                        // 旧实现用 `data.favorites.filter { -10 in it.categories }`，而
                        // `data.favorites` 来自 `libraryView`（`hidden = 0`）—— 已经被视图
                        // 过滤掉了，过滤结果**恒为空**。表现就是"书移进隐藏空间后，隐藏空间
                        // 显示空书架，且再也无法把它移回来"。
                        //
                        // 现在改用专用查询得到的 `data.hiddenFavorites`（`hidden = 1`）。
                        // 其中的 `-10 in categories` 判断保留为**一致性断言**：正常情况下
                        // hidden 列与 -10 关联由 `HiddenSpaceMembership` 双向同步，必须同时成立；
                        // 万一两者漂移，这里只会少显示（不会把普通书误显示到隐藏空间）。
                        val hiddenCategory = hiddenSpaceCategory
                        val hiddenItems = data.hiddenFavorites.filter { item ->
                            Category.COMIC_HIDDEN_SPACE_ID in item.libraryManga.categories
                        }
                        mapOf(hiddenCategory to hiddenItems.map { it.id })
                            // 排序/取数都用 `favoritesById`（它已包含隐藏书，见 LibraryData 的说明）。
                            .applySort(data.favoritesById, data.tracksMap, data.loggedInTrackerIds)
                    } else {
                        data.favorites
                            .applyGrouping(
                                categories = data.categories,
                                showSystemCategory = data.showSystemCategory,
                            )
                            .applySort(data.favoritesById, data.tracksMap, data.loggedInTrackerIds)
                    }
                }
                .catch { e ->
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Library grouping failed" }
                    mutableState.update { state ->
                        state.copy(isLoading = false, loadError = LibraryLoadError.from(e))
                    }
                }
                .collectLatest {
                    mutableState.update { state ->
                        state.copy(
                            isLoading = false,
                            groupedFavorites = it,
                        )
                    }
                }
        }
    }

    /**
     * 手动重试书架加载（错误态的"重试"入口）。
     *
     * 幂等：先取消在跑的加载链再重建，因此连续点击不会叠加多个并发加载任务。
     * 已加载成功时也可以安全调用（会重新订阅一次，用于回到前台后强制刷新）。
     */
    fun retryLoad() {
        mutableState.update { state ->
            state.copy(isLoading = !state.libraryData.isInitialized, loadError = null)
        }
        startLibraryDataCollection()
        startGroupingCollection()
    }

    /**
     * 隐藏空间作为一个**独立书架**的唯一分类条目。
     *
     * 它并不是"普通分类栏里的一个页签"：解锁后书架的数据集整体被替换成只有这一项，
     * 因此页面里只剩隐藏空间自己的书，不出现任何普通分类标签。
     *
     * 用 id = -10 构造（与 DB 中的系统分类一致），使排序/标题/内容取数完全复用既有逻辑
     * （`getToolbarTitle` 已能识别 `isComicHiddenSpace` 并显示「隐藏空间」）。
     */
    private val hiddenSpaceCategory: Category
        get() = Category(
            id = Category.COMIC_HIDDEN_SPACE_ID,
            name = "",
            order = Category.COMIC_HIDDEN_SPACE_ORDER,
            flags = 0,
            kind = CategoryKind.COMIC,
        )

    private fun List<LibraryItem>.applyFilters(
        trackMap: Map<Long, List<Track>>,
        trackingFilter: Map<Long, TriState>,
        preferences: ItemPreferences,
    ): List<LibraryItem> {
        val skipOutsideReleasePeriod = preferences.skipOutsideReleasePeriod
        val filterUnread = preferences.filterUnread
        val filterStarted = preferences.filterStarted
        val filterBookmarked = preferences.filterBookmarked
        val filterCompleted = preferences.filterCompleted
        val filterIntervalCustom = preferences.filterIntervalCustom

        val isNotLoggedInAnyTrack = trackingFilter.isEmpty()

        val excludedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_NOT) it.key else null }
        val includedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_IS) it.key else null }
        val trackFiltersIsIgnored = includedTracks.isEmpty() && excludedTracks.isEmpty()

        val filterFnUnread: (LibraryItem) -> Boolean = {
            applyFilter(filterUnread) { it.libraryManga.unreadCount > 0 }
        }

        val filterFnStarted: (LibraryItem) -> Boolean = {
            applyFilter(filterStarted) { it.libraryManga.hasStarted }
        }

        val filterFnBookmarked: (LibraryItem) -> Boolean = {
            applyFilter(filterBookmarked) { it.libraryManga.hasBookmarks }
        }

        val filterFnCompleted: (LibraryItem) -> Boolean = {
            applyFilter(filterCompleted) { it.libraryManga.manga.status.toInt() == SManga.COMPLETED }
        }

        val filterFnIntervalCustom: (LibraryItem) -> Boolean = {
            if (skipOutsideReleasePeriod) {
                applyFilter(filterIntervalCustom) { it.libraryManga.manga.fetchInterval < 0 }
            } else {
                true
            }
        }

        val filterFnTracking: (LibraryItem) -> Boolean = tracking@{ item ->
            if (isNotLoggedInAnyTrack || trackFiltersIsIgnored) return@tracking true

            val mangaTracks = trackMap[item.id].orEmpty().map { it.trackerId }

            val isExcluded = excludedTracks.isNotEmpty() && mangaTracks.fastAny { it in excludedTracks }
            val isIncluded = includedTracks.isEmpty() || mangaTracks.fastAny { it in includedTracks }

            !isExcluded && isIncluded
        }

        return fastFilter {
            filterFnUnread(it) &&
                filterFnStarted(it) &&
                filterFnBookmarked(it) &&
                filterFnCompleted(it) &&
                filterFnIntervalCustom(it) &&
                filterFnTracking(it)
        }
    }

    private fun List<LibraryItem>.applyGrouping(
        categories: List<Category>,
        showSystemCategory: Boolean,
    ): Map<Category, List</* LibraryItem */ Long>> {
        val groupCache = mutableMapOf</* Category */ Long, MutableList</* LibraryItem */ Long>>()

        // 隐藏空间隔离（漫画侧，**普通书架**视角）：
        //  - 属于「漫画隐藏空间」（分类 -10）的书**绝不**出现在任何普通分类页签里；
        //    （解锁后走的是另一条独立路径：整页只显示隐藏空间自己的书，见 init）
        //  - 同时属于普通分类的书，其 -10 归属在分组时被忽略，不会造成重复出现。
        forEach { item ->
            val categoryIds = item.libraryManga.categories
            if (Category.COMIC_HIDDEN_SPACE_ID in categoryIds) return@forEach
            for (categoryId in categoryIds) {
                groupCache.getOrPut(categoryId) { mutableListOf() }.add(item.id)
            }
        }

        // 隐藏空间**永远不作为普通分类页签出现**：它是独立入口，必须靠书架标题区
        // 连续点击 6 次才能进入（需求：不许从分类栏点进去）。
        val visible = categories.filter { category ->
            when {
                category.isComicHiddenSpace -> false
                category.isSystemCategory -> showSystemCategory
                else -> true
            }
        }
        return visible.associateWith { groupCache[it.id]?.toList().orEmpty() }
    }

    private fun Map<Category, List</* LibraryItem */ Long>>.applySort(
        favoritesById: Map<Long, LibraryItem>,
        trackMap: Map<Long, List<Track>>,
        loggedInTrackerIds: Set<Long>,
    ): Map<Category, List</* LibraryItem */ Long>> {
        val sortAlphabetically: (LibraryItem, LibraryItem) -> Int = { manga1, manga2 ->
            val title1 = manga1.libraryManga.manga.title.lowercase()
            val title2 = manga2.libraryManga.manga.title.lowercase()
            title1.compareToWithCollator(title2)
        }

        val defaultTrackerScoreSortValue = -1.0
        val trackerScores by lazy {
            val trackerMap = trackerManager.getAll(loggedInTrackerIds).associateBy { e -> e.id }
            trackMap.mapValues { entry ->
                when {
                    entry.value.isEmpty() -> null
                    else ->
                        entry.value
                            .mapNotNull { trackerMap[it.trackerId]?.get10PointScore(it) }
                            .average()
                }
            }
        }

        fun LibrarySort.comparator(): Comparator<LibraryItem> = Comparator { manga1, manga2 ->
            when (this.type) {
                LibrarySort.Type.Alphabetical -> {
                    sortAlphabetically(manga1, manga2)
                }
                LibrarySort.Type.LastRead -> {
                    manga1.libraryManga.lastRead.compareTo(manga2.libraryManga.lastRead)
                }
                LibrarySort.Type.LastUpdate -> {
                    manga1.libraryManga.manga.lastUpdate.compareTo(manga2.libraryManga.manga.lastUpdate)
                }
                LibrarySort.Type.UnreadCount -> when {
                    // Ensure unread content comes first
                    manga1.libraryManga.unreadCount == manga2.libraryManga.unreadCount -> 0
                    manga1.libraryManga.unreadCount == 0L -> if (this.isAscending) 1 else -1
                    manga2.libraryManga.unreadCount == 0L -> if (this.isAscending) -1 else 1
                    else -> manga1.libraryManga.unreadCount.compareTo(manga2.libraryManga.unreadCount)
                }
                LibrarySort.Type.TotalChapters -> {
                    manga1.libraryManga.totalChapters.compareTo(manga2.libraryManga.totalChapters)
                }
                LibrarySort.Type.LatestChapter -> {
                    manga1.libraryManga.latestUpload.compareTo(manga2.libraryManga.latestUpload)
                }
                LibrarySort.Type.ChapterFetchDate -> {
                    manga1.libraryManga.chapterFetchedAt.compareTo(manga2.libraryManga.chapterFetchedAt)
                }
                LibrarySort.Type.DateAdded -> {
                    manga1.libraryManga.manga.dateAdded.compareTo(manga2.libraryManga.manga.dateAdded)
                }
                LibrarySort.Type.TrackerMean -> {
                    val item1Score = trackerScores[manga1.id] ?: defaultTrackerScoreSortValue
                    val item2Score = trackerScores[manga2.id] ?: defaultTrackerScoreSortValue
                    item1Score.compareTo(item2Score)
                }
                LibrarySort.Type.Random -> {
                    error("Why Are We Still Here? Just To Suffer?")
                }
            }
        }

        return mapValues { (key, value) ->
            if (key.sort.type == LibrarySort.Type.Random) {
                return@mapValues value.shuffled(Random(libraryPreferences.randomSortSeed.get()))
            }

            val manga = value.mapNotNull { favoritesById[it] }

            val comparator = key.sort.comparator()
                .let { if (key.sort.isAscending) it else it.reversed() }
                .thenComparator(sortAlphabetically)

            manga.sortedWith(comparator).map { it.id }
        }
    }

    private fun getLibraryItemPreferencesFlow(): Flow<ItemPreferences> {
        return combine(
            libraryPreferences.unreadBadge.changes(),
            libraryPreferences.localBadge.changes(),
            libraryPreferences.languageBadge.changes(),
            libraryPreferences.autoUpdateMangaRestrictions.changes(),

            libraryPreferences.filterUnread.changes(),
            libraryPreferences.filterStarted.changes(),
            libraryPreferences.filterBookmarked.changes(),
            libraryPreferences.filterCompleted.changes(),
            libraryPreferences.filterIntervalCustom.changes(),
        ) {
            ItemPreferences(
                unreadBadge = it[0] as Boolean,
                localBadge = it[1] as Boolean,
                languageBadge = it[2] as Boolean,
                skipOutsideReleasePeriod = LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in (it[3] as Set<*>),
                filterUnread = it[4] as TriState,
                filterStarted = it[5] as TriState,
                filterBookmarked = it[6] as TriState,
                filterCompleted = it[7] as TriState,
                filterIntervalCustom = it[8] as TriState,
            )
        }
    }

    private fun getFavoritesFlow(): Flow<List<LibraryItem>> {
        return combine(
            getLibraryManga.subscribe(),
            getLibraryItemPreferencesFlow(),
        ) { libraryManga, preferences ->
            libraryManga.map { it.toLibraryItem(preferences) }
        }
    }

    /**
     * 隐藏空间书架的条目（`hidden = 1`），与 [getFavoritesFlow] **同一套映射**。
     *
     * 必须单独订阅 `getLibraryManga.subscribeHidden()`：
     * `getLibraryManga.subscribe()` 走 `libraryView`，而该视图的 WHERE 是
     * `favorite = 1 AND hidden = 0`，所以隐藏书**永远不会**出现在普通列表里。
     * 旧的隐藏空间分支用 `data.favorites.filter { -10 in it.categories }` 取数，
     * 在视图过滤之后自然恒为空 —— 这就是"书放进去后隐藏空间仍显示空书架"的根因。
     */
    private fun getHiddenFavoritesFlow(): Flow<List<LibraryItem>> {
        return combine(
            getLibraryManga.subscribeHidden(),
            getLibraryItemPreferencesFlow(),
        ) { libraryManga, preferences ->
            libraryManga.map { it.toLibraryItem(preferences) }
        }
    }

    /**
     * `LibraryManga` → `LibraryItem`（普通书架与隐藏空间书架共用的唯一映射，避免两处漂移）。
     */
    private suspend fun LibraryManga.toLibraryItem(preferences: ItemPreferences): LibraryItem {
        // A-03: the library needs the source's display name/language, so resolve the stubs
        // with the suspending accessor; the non-suspending one no longer blocks and would
        // render an empty source name on a cache miss.
        val source = sourceManager.getOrStubSuspend(manga.source)
        return LibraryItem(
            libraryManga = this,
            unreadCount = unreadCount,
            isLocal = manga.isLocal(),
            sourceName = source.name.lowercase(),
            sourceLanguage = source.lang,
            badges = LibraryItem.Badges(
                unreadCount = if (preferences.unreadBadge) unreadCount else 0,
                isLocal = if (preferences.localBadge) manga.isLocal() else false,
                sourceLanguage = if (preferences.languageBadge) source.lang else "",
            ),
        )
    }

    /**
     * Flow of tracking filter preferences
     *
     * @return map of track id with the filter value
     */
    private fun getTrackingFiltersFlow(): Flow<Map<Long, TriState>> {
        return trackerManager.loggedInTrackersFlow().flatMapLatest { loggedInTrackers ->
            if (loggedInTrackers.isEmpty()) {
                flowOf(emptyMap())
            } else {
                val filterFlows = loggedInTrackers.map { tracker ->
                    libraryPreferences.filterTracking(tracker.id.toInt()).changes().map { tracker.id to it }
                }
                combine(filterFlows) { it.toMap() }
            }
        }
    }

    /**
     * Returns the common categories for the given list of manga.
     *
     * @param mangas the list of manga.
     */
    private suspend fun getCommonCategories(mangas: List<Manga>): Collection<Category> {
        if (mangas.isEmpty()) return emptyList()
        return mangas
            .map { getCategories.await(it.id).toSet() }
            .reduce { set1, set2 -> set1.intersect(set2) }
    }

    suspend fun getNextUnreadChapter(manga: Manga): Chapter? {
        return getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true).getNextUnread(manga)
    }

    /**
     * Returns the mix (non-common) categories for the given list of manga.
     *
     * @param mangas the list of manga.
     */
    private suspend fun getMixCategories(mangas: List<Manga>): Collection<Category> {
        if (mangas.isEmpty()) return emptyList()
        val mangaCategories = mangas.map { getCategories.await(it.id).toSet() }
        val common = mangaCategories.reduce { set1, set2 -> set1.intersect(set2) }
        return mangaCategories.flatten().distinct().subtract(common)
    }

    /**
     * Marks mangas' chapters read status.
     */
    fun markReadSelection(read: Boolean) {
        val selection = state.value.selectedManga
        viewModelScope.launchNonCancellable {
            selection.forEach { manga ->
                setReadStatus.await(
                    manga = manga,
                    read = read,
                )
            }
        }
        clearSelection()
    }

    /**
     * Remove the selected manga.
     *
     * @param mangas the list of manga to delete.
     * @param deleteFromLibrary whether to delete manga from library.
     */
    fun removeMangas(mangas: List<Manga>, deleteFromLibrary: Boolean) {
        viewModelScope.launchNonCancellable {
            if (deleteFromLibrary) {
                val toDelete = mangas.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(
                        favorite = false,
                        id = it.id,
                    )
                }
                updateManga.awaitAll(toDelete)
            }
        }
    }

    /**
     * 选项 A：**仅移除书架**——不删任何文件。
     *
     * 与 [removeMangas] 的区别是这里明确把语义写清楚，并且对**本地漫画**额外保证：
     *  - 只把 `favorite` 置 false（行/章节/进度/封面缓存全部保留）；
     *  - 不触碰文件系统；
     *  - 之后用户主动刷新书架时，扫描器发现文件仍在会把它置回书架。
     *
     * 静默自动扫描**不会**把它恢复（见 `ComicLibraryScanner.scanInternal(allowReshelf)`），
     * 否则移除动作会在几分钟内失效。
     */
    fun removeFromShelf(mangas: List<Manga>) {
        if (mangas.isEmpty()) return
        viewModelScope.launchNonCancellable {
            // 走与小说端同一个业务入口（见 UnifiedBookActionHandler）。
            bookActions.removeFromShelf(
                mangas.map {
                    BookshelfTarget.Comic(id = it.id, relativePath = it.url, isLocal = it.isLocal())
                },
            )
        }
    }

    /**
     * 选项 B：**删除本地文件**。
     *
     * 顺序很重要：
     *  1. 先用 [LocalFileRemover] 做路径合法性/越界校验，**只删该书自己的文件/目录**；
     *  2. 被拒绝（路径不可信）→ 什么都不做，绝不扩大删除范围；
     *  3. 成功后才把 DB 行移出书架（`favorite=false`），后续扫描发现文件已不存在，
     *     由既有的 `deleteLocalMangaNotInUrls` 逻辑自然回收残留行与章节。
     *
     * 注意：远程（电脑漫画）条目没有本地文件，直接拒绝删除文件（不误伤服务器）。
     */
    fun deleteFiles(mangas: List<Manga>, onResult: (DeletedFilesSummary) -> Unit = {}) {
        if (mangas.isEmpty()) return
        viewModelScope.launchNonCancellable {
            // 业务规则（路径校验 / 越界保护 / 失败保留记录 / 封面缓存清理）
            // 全部下沉到与小说端共用的 UnifiedBookActionHandler。
            val result = bookActions.deleteFiles(
                mangas.map {
                    BookshelfTarget.Comic(id = it.id, relativePath = it.url, isLocal = it.isLocal())
                },
            )
            onResult(
                DeletedFilesSummary(
                    deleted = result.deleted,
                    alreadyAbsent = result.alreadyAbsent,
                    refused = result.refused,
                    failed = result.failed,
                    sharedReference = result.sharedReference,
                    busy = result.busy,
                ),
            )
        }
    }

    /**
     * Bulk update categories of manga using old and new common categories.
     *
     * @param mangaList the list of manga to move.
     * @param addCategories the categories to add for all mangas.
     * @param removeCategories the categories to remove in all mangas.
     */
    fun setMangaCategories(mangaList: List<Manga>, addCategories: List<Long>, removeCategories: List<Long>) {
        viewModelScope.launchNonCancellable {
            mangaList.forEach { manga ->
                val categoryIds = getCategories.await(manga.id)
                    .map { it.id }
                    .subtract(removeCategories.toSet())
                    .plus(addCategories)
                    .toList()

                setMangaCategories.await(manga.id, categoryIds)
            }
        }
    }

    fun getDisplayMode(): PreferenceMutableState<LibraryDisplayMode> {
        return libraryPreferences.displayMode.asState(viewModelScope)
    }

    fun getColumnsForOrientation(isLandscape: Boolean): PreferenceMutableState<Int> {
        return (if (isLandscape) libraryPreferences.landscapeColumns else libraryPreferences.portraitColumns)
            .asState(viewModelScope)
    }

    fun showSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.SettingsSheet) }
    }

    private var lastSelectionCategory: Long? = null

    fun clearSelection() {
        lastSelectionCategory = null
        mutableState.update { it.copy(selection = setOf()) }
    }

    fun toggleSelection(category: Category, manga: LibraryManga) {
        mutableState.update { state ->
            val newSelection = state.selection.mutate { set ->
                if (!set.remove(manga.id)) set.add(manga.id)
            }
            lastSelectionCategory = category.id.takeIf { newSelection.isNotEmpty() }
            state.copy(selection = newSelection)
        }
    }

    /**
     * Selects all mangas between and including the given manga and the last pressed manga from the
     * same category as the given manga
     */
    fun toggleRangeSelection(category: Category, manga: LibraryManga) {
        mutableState.update { state ->
            val newSelection = state.selection.mutate { list ->
                val lastSelected = list.lastOrNull()
                if (lastSelectionCategory != category.id) {
                    list.add(manga.id)
                    return@mutate
                }

                val items = state.getItemsForCategoryId(category.id).fastMap { it.id }
                val lastMangaIndex = items.indexOf(lastSelected)
                val curMangaIndex = items.indexOf(manga.id)

                val selectionRange = when {
                    lastMangaIndex < curMangaIndex -> lastMangaIndex..curMangaIndex
                    curMangaIndex < lastMangaIndex -> curMangaIndex..lastMangaIndex
                    // We shouldn't reach this point
                    else -> return@mutate
                }
                selectionRange.mapNotNull { items[it] }.let(list::addAll)
            }
            lastSelectionCategory = category.id
            state.copy(selection = newSelection)
        }
    }

    fun selectAll() {
        lastSelectionCategory = null
        mutableState.update { state ->
            val newSelection = state.selection.mutate { list ->
                state.getItemsForCategoryId(state.activeCategory?.id).map { it.id }.let(list::addAll)
            }
            state.copy(selection = newSelection)
        }
    }

    fun invertSelection() {
        lastSelectionCategory = null
        mutableState.update { state ->
            val newSelection = state.selection.mutate { list ->
                val itemIds = state.getItemsForCategoryId(state.activeCategory?.id).fastMap { it.id }
                val (toRemove, toAdd) = itemIds.partition { it in list }
                list.removeAll(toRemove)
                list.addAll(toAdd)
            }
            state.copy(selection = newSelection)
        }
    }

    fun search(query: String?) {
        mutableState.update { it.copy(searchQuery = query) }
    }

    fun updateActiveCategoryIndex(index: Int) {
        val newIndex = mutableState.updateAndGet { state ->
            state.copy(activeCategoryIndex = index)
        }
            .coercedActiveCategoryIndex

        libraryPreferences.lastUsedCategory.set(newIndex)
    }

    /**
     * 打开「移动分类」对话框。
     *
     * ## 修复：隐藏空间此前**根本不在候选列表里**（"有房间，没有门"的直接原因）
     *
     * 旧实现取的是 `state.value.displayedCategories`，而 `displayedCategories` 来自
     * `groupedFavorites.keys` —— 也就是 `applyGrouping()` 的输出。而 `applyGrouping()` 里
     * 明确写了「隐藏空间永远不作为普通分类页签出现」：
     *
     * ```
     * val visible = categories.filter { category ->
     *     when {
     *         category.isComicHiddenSpace -> false   // ← 被排除
     *         category.isSystemCategory -> showSystemCategory
     *         else -> true
     *     }
     * }
     * ```
     *
     * 于是隐藏空间（-10）在**所有**普通书架视图里都不存在，移动对话框自然也没有它 ——
     * 用户能看到分类管理页里那行「隐藏空间」，却没有任何入口把书放进去。
     * 这不是 UI 样式问题，是**取数口径用错了数据源**：对话框要的是"可归属的全部分类"，
     * 而不是"当前书架正在显示的分类页签"。
     *
     * 现在改用 `libraryData.categories`（= `GetCategories.subscribe(CategoryKind.COMIC)`
     * 的完整结果，含 -10），只排除默认分类（id=0，语义特殊、不参与归属）。
     *
     * 排序：隐藏空间放**最后**（按 `isHiddenSpace` 降序），避免它插在用户分类中间
     * 被误点；普通分类保持原有顺序。
     */
    fun openChangeCategoryDialog() {
        viewModelScope.launchIO {
            // Create a copy of selected manga
            val mangaList = state.value.selectedManga

            // 全部可归属分类（含隐藏空间），只排除默认分类（id=0 语义不同）。
            //
            // 注意：**不能**用 displayedCategories —— 它刻意剔除了隐藏空间，
            // 那正是"书无法移入隐藏空间"的根因（见本函数 KDoc）。
            val categories = state.value.libraryData.categories
                .filter { it.id != Category.UNCATEGORIZED_ID }
                .sortedByDescending { it.isHiddenSpace }

            // Get indexes of the common categories to preselect.
            val common = getCommonCategories(mangaList)
            // Get indexes of the mix categories to preselect.
            val mix = getMixCategories(mangaList)
            val preselected = categories
                .map {
                    when (it) {
                        in common -> CheckboxState.State.Checked(it)
                        in mix -> CheckboxState.TriState.Exclude(it)
                        else -> CheckboxState.State.None(it)
                    }
                }

            mutableState.update { it.copy(dialog = Dialog.ChangeCategory(mangaList, preselected)) }
        }
    }

    fun openDeleteMangaDialog() {
        mutableState.update { it.copy(dialog = Dialog.DeleteManga(state.value.selectedManga)) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    /**
     * P1-8：书架加载失败的类型。
     *
     * 只区分"能给出不同用户指引"的类别，不把异常消息直接抛给 UI（可能包含路径等内部信息，
     * 也依赖语言环境）。真正的异常对象只写入 logcat。
     */
    enum class LibraryLoadError {
        /** 数据库查询/分组/排序失败（DB 损坏、只读、迁移未完成等）。 */
        DATA,

        /** 文件系统/存储权限失败（书架根不可写、SAF 授权被回收等）。 */
        STORAGE,
        ;

        companion object {
            /**
             * 把异常映射成用户可理解的类别。
             *
             * 注意：这里**不**吞掉异常信息，只决定文案；异常本身仍然进 logcat。
             * 数据库异常优先判为 [DATA]（`SQLException` 及其子类，如 `SQLiteException`），
             * 存储权限/IO 问题判为 [STORAGE]。
             */
            fun from(error: Throwable): LibraryLoadError {
                return when (error) {
                    is java.sql.SQLException, is android.database.SQLException -> DATA
                    is SecurityException, is java.io.IOException -> STORAGE
                    else -> DATA
                }
            }
        }
    }

    sealed interface Dialog {
        data object SettingsSheet : Dialog
        data class ChangeCategory(
            val manga: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog

        data class DeleteManga(val manga: List<Manga>) : Dialog
    }

    /**
     * 「删除本地文件」的执行结果汇总（供 UI 给出明确反馈，而不是静默失败）。
     *
     * 0.21.3.16：新增 [sharedReference] 与 [busy]，与小说端 [DeleteFilesResult] 保持**同一套字段**
     * —— 两端对同一个操作必须给出同样的结论。
     */
    @Immutable
    data class DeletedFilesSummary(
        /** 真正被删除的条目数。 */
        val deleted: Int,
        /** 未删除但已确认本来就不存在的条目数（记录已安全清理）。 */
        val alreadyAbsent: Int = 0,
        /** 被拒绝（非本地漫画 / 路径不可信）的条目数。 */
        val refused: Int,
        /** 无法确认删除结果的条目数：**记录已保留**。 */
        val failed: Int,
        /** 同一路径还被别的记录引用，拒绝删除的条目数。 */
        val sharedReference: Int = 0,
        /** 已有批次在跑（用户快速连点）：本次**没有执行任何操作**。 */
        val busy: Boolean = false,
    )

    @Immutable
    private data class ItemPreferences(
        val unreadBadge: Boolean,
        val localBadge: Boolean,
        val languageBadge: Boolean,
        val skipOutsideReleasePeriod: Boolean,

        val filterUnread: TriState,
        val filterStarted: TriState,
        val filterBookmarked: TriState,
        val filterCompleted: TriState,
        val filterIntervalCustom: TriState,
    )

    @Immutable
    data class LibraryData(
        val isInitialized: Boolean = false,
        val showSystemCategory: Boolean = false,
        val categories: List<Category> = emptyList(),
        val favorites: List<LibraryItem> = emptyList(),
        /**
         * 隐藏空间里的书（`favorite = 1 AND hidden = 1`）。
         *
         * 与 [favorites] **互斥**：`libraryView` 的 WHERE 是 `hidden = 0`，所以隐藏书
         * 绝不会出现在 [favorites] 里；这里由专用查询单独填充（见 `getHiddenFavoritesFlow`）。
         */
        val hiddenFavorites: List<LibraryItem> = emptyList(),
        val tracksMap: Map</* Manga */ Long, List<Track>> = emptyMap(),
        val loggedInTrackerIds: Set<Long> = emptySet(),
    ) {
        /**
         * 全部书架条目的 id 索引：**可见书 + 隐藏书**。
         *
         * 为什么必须并集（而不是只放可见书）：
         * `State.getItemsForCategory()` 与 `applySort()` 都用这个索引把 id 还原成条目。
         * 隐藏空间那一支的分组里存的是**隐藏书的 id**，如果索引里没有它们，
         * `mapNotNull` 会把整页过滤成空 —— 隐藏书架又会变成"空书架"。
         *
         * 两侧 id 天然互斥（同一本书不可能既 `hidden = 0` 又 `hidden = 1`），
         * 因此并集不会造成重复或串页；普通分类的分组只含可见 id，数量统计也不受影响。
         */
        val favoritesById by lazy { (favorites + hiddenFavorites).associateBy { it.id } }
    }

    @Immutable
    data class State(
        val isInitialized: Boolean = false,
        val isLoading: Boolean = true,
        val searchQuery: String? = null,
        val selection: Set</* Manga */ Long> = setOf(),
        val hasActiveFilters: Boolean = false,
        val showCategoryTabs: Boolean = false,
        val showMangaCount: Boolean = false,
        val showMangaContinueButton: Boolean = false,
        /**
         * 当前是否处于「漫画隐藏空间」独立界面。
         *
         * 由会话解锁状态驱动；为 true 时书架只含隐藏空间自己的书，
         * **不显示任何分类页签**（没有默认分类、用户分类、隐藏空间分类标签）。
         */
        val hiddenSpaceMode: Boolean = false,
        val dialog: Dialog? = null,
        val libraryData: LibraryData = LibraryData(),
        /**
         * P1-8：加载失败原因。非 null 时 UI 必须显示错误页（含重试），而不是空书架。
         *
         * 与 [isLoading] 的关系是**互斥的终态**：`isLoading == false` 且 `loadError != null`
         * 表示"加载已结束但失败"。异常永远不会被折叠成"空数据"。
         */
        val loadError: LibraryLoadError? = null,
        private val activeCategoryIndex: Int = 0,
        private val groupedFavorites: Map<Category, List</* LibraryItem */ Long>> = emptyMap(),
    ) {
        val displayedCategories: List<Category> = groupedFavorites.keys.toList()

        /**
         * 是否显示分类页签行。
         *
         * 隐藏空间是**独立书架**：它只有一个"页面"，显示页签行就等于把隐藏空间
         * 又变成"分类合集"，与需求「不进入分类合集页面」冲突。因此在隐藏空间里恒为 false。
         */
        val showTabsRow: Boolean = showCategoryTabs && !hiddenSpaceMode

        val coercedActiveCategoryIndex = activeCategoryIndex.coerceIn(
            minimumValue = 0,
            maximumValue = displayedCategories.lastIndex.coerceAtLeast(0),
        )

        val activeCategory: Category? = displayedCategories.getOrNull(coercedActiveCategoryIndex)

        /**
         * 书库是否为空：按**当前实际展示的分类**统计，而不是原始 favorites。
         *
         * 原因：隐藏空间里的漫画仍留在 `favorites` 里（`favorite = 1`），只是不出现在
         * 任何普通分类页签。若用 `libraryData.favorites.isEmpty()`，一个只装了隐藏空间漫画
         * 的书库会被判定为"非空"，从而不显示空态提示。
         */
        val isLibraryEmpty = displayedCategories.sumOf { getItemCountForCategoryRaw(it) } == 0

        val selectionMode = selection.isNotEmpty()

        val selectedManga by lazy { selection.mapNotNull { libraryData.favoritesById[it]?.libraryManga?.manga } }

        fun getItemsForCategoryId(categoryId: Long?): List<LibraryItem> {
            if (categoryId == null) return emptyList()
            val category = displayedCategories.find { it.id == categoryId } ?: return emptyList()
            return getItemsForCategory(category)
        }

        fun getItemsForCategory(category: Category): List<LibraryItem> {
            return groupedFavorites[category].orEmpty().mapNotNull { libraryData.favoritesById[it] }
        }

        /** 分类内的条目数（不受 showMangaCount 影响，专供 isEmpty 判定使用）。 */
        fun getItemCountForCategoryRaw(category: Category): Int {
            return groupedFavorites[category]?.size ?: 0
        }

        fun getItemCountForCategory(category: Category): Int? {
            return if (showMangaCount || !searchQuery.isNullOrEmpty()) groupedFavorites[category]?.size else null
        }

        fun getToolbarTitle(
            defaultTitle: String,
            defaultCategoryTitle: String,
            page: Int,
            hiddenSpaceTitle: String = "",
        ): LibraryToolbarTitle {
            // 隐藏空间是独立书架：标题恒为「隐藏空间」，不跟随分类切换。
            if (hiddenSpaceMode) {
                val count = if (showMangaCount) {
                    displayedCategories.sumOf { getItemCountForCategoryRaw(it) }
                } else {
                    null
                }
                return LibraryToolbarTitle(hiddenSpaceTitle, count)
            }
            val category = displayedCategories.getOrNull(page) ?: return LibraryToolbarTitle(defaultTitle)
            val categoryName = category.let {
                when {
                    it.isComicHiddenSpace -> hiddenSpaceTitle
                    it.isSystemCategory -> defaultCategoryTitle
                    else -> it.name
                }
            }
            val title = if (showCategoryTabs) defaultTitle else categoryName
            val count = when {
                !showMangaCount -> null
                !showCategoryTabs -> getItemCountForCategory(category)
                // Whole library count：只累加**当前可见的分类页签**，而不是原始 favorites。
                // 隐藏空间里的漫画也在 favorites 里，但不出现在任何普通页签中，
                // 直接用 favorites.size 会把它们算进"整个书库"的数量。
                else -> displayedCategories.sumOf { getItemCountForCategoryRaw(it) }
            }
            return LibraryToolbarTitle(title, count)
        }
    }
}
