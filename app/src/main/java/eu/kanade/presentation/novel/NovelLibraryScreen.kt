package eu.kanade.presentation.novel

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.components.HiddenShelfNotice
import eu.kanade.presentation.library.components.LibraryLocateUi
import eu.kanade.presentation.library.components.LibraryScrollableTabRow
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.library.components.LibraryToolbarTitle
import eu.kanade.tachiyomi.data.novel.NovelLibraryState
import eu.kanade.tachiyomi.ui.novels.NovelsTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryReadingFilter
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelSort
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.rememberRefreshIndicator
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.active

/** 上次已完成封面预热的（rootUri, 封面签名）——Tab 重进时跳过重复预热与整表 rebind（本轮性能优化）。 */
@Volatile private var lastWarmedRoot: String? = null

@Volatile private var lastWarmedSig: String? = null

/**
 * 封面身份签名：rootUri + 每本书 id:coverPath。
 *
 * ## 性能修复：必须与**顺序无关**
 *
 * 旧实现按传入列表的当前顺序拼接。而传入的 `novels` 是**已排序/已筛选**的列表，
 * 于是"改排序方向、切分类页签、输入搜索词"都会改变顺序 → 签名变化 →
 * `LaunchedEffect(novels, rootUri)` 重启 → 触发一整轮封面解析 + 预解码。
 * 但封面集合其实一本都没变。这正是"小说书架操作明显不跟手"的主要来源之一
 * （配套修复见 `NovelCover.prefetchNovelCovers` 的 main→IO 迁移）。
 *
 * 现在先把 `id:coverPath` 排序再拼接：只有**封面集合本身**变化（新增书、换封面、
 * 书被删）才会让签名变化，与展示顺序完全解耦。
 */
private fun novelCoverSignature(rootUri: String, novels: List<Novel>): String {
    if (novels.isEmpty()) return rootUri
    val entries = ArrayList<String>(novels.size)
    for (novel in novels) {
        entries.add("${novel.id}:${novel.coverPath}")
    }
    entries.sort()
    val sb = StringBuilder(rootUri.length + entries.size * 24)
    sb.append(rootUri)
    for (entry in entries) {
        sb.append(entry).append(';')
    }
    return sb.toString()
}

/**
 * 小说书架界面。
 *
 * ## 与漫画书架一致的结构（需求第二部分）
 *
 * 此前小说书架在**内容顶部**有一个独立的「继续阅读」区域（作为 RecyclerView header）。
 * 该区域已**彻底移除**，不是因为隐藏后留白，而是整段布局与漫画书架对齐：
 *
 *  - 顶栏：**复用漫画端的 [LibraryToolbar]**（普通态 = 标题 + 搜索 + 筛选；
 *    多选态 = 计数 + 全选/反选/取消）。此前小说自己写了一个 `NovelToolbar`。
 *  - 内容：页签（分类）→ 网格/列表，均无 header 区。
 *  - 多选：与漫画一样通过长按进入，选中态高亮，底部公共动作栏操作。
 *
 * 小说自身的业务（阅读器、章节、进度、元数据、扫描）完全不受影响 —— 这里只改了
 * 书架的**布局与管理交互**，没有触碰阅读链路。
 *
 * 注意：「继续阅读」功能本身仍然存在，只是不在**书架**里；仪表盘的继续阅读保留，
 * 并继续遵循隐藏空间数据隔离规则。
 */
