package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.dashboard.DashboardTab
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.novels.NovelsTab
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.servermanga.ServerMangaTab
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.FloatingNavigationBar
import tachiyomi.presentation.core.components.material.FloatingNavigationBarDefaults
import tachiyomi.presentation.core.components.material.FloatingNavigationBarItem
import tachiyomi.presentation.core.components.material.LocalBottomNavContentPadding
import tachiyomi.presentation.core.components.material.NavigationRail
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.floatingNavigationBarOccupiedHeight
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object HomeScreen : Screen() {

    private val librarySearchEvent = Channel<String>()
    private val openTabEvent = Channel<Tab>()
    private val showBottomNavEvent = Channel<Boolean>()

    /**
     * 桌面快捷方式「继续阅读」的信号通道。
     *
     * 与 [openTabEvent] 一样是进程级 `Channel`：快捷方式从 `MainActivity` 投递，
     * `HomeScreen` 的内容端收集。冷启动时 `MainActivity` 在 `handleIntentAction` 里发出信号，
     * 此时 `HomeScreen` 的收集协程尚未开始 —— 这是**安全的**，因为 `Channel` 是缓冲的
     * （`Channel.BUFFERED`），信号会留到收集端启动后再被投递，不会丢失。
     */
    private val continueReadingEvent = Channel<Unit>(Channel.BUFFERED)

    @Suppress("ConstPropertyName")
    private const val TAB_FADE_DURATION = 200

    @Suppress("ConstPropertyName")
    private const val TAB_NAVIGATOR_KEY = "HomeTabs"

    /**
     * 底部导航（左 → 右，**固定三项**）：漫画 / **仪表盘** / 小说。
     *
     * 依据用户本轮要求：「底部导航栏最终只保留三个入口，均匀分布；左侧漫画、中间仪表盘、
     * 右侧小说；移除底部导航栏原本的服务器可见性入口」。
     *
     * 因此这里**不再**按偏好动态增删条目：列表恒为三项，三项各占 1/3 宽度
     * （`NavigationBarItem` 默认 `weight(1f)`，且下方不再对仪表盘做特殊尺寸处理），
     * 任何一项都不会因为图标更大或标题更长而占据更多空间。
     *
     * 「服务器漫画」不再是底栏条目。它改为**漫画页顶部的分类切换**（本地漫画 / 服务器漫画），
     * 由 [SourcePreferences.showServerMangaInNavigation] 控制是否出现；切换时仍然是切换
     * Voyager 的 Tab（`LibraryTab` ⇄ `ServerMangaTab`），所以两侧页面状态、滚动位置与
     * 现有业务逻辑完全复用，没有新建数据源，也没有复制页面。
     */
    private val TABS: List<eu.kanade.presentation.util.Tab> = listOf(
        LibraryTab, // 左：漫画
        DashboardTab, // 中：仪表盘
        NovelsTab, // 右：小说
    )

    /** 视觉中心：底栏中间项（仪表盘）。仅用于"中间"语义，不再放大图标或改字号。 */
    private val centerTab: eu.kanade.presentation.util.Tab = DashboardTab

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
                        AnimatedContent(
                            targetState = tabNavigator.current,
                            transitionSpec = {
                                materialFadeThroughIn(
                                    initialScale = 1f,
                                    durationMillis = TAB_FADE_DURATION,
                                ) togetherWith
                                    materialFadeThroughOut(durationMillis = TAB_FADE_DURATION)
                            },
                            label = "tabContent",
                        ) {
                            tabNavigator.saveableState(key = "currentTab", it) {
                                it.Content()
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
                                FloatingNavigationBar {
                                    tabs.fastForEach { tab ->
                                        // 三项统一渲染：图标同尺寸、各占 1/3 宽度。
                                        NavigationBarItem(tab)
                                    }
                                }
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
            val currentTab = tabNavigator.current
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
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            // 「更新」栏目已按要求删除（UpdatesTab 已移除）。
                            // 通知深链与主屏快捷方式仍会发来 Tab.Updates，这里**回落到书架**：
                            // 那是用户查看"最近更新了什么"的实际位置（书架按最近更新排序），
                            // 而不是让链接落空、点了没反应。
                            Tab.Updates -> LibraryTab
                            Tab.History -> HistoryTab
                            is Tab.Browse -> {
                                if (it.toExtensions) {
                                    BrowseTab.showExtension()
                                }
                                BrowseTab
                            }
                            is Tab.More -> MoreTab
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
                launch {
                    continueReadingEvent.receiveAsFlow().collectLatest {
                        // 解析与跳转都在 IO/主线程交界处完成，失败只提示不崩溃。
                        resolveAndOpenContinueReading(context, navigator, tabNavigator)
                    }
                }
            }
        }
    }

    /**
     * 桌面快捷方式「继续阅读」的实际实现。
     *
     * ## 为什么复用仪表盘的同一套逻辑
     *
     * 需求要求"尽可能复用现有的阅读历史、阅读进度和继续阅读逻辑，不要额外创建一套独立的
     * 阅读记录机制"。仪表盘的「继续阅读」区块已经把这套口径定死了：
     *
     *  - 漫画：`HistoryRepository.getHistory("")` 只返回**每本漫画最近一次**的章节行（按
     *    `readAt` 倒序），再经 `ContinueComicsSourceFilter.localOnly` 剔除服务器漫画、
     *    经 `GetHiddenSpaceIds` 剔除隐藏空间。打开时走
     *    `DashboardViewModel.resolveComicOpen`（本地漫画先过
     *    `LocalComicOpenGuard` 的文件新鲜度守卫）。
     *  - 小说：`NovelLibraryStore.novels` 里 `lastReadAt != null` 的按时间倒序取第一本，
     *    用 `NovelReaderScreen` 打开 —— 阅读器自己会恢复到 `currentChapterPath` +
     *    `currentChapterPosition`。
     *
     * 因此这里**不新建任何记录**，只是把同一批数据源再取一次，取"最新的一条"。
     *
     * ## 漫画与小说混在一起时怎么选
     *
     * 需求是"上一次阅读的内容"，所以两类必须比较**同一个时间轴**：漫画用历史行的
     * `readAt`，小说用 `lastReadAt`，取两者中更晚的那个。这与仪表盘「继续阅读」混排排序
     * 的口径完全一致（见 `ContinueReadingSection` 的 `sortKey`）。
     *
     * ## 没有可恢复记录时
     *
     * 三条分支都兜住：查询异常 → 记日志；确实没有记录 → 提示一次并回到仪表盘。
     * 绝不会崩溃或卡在空白页（各数据源都包在 `runCatching` 里）。
     */
    private suspend fun resolveAndOpenContinueReading(
        context: android.content.Context,
        navigator: Navigator,
        tabNavigator: cafe.adriel.voyager.navigator.tab.TabNavigator,
    ) {
        // 解析全程在 IO 上跑：要读数据库、可能要碰文件系统（本地漫画守卫）。
        val target = ContinueReadingResolver(
            historyRepository = Injekt.get(),
            novelLibraryStore = Injekt.get(),
            getHiddenSpaceIds = Injekt.get(),
        ).resolve()

        when (target) {
            is ContinueReadingTarget.Comic -> {
                // 先切到漫画书架：这样从阅读器返回时落在书架上，而不是仪表盘。
                tabNavigator.current = LibraryTab
                // 与仪表盘的「继续阅读·漫画」同一套打开逻辑：本地漫画先过
                // LocalComicOpenGuard 的文件新鲜度守卫，文件被删/改名时退回详情页而不是报错。
                when (
                    val resolved = ContinueReadingComicOpener.resolve(
                        mangaId = target.mangaId,
                        chapterId = target.chapterId,
                    )
                ) {
                    is ContinueReadingComicOpener.Result.Read -> context.startActivity(
                        ReaderActivity.newIntent(context, resolved.mangaId, resolved.chapterId),
                    )
                    is ContinueReadingComicOpener.Result.OpenDetail ->
                        navigator.push(MangaScreen(resolved.mangaId))
                    ContinueReadingComicOpener.Result.Unavailable -> {
                        tabNavigator.current = DashboardTab
                        context.toast(MR.strings.shortcut_continue_reading_empty)
                    }
                }
            }
            is ContinueReadingTarget.Novel -> {
                tabNavigator.current = NovelsTab
                // 阅读器自己恢复 currentChapterPath + position，不从头开始。
                navigator.push(NovelReaderScreen(target.novelId))
            }
            ContinueReadingTarget.None -> {
                // 没有可恢复的记录：给一句明确提示，并回到仪表盘（不做无声无息的空操作）。
                tabNavigator.current = DashboardTab
                context.toast(MR.strings.shortcut_continue_reading_empty)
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
    private fun RowScope.NavigationBarItem(tab: eu.kanade.presentation.util.Tab) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        // 「漫画」槽位把 ServerMangaTab 也算作选中（它已不在底栏，见 [isSelectedSlot]）。
        val selected = isSelectedSlot(tabNavigator.current, tab)

        FloatingNavigationBarItem(
            selected = selected,
            onClick = {
                if (!selected) {
                    tabNavigator.current = tab
                } else {
                    scope.launch { tab.onReselect(navigator) }
                }
            },
            icon = {
                // 颜色由 FloatingNavigationBarItem 通过 LocalContentColor 下发，
                // 这里保持与 ServerMangaTab / LibraryTab 同一套着色逻辑。
                NavigationIconItem(
                    tab = tab,
                    iconSize = FloatingNavigationBarDefaults.IconSize,
                )
            },
        )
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
        BadgedBox(
            badge = {
                when {
                    // 「更新」栏目已删除（UpdatesTab 移除），因此这里不再有未读章节角标分支。
                    // 保留的是**扩展更新**角标：它属于「浏览/扩展」，与「更新」栏目无关。
                    BrowseTab::class.isInstance(tab) -> {
                        val count by produceState(initialValue = 0) {
                            Injekt.get<SourcePreferences>().extensionUpdatesCount.changes()
                                .collectLatest { value = it }
                        }
                        if (count > 0) {
                            Badge {
                                val desc = pluralStringResource(
                                    MR.plurals.update_check_notification_ext_updates,
                                    count = count,
                                    count,
                                )
                                Text(
                                    text = count.toString(),
                                    modifier = Modifier.semantics { contentDescription = desc },
                                )
                            }
                        }
                    }
                }
            },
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
    }

    suspend fun search(query: String) {
        librarySearchEvent.send(query)
    }

    suspend fun openTab(tab: Tab) {
        openTabEvent.send(tab)
    }

    /**
     * 桌面快捷方式「继续阅读」：请求恢复上一次阅读。
     *
     * 真正的解析放在 [Content] 的收集端做（那里能拿到 `Navigator` 和 `Context`，也能起协程），
     * 这里只发一个信号。用 `Channel` 而不是 `StateFlow`：同一个快捷方式连续点两次必须
     * 各触发一次，而不是被去重掉。
     */
    suspend fun openContinueReading() {
        continueReadingEvent.send(Unit)
    }

    suspend fun showBottomNav(show: Boolean) {
        showBottomNavEvent.send(show)
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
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
