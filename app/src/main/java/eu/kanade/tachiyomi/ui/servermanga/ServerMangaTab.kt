package eu.kanade.tachiyomi.ui.servermanga

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.util.Tab
import eu.kanade.presentation.theme.ReadingCenterTheme
import eu.kanade.tachiyomi.ui.library.ComicLibraryPage
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.main.MainActivity
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 服务器漫画入口 —— 现在**只是漫画页的一个入口**，不再是一套独立页面。
 *
 * ## 为什么保留这个 Tab 对象
 *
 * 用户要求：本地漫画与服务器漫画共享同一个页面框架，点「服务器」只替换书架的数据内容。
 * 切换本身因此不再走 Tab 导航（切换栏直接改共享页面内的一个状态），但 [ServerMangaTab] 仍被
 * 多处引用，不能删除：
 *  - `HomeScreen.isSelectedSlot` 把它与 `LibraryTab` 视为同一个底栏槽位（否则从服务器书架
 *    看过来会出现"三个入口都没选中"）；
 *  - `DashboardTab` 的「服务器漫画」快捷入口直接切到它；
 *  - 通知深链等既有入口仍可能落到它。
 *
 * 所以它保留为 Tab 对象，但 [Content] 只是把**同一个** [ComicLibraryPage] 渲染出来，
 * 并把初始数据源预置为服务器：与 `LibraryTab.Content()` 是同一份页面代码，唯一的差别是
 * 首帧显示服务器书架。这样外部入口的落点行为不变（点「服务器漫画」进来就是服务器书架），
 * 而页面顶部结构、工具栏、底栏、切换栏全部与本地漫画页完全一致 —— 也正是用户要的
 * "同一个页面框架"。
 *
 * ## 服务器可见性关闭时的安全网
 *
 * 关闭「服务器可见性」后切换栏整条消失（连「本地」按钮都不渲染），用户将没有任何返程。
 * 因此这里显式回落到 [LibraryTab]；[ComicLibraryPage] 内部还有一层兜底（关闭时强制显示
 * 本地书架），两层保证"绝不会被困在服务器视图里"。
 */
data object ServerMangaTab : Tab {

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 2u,
            title = stringResource(MR.strings.label_computer_manga),
            icon = rememberVectorPainter(Icons.Outlined.Computer),
        )

    /** 再次点击已选中的「服务器漫画」Tab：页面已在共享框架里，无需重复压页。 */
    override suspend fun onReselect(navigator: Navigator) {
        // 无操作：服务器书架就是共享漫画页的一份数据内容（含自动重试）。
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val tabNavigator = LocalTabNavigator.current
        val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
        // 服务器可见性：关闭时由 HomeScreen 回落到本地漫画，这里再兜一层 ——
        // 即使因为瞬间状态竞争仍然组合到本页，也立即切回本地漫画（不显示服务器视图）。
        val serverVisible by sourcePreferences.showServerMangaInNavigation.collectAsState()
        LaunchedEffect(serverVisible) {
            if (!serverVisible) tabNavigator.current = LibraryTab
        }

        // 与 LibraryTab 同一个页面框架、同一份代码，只是首帧预置为服务器数据源。
        // 顶部结构、工具栏、切换栏、底栏全部由它提供，本 Tab 不再内嵌任何 Scaffold/TopAppBar。
        // 与本地漫画/小说/仪表盘同一个页面底色主题包装（同一个 ComicLibraryPage 框架）。
        ReadingCenterTheme {
            ComicLibraryPage(initialServerSource = true)
        }

        LaunchedEffect(Unit) {
            (context as? MainActivity)?.ready = true
        }
    }
}
