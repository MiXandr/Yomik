package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import eu.kanade.presentation.chapters.ChapterOverviewHeader
import eu.kanade.presentation.components.BookFileMenuActions
import eu.kanade.presentation.components.BookSwitchTarget
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaCoverBackdrop
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaViewModel
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterStats
import tachiyomi.domain.chapter.service.chapterStatsOf
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.rememberRefreshIndicator
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.shouldExpandFAB
import tachiyomi.source.local.isLocal
import java.io.File
import kotlin.time.Instant
import androidx.compose.foundation.lazy.grid.items as gridItems

@Composable
fun MangaScreen(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onAddToLibraryClicked: (() -> Unit)?,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,

    onFilterButtonClicked: () -> Unit,
    // 章节选择器「共 X 章」点击：本地漫画直接切换排序方向（正序↔倒序），不弹对话框
    onFlipChapterSortDirection: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,

    // 章节选择页视图模式（本地漫画：文字列表 / 图片网格）
    chapterViewMode: ChapterViewMode = ChapterViewMode.LIST,
    onToggleChapterViewMode: (() -> Unit)? = null,
    onChapterCoverRequested: ((Chapter) -> Unit)? = null,
    /**
     * 章节行/卡片进入可见范围时回调一次（用于触发该章节的页数统计）。
     * 默认空实现：不影响既有调用点；目前只有本地漫画详情页接线。
     */
    onChapterVisible: (Chapter) -> Unit = {},

    /** 文件管理菜单动作（与小说详情页同一个 [BookFileMenuButton]）；null 时不显示按钮。 */
    fileMenuActions: BookFileMenuActions? = null,
    /** 同名快速切换：目标小说 id；null 表示不显示切换区域。 */
    switchToNovelId: Long? = null,
    /** 同名快速切换：打开目标小说详情（由宿主更新导航状态并替换当前页面）。 */
    onSwitchToNovel: (Long) -> Unit = {},
) {
    if (!isTabletUi) {
        MangaScreenSmallImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onFilterClicked = onFilterButtonClicked,
            onFlipChapterSortDirection = onFlipChapterSortDirection,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            chapterViewMode = chapterViewMode,
            onToggleChapterViewMode = onToggleChapterViewMode,
            onChapterCoverRequested = onChapterCoverRequested,
            onChapterVisible = onChapterVisible,
            fileMenuActions = fileMenuActions,
            switchToNovelId = switchToNovelId,
            onSwitchToNovel = onSwitchToNovel,
        )
    } else {
        MangaScreenLargeImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            nextUpdate = nextUpdate,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onFilterButtonClicked = onFilterButtonClicked,
            onFlipChapterSortDirection = onFlipChapterSortDirection,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            onChapterVisible = onChapterVisible,
            fileMenuActions = fileMenuActions,
            switchToNovelId = switchToNovelId,
            onSwitchToNovel = onSwitchToNovel,
        )
    }
}

