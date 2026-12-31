package eu.kanade.tachiyomi.ui.library

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.util.Tab
import eu.kanade.presentation.theme.ReadingCenterTheme
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 漫画 Tab（底部导航左侧槽位）。
 *
 * ## 页面本体在 [ComicLibraryPage]
 *
 * 用户要求：本地漫画书架与服务器漫画书架共享**同一个**页面框架，点「服务器」只替换书架的
 * 数据内容；标题、工具栏、状态栏区域、背景、底栏一律不动，切换数据源不能整页重建/闪烁/跳动。
 *
 * 因此"本地漫画"与"服务器漫画"不能再是两个独立 Tab 页面，而必须是同一个页面里的两个数据源。
 * 本 Tab 只负责底部导航的身份（标题、图标）以及两个**外部意图通道**（书库搜索、再次点击
 * 已选中 Tab 时打开筛选面板），页面全部内容由 [ComicLibraryPage] 提供；
 * [eu.kanade.tachiyomi.ui.servermanga.ServerMangaTab] 渲染的也是同一个 [ComicLibraryPage]，
 * 只是首帧预置为服务器数据源 —— 一份实现，两个入口。
 */
data object LibraryTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_library_enter)
            return TabOptions(
                index = 1u,
                // 页面/底栏标题统一为「漫画」：它现在是"本地 + 服务器"同一个漫画页，
                // 再叫「本地漫画」会与实际内容不符（服务器书架也在这个页面里）。
                title = stringResource(MR.strings.label_local_manga),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        // Never suspend waiting for the library page: a reselect request belongs to the tap
        // that produced it. If the page is not composed to receive it right now (or the user
        // has already navigated elsewhere), drop it instead of leaving it queued in the channel
        // to pop the Filter/Sort/Display sheet at some later, unrelated moment.
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        // 默认显示本地书架；页面内顶部的切换栏负责在本地 / 服务器之间切换数据源。
        // 两个事件流仍由本 Tab 持有（与旧实现同一套通道），只是交给页本体去消费。
        // remember：`Channel.receiveAsFlow()` 每个 Channel 只允许取一次，重组时重复取会抛异常。
        val searchEvents = remember { queryEvent.receiveAsFlow() }
        val settingsSheetEvents = remember { requestSettingsSheetEvent.receiveAsFlow() }
        // 与仪表盘共用同一套页面底色（深色下为 #0C0D0F，AMOLED 下为纯黑）；
        // 书库页不再单独使用主题 background，避免与仪表盘/小说之间出现色差。
        ReadingCenterTheme {
            ComicLibraryPage(
                searchEvents = searchEvents,
                settingsSheetEvents = settingsSheetEvents,
            )
        }
    }

    // For invoking search from other screen
    private val queryEvent = Channel<String>()
    suspend fun search(query: String) = queryEvent.send(query)

    // For opening the settings sheet from the bottom navigation's "tap the selected tab again".
    // RENDEZVOUS + trySend: delivered immediately only while the library page is collecting;
    // never buffered, so no stale event can surface on another tab later.
    private val requestSettingsSheetEvent = Channel<Unit>()
    private fun requestOpenSettingsSheet() {
        requestSettingsSheetEvent.trySend(Unit)
    }
}
