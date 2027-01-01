package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.HiddenShelfNotice
import eu.kanade.presentation.library.BatchRemoveFromShelfDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.DiscoveredContentDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryLocatePageUi
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.manga.components.MangaSourceSwitch
import eu.kanade.tachiyomi.data.comic.ComicLibraryScanner
import eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard
import eu.kanade.tachiyomi.data.comic.LocalComicOpenTarget
import eu.kanade.tachiyomi.data.library.HiddenSpaceTapDetector
import eu.kanade.tachiyomi.data.library.LibraryLocate
import eu.kanade.tachiyomi.data.library.ScanNotificationCenter
import eu.kanade.tachiyomi.data.local.LocalFileImporter
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.search.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.servermanga.ServerMangaBody
import eu.kanade.tachiyomi.ui.servermanga.ServerMangaTab
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.rememberRefreshIndicator
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** How long the comic shelf state must stay unchanged before a pending locate counts as failed. */
private const val LOCATE_FAILURE_TIMEOUT_MS = 3000L

/**
 * 漫画页（**本地书架 + 服务器书架**共用）的唯一页面框架。
 *
 * ## 为什么抽成一个页面
 *
 * 用户本轮的明确要求：本地漫画与服务器漫画共享**同一个**页面框架，点「服务器」时只替换
 * 书架的数据内容，页面顶部结构不准重建 —— 标题、工具栏、状态栏区域、背景、底部导航以及
 * 其余布局必须完全一致，切换数据源不能出现整页重建、闪烁或布局跳动。
 *
 * 旧实现把「服务器漫画」做成**另一个 Voyager Tab**，于是切换数据源等于换页：另一套
 * `Scaffold` + 另一套 `TopAppBar`（服务器名 + 刷新图标）、没有书架工具栏、没有切换栏。
 * 那是"在两个独立页面之间导航"，而需求本质上是"在同一个漫画页里切换数据源"。
 *
 * 现在的结构：
 *  - `Scaffold` + [LibraryToolbar] + [MangaSourceSwitch] + 底部操作条**始终**在同一层组合，
 *    切换数据源时它们不参与任何条件分支，因此不会重新挂载、不会重建、不会闪；
 *  - 只有 `Scaffold` 的 **content 槽位**按 `showServer` 二选一：本地分支是原有的完整书架
 *    （下拉刷新 / 加载 / 错误 / 空态 / 书架本体，行为一字未改），服务器分支是
 *    [ServerMangaBody]（无服务器空态 / 多服务器选择 / 单服务器书库列表，全部复用既有实现）；
 *  - 两侧主体的可保存状态（分类分页位置、网格滚动位置等）用 `rememberSaveableStateHolder`
 *    分别存档，来回切换后回到原处，而不是从顶部重新开始。
 *
 * 选中态与底栏：本页仍然属于「漫画」这一个槽位（`HomeScreen.isSelectedSlot` 把
 * `ServerMangaTab` 也算作同一个槽位），因此切换数据源不会改变底栏选中项 —— 本来就不该变，
 * 它只是同一个页面的另一份数据。
 *
 * @param initialServerSource 首次进入时直接显示服务器书架（`ServerMangaTab` 等外部入口用），
 *   默认 false = 本地书架；之后由页面内顶部的切换栏自行切换，不再改动任何 Tab 导航。
 * @param searchEvents 外部搜索意图（其他页面/通知深链要求"在书架里搜 xxx"），由宿主 Tab 提供；
 *   只在宿主是本地漫画入口时传入，服务器入口传 null 表示不接管。
 * @param settingsSheetEvents 外部要求打开筛选/设置面板（再次点击已选中的 Tab）。
 */
