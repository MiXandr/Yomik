package eu.kanade.tachiyomi.ui.novels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.data.library.BookshelfTarget
import eu.kanade.tachiyomi.data.library.HiddenSpaceSession
import eu.kanade.tachiyomi.data.library.LocalFileRemover
import eu.kanade.tachiyomi.data.library.ScanDiscoveryBatch
import eu.kanade.tachiyomi.data.library.ScanNotificationCenter
import eu.kanade.tachiyomi.data.library.UnifiedBookActionHandler
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import eu.kanade.tachiyomi.data.novel.NovelLibraryState
import eu.kanade.tachiyomi.data.novel.NovelLibraryStore
import eu.kanade.tachiyomi.data.novel.NovelScanJob
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.category.interactor.GetNovelCategoryPairs
import tachiyomi.domain.category.interactor.SetNovelCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelDisplayMode
import tachiyomi.domain.novel.model.NovelLibraryFilter
import tachiyomi.domain.novel.model.NovelLibraryFilters
import tachiyomi.domain.novel.model.NovelSort
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.novel.service.NovelLibraryPreferences
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 小说书架 ViewModel。
 *
 * ## 与漫画书架对齐（需求：小说在书架界面/管理交互上以漫画为标准）
 *
 * 交互能力已与漫画端逐项对齐：多选、批量删除、单本删除、创建/编辑分类、
 * 把书移动到分类、排序、搜索、筛选、下拉刷新。
 *
 * 对齐方式**复用同一批共享组件**而不是复制漫画 UI：
 *  - 工具栏：`presentation.library.components.LibraryToolbar`（含全选/反选/取消）；
 *  - 底部动作栏：`presentation.manga.components.LibraryBottomActionMenu`；
 *  - 分类对话框：`ChangeCategoryDialog` / `CategoryCreateDialog` 等；
 *  - 删除对话框：`DeleteLibraryMangaDialog`（与漫画同一份，含反常规二级配色）。
 *
 * 但**数据是各自独立的**：小说分类走 `categories(kind=NOVEL)` + `novels_categories`，
 * 漫画分类走 `categories(kind=COMIC)` + `mangas_categories`，两张关联表物理分离，
 * 因此不会出现小说被放进漫画分类、或小说分类混入漫画资源的情况。
 *
 * ## 隐藏空间隔离
 *
 * - 未解锁：普通书架，**排除**小说隐藏空间（分类 -20）里的书；
 * - 已解锁：只显示隐藏空间里的书。
 * 两条路径都不修改任何阅读进度 —— 隔离的是"普通展示与统计"，不是阅读能力。
 */