@Composable
private fun MangaScreenSmallImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onAddToLibraryClicked: (() -> Unit)?,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,

    onFilterClicked: () -> Unit,
    onFlipChapterSortDirection: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,

    // 章节选择页视图模式（本地漫画：文字列表 / 图片网格）
    chapterViewMode: ChapterViewMode = ChapterViewMode.LIST,
    onToggleChapterViewMode: (() -> Unit)? = null,
    onChapterCoverRequested: ((Chapter) -> Unit)? = null,
    /** 章节行/卡片进入可见范围时回调一次（用于触发该章节的页数统计）。 */
    onChapterVisible: (Chapter) -> Unit = {},
    fileMenuActions: BookFileMenuActions? = null,
    switchToNovelId: Long? = null,
    onSwitchToNovel: (Long) -> Unit = {},
) {
    val chapterListState = rememberLazyListState()
    val chapterGridState = rememberLazyGridState()
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = state.isRefreshingData,
        onRefresh = onRefresh,
    )

    // 悬浮工具栏（透明）作为滚动内容首项：其静止高度（状态栏 Insets + 顶栏）
    // 用于定位下拉刷新指示器与快速滚动条——指示器仍出现在静止工具栏正下方、
    // 滚动条不进入按钮区域，与固定顶栏时代行为一致；工具栏本身随内容滚动。
    val density = LocalDensity.current
    var toolbarHeightPx by remember { mutableIntStateOf(0) }

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }
    // 统一章节统计（与小说共用 ChapterStats / chapterStatsOf / ChapterOverviewHeader）。
    // 漫画编号直接取 Chapter.chapterNumber（未知 = -1 由 missingChaptersCount 忽略）。
    val chapterStats: ChapterStats = remember(chapters) {
        chapterStatsOf(
            numbers = chapters.map { it.chapter.chapterNumber },
            readFlags = chapters.map { it.chapter.read },
        )
    }
    val switchTarget = switchToNovelId?.let { BookSwitchTarget.NOVEL }
    val onSwitchTarget: (() -> Unit)? = switchToNovelId?.let { id ->
        { onSwitchToNovel(id) }
    }

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    Scaffold(
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            SharedMangaBottomActionMenu(
                selected = selectedChapters,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                fillFraction = 1f,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            SmallExtendedFloatingActionButton(
                text = {
                    val isReading = remember(state.chapters) {
                        state.chapters.fastAny { it.chapter.read }
                    }
                    Text(
                        text = stringResource(if (isReading) MR.strings.action_resume else MR.strings.action_start),
                    )
                },
                icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        val layoutDirection = LocalLayoutDirection.current

        PullRefresh(
            refreshing = refreshIndicator.refreshing,
            onRefresh = refreshIndicator.onRefresh,
            enabled = !isAnySelected,
            // 指示器位于静止工具栏正下方（工具栏高度含状态栏 Insets）。工具栏随内容
            // 滚动后该偏移仍对应其静止位置——顶部下拉时指示器出现在工具栏之下，
            // 工具栏与内容遵循同一滚动布局，不固定到窗口顶、不跳变。
            indicatorPadding = PaddingValues(top = with(density) { toolbarHeightPx.toDp() }),
        ) {
            if (chapterViewMode == ChapterViewMode.GRID) {
                // 图片网格模式：章节头（共 X 章，点击翻转排序）+ 章节卡片网格。
                // 与文字列表共享同一章节数据（state.processedChapters / chapterListItems），
                // 只改变展示形式；网格跳过 MissingCount 装饰项，顺序与列表完全一致。
                // 顶部局部背景：只覆盖「工具栏 + 章节头」这一个全宽首项（matchParentSize，
                // 随内容滚动），卡片区为正常页面背景——不再整页铺开模糊封面。
                LazyVerticalGrid(
                    modifier = Modifier.fillMaxHeight(),
                    state = chapterGridState,
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(
                        key = MangaScreenItem.TOOLBAR,
                        contentType = MangaScreenItem.TOOLBAR,
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Box {
                            MangaCoverBackdrop(
                                manga = state.manga,
                                modifier = Modifier.matchParentSize(),
                            )
                            Column {
                                MangaScreenSmallToolbar(
                                    state = state,
                                    navigateUp = navigateUp,
                                    onFilterClicked = onFilterClicked,
                                    onShareClicked = onShareClicked,
                                    onEditCategoryClicked = onEditCategoryClicked,
                                    onRefresh = onRefresh,
                                    onAllChapterSelected = onAllChapterSelected,
                                    onInvertSelection = onInvertSelection,
                                    chapterViewMode = chapterViewMode,
                                    onToggleChapterViewMode = onToggleChapterViewMode,
                                    fileMenuActions = fileMenuActions,
                                    switchTarget = switchTarget,
                                    onSwitchTarget = onSwitchTarget,
                                    modifier = Modifier.onSizeChanged { toolbarHeightPx = it.height },
                                )
                                ChapterOverviewHeader(
                                    stats = chapterStats,
                                    descending = state.manga.sortDescending(),
                                    hideMissingChapters = state.hideMissingChapters,
                                    onFlipSort = onFlipChapterSortDirection,
                                    enabled = !isAnySelected,
                                )
                            }
                        }
                    }

                    gridItems(
                        items = listItem,
                        key = { item -> "chapter-grid-${item.id}" },
                    ) { item ->
                        MangaChapterGridItem(
                            chapter = item.chapter,
                            isLocal = state.manga.isLocal(),
                            localTotalPages = state.localChapterPageCounts[item.chapter.id],
                            coverUri = state.localChapterCoverUris[item.chapter.id],
                            onChapterClicked = onChapterClicked,
                            onChapterCoverRequested = onChapterCoverRequested,
                            onChapterVisible = onChapterVisible,
                        )
                    }
                }
            } else {
                // 文字列表模式：顶部局部背景（工具栏 + 信息区，matchParentSize 铺满首项、
                // 随内容滚动）只覆盖顶部区域，章节列表区为正常页面背景——不再整页铺开模糊封面。
                VerticalFastScroller(
                    listState = chapterListState,
                    topContentPadding = with(density) { toolbarHeightPx.toDp() },
                    endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxHeight(),
                        state = chapterListState,
                        contentPadding = PaddingValues(
                            start = contentPadding.calculateStartPadding(layoutDirection),
                            end = contentPadding.calculateEndPadding(layoutDirection),
                            bottom = contentPadding.calculateBottomPadding(),
                        ),
                    ) {
                        item(
                            key = MangaScreenItem.INFO_BOX,
                            contentType = MangaScreenItem.INFO_BOX,
                        ) {
                            // 顶部局部背景：工具栏 + 信息区合一的首项，背景只铺满这一项
                            // （覆盖工具栏与信息区，不到整页），随内容一起滚出/返回。
                            Box {
                                MangaCoverBackdrop(
                                    manga = state.manga,
                                    modifier = Modifier.matchParentSize(),
                                )
                                Column {
                                    MangaScreenSmallToolbar(
                                        state = state,
                                        navigateUp = navigateUp,
                                        onFilterClicked = onFilterClicked,
                                        onShareClicked = onShareClicked,
                                        onEditCategoryClicked = onEditCategoryClicked,
                                        onRefresh = onRefresh,
                                        onAllChapterSelected = onAllChapterSelected,
                                        onInvertSelection = onInvertSelection,
                                        chapterViewMode = chapterViewMode,
                                        onToggleChapterViewMode = onToggleChapterViewMode,
                                        fileMenuActions = fileMenuActions,
                                        switchTarget = switchTarget,
                                        onSwitchTarget = onSwitchTarget,
                                        modifier = Modifier.onSizeChanged { toolbarHeightPx = it.height },
                                    )
                                    MangaInfoBox(
                                        isTabletUi = false,
                                        // 工具栏与信息区同属一个首项：信息区不再额外留顶距；
                                        // 背景由外层 MangaCoverBackdrop 提供（避免双重绘制）。
                                        appBarPadding = 0.dp,
                                        manga = state.manga,
                                        sourceName = remember { state.source.getNameForMangaInfo() },
                                        isStubSource = remember { state.source is StubSource },
                                        isLocalSource = remember { state.source.isLocal() },
                                        onCoverClick = onCoverClicked,
                                        doSearch = onSearch,
                                        showBackdrop = false,
                                    )
                                }
                            }
                        }

                        item(
                            key = MangaScreenItem.ACTION_ROW,
                            contentType = MangaScreenItem.ACTION_ROW,
                        ) {
                            MangaActionRow(
                                favorite = state.manga.favorite,
                                nextUpdate = nextUpdate,
                                isUserIntervalMode = state.manga.fetchInterval < 0,
                                onAddToLibraryClicked = onAddToLibraryClicked,
                                onWebViewClicked = onWebViewClicked,
                                onWebViewLongClicked = onWebViewLongClicked,
                                onEditIntervalClicked = onEditIntervalClicked,
                                onEditCategory = onEditCategoryClicked,
                            )
                        }

                        item(
                            key = MangaScreenItem.CHAPTER_HEADER,
                            contentType = MangaScreenItem.CHAPTER_HEADER,
                        ) {
                            ChapterOverviewHeader(
                                stats = chapterStats,
                                descending = state.manga.sortDescending(),
                                hideMissingChapters = state.hideMissingChapters,
                                onFlipSort = onFlipChapterSortDirection,
                                enabled = !isAnySelected,
                            )
                        }

                        sharedChapterItems(
                            manga = state.manga,
                            chapters = listItem,
                            isAnyChapterSelected = chapters.fastAny { it.selected },
                            chapterSwipeStartAction = chapterSwipeStartAction,
                            chapterSwipeEndAction = chapterSwipeEndAction,
                            onChapterClicked = onChapterClicked,
                            onChapterSelected = onChapterSelected,
                            onChapterSwipe = onChapterSwipe,
                            localChapterPageCounts = state.localChapterPageCounts,
                            onChapterVisible = onChapterVisible,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 章节选择页的透明悬浮工具栏（手机端）：返回按钮 + 视图模式切换按钮，背景/标题恒透明。
 * 作为滚动容器（文字列表 / 图片网格）顶部首项的一部分参与内容滚动——静止时悬浮于
 * 顶部局部背景（工具栏 + 信息区/章节头的模糊封面层）之上，向上滚动随内容一起滚出屏幕，
 * 回到顶部自然返回；滚动过程中不改变透明度、无跳变。
 * 状态栏 Insets 由 TopAppBar 自身处理（按钮避开状态栏图标），滚动时随内容移出。
 * 多选（action mode）时仍为不透明实体栏（MangaToolbar 内 isActionMode 强制 alpha 1，
 * 保证选择态可读性）。
 */
@Composable
private fun MangaScreenSmallToolbar(
    state: MangaViewModel.State.Success,
    navigateUp: () -> Unit,
    onFilterClicked: () -> Unit,
    onShareClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onRefresh: () -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    chapterViewMode: ChapterViewMode,
    onToggleChapterViewMode: (() -> Unit)?,
    fileMenuActions: BookFileMenuActions?,
    switchTarget: BookSwitchTarget?,
    onSwitchTarget: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val chapters = state.processedChapters
    val selectedChapterCount: Int = remember(chapters) {
        chapters.count { it.selected }
    }
    MangaToolbar(
        modifier = modifier,
        title = state.manga.title,
        hasFilters = state.filterActive,
        navigateUp = navigateUp,
        onClickFilter = if (state.manga.isLocal()) null else onFilterClicked,
        onClickShare = onShareClicked,
        // 本地漫画详情页不提供刷新/编辑分类/迁移（网络漫画功能）。
        onClickEditCategory = if (state.manga.isLocal()) null else onEditCategoryClicked,
        onClickRefresh = if (state.manga.isLocal()) null else onRefresh,
        actionModeCounter = selectedChapterCount,
        onCancelActionMode = { onAllChapterSelected(false) },
        onSelectAll = { onAllChapterSelected(true) },
        onInvertSelection = { onInvertSelection() },
        // 视图模式切换仅本地漫画提供（网格封面来自本地章节首图）。
        chapterViewMode = if (state.manga.isLocal()) chapterViewMode else null,
        onToggleChapterViewMode = onToggleChapterViewMode.takeIf { state.manga.isLocal() },
        // 文件管理菜单：仅本地漫画（与视图切换同一入口；网络漫画沿用原有筛选/刷新菜单）。
        fileMenuActions = fileMenuActions.takeIf { state.manga.isLocal() },
        switchTarget = switchTarget,
        onSwitchTarget = onSwitchTarget,
        // 透明悬浮：背景恒 0（无实体色块）、标题恒隐藏——顶部只保留悬浮按钮。
        titleAlphaProvider = { 0f },
        backgroundAlphaProvider = { 0f },
    )
}

@Composable
fun MangaScreenLargeImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onAddToLibraryClicked: (() -> Unit)?,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,

    onFilterButtonClicked: () -> Unit,
    onFlipChapterSortDirection: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,

    // For swipe actions
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    /** 章节行进入可见范围时回调一次（用于触发该章节的页数统计）。 */
    onChapterVisible: (Chapter) -> Unit = {},
    fileMenuActions: BookFileMenuActions? = null,
    switchToNovelId: Long? = null,
    onSwitchToNovel: (Long) -> Unit = {},
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }
    val chapterStats: ChapterStats = remember(chapters) {
        chapterStatsOf(
            numbers = chapters.map { it.chapter.chapterNumber },
            readFlags = chapters.map { it.chapter.read },
        )
    }
    val switchTarget = switchToNovelId?.let { BookSwitchTarget.NOVEL }
    val onSwitchTarget: (() -> Unit)? = switchToNovelId?.let { id ->
        { onSwitchToNovel(id) }
    }

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val chapterListState = rememberLazyListState()
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = state.isRefreshingData,
        onRefresh = onRefresh,
    )

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    Scaffold(
        topBar = {
            val selectedChapterCount = remember(chapters) {
                chapters.count { it.selected }
            }
            MangaToolbar(
                modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = if (state.manga.isLocal()) null else onFilterButtonClicked,
                onClickShare = onShareClicked,
                // 本地漫画详情页不提供刷新/编辑分类/迁移（网络漫画功能）。
                onClickEditCategory = if (state.manga.isLocal()) null else onEditCategoryClicked,
                onClickRefresh = if (state.manga.isLocal()) null else onRefresh,
                onCancelActionMode = { onAllChapterSelected(false) },
                actionModeCounter = selectedChapterCount,
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                fileMenuActions = fileMenuActions.takeIf { state.manga.isLocal() },
                chapterViewMode = null,
                onToggleChapterViewMode = null,
                switchTarget = switchTarget,
                onSwitchTarget = onSwitchTarget,
                titleAlphaProvider = { 1f },
                backgroundAlphaProvider = { 1f },
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomEnd,
            ) {
                val selectedChapters = remember(chapters) {
                    chapters.filter { it.selected }
                }
                SharedMangaBottomActionMenu(
                    selected = selectedChapters,
                    onMultiBookmarkClicked = onMultiBookmarkClicked,
                    onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                    onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                    fillFraction = 0.5f,
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            SmallExtendedFloatingActionButton(
                text = {
                    val isReading = remember(state.chapters) {
                        state.chapters.fastAny { it.chapter.read }
                    }
                    Text(
                        text = stringResource(
                            if (isReading) MR.strings.action_resume else MR.strings.action_start,
                        ),
                    )
                },
                icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        PullRefresh(
            refreshing = refreshIndicator.refreshing,
            onRefresh = refreshIndicator.onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(
                start = insetPadding.calculateStartPadding(layoutDirection),
                top = with(density) { topBarHeight.toDp() },
                end = insetPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            TwoPanelBox(
                modifier = Modifier.padding(
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
                startContent = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                    ) {
                        MangaInfoBox(
                            isTabletUi = true,
                            appBarPadding = contentPadding.calculateTopPadding(),
                            manga = state.manga,
                            sourceName = remember { state.source.getNameForMangaInfo() },
                            isStubSource = remember { state.source is StubSource },
                            isLocalSource = remember { state.source.isLocal() },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                    }
                },
                endContent = {
                    VerticalFastScroller(
                        listState = chapterListState,
                        topContentPadding = contentPadding.calculateTopPadding(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxHeight(),
                            state = chapterListState,
                            contentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding(),
                            ),
                        ) {
                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                ChapterOverviewHeader(
                                    stats = chapterStats,
                                    descending = state.manga.sortDescending(),
                                    hideMissingChapters = state.hideMissingChapters,
                                    onFlipSort = onFlipChapterSortDirection,
                                    enabled = !isAnySelected,
                                )
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                chapters = listItem,
                                isAnyChapterSelected = chapters.fastAny { it.selected },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                onChapterClicked = onChapterClicked,
                                onChapterSelected = onChapterSelected,
                                onChapterSwipe = onChapterSwipe,
                                localChapterPageCounts = state.localChapterPageCounts,
                                onChapterVisible = onChapterVisible,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SharedMangaBottomActionMenu(
    selected: List<ChapterList.Item>,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAll { it.chapter.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAny { it.chapter.read || it.chapter.lastPageRead > 0L } },
        onMarkPreviousAsReadClicked = {
            onMarkPreviousAsReadClicked(selected[0].chapter)
        }.takeIf { selected.size == 1 },
    )
}

private fun LazyListScope.sharedChapterItems(
    manga: Manga,
    chapters: List<ChapterList.Item>,
    isAnyChapterSelected: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    /** 需求四/五：本地漫画章节 id → 实际可用页数（VM 异步统计）。远程恒为空 Map。 */
    localChapterPageCounts: Map<Long, Int>,
    /** 章节行进入可见范围时回调一次（本地漫画页数懒统计） */
    onChapterVisible: (Chapter) -> Unit = {},
) {
    items(
        items = chapters,
        key = { item -> "chapter-${item.id}" },
        contentType = { MangaScreenItem.CHAPTER },
    ) { item ->
        val haptic = LocalHapticFeedback.current

        val isLocal = manga.isLocal()
        // 可见性回调：本地漫画按需统计该章节页数（LaunchedEffect 保证每项只触发一次，
        // 不会随重组重复调用；滚动出屏再回来时由 VM 去重，不重算）。
        if (isLocal) {
            LaunchedEffect(item.chapter.id) { onChapterVisible(item.chapter) }
        }
        // 需求四/五：本地章节第二行固定为页数信息（"共 X 页" / "第 X 页 · 共 X 页"），
        // 与网格模式共用 [localChapterProgressText] 同一格式化逻辑，数据/文案完全一致。
        val localReadProgress = localChapterProgressText(
            isLocal = isLocal,
            chapter = item.chapter,
            totalPages = localChapterPageCounts[item.chapter.id],
        )
        MangaChapterListItem(
            // 需求五：本地章节标题 = 实际文件/文件夹名称（zip 保留扩展名，如 "01.zip"），
            // 不受显示模式（章节号）影响，也不人为生成「第一章/第三章」。
            title = if (!isLocal && manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                stringResource(
                    MR.strings.display_mode_chapter,
                    formatChapterNumber(item.chapter.chapterNumber),
                )
            } else {
                item.chapter.name
            },
            // 本地漫画不显示网络漫画的「更新时间」表头
            date = if (isLocal) null else relativeDateText(item.chapter.dateUpload),
            readProgress = if (isLocal) {
                localReadProgress
            } else {
                item.chapter.lastPageRead
                    .takeIf { !item.chapter.read && it > 0L }
                    ?.let {
                        stringResource(
                            MR.strings.chapter_progress,
                            it + 1,
                        )
                    }
            },
            scanlator = if (isLocal) null else item.chapter.scanlator.takeIf { !it.isNullOrBlank() },
            read = item.chapter.read,
            bookmark = item.chapter.bookmark,
            selected = item.selected,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            onLongClick = {
                onChapterSelected(item, !item.selected, true)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            onClick = {
                onChapterItemClick(
                    chapterItem = item,
                    isAnyChapterSelected = isAnyChapterSelected,
                    onToggleSelection = { onChapterSelected(item, !item.selected, false) },
                    onChapterClicked = onChapterClicked,
                )
            },
            onChapterSwipe = {
                onChapterSwipe(item, it)
            },
            reserveSubtitleLine = isLocal,
        )
    }
}

private fun onChapterItemClick(
    chapterItem: ChapterList.Item,
    isAnyChapterSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    when {
        chapterItem.selected -> onToggleSelection(false)
        isAnyChapterSelected -> onToggleSelection(true)
        else -> onChapterClicked(chapterItem.chapter)
    }
}

/**
 * 章节阅读位置文案（文字列表与图片网格共用同一格式化逻辑，数据同源）：
 * - 本地漫画：优先「第 X 页 · 共 Y 页」（lastPageRead+1，Y 来自实际页数统计）；
 *   无进度时「共 Y 页」；页数未知返回 null（行/卡占位）。
 * - 网络漫画：保持原有「第 X 页」语义（网格模式仅本地漫画启用，此分支供列表复用）。
 */
@Composable
private fun localChapterProgressText(
    isLocal: Boolean,
    chapter: Chapter,
    totalPages: Int?,
): String? {
    if (!isLocal) {
        return chapter.lastPageRead
            .takeIf { !chapter.read && it > 0L }
            ?.let { stringResource(MR.strings.chapter_progress, it + 1) }
    }
    val progressPage = chapter.lastPageRead
        .takeIf { !chapter.read && it > 0L }
        ?.plus(1)
    return when {
        totalPages != null && progressPage != null ->
            stringResource(MR.strings.chapter_progress_total_pages, progressPage, totalPages)
        totalPages != null ->
            stringResource(MR.strings.chapter_total_pages, totalPages)
        else -> null
    }
}

/** 图片网格模式下的章节卡片：封面（首图，懒提取缓存）+ 章节名 + 阅读位置。 */
@Composable
private fun MangaChapterGridItem(
    chapter: Chapter,
    isLocal: Boolean,
    localTotalPages: Int?,
    coverUri: String?,
    onChapterClicked: (Chapter) -> Unit,
    onChapterCoverRequested: ((Chapter) -> Unit)?,
    onChapterVisible: (Chapter) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 可见性回调：本地漫画按需统计该章节页数（LaunchedEffect 保证每项只触发一次）。
    LaunchedEffect(chapter.id) { onChapterVisible(chapter) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onChapterClicked(chapter) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val uri = coverUri
            if (uri != null) {
                AsyncImage(
                    model = remember(uri) { uri.toUri().path?.let { File(it) } },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 占位回退：章节名前 2 字符（与远程文件夹网格同款语义），加载失败不崩溃。
                Text(
                    text = chapter.name.take(2),
                    style = MaterialTheme.typography.titleMedium,
                    color = LocalContentColor.current.copy(alpha = SECONDARY_ALPHA),
                )
                if (onChapterCoverRequested != null) {
                    LaunchedEffect(chapter.id) { onChapterCoverRequested(chapter) }
                }
            }
        }

        Text(
            text = chapter.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
            textAlign = TextAlign.Center,
            color = LocalContentColor.current.copy(alpha = if (chapter.read) DISABLED_ALPHA else 1f),
        )

        Text(
            text = localChapterProgressText(isLocal, chapter, localTotalPages).orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = LocalContentColor.current.copy(alpha = SECONDARY_ALPHA),
        )
    }
}
