package eu.kanade.presentation.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.HomeTabLayoutDefaults
import eu.kanade.presentation.dashboard.components.ContinueReadingSection
import eu.kanade.presentation.dashboard.components.DashboardHeader
import eu.kanade.presentation.dashboard.components.LibraryStatusSection
import eu.kanade.presentation.dashboard.components.MyComicLibraryCard
import eu.kanade.presentation.dashboard.components.MyNovelLibraryCard
import eu.kanade.presentation.dashboard.components.ReadingStatsCard
import eu.kanade.presentation.dashboard.components.StatChartsSection
import eu.kanade.presentation.theme.LocalReadingCenterColors
import eu.kanade.presentation.theme.ReadingCenterTheme
import eu.kanade.tachiyomi.ui.dashboard.DashboardState
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.ResponsivePullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.rememberRefreshIndicator
import tachiyomi.presentation.core.components.material.rememberReverseFirstOverscrollEffect
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * 仪表盘内容（纯 UI，无副作用：状态由外部传入，事件全部通过回调上抛）。
 *
 * 结构（spec §4，自上而下纵向滚动）：
 *  1. 顶部标题 / 日期 / 搜索 / 设置入口（轻量，不占大块）
 *  2. 核心数据卡：今日 / 本周 / 本月 / 累计 + 今日章节 / 累计章节 + 连续天数 / 最长连续
 *  3. 活动图表：最近 7 天柱状 + 最近 30 天热力条 + 漫画/小说时长对比
 *  4. 继续阅读：漫画、小说各一组
 *  5. 我的漫画书库 / 我的小说书库（分开统计）
 *  6. 书库状态（漫画/小说扫描各自状态、上次扫描时间、异常/缺失项）
 *
 * 每一块数据都独立可空：某块为 null 时只渲染该块的空态，其余块照常显示。
 */
@Composable
fun DashboardScreenContent(
    state: DashboardState,
    onRefresh: () -> Unit,
    onOpenLocalComics: () -> Unit,
    onOpenNovels: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMore: () -> Unit,
    onResumeNovel: (Long) -> Unit,
    onResumeComic: (Long, Long) -> Unit,
    onRescan: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    ReadingCenterTheme {
        DashboardScreenOnPalette(
            state = state,
            onRefresh = onRefresh,
            onOpenLocalComics = onOpenLocalComics,
            onOpenNovels = onOpenNovels,
            onOpenSearch = onOpenSearch,
            onOpenMore = onOpenMore,
            onResumeNovel = onResumeNovel,
            onResumeComic = onResumeComic,
            onRescan = onRescan,
            snackbarHostState = snackbarHostState,
        )
    }
}