@Composable
fun NovelLibraryScreen(
    scanState: NovelLibraryState,
    novels: List<Novel>,
    readingFilter: LibraryReadingFilter?,
    categories: List<Category>,
    selectedCategoryId: Long?,
    searchQuery: String,
    displayMode: LibraryDisplayMode,
    sortMode: NovelSort,
    sortAscending: Boolean,
    rootUri: String,
    selection: Set<Long>,
    columnsPortrait: Int = 0,
    columnsLandscape: Int = 0,
    onFilterChange: (LibraryReadingFilter?) -> Unit,
    onClearFilters: () -> Unit,
    onSelectCategory: (Long?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    onColumnsChange: (Int) -> Unit = {},
    onSortModeChange: (NovelSort) -> Unit,
    onToggleSortDirection: () -> Unit,
    onScan: () -> Unit,
    onPickRoot: () -> Unit,
    onCreateNovelDir: () -> Unit,
    onImportClick: (() -> Unit)? = null,
    onOpenNovel: (Long) -> Unit,
    onTitleTap: () -> Unit = {},
    hiddenSpaceUnlocked: Boolean = false,
    onToggleSelection: (Novel) -> Unit = {},
    onToggleRangeSelection: (Novel) -> Unit = {},
    onClickUnselectAll: () -> Unit = {},
    onClickSelectAll: () -> Unit = {},
    onClickInvertSelection: () -> Unit = {},
    /** Global-search "locate file" request (scroll + accent highlight). */
    locate: LibraryLocateUi? = null,
    /** 与漫画书库一致：搜索状态首行提供全局搜索入口。 */
    onGlobalSearchClicked: (() -> Unit)? = null,
    /** 外部要求打开筛选/排序/显示面板（再次点击已选中的小说 Tab）。null = 不组合该 effect。 */
    settingsSheetEvents: Flow<Unit>? = null,
    bottomBar: @Composable () -> Unit = {},
) {
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var showSettingsDialog by rememberSaveable { mutableStateOf(false) }

    // 与漫画端（LibraryTab → ComicLibraryPage）同构：「再次点击已选中的小说 Tab」由
    // NovelsTab 的 RENDEZVOUS Channel 送来一个事件，这里只在小说槽位被选中时打开小说自己的
    // 筛选/排序/显示面板；其它时候收到的迟到事件一律忽略。
    val tabNavigator = LocalTabNavigator.current
    if (settingsSheetEvents != null) {
        LaunchedEffect(settingsSheetEvents) {
            settingsSheetEvents.collectLatest {
                if (tabNavigator.current is NovelsTab) showSettingsDialog = true
            }
        }
    }
    // Pager 会让相邻页保持组合：从小说页离开（程序化切 Tab）时若面板还开着，它会继续盖在
    // 别的 Tab 上。与漫画端一致：一旦当前选中的不是小说槽位就把它关掉。
    val selectedTab = tabNavigator.current
    LaunchedEffect(selectedTab) {
        if (selectedTab !is NovelsTab && showSettingsDialog) {
            showSettingsDialog = false
        }
    }

    // 列数：与漫画书架同一套规则（0 = 自适应 128dp；否则固定列数），
    // 由 ViewModel 传入的偏好值 + 当前屏幕方向决定。
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val columns = if (isLandscape) columnsLandscape else columnsPortrait
    // 封面预热：内存 LRU → 磁盘缩略图 → 源文件解码。全部在 IO 线程，不阻塞 UI。
    // 封面集合未变（rootUri + id:coverPath 签名一致）时跳过重复预热。
    //
    // 说明：改用漫画那套 Compose 列表后，不再需要"预热完成后递增 generation 触发整表 rebind"
    // 的机制 —— Compose 的 AsyncImage/状态会自然重组显示新封面，那个计数只服务于原生
    // RecyclerView 的 notifyDataSetChanged。
    val context = LocalContext.current
    LaunchedEffect(novels, rootUri) {
        // Sorting/allocating a signature for a large shelf is O(n log n); keep it off the frame
        // thread. Cover IO already switches to Dispatchers.IO inside prefetchNovelCovers.
        val sig = withContext(Dispatchers.Default) { novelCoverSignature(rootUri, novels) }
        if (rootUri != lastWarmedRoot || sig != lastWarmedSig) {
            prefetchNovelCovers(context, rootUri, novels)
            lastWarmedRoot = rootUri
            lastWarmedSig = sig
        }
    }

    // Shared minimum-display controller: the hold starts before onScan() so an instant/failed
    // scan cannot flash the indicator; a longer real scan still keeps it visible.
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = scanState is NovelLibraryState.Scanning,
        onRefresh = onScan,
        minDisplayMillis = 1_000L,
    )

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val exitSearch: () -> Unit = {
        searchActive = false
        onSearchQueryChange("")
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    BackHandler(enabled = searchActive) { exitSearch() }

    val selectionMode = selection.isNotEmpty()
    val hasActiveFilters = readingFilter != null || selectedCategoryId != null

    /**
     * 是否显示分类页签行。与漫画 `State.showTabsRow` 同一判定：
     * 有分类、非多选、非搜索、且不在隐藏空间里。
     *
     * 注意：这个值**只**决定页签行是否显示，不再参与顶栏滚动状态判定。
     * 小说顶部已按要求恒定与页面背景一致（见下方 scrollBehavior = null 的说明），
     * 不再随滚动出现背景变化。
     */
    val showTabsRow = categories.isNotEmpty() && !selectionMode && !searchActive && !hiddenSpaceUnlocked

    Scaffold(
        // `scrollBehavior` 形参刻意不使用：小说顶部不再有任何滚动背景效果。
        topBar = { _ ->
            // 与漫画书架同一套顶栏组件（多选态自动切换为计数 + 全选/反选/取消）。
            LibraryToolbar(
                hasActiveFilters = hasActiveFilters,
                selectedCount = selection.size,
                title = LibraryToolbarTitle(
                    text = if (hiddenSpaceUnlocked) {
                        stringResource(MR.strings.hidden_space)
                    } else {
                        stringResource(MR.strings.label_novels)
                    },
                    // 小说端**不显示书籍数量**（用户明确要求：右侧不要出现"几本书"的数字）。
                    // 传 null 而不是隐藏 Pill，可保证不留空白占位（LibraryToolbar 在
                    // numberOfManga == null 时根本不组合该组件）。
                    // 注意：这只是取消 UI 展示，书架内部的数量统计逻辑未受影响。
                    numberOfManga = null,
                ),
                onClickUnselectAll = onClickUnselectAll,
                onClickSelectAll = onClickSelectAll,
                onClickInvertSelection = onClickInvertSelection,
                // 筛选入口沿用小说书架的设置对话框（筛选/排序/显示三 Tab），
                // 与漫画端点击筛选图标打开 LibrarySettingsDialog 的交互一致。
                onClickFilter = { showSettingsDialog = true },
                searchQuery = if (searchActive) searchQuery else null,
                onSearchQueryChange = { q ->
                    if (q == null) {
                        exitSearch()
                    } else {
                        searchActive = true
                        onSearchQueryChange(q)
                    }
                },
                // 顶栏**彻底不参与滚动状态**：小说书架顶部恒定与页面背景一致，
                // 不随滚动出现任何背景框/渐变/透明度变化。
                //
                // ## 根因（本轮实测，不是推测）
                //
                // `LibraryToolbar` 会把 `scrollBehavior` 透传给 M3 `TopAppBar`。一旦传了
                // `TopAppBarScrollBehavior`，`TopAppBar` 就会用 `NestedScrollConnection` 消费
                // 嵌套滚动的 delta 推算 `overlappedFraction`，并据此把顶栏底色从 `surface`
                // 插值成"内容已滚到下方"的叠加色（`surfaceContainer` 系）。
                //
                // 问题在于**本页的列表根本不会滚到顶栏底下**：`Scaffold` 已经通过
                // `contentPadding.top` 把内容整体下移（见下方 `Box(Modifier.padding(contentPadding))`），
                // 顶栏区域内永远不会有内容经过。于是这个状态机只能靠 delta 猜，且猜错后不会自愈：
                //  - 实测：漫画书架顶栏颜色恒为 (18,19,24)（= surface），但小说书架在滚动后
                //    变为 (30,31,37)（叠加色）；
                //  - 更关键的是：手指按住把列表拖到最上沿（overscroll）那一刻就会判成
                //    "已重叠"，此后**即使回到列表最顶端、甚至松手，颜色也不再复位** ——
                //    这正是用户反复报告的"松手后背景又变了"。
                //
                // ## 为什么是"取消"而不是"修好它"
                //
                // 按本轮最新要求：小说页顶部不再保留动态背景切换效果，恒定与页面背景一致。
                // 因此这里直接不提供滚动行为 —— 顶栏底色回到主题 `surface`，与页面背景
                // 同色，滚动、快速滑动、按住拖动、回顶全程不变。
                //
                // 这不是"把透明度写死"：没有额外的背景色/遮罩/alpha 被设置，顶栏用的就是
                // 主题自身的 `surface`；被移除的是**会改写它的那套滚动状态逻辑**。
                // 同时页面自身的滚动监听（LazyListState/FastScroller/下拉刷新/无限滚动）
                // 完全没有改动，搜索/筛选/排序/多选也不受影响。
                scrollBehavior = null,
                // 隐藏空间入口：小说书架标题区域连续点击 6 次（无任何提示/次数/进度）。
                onTitleTap = onTitleTap,
                onImportClick = onImportClick,
            )
        },
        // 底部动作栏由调用方以 bottomBar 传入，交给 Scaffold 摆放 —— 与漫画书架
        // （LibraryTab 同样把 LibraryBottomActionMenu 放在 Scaffold 的 bottomBar）一致。
        // 若在 Scaffold 之外直接渲染，位置会贴到屏幕顶部、被状态栏遮住而无法点击。
        bottomBar = bottomBar,
    ) { contentPadding ->
        Box(Modifier.padding(contentPadding)) {
            Column(Modifier.fillMaxSize()) {
                // 分类页签：与漫画书架的分页页签同构（仅作筛选入口，不再固定 header 区）。
                // 隐藏空间是**独立书架**：不显示任何普通分类页签（否则又变成"分类合集"，
                // 与需求「不显示普通漫画分类标签」相冲突）。两侧规则一致。
                if (showTabsRow) {
                    NovelCategoryTabs(
                        categories = categories,
                        selectedCategoryId = selectedCategoryId,
                        onSelectCategory = onSelectCategory,
                    )
                }
                if (hiddenSpaceUnlocked) {
                    HiddenShelfNotice()
                }

                Box(Modifier.weight(1f)) {
                    when {
                        scanState is NovelLibraryState.NoRootDirectory -> EmptyScreen(
                            message = stringResource(MR.strings.novel_no_root),
                            actions = listOf(
                                EmptyScreenAction(MR.strings.novel_select_root, Icons.Outlined.Folder, onPickRoot),
                            ),
                        )
                        scanState is NovelLibraryState.NoNovelDirectory -> EmptyScreen(
                            message = stringResource(MR.strings.novel_no_directory),
                            actions = listOf(
                                EmptyScreenAction(
                                    MR.strings.novel_create_directory,
                                    Icons.Outlined.Folder,
                                    onCreateNovelDir,
                                ),
                            ),
                        )
                        // 扫描失败但书架已有数据：保留书架（数据仍然可用），不再整屏替换成错误页
                        // （后台静默扫描的一次瞬时失败不应让整个书架消失）。
                        scanState is NovelLibraryState.Error && novels.isEmpty() -> EmptyScreen(
                            message = stringResource(MR.strings.novel_scan_failed),
                            actions = listOf(
                                EmptyScreenAction(MR.strings.action_retry, Icons.Outlined.Refresh, onScan),
                            ),
                        )
                        scanState is NovelLibraryState.Error ||
                            scanState is NovelLibraryState.Scanning ||
                            scanState is NovelLibraryState.Idle -> {
                            // 打开书架不做扫描：直接显示已入库数据。只有下拉刷新/刷新按钮才触发扫描，
                            // 增量更新、不清空书架。
                            if (scanState is NovelLibraryState.Scanning && novels.isEmpty()) {
                                LoadingScreen()
                            } else if (novels.isEmpty()) {
                                // 空状态。关键：**选中了某个分类但该分类没有书**时，
                                // 仍然是"有筛选条件"的空列表，而不是"整个书库为空"。
                                // 两者文案必须区分，否则用户会以为书被删了；
                                // 且页签行在外层始终保留（showTabsRow 不受 novels 影响），
                                // 用户随时能切回「全部」—— 这正是之前"点进去就出不来"的成因。
                                val filteredEmpty = hasActiveFilters && searchQuery.isBlank()
                                EmptyScreen(
                                    message = stringResource(
                                        if (filteredEmpty) {
                                            MR.strings.information_no_manga_category
                                        } else {
                                            MR.strings.novel_library_empty
                                        },
                                    ),
                                    subtitle = if (filteredEmpty) {
                                        null
                                    } else {
                                        stringResource(MR.strings.novel_library_empty_message)
                                    },
                                    actions = if (filteredEmpty) {
                                        // 给一条明确的退路，避免用户卡在空分类里。
                                        listOf(
                                            EmptyScreenAction(
                                                MR.strings.action_filter_empty,
                                                Icons.Outlined.ClearAll,
                                                {
                                                    onSelectCategory(null)
                                                    onClearFilters()
                                                },
                                            ),
                                        )
                                    } else {
                                        buildList {
                                            if (onImportClick != null) {
                                                add(
                                                    EmptyScreenAction(
                                                        MR.strings.novel_import_action,
                                                        Icons.Outlined.Add,
                                                        onImportClick,
                                                    ),
                                                )
                                            }
                                            add(
                                                EmptyScreenAction(
                                                    MR.strings.action_refresh,
                                                    Icons.Outlined.Refresh,
                                                    onScan,
                                                ),
                                            )
                                        }
                                    },
                                )
                            } else {
                                // 共用下拉刷新组件：与本地漫画书架同款（图标/转圈、无文字）。
                                PullRefresh(
                                    refreshing = refreshIndicator.refreshing,
                                    enabled = !selectionMode,
                                    onRefresh = refreshIndicator.onRefresh,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    // 注意：**没有任何 header item**。「继续阅读」区域已按要求移除，
                                    // 网格/列表从第一项就是书籍本身（与漫画书架一致）。
                                    // 同时内容层复用漫画的同一批 Compose 组件（见 NovelLibraryContent）。
                                    NovelLibraryContent(
                                        novels = novels,
                                        displayMode = displayMode,
                                        columns = columns,
                                        // 只透传「底部」内边距，与漫画端 LibraryContent 的做法一致
                                        // （它给 LibraryPager 传的也是 PaddingValues(bottom = ...)）。
                                        // 顶部/左右内边距已由外层 Column 的 contentPadding 施加，
                                        // 这里再传一遍会导致顶部出现一大块空白。
                                        contentPadding = PaddingValues(
                                            // 加上悬浮胶囊占用的高度：胶囊叠加在内容之上、
                                            // 不占 Scaffold 的 bottomBar，否则最后一行会被压住。
                                            bottom = contentPadding.calculateBottomPadding() +
                                                LocalBottomNavContentPadding.current,
                                        ),
                                        selection = selection,
                                        rootUri = rootUri,
                                        onOpenNovel = onOpenNovel,
                                        onToggleSelection = onToggleSelection,
                                        onToggleRangeSelection = onToggleRangeSelection,
                                        locate = locate,
                                        searchQuery = searchQuery,
                                        onGlobalSearchClicked = onGlobalSearchClicked,
                                    )
                                }
                            }
                        }
                    }

                    // While searching, a transparent scrim captures taps outside the field and exits
                    // search, without accidentally triggering the book items underneath.
                    if (searchActive) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = exitSearch,
                                ),
                        )
                    }
                }
            }
        }
    }

    if (showSettingsDialog) {
        NovelLibrarySettingsDialog(
            onDismissRequest = { showSettingsDialog = false },
            selectedFilter = readingFilter,
            sortMode = sortMode,
            sortAscending = sortAscending,
            displayMode = displayMode,
            columns = columns,
            onFilterChange = onFilterChange,
            onSortModeChange = onSortModeChange,
            onToggleSortDirection = onToggleSortDirection,
            onDisplayModeChange = onDisplayModeChange,
            onColumnsChange = onColumnsChange,
        )
    }
}

