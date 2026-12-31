package eu.kanade.tachiyomi.ui.home

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.data.library.HiddenSpacePrivacyPolicy
import eu.kanade.tachiyomi.data.library.HiddenSpaceSession
import eu.kanade.tachiyomi.ui.dashboard.DashboardTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.novels.NovelsTab
import eu.kanade.tachiyomi.ui.servermanga.ServerMangaTab
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.FloatingNavigationBar
import tachiyomi.presentation.core.components.material.FloatingNavigationBarDefaults
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.NavigationRail
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.floatingNavigationBarOccupiedHeight
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

object HomeScreen : Screen() {

    private val librarySearchEvent = Channel<String>()

    // Buffered: a caller may post the tab switch right before its own screen is popped (the
    // global search screen does), so the event must survive until HomeScreen is composed again.
    private val openTabEvent = Channel<Tab>(Channel.BUFFERED)
    private val showBottomNavEvent = Channel<Boolean>()

    @Suppress("ConstPropertyName")
    private const val TAB_NAVIGATOR_KEY = "HomeTabs"

    /**
     * 底栏点击切页的滑动时长（毫秒）。既要能看见整页「滑过去」的切换过程（0.0.5-4 的瞬切
     * 让切换变得生硬、没有动效），又要让快速左右交替连点最左/最右 Tab 时每一次点击都能在
     * 很短时间内落到所点页（旧版默认弹簧动画跨两页较慢，每次点击只会打断上一段）。
     */
    private const val BOTTOM_BAR_TAP_SCROLL_MILLIS = 280

    /**
     * 「再次点击已选中的 Tab」只在所选 Tab 已提交超过该时长后才生效（防误触）。
     * 刚切到某个 Tab 后紧跟着的连点（例如从仪表盘点漫画时连点两下）不应被当成「再次点击
     * 已选中的漫画 Tab」而弹出筛选/排序/显示面板。
     */
    private const val RESELECT_MIN_STABLE_MILLIS = 500L

    /**
     * 横向滑动翻页的位置阈值（占页宽比例）。默认 0.5 要拖过一半屏幕宽才翻页，轻扫经常弹回
     * 原页（用户体感「要划两次才能划过来」）；调到 0.3 后拖过约三成页宽即可翻到下一页。
     */
    private const val PAGER_SNAP_POSITIONAL_THRESHOLD = 0.3f

    /**
     * 底部导航（左 → 右，固定三项）：漫画 → 仪表盘 → 小说（仪表盘居中）。
     *
     * 这个顺序同时也是 [HorizontalPager] 的页序：中间是启动默认页仪表盘；在仪表盘向左滑
     * 进入左侧的漫画，向右滑进入右侧的小说。底栏点击、滑动手势和外部 openTab 都操作同一个
     * PagerState。三项等宽，底栏只保留这三个入口。
     *
     * 「服务器漫画」仍属于漫画槽位：它作为漫画页顶部的数据源切换存在，并通过
     * [isSelectedSlot] 让底栏继续高亮漫画。
     */
    private val TABS: List<eu.kanade.presentation.util.Tab> = listOf(
        LibraryTab, // 左：漫画
        DashboardTab, // 中：仪表盘
        NovelsTab, // 右：小说
    )