@Composable
private fun DashboardScreenOnPalette(
    state: DashboardState,
    onRefresh: () -> Unit,
    onOpenLocalComics: () -> Unit,
    onOpenNovels: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMore: () -> Unit,
    onResumeNovel: (Long) -> Unit,
    onResumeComic: (Long, Long) -> Unit,
    onRescan: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val refreshing = (state as? DashboardState.Success)?.refreshing == true
    val refreshIndicator = rememberRefreshIndicator(
        externalRefreshing = refreshing,
        onRefresh = onRefresh,
    )
    val readingCenterColors = LocalReadingCenterColors.current

    // 滚动性能（2026-11-29）：这里**不再**套一层 Scaffold。
    //
    // 旧实现是本页再包一个 `Scaffold(snackbarHost = ...)`。外层 `HomeScreen` 的 Scaffold 用
    // `contentWindowInsets = WindowInsets(0)`（顶部内边距恒为 0，状态栏内边距原本是**由内层
    // Scaffold 的默认 systemBars insets 提供**的）。这一层多带来三个纯开销、且都挂在滚动
    // 列表的**父链**上：
    //  1. 一个 `SubcomposeLayout`（Scaffold 的实现方式）——每个滚动帧的 measure 都要重走一遍
    //     子组合 / place 逻辑；
    //  2. 一个额外的 `Surface`（多一层绘制节点 + 背景绘制）；
    //  3. 一个 `Modifier.nestedScroll(TopAppBarDefaults.pinnedScrollBehavior().nestedScrollConnection)`
    //     ——本页**没有 topBar**，该 connection 不会做任何事，却仍在每次手势的 NestedScroll
    //     派发链上被调用。
    //
    // 等价替代：状态栏内边距改成显式的 `windowInsetsPadding(WindowInsets.statusBars)`（旧行为
    // 就是内层 Scaffold 的 top inset），Snackbar 用 `Box` + `SnackbarHost` 叠在内容之上
    // （Scaffold 内部也只是这么放）。这样列表的父链只剩 PullRefresh 一层 Box。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(readingCenterColors.page)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        ResponsivePullRefresh(
            refreshing = refreshIndicator.refreshing,
            enabled = true,
            onRefresh = refreshIndicator.onRefresh,
            modifier = Modifier.fillMaxSize(),
            // 状态栏内边距已经由外层 Box 施加，指示器直接贴在该 Box 顶部即可（与旧实现
            // 「contentPadding.top 同时下移内容与指示器」的最终位置一致）。
            indicatorPadding = PaddingValues(0.dp),
        ) {
            when (state) {
                DashboardState.Loading -> LoadingScreen()
                is DashboardState.Success -> DashboardContent(
                    state = state,
                    onOpenLocalComics = onOpenLocalComics,
                    onOpenNovels = onOpenNovels,
                    onOpenSearch = onOpenSearch,
                    onOpenMore = onOpenMore,
                    onResumeNovel = onResumeNovel,
                    onResumeComic = onResumeComic,
                    onRescan = onRescan,
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun DashboardContent(
    state: DashboardState.Success,
    onOpenLocalComics: () -> Unit,
    onOpenNovels: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMore: () -> Unit,
    onResumeNovel: (Long) -> Unit,
    onResumeComic: (Long, Long) -> Unit,
    onRescan: () -> Unit,
) {
    // 反向滑动优先：边缘拉伸（stretch）在做完释放之前会吃掉反向拖拽，
    // 这是"触顶后反向滑动要等一下才跟手"的直接原因（详见 ReverseFirstOverscrollEffect 的说明）。
    val overscrollEffect = rememberReverseFirstOverscrollEffect()
    // 内容起始位置由父级 `windowInsetsPadding(WindowInsets.statusBars)` 决定；
    // 底部由**悬浮胶囊**承担 —— 它叠加在内容之上、不占 Scaffold 的 bottomBar，
    // 所以这里必须自己加上 `LocalBottomNavContentPadding`，否则滚到底时
    // 最后一块卡片会被胶囊压住（平板无胶囊时为 0，天然安全）。
    val bottomNavPadding = LocalBottomNavContentPadding.current
    // Read each block once before building the item lambdas. The item lambdas then capture only
    // the value they render, so an update to one block (scan status, library counts, a new reading
    // session...) no longer invalidates every item of the list.
    val readingStats = state.readingStats
    val continueComics = state.continueComics
    val continueNovels = state.continueNovels
    val novelRootUri = state.novelRootUri
    val comicLibrary = state.comicLibrary
    val novelLibrary = state.novelLibrary
    val comicScan = state.comicScan
    val novelScan = state.novelScan
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        overscrollEffect = overscrollEffect,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        contentPadding = PaddingValues(bottom = bottomNavPadding),
    ) {
        item(key = "header") {
            Column {
                DashboardHeader(onOpenSearch = onOpenSearch, onOpenMore = onOpenMore)
                // 与漫画来源切换栏、小说分类栏共用的 48dp 二级控制区。
                // 仪表盘在这里没有额外控件，但保留同一布局占位，使首张内容卡
                // 和两个书库的首行作品始终从同一垂直锚点开始，切换板块不上下跳动。
                Spacer(modifier = Modifier.height(HomeTabLayoutDefaults.SecondaryHeaderHeight))
            }
        }

        item(key = "stats") {
            ReadingStatsCard(stats = readingStats)
        }

        item(key = "charts") {
            StatChartsSection(stats = readingStats)
        }

        item(key = "continue") {
            ContinueReadingSection(
                comics = continueComics,
                novels = continueNovels,
                novelRootUri = novelRootUri,
                onOpenComic = onResumeComic,
                onOpenNovel = onResumeNovel,
            )
        }

        item(key = "comic_library") {
            MyComicLibraryCard(summary = comicLibrary, onOpen = onOpenLocalComics)
        }

        item(key = "novel_library") {
            MyNovelLibraryCard(summary = novelLibrary, onOpen = onOpenNovels)
        }

        item(key = "status") {
            LibraryStatusSection(
                comicScan = comicScan,
                novelScan = novelScan,
                comicSummary = comicLibrary,
                novelSummary = novelLibrary,
                onRescan = onRescan,
            )
        }

        item(key = "footer") {
            // 底部留白：避免最后一张卡贴住底栏
            Spacer(modifier = Modifier.height(MaterialTheme.padding.extraLarge))
        }
    }
}