class NovelLibraryViewModel(
    private val store: NovelLibraryStore = Injekt.get(),
    private val scanner: NovelLibraryScanner = Injekt.get(),
    private val preferences: NovelLibraryPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val hiddenSpaceIds: GetHiddenSpaceIds = Injekt.get(),
    private val hiddenSpaceSession: HiddenSpaceSession = Injekt.get(),
    private val novelRepository: NovelRepository = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getNovelCategoryPairs: GetNovelCategoryPairs = Injekt.get(),
    private val setNovelCategories: SetNovelCategories = Injekt.get(),
    private val createCategoryWithName: CreateCategoryWithName = Injekt.get(),
    private val localFileRemover: LocalFileRemover = Injekt.get(),
    /**
     * P1-15：WorkManager 需要 Application context（不持有 Activity，不会泄漏）。
     */
    private val appContext: Context = Injekt.get(),
    /** 「发现新内容」通知中心（进程级，漫画与小说共用）。 */
    private val scanNotificationCenter: ScanNotificationCenter = Injekt.get(),
    /** 统一的移除/删除业务入口（漫画 + 小说共用同一份规则）。 */
    private val bookActions: UnifiedBookActionHandler = Injekt.get(),
) : ViewModel() {

    val scanState: StateFlow<NovelLibraryState> = scanner.state

    /**
     * 「发现新内容」批次（漫画 + 小说合并）。null = 当前没有需要提示的内容。
     *
     * 直接来自进程级 [ScanNotificationCenter]，因此漫画页刷新产生的新增内容
     * 在小说页也能看到（反之亦然）——这正是"统一"的意义。
     */
    val discoveryBatch: StateFlow<ScanDiscoveryBatch?> = scanNotificationCenter.batch

    /** 当前生效的「本地阅读库」root：未自定义时回退到默认存储位置（如 /storage/emulated/0/Yomik）。 */
    private val _rootUri = MutableStateFlow(scanner.getRootUri())
    val rootUri: StateFlow<String> = _rootUri.asStateFlow()

    val displayMode: StateFlow<NovelDisplayMode> = preferences.displayMode.stateIn(viewModelScope)

    val sortMode: StateFlow<NovelSort> = preferences.sortMode.stateIn(viewModelScope)

    /**
     * 筛选状态：与漫画书库同一套三态组合（收藏 / 未读 / 阅读中 / 已完成），
     * 不再使用小说独有的单选分类枚举。收藏、未读等各自可独立包含或排除。
     */
    val filters: StateFlow<NovelLibraryFilters> = combine(
        preferences.filterFavorites.changes(),
        preferences.filterUnread.changes(),
        preferences.filterReading.changes(),
        preferences.filterCompleted.changes(),
    ) { favorites, unread, reading, completed ->
        NovelLibraryFilters(favorites, unread, reading, completed)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        NovelLibraryFilters(
            favorites = preferences.filterFavorites.get(),
            unread = preferences.filterUnread.get(),
            reading = preferences.filterReading.get(),
            completed = preferences.filterCompleted.get(),
        ),
    )

    private val searchQuery = MutableStateFlow("")
    val searchQueryState: StateFlow<String> = searchQuery.asStateFlow()

    /**
     * 进入过滤管线的搜索词（250ms 防抖，与漫画书架一致）。
     * 只作用于过滤/排序；输入框回显用 [searchQuery]。
     */
    private val debouncedSearchQuery = searchQuery.debounce(250)

    // 排序方向：用户显式切换过的方向优先（跨重启保留），否则跟随持久化 sortMode 的默认方向
    // （RECENT/DATE_ADDED/PROGRESS 降序、TITLE/AUTHOR 升序），保证重启后第一帧方向与用户预期一致。
    private val sortAscending = MutableStateFlow(
        preferences.sortAscendingOverride.get().toBooleanStrictOrNull()
            ?: preferences.sortMode.get().defaultAscending(),
    )
    val sortAscendingState: StateFlow<Boolean> = sortAscending.asStateFlow()

    /** 网格列数（0 = 自适应）。与漫画端同一语义，由同一套"竖向/横向"偏好决定。 */
    val columnsPortrait: StateFlow<Int> = preferences.portraitColumns.changes()
        .map { it ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), preferences.portraitColumns.get())

    val columnsLandscape: StateFlow<Int> = preferences.landscapeColumns.changes()
        .map { it ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), preferences.landscapeColumns.get())

    /**
     * DB 快照（应用启动即开始收集，见 NovelLibraryStore）：
     * 进入页面时通常已持有数据 → 首帧直接显示书架，不闪空状态。
     */
    private val allNovels: StateFlow<List<Novel>> = store.novels

    /** 小说隐藏空间里的 id 集合（统一口径，来自 GetHiddenSpaceIds）。 */
    private val hiddenNovelIds: StateFlow<Set<Long>> = hiddenSpaceIds.novelIds()
        // `subscribeToList()` 的 SQLDelight 结果映射在**收集线程**上跑（QueryExtension 传的是
        // EmptyCoroutineContext）。不加 flowOn 就是在 viewModelScope 的 Main.immediate 上
        // 做整表映射 —— 这是我审计到的真实卡顿源之一（漫画侧整条链在 launchIO）。
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /**
     * 隐藏空间书架上的小说（`on_shelf = 1 AND hidden = 1`）。
     *
     * 必须来自 store 的**专用** flow：`store.novels` 的查询是 `hidden = 0`，
     * 所以拿它去 `filter { id in hiddenIds }` 永远得到空列表（隐藏空间显示"还没有小说"）。
     */
    private val allHiddenNovels: StateFlow<List<Novel>> = store.hiddenNovels

    /** 小说分类（kind = NOVEL）：只订阅这一侧，漫画分类不可能进入本页。 */
    private val novelCategories: StateFlow<List<Category>> = getCategories.subscribe(CategoryKind.NOVEL)
        .map { list -> list.filterNot { it.isDefaultCategory } }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 小说 id → 所属分类 id（批量读取，避免逐本查询）。 */
    private val novelCategoryPairs: StateFlow<Map<Long, Set<Long>>> = getNovelCategoryPairs.subscribe()
        // 这里不只是 SQL 映射：interactor 还要 buildMap 整张 novels_categories 表。
        // 留在主线程就是"每次书架刷新在主线程重建一次全量关联表"。
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** 当前选中的分类页签：null = 全部（不按分类过滤）。 */
    private val selectedCategoryId = MutableStateFlow<Long?>(null)
    val selectedCategoryIdState: StateFlow<Long?> = selectedCategoryId.asStateFlow()

    init {
        // 页签选择的有效性守卫（用户实测：删掉唯一分类后小说列表变成空白、"书全没了"）。
        //
        // 旧缺陷链：用户选中分类页签 X → 进分类管理删除 X → 返回书架。此时
        // selectedCategoryId 仍指向已删除的 X，列表按死分类过滤成空；同时分类数为 0 →
        // 页签行整体消失（showTabsRow = categories.isNotEmpty()），用户连「全部」页签
        // 都看不到，只剩一个不显眼的空态按钮 —— 表现就是"已有小说全部消失"。
        // 这里订阅小说分类流：当前选择一旦不存在于最新分类集合，立即重置为「全部」。
        viewModelScope.launch {
            novelCategories.collect { categories ->
                val selected = selectedCategoryId.value ?: return@collect
                if (categories.none { it.id == selected }) {
                    selectedCategoryId.value = null
                }
            }
        }

        // 扫描失败的一次性反馈（与 P1-16 的 Category 事件同款语义）。
        // 只在"空闲 → Error"的**边沿**发事件：VM 存活期间持续收集，页面离开/返回不会重放；
        // 书架有数据时 UI 层对 Error 是保留书架的（整屏错误页只在空书架时出现），
        // 所以失败必须在这里转成显式消息，否则用户刷新失败毫无感知。
        viewModelScope.launch {
            scanner.state
                .map { it is NovelLibraryState.Error }
                .distinctUntilChanged()
                .collect { failed ->
                    if (failed) _events.send(NovelLibraryMessage.SCAN_FAILED)
                }
        }
    }

    /** 多选状态（与漫画端 `LibraryViewModel.State.selection` 同一套语义）。 */
    private val selection = MutableStateFlow<Set<Long>>(emptySet())
    val selectionState: StateFlow<Set<Long>> = selection.asStateFlow()

    /** 弹窗状态：与漫画端 Dialog 结构对齐，但承载的是小说实体。 */
    private val _dialog = MutableStateFlow<NovelLibraryDialog?>(null)
    val dialog: StateFlow<NovelLibraryDialog?> = _dialog.asStateFlow()

    /** 删除文件结果（供 UI 明确反馈，而不是静默失败）。 */
    private val _deleteResult = MutableStateFlow<DeleteFilesResult?>(null)
    val deleteResult: StateFlow<DeleteFilesResult?> = _deleteResult.asStateFlow()

    /**
     * 一次性 UI 消息（分类操作失败等）。
     *
     * ## P1-16：为什么必须是 Channel 而不是 StateFlow
     *
     * 旧实现是 `MutableStateFlow<NovelLibraryMessage?>` + `consumeMessage()`，并且**全仓没有
     * 任何 UI 收集它** —— 分类创建失败时用户零反馈（静默失败）。
     *
     * 即使补上收集，StateFlow 也不适合做一次性事件：
     *  - 它有"当前值"，页面重组/从后台返回会**重新收到旧消息**（重复弹出早已看过的错误）；
     *  - 配置变更（旋转）后新订阅者立刻拿到旧值；
     *  - 快速连续两次失败，若值相同（都是 CATEGORY_TASK_FAILED）会被 `distinctUntilChanged`
     *    合并成一次，第二层的错误反馈丢失。
     *
     * [Channel] + [events] 的语义正好是"事件流"：每条消息**恰好投递一次**给当前收集者，
     * 没有重放、没有去重合并。这与项目既有的 `CategoryViewModel.events`
     * (`Channel` + `receiveAsFlow`，由 `CategoryScreen` 收集) 完全一致，
     * 因此没有引入第二套并行的事件机制。
     *
     * 采用 `Channel.BUFFERED`：协程在页面销毁瞬间 send 时不会丢消息（也不会阻塞 VM），
     * 且并发 send 安全。
     */
    private val _events = Channel<NovelLibraryMessage>(Channel.BUFFERED)
    val events: Flow<NovelLibraryMessage> = _events.receiveAsFlow()

    /**
     * 是否已解锁小说隐藏空间（会话级内存态）。
     *
     * 决定 [visibleNovels] 里保留哪些书：
     *  - 未解锁 → 普通书架：**排除**隐藏空间里的书（普通展示隔离）；
     *  - 已解锁 → 只显示隐藏空间里的书（用户此刻就是在看隐藏空间）。
     *
     * 注意：无论哪一侧，[Novel] 行里的阅读进度都照常存在，本类从不修改进度。
     */
    val hiddenSpaceUnlocked: StateFlow<Boolean> = hiddenSpaceSession.novelUnlocked

    /**
     * 当前可见的小说（按「是否在隐藏空间」过滤后的普通书架或隐藏空间内容）。
     *
     * 两个分支的数据源**必须不同**：
     *  - 未解锁 → 普通书架 [allNovels]（查询 `hidden = 0`），再按 id 排除隐藏书（双保险）；
     *  - 已解锁 → 隐藏空间 [allHiddenNovels]（查询 `hidden = 1`）。
     *
     * 旧实现两个分支都只用 [allNovels]，而已解锁分支再 `filter { id in hidden }` ——
     * 因为普通查询已经排除隐藏书，这个过滤恒为空集，隐藏空间书架永远显示"还没有小说"。
     */
    private val visibleNovels: StateFlow<List<Novel>> = combine(
        allNovels,
        allHiddenNovels,
        hiddenNovelIds,
        hiddenSpaceSession.novelUnlocked,
    ) { list, hiddenList, hidden, unlocked ->
        if (unlocked) {
            // 隐藏空间：用**专用查询**的结果；`hidden` 集合作为一致性兜底
            // （正常两者一致；万一 hidden 列与 -20 关联漂移，这里只少显示、不误显示普通书）。
            hiddenList.filter { it.id in hidden }
        } else {
            if (hidden.isEmpty()) list else list.filterNot { it.id in hidden }
        }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), store.novels.value)

    /**
     * 书架显示的小说：已按隐藏空间过滤 → 按分类页签过滤 → 按筛选/搜索 → 排序。
     *
     * 分类页签过滤是新能力（此前小说书架的分类筛选只是读取状态枚举，
     * 无法按用户自建分类查看）。它同时让「把书移动到某个分类」在 UI 上可验证：
     * 切到该分类页签即可看到书。
     *
     * 搜索词走 250ms 防抖（与漫画书架 LibraryViewModel 同一取值）：过滤+排序是对**全列表**
     * 的 O(n log n) 计算（标题比较还是逐字符自然排序解析），输入法每个组合键都会发射一次，
     * 大书库上逐键全量重排会拖慢输入。文本框本身仍绑 [searchQuery]（立即回显）。
     *
     * 7 个数据源超过 combine 的类型安全重载上限，因此分组嵌套：
     * 内层 (filters, query, sort, asc)，外层再与 (list, pairs, categoryId) 组合。
     */
    val novels: StateFlow<List<Novel>> = combine(
        combine(filters, debouncedSearchQuery, sortMode, sortAscending, ::NovelFilterQuery),
        visibleNovels,
        novelCategoryPairs,
        selectedCategoryId,
        ::NovelShelfInputs,
    )
        .map { inputs ->
            filterAndSort(
                list = inputs.novels,
                filters = inputs.query.filters,
                query = inputs.query.searchQuery,
                sort = inputs.query.sort,
                ascending = inputs.query.ascending,
                categoryPairs = inputs.categoryPairs,
                selectedCategoryId = inputs.selectedCategoryId,
            )
        }
        // 审计 R2-P1（性能）：
        //  1. `flowOn(Default)` —— 旧实现整条链跑在 viewModelScope（Main.immediate）上，
        //     过滤 + O(n log n) 排序整库在主线程同步执行；漫画侧 LibraryViewModel 早已是
        //     launchIO，小说侧漏了。大书库里改排序/搜索/任何一次书架写入都会卡帧。
        //  2. `distinctUntilChanged()` —— 排序键与结果没变时不必向下游发射（combine 不去重，
        //     分类对变化、同一排序值重复设置都会触发一次全量重排）。
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            filterAndSort(
                list = store.novels.value,
                filters = NovelLibraryFilters.NONE,
                query = "",
                sort = preferences.sortMode.get(),
                ascending = sortAscending.value,
                categoryPairs = emptyMap(),
                selectedCategoryId = null,
            ),
        )

    /**
     * 书架页签显示的分类。
     *
     * **隐藏空间绝不作为页签出现**：它是特殊入口，只能靠标题区连续点击 6 次进入。
     * 若这里把它当普通分类列出来，用户就能从分类栏直接点进去，完全绕过六连击入口
     * （需求第三部分第 1 条明确禁止"在普通书架界面暴露隐藏空间的入口"）。
     *
     * 因此无论是否已解锁，都把系统分类（含隐藏空间 -20）从页签里剔除；
     * 解锁后的"当前在看隐藏空间"通过标题文字与内容集合体现，而不是多出一个页签。
     */
    val categoryTabs: StateFlow<List<Category>> = novelCategories
        .map { list -> list.filter { !it.isSystemCategory } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 小说库总量（不受筛选影响）。 */
    val novelTotalCount: StateFlow<Int> = visibleNovels
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), store.novels.value.size)

    /**
     * 「继续阅读」：**只取普通书架的书**，隐藏空间里的书不参与普通继续阅读。
     *
     * 注意：小说书架**顶部不再有独立的「继续阅读」区域**（需求：小说书架完全采用漫画
     * 原生书架结构，漫画书架顶部没有这个区域）。本属性保留，因为它仍被
     * 仪表盘/其他统计口径复用，且其隐藏空间隔离规则必须继续成立。
     */
    val continueReading: StateFlow<List<Novel>> = combine(
        allNovels,
        hiddenNovelIds,
    ) { list, hidden ->
        val visible = if (hidden.isEmpty()) list else list.filterNot { it.id in hidden }
        visible.filter { it.lastReadAt != null }
            .sortedByDescending { it.lastReadAt }
            .take(CONTINUE_READING_LIMIT)
    }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            store.novels.value.filter { it.lastReadAt != null }
                .sortedByDescending { it.lastReadAt }
                .take(CONTINUE_READING_LIMIT),
        )

    /** 本地漫画数（Mihon library 中 source == LocalSource.ID 的条目）。
     *  换用轻查询：只取 LocalSource 的收藏流 count，避免原来整条 library 视图
     *  （mangas+chapters+history+categories 多层 JOIN）只为数个数。 */
    val comicCount: StateFlow<Int> = mangaRepository.getFavoritesBySourceId(LocalSource.ID)
        .flowOn(Dispatchers.IO)
        .map { it.count { it.isLocal() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _legacyData = MutableStateFlow<NovelLibraryScanner.LegacyData?>(null)
    val legacyData: StateFlow<NovelLibraryScanner.LegacyData?> = _legacyData.asStateFlow()

    private val _migration = MutableStateFlow<NovelLibraryScanner.MigrationResult?>(null)
    val migration: StateFlow<NovelLibraryScanner.MigrationResult?> = _migration.asStateFlow()

    fun setSelectedCategoryId(value: Long?) {
        selectedCategoryId.value = value
    }

    // --- 隐藏空间 ---------------------------------------------------------

    /** 书架连续点击 6 次后进入小说隐藏空间（会话级，无任何提示）。 */
    fun enterHiddenSpace() {
        hiddenSpaceSession.unlockNovel()
    }

    /** 退出隐藏空间，回到普通书架。 */
    fun exitHiddenSpace() {
        hiddenSpaceSession.lockNovel()
        selectedCategoryId.value = null
        clearSelection()
    }

    fun setSearchQuery(value: String) {
        searchQuery.value = value
    }

    /**
     * Prepare the shelf for a "locate file" request coming from the global search.
     *
     * Clears every filter that could hide the target (search text, category tab, tri-state filters,
     * multi-selection, open dialog, hidden-space view) so the file is guaranteed to be in the
     * shelf list the UI scrolls. The locate highlight itself is driven by the tab/shelf UI.
     */
    fun prepareForLocate() {
        if (hiddenSpaceSession.novelUnlocked.value) exitHiddenSpace()
        clearSelection()
        closeDialog()
        setSearchQuery("")
        clearFilters()
        setSelectedCategoryId(null)
    }

    private fun preferenceOf(filter: NovelLibraryFilter): Preference<TriState> = when (filter) {
        NovelLibraryFilter.FAVORITES -> preferences.filterFavorites
        NovelLibraryFilter.UNREAD -> preferences.filterUnread
        NovelLibraryFilter.READING -> preferences.filterReading
        NovelLibraryFilter.COMPLETED -> preferences.filterCompleted
    }

    /** 与漫画筛选笼统的 toggleFilter 同一交互：点一下在「不过滤 → 只保留 → 排除」间循环。 */
    fun toggleFilter(filter: NovelLibraryFilter) {
        preferenceOf(filter).getAndSet { it.next() }
    }

    /** 空态「取消筛选」：一次清掉全部小说筛选维度，不影响搜索与分类页签以外的数据。 */
    fun clearFilters() {
        NovelLibraryFilter.entries.forEach { preferenceOf(it).set(TriState.DISABLED) }
    }

    fun setDisplayMode(value: NovelDisplayMode) {
        preferences.displayMode.set(value)
    }

    fun setSortMode(value: NovelSort) {
        preferences.sortMode.set(value)
        // 与漫画端统一：切换排序项时保留当前升降序，只有再次点击同一项才翻转方向。
        preferences.sortAscendingOverride.set(sortAscending.value.toString())
    }

    fun toggleSortDirection() {
        sortAscending.value = !sortAscending.value
        preferences.sortAscendingOverride.set(sortAscending.value.toString())
    }

    fun scan() {
        // P1-15：扫描不再由 `viewModelScope` 拥有。
        //
        // 旧实现 `viewModelScope.launch { scanner.scan() }` 的问题：用户下拉刷新后立刻切页面/
        // 切后台时 ViewModel 被清除 → 协程取消 → 全库扫描被中途掐断（DB 只写了一部分增量）。
        // 现在交给 WorkManager（`NovelScanJob`，KEEP + 唯一名），页面只**订阅**
        // `scanState`（= `scanner.state`），不再拥有任务生命周期。
        NovelScanJob.enqueue(appContext, silent = false)
    }

    /** Zero-IO open-shelf check: only surfaces root guidance; never scans. */
    fun checkRootOnly() {
        scanner.checkRootOnly()
    }

    /**
     * Background silent auto-scan, gated by the scanner's scan policy (once per interval, cold
     * start scans once). Runs entirely on the IO dispatcher and WITHOUT publishing the Scanning
     * state, so no refresh spinner appears; the shelf keeps showing the cached DB data and new
     * books appear incrementally when the scan finishes.
     *
     * P1-15：与 [scan] 一样交给 WorkManager（KEEP 保证与手动扫描不叠加），
     * 因此"打开书架触发一次自动扫描后就切后台"不会再中途取消扫描。
     */
    fun scanAuto() {
        if (!scanner.shouldAutoScan()) return
        NovelScanJob.enqueue(appContext, silent = true)
    }

    // --- 多选（与漫画端 LibraryViewModel 同语义）----------------------------

    val isSelectionMode: StateFlow<Boolean> = selection
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** 选中项对应的 Novel 实体（按当前列表顺序，便于"删除范围"逐一交代）。 */
    fun selectedNovels(): List<Novel> {
        val ids = selection.value
        if (ids.isEmpty()) return emptyList()
        return novels.value.filter { it.id in ids }
    }

    fun toggleSelection(novel: Novel) {
        selection.value = selection.value.toMutableSet().apply {
            if (!remove(novel.id)) add(novel.id)
        }
    }

    /**
     * 长按区间选择：从上次选中的书到本次长按的书，按当前列表顺序全选。
     *
     * 与漫画端的 `toggleRangeSelection` 同一交互（漫画端还需要 category 参数，因为它在
     * 分页里取某个页签的 items；小说书架按单一列表渲染，直接用当前 [novels] 顺序）。
     */
    fun toggleRangeSelection(novel: Novel) {
        val current = novels.value
        val ids = selection.value
        val lastSelectedId = ids.lastOrNull()
        val currentIndex = current.indexOfFirst { it.id == novel.id }
        if (currentIndex < 0) return
        val lastIndex = current.indexOfFirst { it.id == lastSelectedId }
        val newIds = if (lastIndex < 0) {
            ids + novel.id
        } else {
            val range = if (lastIndex <= currentIndex) lastIndex..currentIndex else currentIndex..lastIndex
            ids + range.map { current[it].id }
        }
        selection.value = newIds
    }

    fun selectAll() {
        selection.value = novels.value.map { it.id }.toSet()
    }

    fun invertSelection() {
        val allIds = novels.value.map { it.id }.toSet()
        selection.value = allIds - selection.value
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    // --- 删除（选项 A / 选项 B，与漫画端同一语义）-------------------------

    /**
     * 选项 A：**仅移出书架** —— 不删任何文件。
     *
     * 只把 `on_shelf` 置 false：书籍行、章节行、阅读进度、元数据、封面缓存全部保留，
     * 本地文件也不动。之后用户**主动刷新**书库时，扫描器发现文件仍在即把它置回书架
     * （静默自动扫描不会，见 [NovelLibraryScanner.synchronize] 的 `allowReshelf`）。
     *
     * 与漫画端走同一个业务入口 [UnifiedBookActionHandler.removeFromShelf]。
     */
    fun removeFromShelf(novels: List<Novel>) {
        if (novels.isEmpty()) return
        viewModelScope.launchNonCancellable {
            bookActions.removeFromShelf(
                novels.map { BookshelfTarget.Novel(id = it.id, relativePath = it.relativePath) },
            )
            clearSelection()
        }
    }

    /**
     * 选项 B：**删除本地文件**。
     *
     * 顺序很重要：
     *  1. 先用 [LocalFileRemover] 做路径合法性/越界校验，**只删这本书自己的文件/目录**；
     *  2. 被拒绝（路径不可信）→ 什么都不做，绝不扩大删除范围；
     *  3. 只有**确认文件不在了**（真正删掉，或已确认原本就不存在）才清索引；
     *  4. 查询失败（父目录不可读 / SAF 授权失效 / delete 返回 false 且无法确认）
     *     → **保留数据库行与阅读进度**，并把失败反馈给用户。
     *
     * ## 与漫画端统一（本轮修复）
     *
     * 业务逻辑全部下沉到 [UnifiedBookActionHandler.deleteFiles]，两端共用同一份规则
     * （含封面缓存清理）。这里**必须**用 `launchNonCancellable`：旧实现是普通
     * `viewModelScope.launch`，用户删完立刻离开书架页会取消协程 →
     * **文件已删、数据库行未清、书架仍显示一本打不开的书**。漫画侧一直是 NonCancellable。
     */
    fun deleteFiles(novels: List<Novel>) {
        if (novels.isEmpty()) return
        viewModelScope.launchNonCancellable {
            val result = bookActions.deleteFiles(
                novels.map { BookshelfTarget.Novel(id = it.id, relativePath = it.relativePath) },
            )
            _deleteResult.value = DeleteFilesResult(
                deleted = result.deleted,
                alreadyAbsent = result.alreadyAbsent,
                refused = result.refused,
                failed = result.failed,
                sharedReference = result.sharedReference,
                busy = result.busy,
            )
            clearSelection()
        }
    }

    fun consumeDeleteResult() {
        _deleteResult.value = null
    }

    // --- 分类（小说分类，kind = NOVEL）------------------------------------

    /**
     * 打开「移动分类」对话框。
     *
     * ## 修复：隐藏空间此前不在候选列表里（与漫画侧同一根因）
     *
     * 旧实现取 `novelCategories.value`，而 `novelCategories` 在初始化时就把系统分类
     * （含隐藏空间 -20）**过滤掉**了：
     *
     * ```
     * private val novelCategories = getCategories.subscribe(CategoryKind.NOVEL)
     *     .map { list -> list.filterNot { it.isDefaultCategory } }
     * ```
     * 之后 `categoryTabs` 又做了一次 `.filter { !it.isSystemCategory }`。于是对话框里
     * 只有用户自建分类，隐藏空间永远无法被选中 —— 这就是"有房间没有门"。
     *
     * 现在改用 `getCategories.await(CategoryKind.NOVEL)` 取**完整**分类表（含 -20），
     * 只排除默认分类；隐藏空间排最后，避免插在用户分类中间被误点。
     */
    fun openChangeCategoryDialog() {
        val selected = selectedNovels()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            // 完整分类表（含隐藏空间 -20），而不是被过滤过的页签列表。
            val categories = getCategories.await(CategoryKind.NOVEL)
            // 与漫画端一致：默认分类（id=0）不参与，因为它有不同语义。
            val visible = categories
                .filterNot { it.isDefaultCategory }
                .sortedByDescending { it.isHiddenSpace }
            val pairs = novelCategoryPairs.value
            val perNovel = selected.map { pairs[it.id].orEmpty() }
            val common = perNovel.reduceOrNull { acc, set -> acc intersect set }.orEmpty()
            val mixed = perNovel.flatten().toSet() - common
            val preselected = visible.map { item ->
                when (item.id) {
                    in common -> tachiyomi.core.common.preference.CheckboxState.State.Checked(item)
                    in mixed -> tachiyomi.core.common.preference.CheckboxState.TriState.Exclude(item)
                    else -> tachiyomi.core.common.preference.CheckboxState.State.None(item)
                }
            }
            _dialog.value = NovelLibraryDialog.ChangeCategory(initialSelection = preselected)
        }
    }

    fun setNovelCategories(addCategories: List<Long>, removeCategories: List<Long>) {
        val selected = selectedNovels()
        if (selected.isEmpty()) {
            clearSelection()
            return
        }
        viewModelScope.launch {
            val pairs = novelCategoryPairs.value
            selected.forEach { novel ->
                val existing = pairs[novel.id].orEmpty()
                val updated = (existing - removeCategories.toSet() + addCategories).toList()
                setNovelCategories.await(novel.id, updated)
            }
            clearSelection()
        }
    }

    fun openDeleteDialog() {
        val selected = selectedNovels()
        if (selected.isEmpty()) return
        _dialog.value = NovelLibraryDialog.DeleteNovel(selected)
    }

    fun openCreateCategoryDialog() {
        _dialog.value = NovelLibraryDialog.CreateCategory
    }

    /**
     * 新建小说分类。
     *
     * 归属固定为 [CategoryKind.NOVEL]：本入口只出现在小说书架，因此"在小说侧创建的分类
     * 必然属于小说"，不可能落成漫画分类（与分类管理页顶部切换的规则一致）。
     *
     * 失败时通过 [events] 投递一次性消息，由 `NovelsTab` 收集并 toast（P1-16）。
     * 注意不能用 `send` 阻塞式写法掩盖失败：这里在 viewModelScope 里，页面销毁时
     * BUFFERED channel 仍会接受该消息（不会抛 CancellationException 把错误吞掉）。
     */
    fun createNovelCategory(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            when (createCategoryWithName.await(trimmed, CategoryKind.NOVEL)) {
                is CreateCategoryWithName.Result.InternalError ->
                    _events.send(NovelLibraryMessage.CATEGORY_TASK_FAILED)
                else -> Unit
            }
        }
    }

    fun showSettingsDialog() {
        _dialog.value = NovelLibraryDialog.SettingsSheet
    }

    fun closeDialog() {
        _dialog.value = null
    }

    // --- root / 迁移 -------------------------------------------------------

    /**
     * 设置「本地阅读库」root：
     *  1. 把当前 root 保存为 legacy（迁移源检测用，绝不删除任何东西）；
     *  2. 写入新 root；
     *  3. 自动创建 `.novel` / `.comic`（失败明确上报）；
     *  4. 检测旧书库（提示导入）；
     *  5. 扫描（WorkManager，不随页面销毁中断，也不被在跑的扫描静默吞掉）。
     */
    fun setRoot(uri: String) {
        val previous = preferences.novelLibraryRoot.get()
        if (previous.isNotBlank() && previous != uri) {
            preferences.legacyLibraryRoot.set(previous)
        }
        preferences.novelLibraryRoot.set(uri)
        _rootUri.value = scanner.getRootUri()
        viewModelScope.launch {
            scanner.ensureDirectories()
            detectLegacy()
            // 旧实现直连 scanner.scan()：切 root 常发生在刚进书架时（静默自动扫描在跑），
            // 直连调用会被并发守卫静默跳过 → 新 root 的书"选完目录不出来"。
            // 走 WorkManager 手动路径（REPLACE）：取消在跑扫描并以新 root 重扫一次。
            NovelScanJob.enqueue(appContext, silent = false)
        }
    }

    fun createNovelDirectory() {
        viewModelScope.launch {
            scanner.createNovelDirectory()
            NovelScanJob.enqueue(appContext, silent = false)
        }
    }

    /** 检测旧书库（旧 novel/ 与 Mihon local/）是否有可导入内容。 */
    fun detectLegacy() {
        viewModelScope.launch {
            _legacyData.value = scanner.detectLegacyData()
        }
    }

    /** 把旧书库内容复制到新书库（只复制，不删除/移动/覆盖源文件），完成后扫描。 */
    fun migrateLegacy() {
        viewModelScope.launch {
            _legacyData.value = null
            _migration.value = scanner.migrateLegacyData().also {
                // 与 setRoot 同理：迁移完成后走 WorkManager 手动扫描，不被在跑扫描吞掉。
                if (it.succeeded) NovelScanJob.enqueue(appContext, silent = false)
            }
        }
    }

    fun clearMigrationResult() {
        _migration.value = null
    }

    private fun filterAndSort(
        list: List<Novel>,
        filters: NovelLibraryFilters,
        query: String,
        sort: NovelSort,
        ascending: Boolean,
        categoryPairs: Map<Long, Set<Long>>,
        selectedCategoryId: Long?,
    ): List<Novel> {
        var result = list.filter { novel ->
            applyFilter(filters.favorites) { novel.favorite } &&
                applyFilter(filters.unread) { novel.readingStatus == tachiyomi.domain.novel.model.ReadingStatus.UNREAD } &&
                applyFilter(filters.reading) { novel.readingStatus == tachiyomi.domain.novel.model.ReadingStatus.READING } &&
                applyFilter(filters.completed) { novel.readingStatus == tachiyomi.domain.novel.model.ReadingStatus.COMPLETED }
        }

        // 分类页签过滤：选中某个小说分类时只显示属于它的书。
        // 页签来自 categories(kind=NOVEL)，关联来自 novels_categories —— 两侧都限定在小说域。
        if (selectedCategoryId != null) {
            result = result.filter { novel -> selectedCategoryId in categoryPairs[novel.id].orEmpty() }
        }

        if (query.isNotBlank()) {
            result = result.filter { novel ->
                novel.title.contains(query, ignoreCase = true) ||
                    novel.author?.contains(query, ignoreCase = true) == true
            }
        }

        // Always sort ascending first, then reverse when descending is requested.
        //
        // 审计 R2-P2（性能）：旧的标题/作者排序在**每次比较**里重新解析规范化键
        // （`compareToCaseInsensitiveNaturalOrder` 内部逐字符切数字/非数字段 + 小写化，
        // 每次比较都会分配 token 列表）。n 本书约 n·log₂n 次比较，3000 本 ≈ 3.5 万次比较
        // ≈ 7 万次字符串解析，且发生在整库排序上。
        // 这里改成 Schwartzian transform：每本书的排序键只算一次，比较器只比已算好的键。
        // 结果与旧实现逐项等价（同一比较器、同一稳定性）。
        val comparator: Comparator<Novel>? = when (sort) {
            NovelSort.RECENT -> compareBy { it.lastReadAt ?: Long.MIN_VALUE }
            NovelSort.DATE_ADDED -> compareBy { it.dateAdded }
            NovelSort.PROGRESS -> compareBy { it.readingProgress }
            NovelSort.TITLE, NovelSort.AUTHOR -> null // handled below via decoration
        }
        val sorted = if (comparator != null) {
            result.sortedWith(if (ascending) comparator else comparator.reversed())
        } else {
            result
                .map { novel ->
                    val key = if (sort == NovelSort.TITLE) {
                        novel.title
                    } else {
                        novel.author ?: ""
                    }
                    key to novel
                }
                .sortedWith { a, b -> a.first.compareToCaseInsensitiveNaturalOrder(b.first) }
                .let { if (ascending) it else it.reversed() }
                .map { it.second }
        }
        // Non-decorated paths already applied direction; decorated path applied it above.
        return sorted
    }

    private fun NovelSort.defaultAscending(): Boolean = when (this) {
        NovelSort.RECENT, NovelSort.DATE_ADDED, NovelSort.PROGRESS -> false
        NovelSort.TITLE, NovelSort.AUTHOR -> true
    }

    private companion object {
        const val CONTINUE_READING_LIMIT = 10
    }
}