    /**
     * 底部导航的选中判定。
     *
     * 「服务器漫画」虽然不在底栏里，但它仍属于**漫画**这一个槽位：从漫画页顶部切到服务器漫画后，
     * 底栏左项必须继续显示为选中状态，否则用户会看到"三个入口都没选中"。这里把
     * [ServerMangaTab] 与 [LibraryTab] 视为同一槽位，其余按类型精确比较。
     */
    private fun isSelectedSlot(
        current: cafe.adriel.voyager.navigator.tab.Tab,
        tab: eu.kanade.presentation.util.Tab,
    ): Boolean {
        if (tab::class == LibraryTab::class && current::class == ServerMangaTab::class) return true
        return current::class == tab::class
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        // 快捷方式「继续阅读」需要用 context 启动阅读器 Activity / 显示提示。
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        // 服务器可见性偏好：**不再**决定底栏条目数量（底栏恒为三项），
        // 而是决定漫画页顶部是否出现「本地漫画 / 服务器漫画」分类切换。
        // 这里仍然读取它，是为了让设置变更立即重组，并在下方把"入口关闭但页面还停在
        // 服务器漫画"的情况回落掉（否则会出现入口没了、页面还在的悬空状态）。
        val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
        val showServerManga by sourcePreferences.showServerMangaInNavigation.collectAsState()

        val tabs = TABS

        TabNavigator(
            // 启动默认进入仪表盘（spec §0）。
            tab = DashboardTab,
            key = TAB_NAVIGATOR_KEY,
        ) { tabNavigator ->
            val activeTab = tabNavigator.current
            // Server manga is a full-screen tab outside the three pager slots. It keeps its
            // original content and state; the pager (and its swipe gesture) is suspended while
            // it is active. The old MoreTab is gone: the reading-centre menu button now pushes
            // the single unified SettingsScreen directly.
            val extraTab = activeTab.takeIf { active -> tabs.none { it === active } }
            val pagerState = rememberPagerState(
                initialPage = tabs.indexOfFirst { isSelectedSlot(tabNavigator.current, it) }.coerceAtLeast(0),
                pageCount = { tabs.size },
            )
            // 由底栏点击触发的目标页（-1 = 无）。
            //
            // 底栏点击要保留「切换」的滑动动效，但不能像旧版那样每次都启动一段默认弹簧动画：
            // 快速左右交替连点最左/最右 Tab 时，旧版每次点击都打断上一段并重起一段跨两页的
            // 长弹簧，页面长期停在途中 —— 用户感受到的就是「按不过来、反应特别愚钝」。
            // 因此底栏点击单独用一段**短时长**的平移滑动（[BOTTOM_BAR_TAP_SCROLL_MILLIS]）：
            // 有整页滑动的切换感，也能在很短时间内落到所点页。外部入口（openTabEvent、返回键、
            // 侧栏、同名切换、仪表盘书库卡片等）不经过这里，仍用默认的 Pager 滑行动画。
            var quickTapTarget by remember { mutableIntStateOf(-1) }
            val bottomBarTapSpec = remember {
                tween<Float>(
                    durationMillis = BOTTOM_BAR_TAP_SCROLL_MILLIS,
                    easing = FastOutSlowInEasing,
                )
            }
            // 当前 Tab 被提交（切换）的时刻：用于「再次点击已选中的 Tab」的防误触。
            // 快速连点（如从仪表盘点漫画时连点两下）的第二下若落在已经静止的所点页上，
            // 不应被误判为「再次点击已选中的漫画 Tab」而弹出筛选/排序/显示面板。
            var tabCommitUptime by remember { mutableLongStateOf(0L) }

            // External tab changes (sidebar/shortcut/back/openTabEvent or a link on a page) are
            // animated by the same Pager that handles horizontal swipes.
            LaunchedEffect(tabNavigator.current) {
                tabCommitUptime = SystemClock.elapsedRealtime()
                val target = tabs.indexOfFirst { isSelectedSlot(tabNavigator.current, it) }
                // Check that the pager is really *resting* on the target, not merely that its
                // closest page equals it: an in-flight scroll to another page must be driven back
                // to the selected tab instead of being mistaken for an already-completed move.
                if (target >= 0 && !pagerRestingAt(pagerState, target)) {
                    if (quickTapTarget == target) {
                        // 底栏点击：短时长滑动，保留切换动效（见 quickTapTarget 的说明）。
                        quickTapTarget = -1
                        pagerState.animateScrollToPage(target, animationSpec = bottomBarTapSpec)
                    } else {
                        quickTapTarget = -1
                        pagerState.animateScrollToPage(target)
                    }
                } else {
                    quickTapTarget = -1
                }
            }
            // A user swipe or a programmatic page jump commits the Voyager Tab only when the
            // Pager actually settles, so hidden-space locking and tab state stay consistent.
            LaunchedEffect(pagerState) {
                snapshotFlow { pagerState.settledPage }
                    .distinctUntilChanged()
                    .collect { page ->
                        val target = tabs.getOrNull(page) ?: return@collect
                        // 只有 Pager 真正静止在该页（不是动画被打断后停在半路）才提交 Tab：
                        // 快速连点时上一条翻页动画会被打断，`settledPage` 会短暂变成「最近的页」，
                        // 若据此回写 Tab 就会把用户刚点下的目标改回去（最后一击不生效）。
                        if (pagerRestingAt(pagerState, page) && !isSelectedSlot(tabNavigator.current, target)) {
                            tabNavigator.current = target
                        }
                    }
            }
            // 横向滑动翻页用更低的「位置阈值」：拖过约三成页宽即可翻页（旧默认 0.5 要拖过半屏，
            // 轻扫容易弹回原页，需要再划一次）。只改用户手势的翻页判定，不影响底栏点击动画。
            val pagerFlingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                snapPositionalThreshold = PAGER_SNAP_POSITIONAL_THRESHOLD,
            )

            // Provide usable navigator to content screen
            CompositionLocalProvider(
                LocalNavigator provides navigator,
                // 悬浮胶囊叠加在内容之上，所以内容需要知道"底部要让出多少"，
                // 才能保证滚到末尾时最后一项不被胶囊压住。平板侧栏没有胶囊 → 0。
                LocalBottomNavContentPadding provides if (isTabletUi()) {
                    0.dp
                } else {
                    floatingNavigationBarOccupiedHeight()
                },
            ) {
                Scaffold(
                    startBar = {
                        if (isTabletUi()) {
                            NavigationRail {
                                tabs.fastForEach { tab ->
                                    MangaSourceNavigationRailItem(tab)
                                }
                            }
                        }
                    },
                    // 底部导航**不再占用 Scaffold 的 bottomBar 槽位**。
                    //
                    // 用户要求：「胶囊像是悬浮在内容上面」「胶囊下面不要留空，要能正常显示内容」。
                    // 放进 bottomBar 时，Scaffold 会为它预留整块高度，内容被整体抬升，
                    // 胶囊下方只剩系统手势区 —— 视觉上就是"胶囊下面一条空白带"。
                    //
                    // 现在改成把胶囊**叠加**在内容之上（见下方 content 里的 Box）。内容一直铺到
                    // 屏幕底边、从胶囊下方穿过；胶囊本身仍为内容保留底部可滚动余量，
                    // 所以滚到底时最后一项不会被永久遮住。
                    bottomBar = {},
                    contentWindowInsets = WindowInsets(0),
                ) { contentPadding ->
                    Box(
                        modifier = Modifier
                            .padding(contentPadding)
                            .consumeWindowInsets(contentPadding),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            key = { page -> tabs[page].key },
                            // Keep both neighbours composed before the drag starts. Otherwise the
                            // entering page can appear late on slower devices, which reads as a
                            // jump even though the pager offset itself is continuous.
                            beyondViewportPageCount = 1,
                            userScrollEnabled = extraTab == null,
                            flingBehavior = pagerFlingBehavior,
                        ) { page ->
                            val tab = tabs[page]
                            tabNavigator.saveableState(key = "homeTab-${tab.key}", tab) {
                                tab.Content()
                            }
                        }

                        if (extraTab != null) {
                            tabNavigator.saveableState(key = "homeTab-${extraTab.key}", extraTab) {
                                extraTab.Content()
                            }
                        }

                if (!isTabletUi()) {
                            val bottomNavVisible by produceState(initialValue = true) {
                                showBottomNavEvent.receiveAsFlow().collectLatest { value = it }
                            }
                            // 悬浮在内容之上：不参与内容布局测量，所以既不会把页面往上顶，
                            // 也不会在胶囊下方留出空白带。内容从胶囊下方穿过。
                            androidx.compose.animation.AnimatedVisibility(
                                visible = bottomNavVisible,
                                modifier = Modifier.align(Alignment.BottomCenter),
                                enter = expandVertically(expandFrom = Alignment.Top),
                                exit = shrinkVertically(shrinkTowards = Alignment.Top),
                            ) {
                                HomeFloatingNavigationBar(
                                    tabs = tabs,
                                    pagerState = pagerState,
                                    onSelect = { index ->
                                        val tab = tabs.getOrNull(index) ?: return@HomeFloatingNavigationBar
                                        // "Tap the already-selected tab again" is judged against
                                        // the pager's real resting page, not against the eagerly
                                        // updated TabNavigator.current. A repeated tap on the
                                        // Dashboard while a page switch is still animating is
                                        // therefore never reinterpreted as a reselect of whatever
                                        // tab happened to be selected before (the comics tab's
                                        // reselect opens the Filter/Sort/Display sheet).
                                        val atRestOnClickedPage = pagerRestingAt(pagerState, index)
                                        val wasCommitted = isSelectedSlot(tabNavigator.current, tab)
                                        val tabStable = SystemClock.elapsedRealtime() - tabCommitUptime >=
                                            RESELECT_MIN_STABLE_MILLIS
                                        if (atRestOnClickedPage && wasCommitted && tabStable) {
                                            scope.launch { tab.onReselect(navigator) }
                                        } else {
                                            if (!wasCommitted) {
                                                // 底栏点击：短时长滑动，LaunchedEffect 按 quickTapTarget 走快动画。
                                                quickTapTarget = index
                                                tabNavigator.current = tab
                                            } else if (!atRestOnClickedPage) {
                                                // 已经提交但 Pager 还在旅途（动画途中）：用短滑动落到所点页，
                                                // 避免旧动画继续把页面带走；保留切换动效。
                                                scope.launch {
                                                    pagerState.animateScrollToPage(
                                                        index,
                                                        animationSpec = bottomBarTapSpec,
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    onDragPosition = { fraction ->
                                        // Dragging the bar must not jump at the nearest-slot
                                        // threshold. Move the real Pager by the same fractional
                                        // offset as the finger, so the current and adjacent pages
                                        // translate together (exactly like a content swipe).
                                        val pageSize = pagerState.layoutInfo.pageSize
                                        if (pageSize > 0) {
                                            val current = pagerState.currentPage +
                                                pagerState.currentPageOffsetFraction
                                            val target = fraction.coerceIn(0f, (tabs.size - 1).toFloat())
                                            pagerState.dispatchRawDelta((target - current) * pageSize)
                                        }
                                    },
                                    onSettle = { index ->
                                        scope.launch { pagerState.animateScrollToPage(index) }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            val goToDefaultTab = { tabNavigator.current = DashboardTab }
            val goToLibraryTab = { tabNavigator.current = LibraryTab }

            // P1-17：切 Tab 时收回隐藏空间解锁态。
            //
            // 两个隐藏空间是**相互独立**的，因此按侧判定：某个隐藏空间一旦不再位于它自己的
            // 书架上，就收回它自己的解锁态。这样：
            //  - 在小说隐藏空间里切到漫画书架 → 小说侧锁定（旧缺陷：仍然解锁）；
            //  - 切到仪表盘/更多等非书架 Tab → 两侧都锁定；
            //  - 打开详情页/阅读器（同 Tab 内导航，`tabNavigator.current` 不变）→ 不触发，
            //    避免正常阅读被反复打断。
            //
            // 用 LaunchedEffect(currentTab) 而不是在导航回调里就地调用：底部导航、返回键、
            // 外部 openTab 三条入口都会改 `currentTab`，挂在状态变化上才不会漏掉任何一条。
            val hiddenSpaceSession = remember { Injekt.get<HiddenSpaceSession>() }
            val currentTab = activeTab
            LaunchedEffect(currentTab) {
                val targets = HiddenSpacePrivacyPolicy.lockTargetsForTab(
                    onNovelShelf = currentTab is NovelsTab,
                    onComicShelf = currentTab is LibraryTab,
                    novelUnlocked = hiddenSpaceSession.novelUnlocked.value,
                    comicUnlocked = hiddenSpaceSession.comicUnlocked.value,
                )
                if (targets.lockNovel) hiddenSpaceSession.lockNovel()
                if (targets.lockComic) hiddenSpaceSession.lockComic()
            }

            BackHandler(enabled = tabNavigator.current != DashboardTab, onBack = goToDefaultTab)

            LaunchedEffect(Unit) {
                launch {
                    // 书库搜索意图仍然直达「本地漫画」（这是书架自身的搜索，与默认 tab 无关）。
                    librarySearchEvent.receiveAsFlow().collectLatest {
                        goToLibraryTab()
                        LibraryTab.search(it)
                    }
                }
                launch {
                    openTabEvent.receiveAsFlow().collectLatest {
                        if (it is Tab.More) {
                            // Compatibility for the old "More" deep entry: there is no legacy
                            // MoreScreen any more, so it opens the unified settings home directly.
                            navigator.push(SettingsScreen())
                            return@collectLatest
                        }
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            // 桌面快捷方式「漫画书架 / 小说书架」：只切换底栏 Tab，
                            // 不压任何详情页/阅读器（与 onOpenLocalComics / onOpenNovels 同一落点）。
                            Tab.ComicShelf -> LibraryTab
                            Tab.NovelShelf -> NovelsTab
                        }

                        if (it is Tab.Library && it.mangaIdToOpen != null) {
                            navigator.push(MangaScreen(it.mangaIdToOpen))
                        }
                    }
                }
            }
        }
    }

    /**
     * 底部导航项（悬浮胶囊形态，三项统一，无特殊项）。
     *
     * ## 为什么不再用 Material3 的 `NavigationBarItem`
     *
     * 原版 Mihon 点击「更多」时有明显的动态反馈，而 Yomik 外观一致却没有。根因不在
     * `anim_more_enter.xml` 本身（它确实是一份完整的 animated-vector，`MoreTab.options`
     * 也正确地把 `isSelected` 喂给了 `rememberAnimatedVectorPainter`），而在于**这个反馈
     * 完全依赖动画矢量图的播放**：
     *
     *  - `rememberAnimatedVectorPainter(image, atEnd = isSelected)` 只有在**重组时拿到新的
     *    `atEnd` 值**才会从头播放。Material3 的 `NavigationBarItem` 内部会把 icon 槽位包进
     *    自己的 `AnimatedIcon`（交叉淡入淡出），在某些版本/低端机上，图标槽的**位置**是稳定的，
     *    交叉淡入淡出会先显示新图标、再让矢量动画追上来 —— 观感就是"没有动画，只是换了个图标"。
     *  - 更深一层：本项目底栏原先用的是自定义 `NavigationBar`（`Surface` + `Row`，80dp），
     *    而不是 Material3 的 `NavigationBar`。`NavigationBarItem` 的选中态指示器依赖
     *    Material3 `NavigationBar` 提供的 `LocalIndicatorColor`/布局参数，脱离它之后
     *    选中态只剩图标换色，**没有任何位移动画**。
     *
     * 因此改用 [FloatingNavigationBarItem]：选中块、图标颜色、图标缩放三者的动画都在
     * 我们自己的代码里显式驱动，与实现无关，保证"点了就有反馈"。
     * compensated：图标内部的 animated-vector 仍然照常接收 `isSelected`，两者叠加不冲突。
     */
    @Composable
    private fun HomeFloatingNavigationBar(
        tabs: List<eu.kanade.presentation.util.Tab>,
        pagerState: PagerState,
        onSelect: (Int) -> Unit,
        onDragPosition: (Float) -> Unit,
        onSettle: (Int) -> Unit,
    ) {
        // Fractional page position keeps the moving slab glued to both a content swipe and a
        // bar drag; no independent position animation can drift out of sync with the Pager.
        val selectedPosition = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
            .coerceIn(0f, (tabs.size - 1).toFloat())
        val selectedTint = MaterialTheme.colorScheme.onSurface
        val idleTint = MaterialTheme.colorScheme.onSurfaceVariant
        FloatingNavigationBar(
            itemCount = tabs.size,
            selectedIndex = pagerState.currentPage,
            selectedPosition = selectedPosition,
            onSelect = onSelect,
            onDragPosition = onDragPosition,
            onSettle = onSettle,
        ) { index, selected ->
            NavigationIconItem(
                tab = tabs[index],
                iconSize = FloatingNavigationBarDefaults.IconSize,
                tint = if (selected) selectedTint else idleTint,
            )
        }
    }

    /**
     * True only when the home pager is idle and exactly on [index].
     *
     * [PagerState.currentPage] alone is not enough: while an animated page change is in flight
     * it already reports the destination page even though the pager is still scrolling, and a
     * swipe that is still settling may momentarily report the old page. Requiring an idle pager
     * with zero offset makes every navigation decision use the page the user can actually see.
     */
    private fun pagerRestingAt(pagerState: PagerState, index: Int): Boolean {
        return !pagerState.isScrollInProgress &&
            pagerState.currentPage == index &&
            abs(pagerState.currentPageOffsetFraction) < 1e-4f
    }

    /**
     * 平板 / 横屏的导航侧栏项。
     *
     * 与底栏使用**完全相同**的选中判定（[isSelectedSlot]）与图标尺寸，
     * 因此"服务器漫画也算漫画槽位选中"这条规则在两种布局下一致。
     */
    @Composable
    private fun MangaSourceNavigationRailItem(tab: eu.kanade.presentation.util.Tab) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = isSelectedSlot(tabNavigator.current, tab)
        androidx.compose.material3.NavigationRailItem(
            selected = selected,
            onClick = {
                if (!selected) {
                    tabNavigator.current = tab
                } else {
                    scope.launch { tab.onReselect(navigator) }
                }
            },
            icon = { NavigationIconItem(tab, iconSize = FloatingNavigationBarDefaults.IconSize) },
            label = {
                Text(
                    text = tab.options.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            alwaysShowLabel = true,
        )
    }

    @Composable
    private fun NavigationIconItem(
        tab: eu.kanade.presentation.util.Tab,
        iconSize: Dp,
        /** 图标着色；null = 沿用 Material3 默认（由 NavigationBarItem 的 contentColor 决定）。 */
        tint: Color? = null,
    ) {
        if (tint != null) {
            Icon(
                painter = tab.options.icon!!,
                contentDescription = tab.options.title,
                modifier = Modifier.size(iconSize),
                tint = tint,
            )
        } else {
            Icon(
                painter = tab.options.icon!!,
                contentDescription = tab.options.title,
                modifier = Modifier.size(iconSize),
            )
        }
    }

    suspend fun search(query: String) {
        librarySearchEvent.send(query)
    }

    suspend fun openTab(tab: Tab) {
        openTabEvent.send(tab)
    }

    /**
     * Non-suspending variant of [openTab] for callers whose coroutine scope is cancelled as they
     * leave (e.g. a pushed screen popping itself right after requesting the tab switch). With the
     * buffered channel above the event is retained until HomeScreen collects it.
     */
    fun openTabNow(tab: Tab) {
        openTabEvent.trySend(tab)
    }

    suspend fun showBottomNav(show: Boolean) {
        showBottomNavEvent.send(show)
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object More : Tab

        /**
         * 桌面快捷方式「漫画书架」：直接回到漫画书架。
         *
         * 单独开一个分支而不是复用 [Library]，是为了语义清晰：[Library] 是"书架（可能附带
         * 要打开的漫画）"，本项是"只进书架、不打开任何东西"。两者在 openTabEvent 里
         * 落到同一个 [LibraryTab]，但本项**不会**触发任何详情页压栈。
         */
        data object ComicShelf : Tab

        /**
         * 桌面快捷方式「小说书架」：直接回到小说书架。
         *
         * 与 [ComicShelf] 对称：只切 Tab，不压任何详情页/阅读器。
         */
        data object NovelShelf : Tab
    }
}