/**
 * 小说分类页签（与漫画书架页签同构：横向可滚动，「全部」+ 用户分类）。
 *
 * 隐藏空间**不作为页签显示**：它只能通过标题区连续点击 6 次进入，不在普通书架暴露入口
 * （需求第三部分第 1 条）。解锁后由标题文字与内容变化体现，而不是多出一个可点的页签。
 */
@Composable
private fun NovelCategoryTabs(
    categories: List<Category>,
    selectedCategoryId: Long?,
    onSelectCategory: (Long?) -> Unit,
) {
    // 页签的选中下标必须跟随当前筛选状态，不能写死 0。
    //
    // 之前 `selectedTabIndex = 0` 是硬编码的，导致：点 TestA 后数据确实被过滤了
    // （筛选图标变黄、列表变空），但**高亮条仍停在「全部」**，用户看起来像"点不进去"。
    // 这与漫画端 LibraryTabs 用 pagerState.currentPage 驱动高亮是同一语义：
    // 选中项由**当前数据状态**决定，而不是由本地临时变量决定。
    val selectedTabIndex = if (selectedCategoryId == null) {
        0
    } else {
        categories.indexOfFirst { it.id == selectedCategoryId }.let { if (it < 0) 0 else it + 1 }
    }

    val titles = listOf(stringResource(MR.strings.novel_category_all)) +
        categories.map { it.visualName }
    LibraryScrollableTabRow(
        titles = titles,
        selectedIndex = selectedTabIndex,
        onTabClick = { index ->
            if (index == 0) {
                onSelectCategory(null)
            } else {
                val category = categories[index - 1]
                // 再次点同一个分类 = 取消该筛选（回到「全部」），避免"选了就退不出来"。
                onSelectCategory(if (selectedCategoryId == category.id) null else category.id)
            }
        },
    )
}

internal fun NovelSort.labelRes() = when (this) {
    NovelSort.RECENT -> MR.strings.novel_sort_recent
    NovelSort.DATE_ADDED -> MR.strings.novel_sort_date_added
    NovelSort.TITLE -> MR.strings.novel_sort_title
    NovelSort.AUTHOR -> MR.strings.novel_sort_author
    NovelSort.PROGRESS -> MR.strings.novel_sort_progress
}
