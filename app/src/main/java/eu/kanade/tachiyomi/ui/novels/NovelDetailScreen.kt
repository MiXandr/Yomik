package eu.kanade.tachiyomi.ui.novels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.hippo.unifile.UniFile
import eu.kanade.presentation.chapters.ChapterOverviewHeader
import eu.kanade.presentation.components.BookFileMenuActions
import eu.kanade.presentation.components.BookFileMenuButton
import eu.kanade.presentation.components.BookSwitchButton
import eu.kanade.presentation.components.BookSwitchTarget
import eu.kanade.presentation.components.ResetBookProgressDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.novel.NovelCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.BookshelfTarget
import eu.kanade.tachiyomi.data.library.ShelfActionResult
import eu.kanade.tachiyomi.data.library.UnifiedBookActionHandler
import eu.kanade.tachiyomi.data.library.handleShelfActionResult
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import eu.kanade.tachiyomi.data.novel.epub.EpubChapter
import eu.kanade.tachiyomi.data.novel.epub.EpubNovelParser
import eu.kanade.tachiyomi.data.novel.epub.NovelTocLeaf
import eu.kanade.tachiyomi.data.novel.epub.NovelTocNode
import eu.kanade.tachiyomi.data.novel.epub.buildNovelTocTree
import eu.kanade.tachiyomi.data.novel.epub.expandableTocPaths
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderEntry
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderScreen
import eu.kanade.tachiyomi.ui.novels.reader.NovelTocRow
import eu.kanade.tachiyomi.ui.novels.reader.UniFileByteSource
import eu.kanade.tachiyomi.ui.novels.reader.buildTocRows
import eu.kanade.tachiyomi.util.system.openBookLocationWithFeedback
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.domain.chapter.service.ChapterStats
import tachiyomi.domain.chapter.service.chapterStatsOf
import tachiyomi.domain.library.model.SameNameBookMatcher
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.novel.content.LargeTxtIndexCache
import tachiyomi.domain.novel.content.NovelChapterLocator
import tachiyomi.domain.novel.content.NovelChapterNumbers
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.domain.novel.content.TxtNovelParser
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.novel.service.NovelChapterSortStore
import tachiyomi.domain.novel.service.NovelTocExpansionStore
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.source.local.LocalSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class NovelDetailScreen(
    private val novelId: Long,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val viewModel = viewModel<NovelDetailViewModel>(
            factory = NovelDetailViewModel.Factory,
            extras = CreationExtras { set(NovelDetailViewModel.NOVEL_ID_KEY, novelId) },
        )

        val novel by viewModel.novel.collectAsStateWithLifecycle()
        val chapters by viewModel.chapters.collectAsStateWithLifecycle()
        val rootUri by viewModel.rootUri.collectAsStateWithLifecycle()
        val tocTree by viewModel.tocTree.collectAsStateWithLifecycle()
        val tocLeaves by viewModel.tocLeaves.collectAsStateWithLifecycle()
        val tocExpanded by viewModel.tocExpanded.collectAsStateWithLifecycle()
        val tocReady by viewModel.tocReady.collectAsStateWithLifecycle()
        val sortDescending by viewModel.sortDescending.collectAsStateWithLifecycle()
        val hideMissingChapters by viewModel.hideMissingChapters.collectAsStateWithLifecycle()
        val switchToMangaId by viewModel.switchToMangaId.collectAsStateWithLifecycle()

        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        var showDeleteDialog by remember { mutableStateOf(false) }
        var showResetProgressDialog by remember { mutableStateOf(false) }

        /**
         * 打开阅读器并防止返回栈堆叠。
         *
         * 连续快速点击目录项时，若每次都 `push`，会在栈里堆出多个 NovelReaderScreen；
         * 用户按返回会一层层"退阅读器"，看起来像卡住/重复页面（需求五明确禁止）。
         * 这里先撤掉栈顶已有的阅读器再 push，保证任意时刻最多一个阅读器实例。
         */
        fun openReader(screen: NovelReaderScreen) {
            val stack = navigator.items
            if (stack.size >= 2 && stack[stack.lastIndex - 1] is NovelReaderScreen) {
                navigator.pop()
            }
            navigator.push(screen)
        }

        // 同名作品切换：先同步 Home 当前槽位到漫画（返回书架即落漫画 Tab），再用漫画
        // 详情替换当前小说详情、不保留旧页在返回栈。工具栏按钮与内容区使用同一目标 id。
        val switchToManga: (Long) -> Unit = { mangaId ->
            HomeScreen.openTabNow(HomeScreen.Tab.ComicShelf)
            navigator.replace(MangaScreen(mangaId))
        }

        val currentNovel = novel
        if (currentNovel == null) {
            LoadingScreen()
            return
        }

        Scaffold(
            topBar = { scrollBehavior ->
                NovelDetailToolbar(
                    onBack = { navigator.pop() },
                    onRescan = viewModel::rescan,
                    onOpenLocation = {
                        openBookLocationWithFeedback(
                            context = context,
                            snackbarHostState = snackbarHostState,
                            scope = scope,
                            libraryDir = LocalLibraryRoot.NOVEL_DIR,
                            relativePath = currentNovel.relativePath,
                        )
                    },
                    onDeleteRecord = { showDeleteDialog = true },
                    onResetProgress = { showResetProgressDialog = true },
                    switchTarget = switchToMangaId?.let { BookSwitchTarget.COMIC },
                    onSwitchTarget = switchToMangaId?.let { id -> { switchToManga(id) } },
                    scrollBehavior = scrollBehavior,
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { contentPadding ->
            NovelDetailContent(
                novel = currentNovel,
                chapters = chapters,
                rootUri = rootUri,
                tocTree = tocTree,
                tocLeaves = tocLeaves,
                tocExpanded = tocExpanded,
                tocReady = tocReady,
                contentPadding = contentPadding,
                sortDescending = sortDescending,
                hideMissingChapters = hideMissingChapters,
                onFlipSort = viewModel::flipChapterSortDirection,
                // 本页已不再有「收藏 / 标记完成」入口（用户要求只保留「开始阅读」）。
                // ViewModel 里的 toggleFavorite()/markCompleted() 及其数据链路仍然保留，
                // 供书库、备份恢复等其它位置使用，未删除任何业务逻辑。
                onStartReading = {
                    openReader(
                        NovelReaderScreen(
                            novelId = currentNovel.id,
                            entry = NovelReaderEntry.RESUME,
                        ),
                    )
                },
                onOpenChapter = { chapter ->
                    // 目录里点章节：显式钉死目标章节（entry 记为 TOC_CHAPTER 仅用于记录来源；
                    // 按用户最终要求，退出后统一回书库）。
                    // TXT 单文件的所有章节共用同一个 relativePath，必须传下标；EPUB 仍走
                    // href（阅读器会合并/丢弃封面页，下标可能不一致）。
                    openReader(
                        NovelReaderScreen(
                            novelId = currentNovel.id,
                            initialChapterHref = chapter.relativePath,
                            initialChapterIndex = chapters.indexOf(chapter)
                                .takeIf { it >= 0 && currentNovel.format != NovelFormat.EPUB },
                            entry = NovelReaderEntry.TOC_CHAPTER,
                        ),
                    )
                },
                onOpenLeaf = { href, chapterIndex ->
                    openReader(
                        NovelReaderScreen(
                            novelId = currentNovel.id,
                            initialChapterHref = href,
                            // 非 EPUB 的树形目录就是章节列表本身，用下标精确定位；
                            // EPUB 的目录叶子可能包含封面页，仍以 href 为准。
                            initialChapterIndex = chapterIndex
                                .takeIf { currentNovel.format != NovelFormat.EPUB },
                            entry = NovelReaderEntry.TOC_CHAPTER,
                        ),
                    )
                },
                onToggleTocNode = viewModel::toggleTocNode,
            )
        }

        if (showResetProgressDialog) {
            // 与漫画详情页共用同一个确认框（文案与确认逻辑同源）。
            ResetBookProgressDialog(
                onDismissRequest = { showResetProgressDialog = false },
                onConfirm = { viewModel.resetProgress() },
            )
        }

        if (showDeleteDialog) {
            DeleteLibraryMangaDialog(
                onDismissRequest = { showDeleteDialog = false },
                fileName = currentNovel.title,
                fileScope = currentNovel.relativePath,
                onRemoveFromShelf = {
                    showDeleteDialog = false
                    viewModel.removeFromShelf { navigator.pop() }
                },
                onDeleteFiles = {
                    showDeleteDialog = false
                    viewModel.deleteFiles { result ->
                        // 与漫画端共用同一套结果判定（handleShelfActionResult）。
                        handleShelfActionResult(context, result) { navigator.pop() }
                    }
                },
            )
        }
    }
}

@Composable
private fun NovelDetailToolbar(
    onBack: () -> Unit,
    onRescan: () -> Unit,
    onOpenLocation: () -> Unit,
    onDeleteRecord: () -> Unit,
    onResetProgress: () -> Unit,
    switchTarget: BookSwitchTarget?,
    onSwitchTarget: (() -> Unit)?,
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
) {
    TopAppBar(
        title = {},
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(MR.strings.action_back))
            }
        },
        actions = {
            // 与漫画详情页右上角的功能按钮共用同一个菜单组件（四项动作与文案同源）。
            BookFileMenuButton(
                actions = BookFileMenuActions(
                    onRescan = onRescan,
                    onOpenLocation = onOpenLocation,
                    onResetProgress = onResetProgress,
                    onRemoveOrDelete = onDeleteRecord,
                ),
            )
            switchTarget?.let { target ->
                onSwitchTarget?.let { action ->
                    BookSwitchButton(target = target, onClick = action)
                }
            }
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun NovelDetailContent(
    novel: Novel,
    chapters: List<NovelChapter>,
    rootUri: String,
    tocTree: List<NovelTocNode>,
    tocLeaves: List<NovelDetailLeaf>,
    tocExpanded: Set<String>,
    tocReady: Boolean,
    contentPadding: androidx.compose.foundation.layout.PaddingValues,
    sortDescending: Boolean,
    hideMissingChapters: Boolean,
    onFlipSort: () -> Unit,
    onStartReading: () -> Unit,
    onOpenChapter: (NovelChapter) -> Unit,
    onOpenLeaf: (String?, Int?) -> Unit,
    onToggleTocNode: (String) -> Unit,
) {
    // 树形目录的可见行只依赖（树, 展开集合），在可组合作用域内预计算一次；
    // 展开/折叠只增删受影响的行，不重建整树、不重新解析。
    // 倒序时镜像整棵树（顶层与各层 children 都反转），可见行恰好是正序的逆序；
    // 节点 path / chapterIndex 不变，因此展开状态与点击跳转章节都不受影响。
    val tocRows = remember(tocTree, tocExpanded, sortDescending) {
        buildTocRows(if (sortDescending) mirrorTocTree(tocTree) else tocTree, tocExpanded)
    }
    // 统一章节统计（与漫画共用 ChapterStats / chapterStatsOf / ChapterOverviewHeader）：
    // 小说没有 chapterNumber 列，编号从章节标题解析（NovelChapterNumbers），缺章算法共用。
    val chapterStats: ChapterStats = remember(tocLeaves, chapters) {
        if (tocLeaves.isNotEmpty()) {
            val readIds = chapters.asSequence().filter { it.read }.map { it.id }.toHashSet()
            chapterStatsOf(
                numbers = tocLeaves.map { NovelChapterNumbers.fromTitle(it.title) ?: -1.0 },
                readFlags = tocLeaves.map { leaf -> leaf.chapterId != null && leaf.chapterId in readIds },
            )
        } else {
            chapterStatsOf(
                numbers = chapters.map { NovelChapterNumbers.fromTitle(it.title) ?: -1.0 },
                readFlags = chapters.map { it.read },
            )
        }
    }
    val displayedChapters = remember(chapters, sortDescending) {
        if (sortDescending) chapters.asReversed() else chapters
    }
    // 真机性能（2026-12-08 / 0.21.3.16）：已读章节判定原本写成
    // `chapters.any { it.id == chapterId && it.read }`，位于**行级 trailing lambda** 里 ——
    // 每个可见目录行、每次重组都要对整章列表做一次线性扫描；大部头 EPUB 上是
    // O(可见行 × 总章数) 的重复计算。
    // 这里在可组合作用域算**一次**不可变 id 集合，行内只做 O(1) 查找。
    // （必须放在 LazyColumn 之外：LazyListScope 的闭包不是 @Composable 上下文。）
    val readChapterIds = remember(chapters) {
        chapters.asSequence().filter { it.read }.map { it.id }.toHashSet()
    }
    val isEpub = novel.format == NovelFormat.EPUB
    // EPUB 目录就绪前显示稳定的加载占位，绝不回退到 DB 平铺旧列表（避免旧 UI → 树形切换）。
    val tocPreparing = isEpub && !tocReady
    Box(modifier = Modifier.fillMaxSize()) {
        // 章节选择栏的可拖动进度条：**直接复用漫画详情页那一个组件**
        // （`tachiyomi.presentation.core.components.VerticalFastScroller`，漫画的 MangaScreen
        // 两种布局都用它），所以拇指粗细、48dp 拇指长度、渐隐时长、边缘缩进、拖动→滚动的换算
        // 以及「拖到底必须真到底」的端点兜底全部与漫画逐像素一致 —— 不新增第二套交互实现。
        //
        // 章节数很多时的性能：VerticalFastScroller 是 SubcomposeLayout，只在滚动/拖动时重组自己的
        // 拇指层，列表本身不会被重组；它读取 layoutInfo 做算术换算，不遍历章节列表，
        // 因此上千章（EPUB/TXT 都会）不会因为这条滚动条多出 O(n) 的工作。
        val chapterListState = rememberLazyListState()
        VerticalFastScroller(
            listState = chapterListState,
            // 列表内容已自带 contentPadding（含状态栏内边距），拇指轨道同样要让开，
            // 否则顶部一段轨道会被工具栏遮住。
            topContentPadding = contentPadding.calculateTopPadding(),
            // LazyColumn 的底部留白（Scaffold 底部内边距 + 给悬浮按钮预留的 88dp）是加在
            // modifier 上的；滚动条轨道要按同样留白收底，否则拇指会一路画到屏幕最底、
            // 盖住底部区域（折叠目录时最明显）。
            bottomContentPadding = contentPadding.calculateBottomPadding() + 88.dp,
            endContentPadding = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
        ) {
            LazyColumn(
                // 底部留出悬浮按钮的高度，避免最后一行章节被按钮盖住。
                modifier = Modifier.fillMaxSize().padding(contentPadding).padding(bottom = 88.dp),
                state = chapterListState,
            ) {
                item {
                    Column(modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium)) {
                        Row(verticalAlignment = Alignment.Top) {
                            NovelCover(
                                novel = novel,
                                rootUri = rootUri,
                                modifier = Modifier
                                    .width(112.dp)
                                    .aspectRatio(3f / 4f),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = MaterialTheme.padding.medium),
                            ) {
                                Text(
                                    text = novel.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                )
                                novel.author?.let {
                                    Text(
                                        text = it,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = formatType(novel),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (novel.metadataStatus == MetadataStatus.FAILED) {
                                    Text(
                                        text = stringResource(MR.strings.novel_corrupted),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                Text(
                                    text = stringResource(MR.strings.novel_file_size, formatBytes(novel.fileSize)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        MR.strings.novel_chapter_count,
                                        novel.chapterCount.toString(),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = MaterialTheme.padding.small),
                        ) {
                            LinearProgressIndicator(
                                progress = { novel.readingProgress.toFloat() },
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(
                                    MR.strings.novel_reading_progress,
                                    // 与阅读器底部「全书进度」同一函数、同一精度（3 位小数），
                                    // 因此从阅读器退回详情页时两处数字完全一致，不会出现
                                    // 「阅读器 23.456% / 详情页 23%」这种口径分裂。
                                    NovelProgress.formatPercent(novel.readingProgress * 100.0),
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = MaterialTheme.padding.small),
                            )
                        }
                        // Prefer the real chapter title from the chapter list. When the saved path no longer maps
                        // to a row (e.g. a leading cover page that the reader now merges into the first
                        // chapter), fall back to the first chapter title instead of a raw path fragment.
                        //
                        // R-01：单文件 TXT 的所有虚拟章节共享同一个 relativePath，光按路径匹配永远命中
                        // 第一章（读到 3.4% 仍显示"前言"）。这里改用 [NovelChapterLocator]：
                        //  - 新记录带 `#@<章节起始字节>` / `#e/<href>` 标记 → 精确定位；
                        //  - 旧记录（只有路径）→ 路径唯一时按路径匹配，否则按整本进度反算章节
                        //    （与阅读器续读、底部百分比同一套 [NovelProgress] 口径）。
                        // 真机性能（2026-12-08 / 0.21.3.16）：这里必须在 `remember` 里算。
                        //
                        // `resolveCurrentChapterTitle` 内部会做 `NovelChapterLocator.parse()` +
                        // `chapters.filter { ... }` / `chapters.map { it.sortIndex }` —— 对目录型大部头
                        // 是**每次重组都跑一遍的全表扫描**。它原来直接写在组合体里，于是详情页任何一次
                        // 重组（封面加载完成、收藏状态变化、目录展开/收起、对话框开关…）都会重新执行。
                        //
                        // 真机实测：打开详情页的 2.5s 窗口内只渲染 26 帧（≈10fps），p95=113ms、p99=200ms，
                        // 慢帧主线程段（in->draw）最高 70ms、平均 35ms —— 就是这个位置贡献的。
                        //
                        // 缓存键只取真正影响结果的三项：章节集合、保存的定位符、整本进度。
                        // 缺一项就会读到过期标题（例如换章后仍显示旧章名）。
                        val currentTitle = remember(chapters, novel.currentChapterPath, novel.readingProgress) {
                            resolveCurrentChapterTitle(novel, chapters)
                                ?: chapters.firstOrNull()?.title
                                ?: novel.currentChapterTitle()
                        }
                        currentTitle?.let {
                            Text(
                                text = stringResource(MR.strings.novel_current_chapter, it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        // 主阅读入口只保留右下角悬浮按钮（见下方 FAB）。旧实现同时有
                        // 「Start reading」全宽按钮 +「Continue reading」FAB，两者点击行为完全相同，
                        // 且进度为 0 时仍显示「继续阅读」，自相矛盾。
                    }
                }

                if (tocLeaves.isNotEmpty() || chapters.isNotEmpty()) {
                    item(key = "chapter-overview-header") {
                        // 与漫画详情页共用同一个固定高度章节统计区域：左侧章节总数+排序切换
                        // （含阅读进度、缺章数量）。同名切换入口统一在顶部工具栏最右侧。
                        ChapterOverviewHeader(
                            stats = chapterStats,
                            descending = sortDescending,
                            hideMissingChapters = hideMissingChapters,
                            onFlipSort = onFlipSort,
                        )
                    }
                    when {
                        tocPreparing -> {
                            // EPUB 目录构建中：稳定加载占位（不进旧平铺列表，不掩盖为“空”）。
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MaterialTheme.padding.medium, vertical = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text(
                                        text = stringResource(MR.strings.novel_loading_chapters),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = MaterialTheme.padding.medium),
                                    )
                                }
                            }
                        }
                        tocTree.isNotEmpty() -> {
                            // 树形目录（EPUB，就绪即首帧；非 EPUB 平铺叶子）：默认递归展开所有层级；
                            // 箭头展开/折叠各分支，行主体点击跳章节。
                            //
                            // 真机性能（2026-12-08 / 0.21.3.16）：已读章节判定原本写成
                            // `chapters.any { it.id == chapterId && it.read }`，位于**行级 trailing lambda**
                            // 里 —— 每个可见目录行、每次重组，都要对整章列表做一次线性扫描。
                            // 大部头（上千章 EPUB）滚动目录时这是 O(可见行 × 总章数) 的重复计算。
                            //
                            // 改为在外层算一次"已读章节 id 集合"，行内只做 O(1) 哈希查找。
                            // 键取 chapters（章节状态变化必须重算），集合本身不可变，可安全跨重组复用。
                            items(tocRows, key = { it.path }) { row ->
                                NovelTocRow(
                                    row = row,
                                    expanded = tocExpanded,
                                    isCurrent = false,
                                    onToggle = onToggleTocNode,
                                    onNodeClick = { node ->
                                        val leaf = node.chapterIndex?.let { tocLeaves.getOrNull(it) }
                                        val canOpen = leaf != null &&
                                            (leaf.href != null || (!isEpub && node.chapterIndex != null))
                                        if (canOpen) {
                                            onOpenLeaf(leaf.href, node.chapterIndex)
                                        } else if (node.children.isNotEmpty()) {
                                            onToggleTocNode(node.path)
                                        }
                                    },
                                    trailing = @Composable { node ->
                                        val leaf = node.chapterIndex?.let { tocLeaves.getOrNull(it) }
                                        val chapterId = leaf?.chapterId
                                        if (chapterId != null && chapterId in readChapterIds) {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(start = 8.dp),
                                            )
                                        }
                                    },
                                )
                                HorizontalDivider()
                            }
                        }
                        else -> {
                            // 非 EPUB（TXT 单文件/目录小说）或 EPUB 解析失败回退：平铺章节列表（最终态）。
                            items(displayedChapters, key = { it.id }) { chapter ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenChapter(chapter) }
                                        .padding(
                                            horizontal = MaterialTheme.padding.medium,
                                            vertical = MaterialTheme.padding.small,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = chapter.title,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            // 与共享目录行 NovelTocRow 保持一致：统一所有目录项（父级/叶子/平铺
                                            // 回退）的字体大小，避免回退列表继承默认正文大号样式而比树形目录大一号。
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        chapter.volume?.let {
                                            Text(
                                                text = it,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (chapter.read) {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        } // VerticalFastScroller

        // --- 目录页唯一的阅读入口 -----------------------------------------------------
        // 位置：右下角悬浮按钮（拇指自然落点）。启动/继续文案随真实进度切换，
        // 不再出现「0% 却写着继续阅读」或两个入口做同一件事。
        val hasProgress = novel.readingProgress > 0.0
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 16.dp),
        ) {
            ExtendedFloatingActionButton(
                onClick = onStartReading,
                icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                text = {
                    Text(
                        stringResource(
                            if (hasProgress) {
                                MR.strings.novel_continue_reading
                            } else {
                                MR.strings.novel_start_reading
                            },
                        ),
                    )
                },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

private fun Novel.currentChapterTitle(): String? = currentChapterPath
    ?.substringAfterLast('/')
    ?.substringBeforeLast('.')

/**
 * 详情页"当前章节"的标题（R-01）。
 *
 * @param chapters 该书的章节列表（按 sortIndex 排序，即阅读顺序）。
 * @return 命中章节的标题；无法定位时返回 null，由调用方回退（绝不谎报第一章）。
 */
private fun resolveCurrentChapterTitle(novel: Novel, chapters: List<NovelChapter>): String? {
    val saved = novel.currentChapterPath ?: return null
    if (chapters.isEmpty()) return null

    return when (val target = NovelChapterLocator.parse(saved)) {
        // EPUB：href 天然唯一，直接命中。
        is NovelChapterLocator.Target.EpubHref ->
            chapters.firstOrNull {
                it.relativePath == target.href || it.relativePath.endsWith("/${target.href}")
            }?.title
                ?: chapters.firstOrNull { it.relativePath == target.href }?.title

        // 当前版本：单文件 TXT 直接存章节序号（0-based），不再依赖整体进度反算。
        is NovelChapterLocator.Target.TxtIndex ->
            chapters.getOrNull(target.chapterIndex)?.title

        // 单文件 TXT 新记录：按章节起始字节精确定位。
        // 章节行里没有字节偏移列，因此用 sortIndex 作为章节序号的反算依据：
        // 扫描器写入的 sortIndex 就是阅读顺序下标，与阅读器的章节序列一一对应。
        is NovelChapterLocator.Target.TxtOffset -> {
            val starts = chapters.map { it.sortIndex }
            // TxtOffset 的 byteOffset 在这里只用于判断"是不是新格式"；
            // 真正的章节由 progress 反算（两边都用 NovelProgress 同一口径）。
            val index = NovelChapterLocator.legacyFallbackIndex(novel.readingProgress, chapters.size)
            index?.let { chapters.getOrNull(it)?.title }
                ?: chapters.firstOrNull()?.title
        }

        // 旧记录 / 目录型小说：路径唯一时按路径匹配。
        is NovelChapterLocator.Target.PathOnly -> {
            val path = target.relativePath
            val exactMatches = chapters.filter { it.relativePath == path }
            when {
                // 路径唯一 → 就是这一章。
                exactMatches.size == 1 -> exactMatches.single().title
                // 路径匹配到多章（单文件 TXT 的旧记录）→ 路径无法定位，
                // 按整本进度反算（与阅读器续读同一口径），避免永远显示第一章。
                exactMatches.size > 1 ->
                    NovelChapterLocator.legacyFallbackIndex(novel.readingProgress, chapters.size)
                        ?.let { chapters.getOrNull(it)?.title }
                else -> null
            }
        }

        null -> null
    }
}

@Composable
private fun formatType(novel: Novel): String {
    val type = stringResource(
        if (novel.type == NovelType.SINGLE_FILE) {
            MR.strings.novel_type_single_file
        } else {
            MR.strings.novel_type_directory
        },
    )
    val format = when (novel.format) {
        NovelFormat.TXT -> "TXT"
        NovelFormat.EPUB -> "EPUB"
        NovelFormat.PDF -> "PDF"
        NovelFormat.MOBI -> "MOBI"
        NovelFormat.AZW3 -> "AZW3"
        NovelFormat.UMD -> "UMD"
    }
    return "$format · $type"
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1_024 -> "%.1f KB".format(bytes / 1_024.0)
        else -> "$bytes B"
    }
}

/**
 * 章节倒序显示用的 TOC 镜像：顶层与每层 children 顺序同时反转，path / chapterIndex 不变。
 * 镜像树的前序遍历结果恰好是原树前序遍历的逆序（正序 ↔ 倒序）。
 */
private fun mirrorTocTree(nodes: List<NovelTocNode>): List<NovelTocNode> =
    nodes.asReversed().map { node ->
        if (node.children.isEmpty()) node else node.copy(children = mirrorTocTree(node.children))
    }

/** A tree leaf of the home-page navigation: a real chapter the leaf opens. */
data class NovelDetailLeaf(
    val title: String,
    /** Resolved entry href (EPUB) or relative path (directory TXT); anchor fragment allowed. */
    val href: String?,
    /** DB chapter row id, used for the read-state checkmark; null when no row matches. */
    val chapterId: Long?,
)

/**
 * 小说主页目录展开状态：**跨进程持久化**（见 [NovelTocExpansionStore]）。
 *
 * 语义（用户明确要求）：
 *  - **首次进入全部收缩**（存储里没有该小说的任何记录 → 返回空集合）；
 *  - 之后恢复用户保存过的展开集合，展开/收缩都会立即落盘；
 *  - 新出现的目录节点**保持收缩**，不擅自展开；
 *  - 按 novelId 隔离，不同小说互不串扰；已失效的节点路径在读取时被丢弃。
 *
 * 早期实现是进程内 mutableMap 且缺省「递归全展开」，退出进程即丢——这正是
 * 「每次重进目录状态都不对」的根因。
 */
private object NovelDetailTocExpansion {
    @Synchronized
    fun resolve(store: NovelTocExpansionStore, novelId: Long, expandable: Set<String>): Set<String> =
        store.expandedPaths(novelId, expandable)

    @Synchronized
    fun save(
        store: NovelTocExpansionStore,
        novelId: Long,
        expandable: Set<String>,
        expanded: Set<String>,
    ) = store.setExpandedPaths(novelId, expanded, expandable)
}

class NovelDetailViewModel(
    private val novelId: Long,
    private val repository: NovelRepository = Injekt.get(),
    private val tocExpansionStore: NovelTocExpansionStore = Injekt.get(),
    private val scanner: NovelLibraryScanner = Injekt.get(),
    private val localLibraryRoot: LocalLibraryRoot = Injekt.get(),
    /**
     * 统一的「移除书架 / 删除文件」业务入口（与漫画端、小说书架列表页**同一个实例**）。
     *
     * 0.21.3.16：上一轮详情页没有接入，仍在直接调 `LocalFileRemover` + `deleteNovel` /
     * `setOnShelf`，形成第二套业务实现（并漏了目录缓存/展开状态清理）。现已全部改走统一层。
     */
    private val bookActions: UnifiedBookActionHandler = Injekt.get(),
    /** 与阅读器/扫描器共享的大 TXT 字节索引缓存（P1-12）。 */
    private val largeTxtIndexCache: LargeTxtIndexCache = Injekt.get(),
    private val context: android.content.Context = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val chapterSortStore: NovelChapterSortStore = Injekt.get(),
) : ViewModel() {

    val novel: StateFlow<Novel?> = repository.getNovelByIdAsFlow(novelId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val chapters: StateFlow<List<NovelChapter>> = repository.getChaptersAsFlow(novelId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // 与 LocalLibraryRoot 保持一致：novelLibraryRoot 未显式设置时回退到默认存储目录，
    // 否则默认配置（未设置小说 root）下列表能扫描到小说但详情/阅读器打不开文件。
    val rootUri: StateFlow<String> = MutableStateFlow(localLibraryRoot.getRootUri())

    /** 章节列表是否倒序显示（按书持久化，默认正序）。点击统计区域左侧切换。 */
    private val _sortDescending = MutableStateFlow(chapterSortStore.isDescending(novelId))
    val sortDescending: StateFlow<Boolean> = _sortDescending.asStateFlow()

    /** 全局「隐藏缺失章节提示符」偏好：与漫画端读取同一个 key。 */
    val hideMissingChapters: StateFlow<Boolean> = libraryPreferences.hideMissingChapters.changes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), libraryPreferences.hideMissingChapters.get())

    /**
     * 同名漫画快速切换目标（mangaId）；不存在 / 开关关闭 / 当前小说不在书架上时恒为 null。
     * 随小说、本地书架漫画与全局开关实时更新：删除漫画或关闭开关后按钮立即消失。
     */
    val switchToMangaId: StateFlow<Long?> = combine(
        repository.getNovelByIdAsFlow(novelId),
        mangaRepository.getFavoritesBySourceId(LocalSource.ID),
        libraryPreferences.sameNameBookSwitch.changes(),
    ) { novel, shelfMangas, enabled ->
        resolveSwitchToMangaId(novel, shelfMangas, enabled)
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 主页导航目录树（EPUB 保留原始层级；非 EPUB 为无层级的叶子列表）。 */
    private val _tocTree = MutableStateFlow<List<NovelTocNode>>(emptyList())
    val tocTree: StateFlow<List<NovelTocNode>> = _tocTree.asStateFlow()

    /** 与 [tocTree] 对应的叶子目标（按 [NovelTocNode.chapterIndex] 索引）。 */
    private val _tocLeaves = MutableStateFlow<List<NovelDetailLeaf>>(emptyList())
    val tocLeaves: StateFlow<List<NovelDetailLeaf>> = _tocLeaves.asStateFlow()

    /** 已展开的节点路径（首次默认全展开；用户折叠状态跨页面返回保持）。 */
    private val _tocExpanded = MutableStateFlow<Set<String>>(emptySet())
    val tocExpanded: StateFlow<Set<String>> = _tocExpanded.asStateFlow()

    /**
     * 目录数据是否已就绪。EPUB 在构建完成前**绝不**渲染 DB 平铺旧列表（避免旧 UI → 树形
     * 延迟切换），而是显示稳定的加载占位；就绪后才显示树形目录。非 EPUB 立即就绪
     * （其平铺叶子就是最终 UI，无需等待）。
     */
    private val _tocReady = MutableStateFlow(false)
    val tocReady: StateFlow<Boolean> = _tocReady.asStateFlow()

    private var expandablePaths: Set<String> = emptySet()
    private val epubParser = EpubNovelParser()

    init {
        viewModelScope.launch { loadTocTree() }
    }

    fun toggleTocNode(path: String) {
        val current = _tocExpanded.value
        val next = if (path in current) current - path else current + path
        _tocExpanded.value = next
        NovelDetailTocExpansion.save(tocExpansionStore, novelId, expandablePaths, next)
    }

    /** 翻转当前小说的章节排序方向（正序 ↔ 倒序），按书持久化，不改章节内容/阅读进度。 */
    fun flipChapterSortDirection() {
        _sortDescending.value = chapterSortStore.flip(novelId)
    }

    /**
     * 解析同名漫画（快速切换目标）：规范化文件名后完全相等才算关联。
     * 只匹配书架上（favorite）、非隐藏的本地漫画；当前小说不在书架上或开关关闭时返回 null。
     */
    private fun resolveSwitchToMangaId(novel: Novel?, shelfMangas: List<Manga>, enabled: Boolean): Long? {
        if (!enabled || novel == null || !novel.onShelf || novel.hidden) return null
        return SameNameBookMatcher.findMatch(
            sourcePath = novel.relativePath,
            candidates = shelfMangas.filter { it.favorite && !it.hidden },
            pathOf = { it.url },
        )?.id
    }

    /**
     * 构建主页目录树（IO）：EPUB 解析一次 TOC（NAV/NCX，含封面页剔除，与阅读器同一套规则），
     * 层级与阅读中目录完全一致；非 EPUB 用 DB 章节生成平铺叶子。
     *
     * 首帧秒出：磁盘持久化的目录树（[NovelTocCache]，key=novelId + 文件指纹）命中时，
     * **先同步渲染缓存树**（tocReady 立即置位，不出现"正在加载目录…"的空窗）；随后在后台
     * 重新解析校验——进程内 TOC 缓存命中则几乎零成本；文件未变则沿用缓存树，变了才用新树
     * 并覆盖缓存。解析后缓存写入，下次进入（含冷启动）再次秒开。
     */
    private suspend fun loadTocTree() = withContext(Dispatchers.IO) {
        val n = repository.getNovelById(novelId)
        if (n == null) {
            _tocReady.value = true
            return@withContext
        }
        val dbChapters = repository.getChaptersAsFlow(novelId).first()
        var leaves: List<NovelDetailLeaf>
        var tree: List<NovelTocNode>
        var fileFingerprint: String? = null
        if (n.format == NovelFormat.EPUB) {
            val file = resolveNovelFile(n.relativePath)
            if (file != null) {
                val fp = NovelTocCache.fingerprint(file.length(), file.lastModified())
                fileFingerprint = fp
                // ① 磁盘缓存命中：首帧立即渲染，避免 96MB 级大书等待全量解析。
                val cached = NovelTocCache.read(context, novelId)
                if (cached != null && cached.fingerprint == fp && cached.tree.isNotEmpty()) {
                    _tocTree.value = cached.tree.map(NovelTocCache::toNode)
                    _tocLeaves.value = cached.leaves.map { NovelDetailLeaf(it.title, it.href, it.chapterId) }
                    expandablePaths = expandableTocPaths(_tocTree.value)
                    _tocExpanded.value = NovelDetailTocExpansion.resolve(tocExpansionStore, novelId, expandablePaths)
                    _tocReady.value = true
                }
                // ② 后台重新解析（进程缓存命中则快；未命中则首次完整解析）。
                val parsed = epubParser.parseChaptersWithToc(context, file)
                // 与阅读器一致：剔除封面页（合并进首章），保证主页目录与阅读中目录理解一致。
                val kept = mutableListOf<EpubChapter>()
                var dropped = 0
                for (ch in parsed.chapters) {
                    val blocks = if (kept.isEmpty() && dropped < EpubNovelParser.MAX_LEADING_COVER_PAGES) {
                        epubParser.readChapterBlocks(context, file, ch.href)
                    } else {
                        null
                    }
                    if (blocks != null && EpubNovelParser.isCoverLike(blocks)) {
                        dropped++
                    } else {
                        kept += ch
                    }
                }
                val dbByFull = dbChapters.associateBy { it.relativePath }
                val dbByFile = dbChapters.groupBy { it.relativePath.substringBefore('#') }
                fun dbIdOf(href: String): Long? = dbByFull[href]?.id
                    ?: dbByFile[href.substringBefore('#')]?.firstOrNull()?.id
                val keptLeaves = kept.map { ch -> NovelDetailLeaf(ch.title, ch.href, dbIdOf(ch.href)) }
                val treeBase = buildNovelTocTree(parsed.tocTree, kept.map { NovelTocLeaf(it.title, it.href) })
                // DB 中有而当前解析未覆盖的章节（扫描结果过期等）：追加为顶层叶子，目录完整。
                val keptHrefs = kept.map { it.href }.toSet()
                val dbOnly = dbChapters.filter { it.relativePath !in keptHrefs }
                val extraLeaves = dbOnly.map { NovelDetailLeaf(it.title, it.relativePath, it.id) }
                val extraNodes = dbOnly.mapIndexed { i, ch ->
                    NovelTocNode(ch.title, ch.relativePath, keptLeaves.size + i, emptyList(), "dbonly_$i")
                }
                leaves = keptLeaves + extraLeaves
                tree = treeBase + extraNodes
            } else {
                leaves = dbChapters.map { NovelDetailLeaf(it.title, it.relativePath, it.id) }
                tree = buildNovelTocTree(null, dbChapters.map { NovelTocLeaf(it.title, it.relativePath) })
            }
        } else {
            // P1-12: 非 EPUB（TXT 单文件/目录小说）此前**只**用 DB 章节生成目录。
            // 对单文件 TXT，DB 行可能还是旧版本用 fallbackSingleChapter 写入的「1 章」，
            // 而阅读器用流式索引能识别出 N 章 —— 详情页与阅读器因此长期不一致。
            // 这里对单文件 TXT 直接用与阅读器**同一份**流式索引（共享 LargeTxtIndexCache）
            // 生成目录，保证章名、章数、顺序与阅读器完全一致；索引失败才回退 DB。
            val liveChapters = if (n.format == NovelFormat.TXT && n.type == NovelType.SINGLE_FILE) {
                txtChaptersForDetail(n, dbChapters)
            } else {
                null
            }
            leaves = liveChapters
                ?: dbChapters.map { NovelDetailLeaf(it.title, it.relativePath, it.id) }
            tree = buildNovelTocTree(null, leaves.map { NovelTocLeaf(it.title, it.href) })
        }
        _tocLeaves.value = leaves
        _tocTree.value = tree
        expandablePaths = expandableTocPaths(tree)
        _tocExpanded.value = NovelDetailTocExpansion.resolve(tocExpansionStore, novelId, expandablePaths)
        _tocReady.value = true
        // ③ EPUB 且解析出非空树：写磁盘缓存，下次进入（含冷启动）秒开。
        if (fileFingerprint != null && tree.isNotEmpty()) {
            NovelTocCache.write(
                context = context,
                novelId = novelId,
                toc = NovelTocCache.CachedToc(
                    fingerprint = fileFingerprint,
                    tree = tree.map(NovelTocCache::toCachedNode),
                    leaves = leaves.map {
                        NovelTocCache.CachedLeaf(it.title, it.href, it.chapterId)
                    },
                ),
            )
        }
    }

    /**
     * 单文件 TXT 的**实时目录**（P1-12）：与阅读器共用同一份流式索引。
     *
     * 为什么详情页不能只信 DB：
     *  - 旧版本扫描器对 ≥4MB 的 TXT 只写一行 fallback（"书名"），该记录会一直留在库里；
     *  - 阅读器从不看 DB 的章节行，它自己用 `TxtNovelParser.indexStreaming` 得到 N 章；
     *  - 两者因此长期不一致（详情页 1 章、阅读器 277 章）。
     *
     * 现在详情页直接复用同一份索引（[LargeTxtIndexCache] 与阅读器/扫描器共享，
     * key 含 size+mtime+PARSE_VERSION），所以：
     *  - 章节名、数量、顺序与阅读器**必然一致**；
     *  - 文件未变时几乎零成本（读缓存），不会每次进详情页都重扫大文件；
     *  - 索引失败（文件不可读/过大）返回 null，调用方回退 DB，不阻断页面。
     */
    private fun txtChaptersForDetail(
        novel: Novel,
        dbChapters: List<NovelChapter>,
    ): List<NovelDetailLeaf>? = runCatching {
        val file = resolveNovelFile(novel.relativePath) ?: return@runCatching null
        val size = file.length()
        if (size <= 0L) return@runCatching null
        val mtime = file.lastModified()
        val key = file.uri.toString()
        val index = largeTxtIndexCache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)
            ?: TxtNovelParser.indexStreaming(UniFileByteSource(file), size).also { built ->
                // 与阅读器同一规则：只缓存完整读取结果的索引。
                if (built.totalBytes.toLong() == size) {
                    largeTxtIndexCache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, built)
                }
            }
        if (index.chapters.isEmpty()) return@runCatching null
        // 单文件 TXT 的各章共享 relativePath，阅读器用 sortIndex 定位；
        // 详情页只需要可读的章名列表（点击时按 index 跳章，由 TOC_CHAPTER + index 处理）。
        // 同时把扫描器写入的 DB 章节行 id 对应回来：统一章节统计里的「已读 a/b」与目录
        // 勾选依赖 readChapterIds（按章节 id 匹配），没有 id 时实时目录永远显示 0 已读。
        // 优先按「同下标 + 同标题」匹配（扫描器与阅读器共用同一份流式索引，顺序一致），
        // 下标对不上（旧版 DB 过期）时按同标题兜底，仍找不到则为 null（宁可不标已读）。
        val dbSamePath = dbChapters.filter { it.relativePath == novel.relativePath }
        val dbByTitle = dbSamePath.groupBy { it.title }
        index.chapters.mapIndexed { i, ch ->
            val id = dbSamePath.getOrNull(i)
                ?.takeIf { it.title == ch.title }
                ?.id
                ?: dbByTitle[ch.title]?.firstOrNull()?.id
            NovelDetailLeaf(ch.title, novel.relativePath, id)
        }
    }.getOrNull()

    private fun resolveNovelFile(relativePath: String): UniFile? {
        val uri = rootUri.value
        if (uri.isBlank()) return null
        return try {
            val root = UniFile.fromUri(context, uri.toUri())
            val novelDir = root?.findFile(LocalLibraryRoot.NOVEL_DIR)
            relativePath.split('/').fold(novelDir) { acc, segment -> acc?.findFile(segment) }
        } catch (_: Exception) {
            null
        }
    }

    fun toggleFavorite() {
        val current = novel.value ?: return
        viewModelScope.launch { repository.setFavorite(current.id, !current.favorite) }
    }

    fun markCompleted() {
        val current = novel.value ?: return
        val newStatus = if (current.readingStatus ==
            ReadingStatus.COMPLETED
        ) {
            ReadingStatus.READING
        } else {
            ReadingStatus.COMPLETED
        }
        viewModelScope.launch { repository.setReadingStatus(current.id, newStatus) }
    }

    fun rescan() {
        viewModelScope.launch { scanner.scan() }
    }

    /**
     * 重置本书的阅读进度（书籍本身保留）。
     *
     * 同时清空「整本进度 / 当前章节 / 章节级 read+position」，并清掉主页目录的展开状态
     * —— 进度都归零了，目录还停在之前展开的分支上会让人以为没重置干净。
     */
    fun resetProgress() {
        val id = novel.value?.id ?: return
        viewModelScope.launch {
            repository.resetReadingProgress(id)
            tocExpansionStore.clear(id)
            _tocExpanded.value = emptySet()
        }
    }

    fun deleteRecord(onDeleted: () -> Unit) {
        val current = novel.value ?: return
        viewModelScope.launchNonCancellable {
            scanner.deleteCoverCache(current.relativePath)
            repository.deleteNovel(current.id)
            // 删书时必须把该书的目录展开记录一并清掉，否则会永久残留无效状态
            // （需求二第 6 条：已删除的目录不应继续保留无效状态）。此前只清了进度，
            // 漏了这一步。
            tocExpansionStore.clear(current.id)
            // 章节排序方向按 novelId 持久化：同 SQLite rowid 复用风险，一并清掉。
            chapterSortStore.clear(current.id)
            _sortDescending.value = false
            // 目录树磁盘缓存同样要清：缓存文件名就是 novelId，而 SQLite 的 rowid 会被复用，
            // 留着会让"新书"命中"旧书"的目录树（指纹 size:lastModified 只能挡住大多数情况，
            // 同一本书的副本会同时满足）。invalidate() 此前没有任何调用点。
            NovelTocCache.invalidate(context, current.id)
            onDeleted()
        }
    }

    /**
     * 选项 A：**仅移出书架**——不删任何文件。
     *
     * 与书架列表页走**同一个业务入口** [UnifiedBookActionHandler.removeFromShelf]。
     * 上一轮此方法是直接 `repository.setOnShelf(...)`，等于详情页绕过了统一层，
     * 形成「书架页走统一服务、详情页走私有实现」的第二套逻辑 —— 这正是"小说端看起来
     * 和漫画端不一致"的根因之一。
     */
    fun removeFromShelf(onRemoved: () -> Unit) {
        val current = novel.value ?: return
        viewModelScope.launchNonCancellable {
            bookActions.removeFromShelf(
                listOf(BookshelfTarget.Novel(id = current.id, relativePath = current.relativePath)),
            )
            onRemoved()
        }
    }

    /**
     * 选项 B：**删除本地文件**。
     *
     * 与书架列表页走**同一个业务入口** [UnifiedBookActionHandler.deleteFiles]：
     * 路径校验、引用保护、失败保留记录、封面缓存清理、目录缓存与展开状态清理，
     * 全部由那一份规则统一决定，这里**不再**自己调 `LocalFileRemover` / `deleteNovel`。
     *
     * `launchNonCancellable`：删除文件是不可逆的 IO，一旦开始就必须跑完。
     * 旧实现是普通 `viewModelScope.launch`，用户点完删除立刻返回上一页会取消协程 →
     * 文件已删、数据库行未清（书架仍显示一本打不开的书）。
     */
    fun deleteFiles(onResult: (ShelfActionResult) -> Unit) {
        val current = novel.value ?: return
        viewModelScope.launchNonCancellable {
            val result = bookActions.deleteFiles(
                listOf(BookshelfTarget.Novel(id = current.id, relativePath = current.relativePath)),
            )
            onResult(result)
        }
    }

    companion object {
        val NOVEL_ID_KEY = CreationExtras.Key<Long>()

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                NovelDetailViewModel(get(NOVEL_ID_KEY)!!)
            }
        }
    }
}
