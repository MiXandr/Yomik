package eu.kanade.presentation.more

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 「更多」页入口列表。
 *
 * ## 本轮删除的两项（用户明确要求）
 *
 *  - **统计**（`label_stats` → `StatsScreen`）：整栏目移除；
 *  - **更新**（`label_recent_updates` → `UpdatesScreen`，含未读章节数角标）：整栏目移除。
 *
 * 删除的不只是这里的两行 UI，还有它们的**关联逻辑**（否则会留下孤立代码）：
 *  - `MoreTab` 不再构造 `updatesBadgeCount`，因此该页不再订阅
 *    `LibraryPreferences.newShowUpdatesCount` / `newUpdatesCount` 两条偏好；
 *  - 「更新」入口消失后，章节更新仍然由书架的下拉/工具栏刷新与后台更新任务驱动，
 *    **更新能力本身没有被删除**，只是不再有一个独立的「最近更新」列表页入口。
 *
 * 保留下来的入口（未在本轮删除范围内）：
 *  分类 / 数据与储存 / 扩展 / 设置 / 关于。
 */
@Composable
fun MoreScreen(
    onClickCategories: () -> Unit,
    onClickDataAndStorage: () -> Unit,
    onClickSettings: () -> Unit,
    onClickAbout: () -> Unit,
    onClickExtensions: () -> Unit,
) {
    Scaffold { contentPadding ->
        ScrollbarLazyColumn(contentPadding = contentPadding) {
            item {
                LogoHeader(
                    iconPadding = PaddingValues(vertical = 32.dp),
                )
            }
            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.categories),
                    icon = Icons.AutoMirrored.Outlined.Label,
                    onPreferenceClick = onClickCategories,
                )
            }
            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.label_data_storage),
                    icon = Icons.Outlined.Storage,
                    onPreferenceClick = onClickDataAndStorage,
                )
            }

            item { HorizontalDivider() }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.label_extensions),
                    icon = Icons.Outlined.Extension,
                    onPreferenceClick = onClickExtensions,
                )
            }

            item { HorizontalDivider() }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.label_settings),
                    icon = Icons.Outlined.Settings,
                    onPreferenceClick = onClickSettings,
                )
            }
            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.pref_category_about),
                    icon = Icons.Outlined.Info,
                    onPreferenceClick = onClickAbout,
                )
            }
        }
    }
}