/** 小说书架弹窗（结构与漫画端 `LibraryViewModel.Dialog` 对齐）。 */
sealed interface NovelLibraryDialog {
    data object SettingsSheet : NovelLibraryDialog
    data object CreateCategory : NovelLibraryDialog
    data class ChangeCategory(
        val initialSelection: List<tachiyomi.core.common.preference.CheckboxState<Category>>,
    ) : NovelLibraryDialog
    data class DeleteNovel(val novels: List<Novel>) : NovelLibraryDialog
}

/**
 * 「删除本地文件」执行结果汇总。
 *
 * 0.21.3.16：新增 [sharedReference] 与 [busy]，与漫画端 [DeletedFilesSummary] 保持**同一套字段**
 * —— 两端的反馈语义必须一致，否则同一个操作在两侧显示不同结论。
 */
data class DeleteFilesResult(
    /** 真正被删除的条目数。 */
    val deleted: Int,
    /** 未删除但**已确认本来就不存在**的条目数（数据库记录已安全清理）。 */
    val alreadyAbsent: Int = 0,
    /** 被拒绝（路径不可信/越界）的条目数：未做任何改动。 */
    val refused: Int,
    /** 无法确认删除结果的条目数：**数据库记录与阅读进度已保留**。 */
    val failed: Int,
    /** 同一路径还被别的记录引用，拒绝删除的条目数：未做任何改动。 */
    val sharedReference: Int = 0,
    /** 已有批次在跑（用户快速连点）：本次**没有执行任何操作**。 */
    val busy: Boolean = false,
)

/** 筛选/排序维度的组合（仅为绕过 combine 的参数个数上限而存在的具名元组）。 */
private data class NovelFilterQuery(
    val filters: NovelLibraryFilters,
    val searchQuery: String,
    val sort: NovelSort,
    val ascending: Boolean,
)

/** 书架输入（同上，具名元组）。 */
private data class NovelShelfInputs(
    val query: NovelFilterQuery,
    val novels: List<Novel>,
    val categoryPairs: Map<Long, Set<Long>>,
    val selectedCategoryId: Long?,
)

/** 一次性提示消息（由 UI 转成 toast/snackbar）。 */
enum class NovelLibraryMessage {
    DELETE_FILES_REFUSED,
    DELETE_FILES_FAILED,
    DELETE_FILES_DONE,
    CATEGORY_TASK_FAILED,

    /** 全库扫描失败。书架有数据时 UI 保留书架，此事件保证失败仍可感知（P1-16 同源）。 */
    SCAN_FAILED,
}
