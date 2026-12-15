package eu.kanade.tachiyomi.ui.more

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.runtime.Composable
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.more.MoreScreen
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object MoreTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_more_enter)
            return TabOptions(
                index = 3u,
                title = stringResource(MR.strings.label_more),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        navigator.push(SettingsScreen())
    }

    /**
     * 「统计」与「更新」两个入口已按要求删除，因此这里不再有 `onClickStats` /
     * `onClickUpdates` 回调，也不再计算未读章节角标（`newUpdatesCount()`）。
     *
     * 角标的移除是**必要的连带改动**：它靠 `produceState` + `combine` 持续订阅
     * `LibraryPreferences.newShowUpdatesCount` / `newUpdatesCount`。入口没了还留着订阅，
     * 就是一条永远不会被看到的常驻数据流 —— 属于「删了 UI 却留下孤立逻辑」。
     *
     * ## 0.0.2：删除「扩展 / 插件」入口（需求 6）
     *
     * 「更多」页里与插件相关的最后一项（`label_extensions` → `ExtensionsScreen`）已删除，
     * 因此这里不再有 `onClickExtensions` 回调，也不再 import `ExtensionsScreen`。
     * 「更多」页现在只剩：分类 / 数据与储存 / 设置 / 关于。
     *
     * **刻意保留** `ExtensionsScreen` 与 `ExtensionsTab` 类本身：它们仍被 `BrowseTab` 引用，
     * 而 `BrowseTab` 已不在底部导航。删掉类会直接编译失败，超出「清理『更多』页插件入口」
     * 的需求范围；真正被清理的是「更多」页上的入口、图标与回调。
     *
     * ## 关联逻辑一并清理（不是只删 UI）
     *
     *  - `UpdatesScreen` / `UpdatesTab` / `UpdatesViewModel` / `UpdatesSettingsViewModel`
     *    以及 `presentation/updates` 包下的全部文件都已移除（它们已无任何引用）；
     *  - `shortcuts.xml` 的「最近更新」快捷方式移除；
     *  - `HomeScreen` 的未读章节角标分支移除。
     *
     * **刻意保留**：
     *  - `Constants.SHORTCUT_UPDATES` 与其在 `MainActivity` 的映射 —— 升级前已存在于用户
     *    桌面的旧快捷方式、以及已经发出的新章节通知都还会发来这个 action，
     *    删除映射会让它们变成死链；现在它回落到书架（按最近更新排序，正是查看新章节的位置）；
     *  - 章节更新能力本身（后台更新任务、书架下拉刷新、通知）—— 本轮只删「更新列表页」入口。
     */
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        MoreScreen(
            onClickCategories = { navigator.push(CategoryScreen()) },
            onClickDataAndStorage = { navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage)) },
            onClickSettings = { navigator.push(SettingsScreen()) },
            onClickAbout = { navigator.push(SettingsScreen(SettingsScreen.Destination.About)) },
        )
    }
}
