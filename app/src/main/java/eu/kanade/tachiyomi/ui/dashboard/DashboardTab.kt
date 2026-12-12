package eu.kanade.tachiyomi.ui.dashboard

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.dashboard.DashboardScreenContent
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.servermanga.ServerMangaTab
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.novels.NovelDetailScreen
import eu.kanade.tachiyomi.ui.novels.NovelsTab
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 仪表盘 Tab —— 应用启动默认首页与阅读数据中心。
 *
 * 底部导航位置（左 → 右）：本地漫画 / 电脑漫画 / **仪表盘** / 小说 / 更多。
 * 视觉权重高于其它四项（独立选中容器 + 更大图标 + SemiBold），见 spec §0 / §5。
 */
data object DashboardTab : Tab {

    /** 再次点击已选中的仪表盘：重新拉取数据（阅读统计 / 书库 / 扫描状态）。 */
    private val refreshEvent = Channel<Unit>()

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            // index 仅作为 TabOptions 自身标识，不参与排序（显示顺序由 HomeScreen.TABS 决定）。
            // 4u 避免与 LibraryTab(1u)/NovelsTab(0u)/ServerMangaTab(2u)/HistoryTab(2u)/MoreTab(3u) 冲突。
            index = 4u,
            title = stringResource(MR.strings.label_dashboard),
            icon = rememberVectorPainter(Icons.Outlined.SpaceDashboard),
        )

    override suspend fun onReselect(navigator: Navigator) {
        refreshEvent.send(Unit)
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val tabNavigator = LocalTabNavigator.current
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val viewModel = viewModel<DashboardViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val snackbarHostState = remember { SnackbarHostState() }

        DashboardScreenContent(
            state = state,
            onRefresh = viewModel::refresh,
            // 快捷区跳转复用既有 Tab：只切换底栏选中项，不额外压栈（返回栈里不出现重复页面）。
            onOpenLocalComics = { tabNavigator.current = LibraryTab },
            onOpenComputerComics = { tabNavigator.current = ServerMangaTab },
            onOpenNovels = { tabNavigator.current = NovelsTab },
            // 阅读历史不在底栏（spec §0），沿用既有 shortcut 通道（与 MainActivity 的
            // SHORTCUT_HISTORY 走同一路径，行为一致）。
            onOpenHistory = { scope.launch { HomeScreen.openTab(HomeScreen.Tab.History) } },
            // 「更多」不再占底栏槽位（底栏固定 漫画/仪表盘/小说 三项），
            // 但「更多」页（分类/数据与储存/扩展/设置/关于）仍必须可达，
            // 因此按用户要求把它挂到仪表盘右上角的图标按钮上。
            // 这里切换的是同一个 Voyager Tab，页面状态与返回栈行为不变。
            onOpenMore = { tabNavigator.current = MoreTab },
            onOpenSearch = { navigator.push(GlobalSearchScreen()) },
            onOpenManga = { mangaId -> navigator.push(MangaScreen(mangaId)) },
            onOpenNovel = { novelId -> navigator.push(NovelDetailScreen(novelId)) },
            onResumeNovel = { novelId -> navigator.push(NovelReaderScreen(novelId)) },
            onResumeComic = { mangaId, chapterId ->
                // 与书架点击共用同一套「本地漫画有效章节判定」：本地漫画必须经
                // LocalComicOpenGuard 自愈解析，否则文件变动后打开会直接报「未找到章节」。
                scope.launch {
                    when (val target = viewModel.resolveComicOpen(mangaId, chapterId)) {
                        is ComicOpenTarget.ReadChapter -> context.startActivity(
                            ReaderActivity.newIntent(context, target.mangaId, target.chapterId),
                        )
                        is ComicOpenTarget.OpenDetail -> navigator.push(MangaScreen(target.mangaId))
                        ComicOpenTarget.Unavailable -> snackbarHostState.showSnackbar(
                            context.stringResource(MR.strings.local_comic_file_missing),
                        )
                    }
                }
            },
            onRescan = viewModel::rescan,
            snackbarHostState = snackbarHostState,
        )

        LaunchedEffect(Unit) {
            refreshEvent.receiveAsFlow().collect { viewModel.refresh() }
        }

        // 仪表盘是启动默认页：首帧数据到达后立刻放行启动屏（与其它 Tab 的 ready 语义一致），
        // 否则 MainActivity 的 splash 会一直等到 SPLASH_MAX_DURATION 超时才消失。
        LaunchedEffect(state) {
            if (state is DashboardState.Success) {
                (context as? MainActivity)?.ready = true
            }
        }
    }
}
