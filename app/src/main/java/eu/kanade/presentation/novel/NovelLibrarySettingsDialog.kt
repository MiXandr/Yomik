package eu.kanade.presentation.novel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import eu.kanade.presentation.components.TabbedDialog
import eu.kanade.presentation.components.TabbedDialogPaddings
import eu.kanade.tachiyomi.ui.novels.NovelLibraryCategory
import tachiyomi.domain.novel.model.NovelDisplayMode
import tachiyomi.domain.novel.model.NovelSort
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.RadioItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SortItem
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 小说书架的筛选/排序/显示设置对话框。
 *
 * 与漫画端（LibrarySettingsDialog）同一套容器组件与交互模式：
 * 使用共享的 TabbedDialog（筛选/排序/显示三 Tab），列表项复用
 * presentation-core 的 SettingsItems（RadioItem / SortItem / SettingsChipRow + FilterChip）。
 */
@Composable
fun NovelLibrarySettingsDialog(
    onDismissRequest: () -> Unit,
    category: NovelLibraryCategory,
    sortMode: NovelSort,
    sortAscending: Boolean,
    displayMode: NovelDisplayMode,
    onCategoryChange: (NovelLibraryCategory) -> Unit,
    onSortModeChange: (NovelSort) -> Unit,
    onToggleSortDirection: () -> Unit,
    onDisplayModeChange: (NovelDisplayMode) -> Unit,
) {
    TabbedDialog(
        onDismissRequest = onDismissRequest,
        tabTitles = listOf(
            stringResource(MR.strings.action_filter),
            stringResource(MR.strings.action_sort),
            stringResource(MR.strings.action_display),
        ),
    ) { page ->
        Column(
            modifier = Modifier
                .padding(vertical = TabbedDialogPaddings.Vertical)
                .verticalScroll(rememberScrollState()),
        ) {
            when (page) {
                0 -> FilterPage(
                    selected = category,
                    onSelect = onCategoryChange,
                )
                1 -> SortPage(
                    sortMode = sortMode,
                    sortAscending = sortAscending,
                    onSortModeChange = onSortModeChange,
                    onToggleSortDirection = onToggleSortDirection,
                )
                2 -> DisplayPage(
                    displayMode = displayMode,
                    onDisplayModeChange = onDisplayModeChange,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.FilterPage(
    selected: NovelLibraryCategory,
    onSelect: (NovelLibraryCategory) -> Unit,
) {
    NovelLibraryCategory.entries.forEach { option ->
        RadioItem(
            label = stringResource(option.labelRes()),
            selected = option == selected,
            onClick = { onSelect(option) },
        )
    }
}

@Composable
private fun ColumnScope.SortPage(
    sortMode: NovelSort,
    sortAscending: Boolean,
    onSortModeChange: (NovelSort) -> Unit,
    onToggleSortDirection: () -> Unit,
) {
    NovelSort.entries.forEach { mode ->
        SortItem(
            label = stringResource(mode.labelRes()),
            sortDescending = if (sortMode == mode) !sortAscending else null,
            onClick = {
                if (sortMode == mode) {
                    onToggleSortDirection()
                } else {
                    onSortModeChange(mode)
                }
            },
        )
    }
}

@Composable
private fun ColumnScope.DisplayPage(
    displayMode: NovelDisplayMode,
    onDisplayModeChange: (NovelDisplayMode) -> Unit,
) {
    SettingsChipRow(MR.strings.novel_display_mode) {
        val displayModes = listOf(
            MR.strings.action_display_grid to NovelDisplayMode.GRID,
            MR.strings.action_display_list to NovelDisplayMode.LIST,
        )
        displayModes.forEach { (titleRes, mode) ->
            FilterChip(
                colors = AppControlDefaults.filterChipColors(),
                selected = displayMode == mode,
                onClick = { onDisplayModeChange(mode) },
                label = { Text(stringResource(titleRes)) },
            )
        }
    }
}