@Composable
fun ComicLibraryPage(
    initialServerSource: Boolean = false,
    searchEvents: Flow<String>? = null,
    settingsSheetEvents: Flow<Unit>? = null,
) {
    val navigator = LocalNavigator.currentOrThrow
    val tabNavigator = LocalTabNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    // 当前显示的数据来源。rememberSaveable：配置变更/进程重建后仍停在用户选的那一侧。
    // 初始值同时受服务器可见性约束：入口关闭时即使外部要求"打开服务器漫画"，也绝不
    // 停在服务器书架（否则用户会看到一个没有任何返回入口的页面）。
    val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
    val showServerSource by sourcePreferences.showServerMangaInNavigation.collectAsState()
    var showServer by rememberSaveable { mutableStateOf(initialServerSource && showServerSource) }

    // 服务器可见性关闭 → 立即回落本地书架。切换栏此时整条不渲染（连「本地」按钮都没有），
    // 因此这里是**唯一**的兜底路径：关闭开关绝不能把用户留在服务器视图里出不来。
    LaunchedEffect(showServerSource) {
        if (!showServerSource && showServer) showServer = false
    }

    // 两侧主体各自保存可保存状态（分页/滚动位置），切换来源时"交换内容"而不是"重来一遍"。
    val sourceStateHolder = rememberSaveableStateHolder()

    val viewModel = viewModel<LibraryViewModel>()
    val settingsViewModel = viewModel<LibrarySettingsViewModel>()
    val state by viewModel.state.collectAsState()

    // 隐藏空间入口检测器：只在书架标题区域的**点击**上累计 6 次，不与书籍点击/滑动/
    // 长按共用任何手势通道，因此不会被误判；也没有任何可显示的中间状态。
    val hiddenSpaceTapDetector = remember { HiddenSpaceTapDetector() }

    val snackbarHostState = remember { SnackbarHostState() }

    // Global search -> "locate file on shelf". The request is consumed here, the shelf filters are
    // cleared through the ViewModel and the target page is computed once the refreshed data has
    // landed (the shelf search/filters are debounced, so the target may not be visible at first).
    val locateBus = remember { Injekt.get<LibraryLocate>() }
    val locateFailedMessage = stringResource(MR.strings.global_search_locate_failed)
    var pendingLocateId by remember { mutableStateOf<Long?>(null) }
    var pendingLocateToken by remember { mutableStateOf(0L) }
    var locateRequest by remember { mutableStateOf<LibraryLocatePageUi?>(null) }
    LaunchedEffect(Unit) {
        locateBus.requests.collect { request ->
            if (request == null || request.kind != LibraryLocate.Kind.COMIC) return@collect
            // A search result only ever points at local shelf comics: leave the server view too.
            if (showServer) showServer = false
            viewModel.prepareForLocate()
            pendingLocateId = request.id
            pendingLocateToken = request.token
            locateBus.consume(request)
        }
    }
    LaunchedEffect(pendingLocateId, state) {
        val id = pendingLocateId ?: return@LaunchedEffect
        val page = state.displayedCategories.indexOfFirst { category ->
            state.getItemsForCategory(category).any { it.id == id }
        }
        if (page >= 0) {
            locateRequest = LibraryLocatePageUi(page = page, id = id, token = pendingLocateToken)
            pendingLocateId = null
        } else {
            // The library may still be loading (or its debounced search/filter refresh is still
            // running) — every state change restarts this wait. Only report failure once the state
            // has been stable for a while without producing the target.
            delay(LOCATE_FAILURE_TIMEOUT_MS)
            if (pendingLocateId == id) {
                pendingLocateId = null
                snackbarHostState.showSnackbar(locateFailedMessage)
            }
        }
    }
    LaunchedEffect(locateRequest?.token) {
        val current = locateRequest ?: return@LaunchedEffect
        delay(2600)
        if (locateRequest?.token == current.token) locateRequest = null
    }

    /**
     * 书架点击：先由 LocalComicOpenGuard 做「统一有效章节判定」——扫描并确定有效章节后按数量分流：
     * 1 章（单文件 ZIP / 多目录 ZIP 单单元 / 纯图片目录 / 文件夹内唯一有效章节）→ 直达 Mihon
     * Reader 打开该唯一章节（DB 身份/进度保留，健康路径零额外扫描）；0 章或 >=2 章 → 进
     * MangaScreen 详情做章节选择/空状态展示。判定与扫描/详情/阅读器共用 LocalSource 同一套
     * 有效章节规则，不再由点击处用 DB 快照 `singleOrNull()` 各自推导（修复同类型单章节漫画
     * 有时直达、有时进选择页的问题）。
     */
    val openGuard = remember { Injekt.get<LocalComicOpenGuard>() }
    val openLocalComicOrManga: (Long) -> Unit = { mangaId ->
        scope.launchIO {
            val manga = Injekt.get<GetManga>().await(mangaId)
            if (manga != null && manga.isLocal()) {
                when (val target = openGuard.resolveEntry(manga)) {
                    is LocalComicOpenTarget.ReadChapter -> {
                        context.startActivity(
                            ReaderActivity.newIntent(context, mangaId, target.chapter.id),
                        )
                    }
                    LocalComicOpenTarget.OpenChapterSelector -> {
                        navigator.push(MangaScreen(mangaId))
                    }
                }
                return@launchIO
            }
            navigator.push(MangaScreen(mangaId))
        }
    }

    // 下拉/工具栏刷新：本地漫画先真正跑一次 ComicLibraryScanner（发现新文件、移除已删除、
    // 补封面；手动指示器跟随真实扫描完成复位），扫描结束再触发后台分类更新任务
    // （已有条目的章节/详情刷新，与原生一致）。扫描已在跑时 scan() 内部会等待在跑扫描结束
    // 并同步点亮手动指示器，不会重复启动扫描（并发守卫），也不会出现「拉了没反应」。
    val comicScanner = remember { Injekt.get<ComicLibraryScanner>() }
    val localImporter = remember { LocalFileImporter(context, Injekt.get()) }
    var showImportDialog by remember { mutableStateOf(false) }

    // F08: archive files and folders are copied into root/comic and discovered by the existing
    // scanner. A failed/duplicate/unsupported import never rewrites or deletes an existing entry.
    val importComicFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val summary = localImporter.importDocuments(uris, LocalFileImporter.Target.COMIC)
                if (summary.hasOutcome) context.toast(localImporter.summaryMessage(summary))
                if (summary.imported > 0) comicScanner.scan(silent = false)
            }
        }
    }
    val importComicFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val summary = localImporter.importComicFolder(uri)
                if (summary.hasOutcome) context.toast(localImporter.summaryMessage(summary))
                if (summary.imported > 0) comicScanner.scan(silent = false)
            }
        }
    }

    /** 新增内容通知中心（与小说共用同一实例，批次合并展示）。 */
    val comicNotificationCenter = remember { Injekt.get<ScanNotificationCenter>() }
    // refreshing 仅跟随手动刷新（静默自动扫描不点亮 indicator）：进页面自动扫描不再
    // 出现顶部圆圈，spinner 只在用户主动下拉/工具栏刷新时出现并跟随真实扫描完成复位。
    val manuallyRefreshing by comicScanner.isManuallyScanning.collectAsState()
    val onClickRefresh: (Category?) -> Boolean = { category ->
        scope.launch {
            comicScanner.scan(silent = false)
            // Only the local file scan exists now; there is no online catalogue job to enqueue.
        }
        true
    }
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = manuallyRefreshing,
        onRefresh = { onClickRefresh(state.activeCategory) },
    )

    Scaffold(
        topBar = { scrollBehavior ->
            val title = state.getToolbarTitle(
                // 用户要求：点进「漫画」后标题应显示「漫画」，而不是「书架」。
                // 这里原先用的是 label_library（书架 / Library），与底栏的
                // label_local_manga（漫画 / Manga）不一致，导致"底栏写漫画、页内写书架"。
                // 统一改用 label_local_manga，使底栏、页面标题、来源切换栏的口径一致。
                defaultTitle = stringResource(MR.strings.label_local_manga),
                defaultCategoryTitle = stringResource(MR.strings.label_default),
                page = state.coercedActiveCategoryIndex,
                hiddenSpaceTitle = stringResource(MR.strings.hidden_space),
            )
            // 顶部结构**不参与**下方 `if (showServer)` 分支：标题栏与来源切换栏在切换数据源
            // 时保持同一份组合，所以不会重建、不会重新测量、不会闪。
            Column {
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    onClickUnselectAll = viewModel::clearSelection,
                    onClickSelectAll = viewModel::selectAll,
                    onClickInvertSelection = viewModel::invertSelection,
                    onClickFilter = viewModel::showSettingsDialog,
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = viewModel::search,
                    // 隐藏空间入口：在书架标题区域连续点击 6 次。
                    // 全程无提示、无次数、无进度、无动画（需求明确禁止），只有解锁后数据变化。
                    onTitleTap = {
                        if (hiddenSpaceTapDetector.onTap(System.currentTimeMillis())) {
                            viewModel.hiddenSpaceSession.unlockComic()
                        }
                    },
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { state.hiddenSpaceMode },
                    onImportClick = if (!showServer) {
                        { showImportDialog = true }
                    } else {
                        null
                    },
                )
                // 漫画来源切换（本地 / 服务器）。
                //
                // 只在「服务器可见性」开启时出现（关闭时本组件直接不渲染，不留占位）。
                // 现在切换的**只是本页主体**的数据来源，不再是 Tab 导航：
                // 本地书架的状态、筛选、分类页签、滚动位置随页面一起保留，页面顶部
                // （标题/工具栏/状态栏区域/背景/底栏）完全不动。
                MangaSourceSwitch(
                    serverVisible = showServerSource,
                    serverSelected = showServer,
                    onSelectLocal = {
                        if (showServer) showServer = false
                    },
                    onSelectServer = {
                        // 入口关闭时即便动画/快速点击触发了回调，也不允许切到服务器书架。
                        if (showServerSource && !showServer) {
                            // 切换数据源前先退出本地书架的选择态：否则工具栏与底部操作条仍然是
                            // 「已选 N 本本地漫画」，却作用在服务器列表上，用户无法判断操作对象。
                            if (state.selectionMode) viewModel.clearSelection()
                            // 隐私语义与旧实现保持一致：离开本地书架就收回隐藏空间解锁态
                            // （旧实现切到服务器 Tab 时由 HomeScreen 的 lockTargetsForTab 收回）。
                            viewModel.hiddenSpaceSession.lockComic()
                            showServer = true
                        }
                    },
                )
            }
        },
        bottomBar = {
            LibraryBottomActionMenu(
                visible = state.selectionMode,
                onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                onDeleteClicked = viewModel::openDeleteMangaDialog,
                onDetailsClicked = state.selection.singleOrNull()?.let { mangaId ->
                    {
                        viewModel.clearSelection()
                        navigator.push(MangaScreen(mangaId))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        // 悬浮胶囊叠加在内容之上（不占 Scaffold bottomBar），所以这里要**手动**把
        // 胶囊占用的底部高度加进内边距，否则滚到末尾时最后一行会被胶囊压住。
        val bottomNavPadding = LocalBottomNavContentPadding.current
        val paddedContentPadding = PaddingValues(
            start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
            top = contentPadding.calculateTopPadding(),
            end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
            bottom = contentPadding.calculateBottomPadding() + bottomNavPadding,
        )
        // 框架固定不动，只有这里是"换数据"：两个数据源各自是一套主体内容，
        // 用 SaveableStateHolder 分别保存状态，切回去时回到原来的位置。
        sourceStateHolder.SaveableStateProvider(if (showServer) "comicSourceServer" else "comicSourceLocal") {
            if (showServer) {
                // 服务器书架：复用既有 RemoteBrowseContent / 无服务器空态 / 多服务器选择，
                // 只传主机框架给出的内边距（它自己不再建 Scaffold 与 TopAppBar）。
                ServerMangaBody(contentPadding = paddedContentPadding)
            } else {
                Column(Modifier.fillMaxSize()) {
                    if (state.hiddenSpaceMode) {
                        HiddenShelfNotice()
                    }
                    Box(Modifier.weight(1f)) {
                        // 下拉刷新提升到 Loading/Empty/内容三分支之外：第一帧起即可下拉，空态/加载态不再吞手势；
                        // refreshing 仅跟随手动刷新（静默自动扫描不显示 indicator），扫描完成正确复位。
                        // PullRefresh Box 从内容区根部开始（在 appbar 之下被覆盖），indicator 锚在 Box TopCenter，
                        // 必须用 indicatorPadding 把它下移到 appbar 之下，否则 spinner 一直被 appbar 遮挡。
                        PullRefresh(
                            refreshing = refreshIndicator.refreshing,
                            enabled = state.selection.isEmpty(),
                            onRefresh = refreshIndicator.onRefresh,
                            indicatorPadding = PaddingValues(top = contentPadding.calculateTopPadding()),
                        ) {
                            when {
                                // P1-8：错误态优先于空态 —— 加载失败绝不能被渲染成"书架为空"。
                                // 已有数据时不整屏替换（后台一次瞬时失败不该让书架消失），
                                // 只有"没有任何数据 + 加载失败"才走整屏错误页（带重试）。
                                state.loadError != null &&
                                    !state.isLoading &&
                                    state.libraryData.favorites.isEmpty() -> {
                                    EmptyScreen(
                                        message = when (state.loadError) {
                                            LibraryViewModel.LibraryLoadError.STORAGE ->
                                                stringResource(MR.strings.library_load_failed_storage)
                                            LibraryViewModel.LibraryLoadError.DATA,
                                            null,
                                            ->
                                                stringResource(MR.strings.library_load_failed)
                                        },
                                        modifier = Modifier.padding(paddedContentPadding),
                                        actions = listOf(
                                            EmptyScreenAction(
                                                stringRes = MR.strings.action_retry,
                                                icon = Icons.Outlined.Refresh,
                                                onClick = viewModel::retryLoad,
                                            ),
                                        ),
                                    )
                                }
                                state.isLoading -> {
                                    // LoadingScreen 本身不可滚动：套一个不消费的 scrollable，让拖动派发到 PullRefresh。
                                    LoadingScreen(
                                        Modifier.padding(paddedContentPadding)
                                            .scrollable(rememberScrollableState { 0f }, Orientation.Vertical),
                                    )
                                }
                                state.searchQuery.isNullOrEmpty() &&
                                    !state.hasActiveFilters &&
                                    state.isLibraryEmpty -> {
                                    EmptyScreen(
                                        stringRes = MR.strings.information_empty_library,
                                        subtitle = stringResource(MR.strings.comic_library_empty_message),
                                        modifier = Modifier.padding(paddedContentPadding),
                                        actions = listOf(
                                            EmptyScreenAction(
                                                stringRes = MR.strings.comic_import_action,
                                                icon = Icons.Outlined.Add,
                                                onClick = { showImportDialog = true },
                                            ),
                                        ),
                                    )
                                }
                                // 与小说书架同一套筛选空态：筛选后没有结果不等于书库为空，
                                // 明确说明并提供「取消筛选」一键退出（不误报删除/丢书）。
                                state.searchQuery.isNullOrEmpty() &&
                                    state.hasActiveFilters &&
                                    state.isLibraryEmpty -> {
                                    EmptyScreen(
                                        message = stringResource(MR.strings.information_no_manga_category),
                                        modifier = Modifier.padding(paddedContentPadding),
                                        actions = listOf(
                                            EmptyScreenAction(
                                                stringRes = MR.strings.action_filter_empty,
                                                icon = Icons.Outlined.ClearAll,
                                                onClick = viewModel::clearFilters,
                                            ),
                                        ),
                                    )
                                }
                                else -> {
                                    LibraryContent(
                                        categories = state.displayedCategories,
                                        searchQuery = state.searchQuery,
                                        selection = state.selection,
                                        contentPadding = paddedContentPadding,
                                        currentPage = state.coercedActiveCategoryIndex,
                                        hasActiveFilters = state.hasActiveFilters,
                                        // 隐藏空间是**独立书架**：不显示分类页签行（否则又变成"分类合集"）。
                                        showPageTabs = state.showTabsRow || !state.searchQuery.isNullOrEmpty(),
                                        onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                                        onClickManga = { mangaId -> openLocalComicOrManga(mangaId) },
                                        onToggleSelection = viewModel::toggleSelection,
                                        onToggleRangeSelection = { category, manga ->
                                            viewModel.toggleRangeSelection(category, manga)
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onGlobalSearchClicked = {
                                            navigator.push(GlobalSearchScreen(viewModel.state.value.searchQuery ?: ""))
                                        },
                                        getItemCountForCategory = { state.getItemCountForCategory(it) },
                                        getDisplayMode = { viewModel.getDisplayMode() },
                                        getColumnsForOrientation = { viewModel.getColumnsForOrientation(it) },
                                        // 稳定 lambda 身份：仅在分类分组或 library 数据变化时重建，避免每次
                                        // recomposition（含每键输入）都让 LibraryPager 各 page 重新建 items 列表。
                                        // （getItemsForCategory 只依赖 groupedFavorites + libraryData.favoritesById；
                                        //  State 一次性构建，groupedFavorites 变化必伴随 libraryData 变化。）
                                        getItemsForCategory = remember(state.displayedCategories, state.libraryData) {
                                            { c: Category -> state.getItemsForCategory(c) }
                                        },
                                        locate = locateRequest,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text(stringResource(MR.strings.import_comic_choose_title)) },
            text = { Text(stringResource(MR.strings.import_comic_choose_message)) },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall)) {
                    Button(
                        onClick = {
                            showImportDialog = false
                            try {
                                importComicFiles.launch(arrayOf("*/*"))
                            } catch (_: Exception) {
                                context.toast(MR.strings.file_picker_error)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(MR.strings.import_choose_files))
                    }
                    OutlinedButton(
                        onClick = {
                            showImportDialog = false
                            try {
                                importComicFolder.launch(null)
                            } catch (_: Exception) {
                                context.toast(MR.strings.file_picker_error)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(MR.strings.import_choose_folder))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    val onDismissRequest = viewModel::closeDialog
    when (val dialog = state.dialog) {
        is LibraryViewModel.Dialog.SettingsSheet -> run {
            LibrarySettingsDialog(
                onDismissRequest = onDismissRequest,
                viewModel = settingsViewModel,
                category = state.activeCategory,
            )
        }
        is LibraryViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = {
                    // 关对话框再跳转：否则从分类管理页返回后，
                    // state.dialog 仍是 ChangeCategory → 旧的分类勾选框会重新弹出。
                    viewModel.closeDialog()
                    viewModel.clearSelection()
                    navigator.push(CategoryScreen())
                },
                onConfirm = { include, exclude ->
                    viewModel.closeDialog()
                    viewModel.clearSelection()
                    viewModel.setMangaCategories(dialog.manga, include, exclude)
                },
            )
        }
        is LibraryViewModel.Dialog.DeleteManga -> {
            // 只对单本提供明确的「移出书架 / 删除文件」二选一；批量选择时同名多本会
            // 让"删除范围"说不清楚，因此批量走的是只含「移出书架」的确认（见下文）。
            val target = dialog.manga.singleOrNull()
            if (target != null) {
                DeleteLibraryMangaDialog(
                    onDismissRequest = onDismissRequest,
                    fileName = target.title,
                    fileScope = target.url,
                    onRemoveFromShelf = {
                        // 必须先关掉对话框状态，否则 `state.dialog` 仍是 DeleteManga，
                        // 重组时又会把第一级对话框画出来（表现为"操作完了对话框还回来"）。
                        // 小说端同样是 closeDialog() + 业务操作，两侧保持一致。
                        viewModel.closeDialog()
                        viewModel.removeFromShelf(dialog.manga)
                        viewModel.clearSelection()
                    },
                    onDeleteFiles = {
                        // 同上：删除文件后不关对话框 → 会退回「删除/移除/删除本地文件」那一屏。
                        // 这是真机反馈的"删完又跳回上一级"的直接原因。
                        viewModel.closeDialog()
                        viewModel.deleteFiles(dialog.manga) { summary ->
                            scope.launch {
                                // 与小说端**同一套判定顺序**（0.21.3.16 统一）：
                                //  busy         → 本次什么都没做，不报成功也不报失败；
                                //  succeeded>0  → 目标状态已达成（含"本来就不存在"）；
                                //  sharedReference → 同一路径还被别的记录引用，拒绝删除；
                                //  refused      → 路径不可信/非本地，拒绝删除；
                                //  else         → 无法确认（记录与进度已保留）。
                                val succeeded = summary.deleted + summary.alreadyAbsent
                                val message = when {
                                    summary.busy -> null
                                    succeeded > 0 ->
                                        context.stringResource(MR.strings.delete_files_done)
                                    summary.sharedReference > 0 ->
                                        context.stringResource(MR.strings.delete_files_shared_reference)
                                    summary.refused > 0 ->
                                        context.stringResource(MR.strings.delete_files_refused)
                                    else -> context.stringResource(MR.strings.delete_files_failed)
                                }
                                if (message != null) {
                                    snackbarHostState.showSnackbar(message)
                                }
                            }
                        }
                        viewModel.clearSelection()
                    },
                )
            } else {
                // 批量：只允许"移出书架"（不删文件），避免一次误操作删掉多个文件。
                BatchRemoveFromShelfDialog(
                    count = dialog.manga.size,
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        // 同样必须先关对话框（批量路径也会踩同一个坑）。
                        viewModel.closeDialog()
                        viewModel.removeFromShelf(dialog.manga)
                        viewModel.clearSelection()
                    },
                )
            }
        }
        null -> {}
    }

    // 「发现新内容」弹窗（漫画端入口）。
    //
    // 与小说书架是**同一个**弹窗 + **同一个**通知中心：本地漫画扫描发现的新条目
    // 会在这里提示，而小说侧发现的内容同样可能出现在这里（反之亦然），
    // 因为批次是进程级共享的。这就是"一次刷新同时发现漫画和小说时统一展示"的实现。
    //
    // `shownBatchId` 只在关窗时写入 —— 在组合期写会让弹窗出现的同一帧就被隐藏
    // （小说端实测踩过同一个坑，见 NovelsTab 的说明）。
    val discoveryBatch by comicNotificationCenter.batch.collectAsStateWithLifecycle()
    val shownBatchId = rememberSaveable { mutableStateOf<Long?>(null) }
    val batchToShow = discoveryBatch?.takeIf {
        !it.isEmpty && it.batchId != shownBatchId.value
    }
    if (batchToShow != null) {
        DiscoveredContentDialog(
            batch = batchToShow,
            onDismiss = {
                shownBatchId.value = batchToShow.batchId
                comicNotificationCenter.dismiss()
            },
        )
    }

    // 隐藏空间是"进入后要能退出"的独立书架：按返回键回到普通书架，并复位到第 0 页。
    val hiddenSpaceComicUnlocked by viewModel.hiddenSpaceSession.comicUnlocked.collectAsState()
    BackHandler(enabled = hiddenSpaceComicUnlocked) {
        viewModel.hiddenSpaceSession.lockComic()
        viewModel.updateActiveCategoryIndex(0)
        viewModel.clearSelection()
    }

    BackHandler(enabled = state.selectionMode || state.searchQuery != null) {
        when {
            state.selectionMode -> viewModel.clearSelection()
            state.searchQuery != null -> viewModel.search(null)
        }
    }

    LaunchedEffect(state.selectionMode, state.dialog) {
        HomeScreen.showBottomNav(!state.selectionMode)
    }

    LaunchedEffect(state.isLoading) {
        if (!state.isLoading) {
            (context as? MainActivity)?.ready = true
        }
    }

    // 外部意图（搜索 / 打开筛选面板）：原来是挂在 LibraryTab.Content() 里的，现在页面本体
    // 在这一层，因此由宿主 Tab 把对应的事件流传进来 —— 同一套通道、同一套消费逻辑。
    // 服务器入口不接管这两个意图，传 null 即可（null 时不组合该 effect，也不影响任何布局）。
    if (searchEvents != null) {
        LaunchedEffect(searchEvents) {
            searchEvents.collect(viewModel::search)
        }
    }
    if (settingsSheetEvents != null) {
        LaunchedEffect(settingsSheetEvents) {
            settingsSheetEvents.collectLatest {
                // The event is only meaningful while the comics slot is the selected tab; a
                // stale/late event received while another tab (e.g. the Dashboard) is active
                // must never pop the Filter/Sort/Display sheet over that tab.
                if (tabNavigator.current is LibraryTab) viewModel.showSettingsDialog()
            }
        }
    }

    // The pager keeps this page composed while the adjacent Dashboard page is on screen, so a
    // Dialog.SettingsSheet left in the ViewModel would still be drawn as a separate window over
    // the Dashboard. Whenever the selected tab stops being the comics slot, dismiss that sheet
    // state instead of letting it reappear on top of another page.
    val selectedTab = tabNavigator.current
    LaunchedEffect(selectedTab) {
        val onComicsSlot = selectedTab is LibraryTab || selectedTab is ServerMangaTab
        if (!onComicsSlot && viewModel.state.value.dialog is LibraryViewModel.Dialog.SettingsSheet) {
            viewModel.closeDialog()
        }
    }

    // 本地漫画自动扫描（与小说一致）：打开 tab 时后台静默增量同步 `comic/` 目录，
    // 新漫画自动出现；目录里已删除的（非收藏）自动移除。
    // 用 shouldAutoScan 限频（冷启动扫一次 + 每 5 分钟一次），避免 AnimatedContent 重建/
    // 切 tab 导致每次进入都无条件全量重扫（手动刷新不受限）。
    LaunchedEffect(Unit) {
        if (comicScanner.shouldAutoScan()) {
            comicScanner.scan(silent = true)
        }
    }
}
