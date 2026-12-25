package eu.kanade.presentation.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.TabbedDialog
import eu.kanade.presentation.components.TabbedDialogPaddings
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryReadingFilter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.BaseSortItem
import tachiyomi.presentation.core.components.RadioItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.components.SortItem
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 设置面板中 Tab 行以下的内容高度，取所有页面/状态中最高的状态：
 * 显示页（非列表模式，四种显示方式 chip + 每行数量滑杆）的 254dp。
 * 过滤页、排序页以及隐藏滑杆的列表显示状态都在同一高度内底部留白，
 * 防止 Tab 或显示模式切换时 sheet 上沿与下方内容移动。
 */
private val LibrarySettingsPageHeight = 254.dp

/**
 * 漫画书库与小说书库共用的设置面板骨架（筛选 / 排序 / 显示）。
 *
 * 两个书库只在“排序选项及回调”上不同；筛选条件、单选控件、显示模式芯片、
 * 每行数量滑杆、Tab 容器、滚动和内边距全部由这里同一份代码生成，避免再次漂移。
 * 排序页由调用方传入 [sortPage]（使用本文件的 [LibrarySortPage] 渲染），保证各书库
 * 自己的排序数据字段可以保留，但选项行的组件、间距与方向反馈完全相同。
 */
@Composable
fun LibrarySettingsDialogContent(
    onDismissRequest: () -> Unit,
    selectedFilter: LibraryReadingFilter?,
    onFilterChange: (LibraryReadingFilter?) -> Unit,
    sortPage: @Composable ColumnScope.() -> Unit,
    displayMode: LibraryDisplayMode,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    columns: Int?,
    onColumnsChange: ((Int) -> Unit)?,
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
                .height(LibrarySettingsPageHeight)
                .padding(vertical = TabbedDialogPaddings.Vertical)
                .verticalScroll(rememberScrollState()),
        ) {
            when (page) {
                0 -> LibraryFilterPage(selected = selectedFilter, onSelect = onFilterChange)
                1 -> sortPage()
                2 -> LibraryDisplayPage(
                    displayMode = displayMode,
                    onDisplayModeChange = onDisplayModeChange,
                    columns = columns,
                    onColumnsChange = onColumnsChange,
                )
            }
        }
    }
}

/** 三选一阅读状态：只保留 未读 / 阅读中 / 已完成，点当前项可取消。 */
@Composable
fun LibraryFilterPage(
    selected: LibraryReadingFilter?,
    onSelect: (LibraryReadingFilter?) -> Unit,
) {
    LibraryReadingFilter.entries.forEach { filter ->
        RadioItem(
            label = stringResource(filter.labelRes()),
            selected = selected == filter,
            onClick = { onSelect(if (selected == filter) null else filter) },
        )
    }
}

fun LibraryReadingFilter.labelRes(): StringResource = when (this) {
    LibraryReadingFilter.UNREAD -> MR.strings.library_filter_unread
    LibraryReadingFilter.READING -> MR.strings.library_filter_reading
    LibraryReadingFilter.COMPLETED -> MR.strings.library_filter_completed
}

/** 排序选项的显示描述；[refreshIconWhenSelected] 只用于漫画的“随机”排序。 */
data class LibrarySortOption<out T>(
    val label: StringResource,
    val value: T,
    val refreshIconWhenSelected: Boolean = false,
)

/**
 * 与漫画书库完全一致的排序页。普通项选中后再次点击翻转当前方向；
 * 带刷新图标的特殊项（漫画随机排序）每次点击都由调用方的 [onSelect] 重新洗牌。
 */
@Composable
fun <T> LibrarySortPage(
    options: List<LibrarySortOption<T>>,
    selected: T,
    descending: Boolean,
    onSelect: (T) -> Unit,
    onToggleDirection: () -> Unit,
) {
    options.forEach { option ->
        val isSelected = option.value == selected
        val label = stringResource(option.label)
        if (option.refreshIconWhenSelected) {
            BaseSortItem(
                label = label,
                icon = Icons.Default.Refresh.takeIf { isSelected },
                onClick = { onSelect(option.value) },
            )
        } else {
            SortItem(
                label = label,
                sortDescending = descending.takeIf { isSelected },
                onClick = { if (isSelected) onToggleDirection() else onSelect(option.value) },
            )
        }
    }
}

private val libraryDisplayModes = listOf(
    MR.strings.action_display_grid to LibraryDisplayMode.CompactGrid,
    MR.strings.action_display_comfortable_grid to LibraryDisplayMode.ComfortableGrid,
    MR.strings.action_display_cover_only_grid to LibraryDisplayMode.CoverOnlyGrid,
    MR.strings.action_display_list to LibraryDisplayMode.List,
)

/** 与漫画书库相同的四种显示方式 + 每行数量滑杆（列表模式隐藏滑杆）。 */
@Composable
fun LibraryDisplayPage(
    displayMode: LibraryDisplayMode,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    columns: Int?,
    onColumnsChange: ((Int) -> Unit)?,
) {
    SettingsChipRow(MR.strings.action_display_mode) {
        libraryDisplayModes.forEach { (titleRes, mode) ->
            FilterChip(
                colors = AppControlDefaults.filterChipColors(),
                selected = displayMode == mode,
                onClick = { onDisplayModeChange(mode) },
                label = { Text(stringResource(titleRes)) },
            )
        }
    }

    if (displayMode != LibraryDisplayMode.List && columns != null && onColumnsChange != null) {
        SliderItem(
            value = columns,
            valueRange = 0..10,
            label = stringResource(MR.strings.pref_library_columns),
            valueString = if (columns > 0) {
                columns.toString()
            } else {
                stringResource(MR.strings.label_auto)
            },
            onChange = onColumnsChange,
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}
