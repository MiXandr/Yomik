package eu.kanade.presentation.novel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import eu.kanade.presentation.library.LibrarySettingsDialogContent
import eu.kanade.presentation.library.LibrarySortOption
import eu.kanade.presentation.library.LibrarySortPage
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryReadingFilter
import tachiyomi.domain.novel.model.NovelSort

/**
 * 小说书库设置面板：只把小说自己的排序数据字段接到共享面板。
 * 筛选单选、三选项、显示模式芯片、每行数量滑杆、Tab 容器和排序行均与漫画共用同一实现。
 */
@Composable
fun NovelLibrarySettingsDialog(
    onDismissRequest: () -> Unit,
    selectedFilter: LibraryReadingFilter?,
    sortMode: NovelSort,
    sortAscending: Boolean,
    displayMode: LibraryDisplayMode,
    columns: Int,
    onFilterChange: (LibraryReadingFilter?) -> Unit,
    onSortModeChange: (NovelSort) -> Unit,
    onToggleSortDirection: () -> Unit,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    onColumnsChange: (Int) -> Unit,
) {
    val sortOptions = remember {
        NovelSort.entries.map { mode -> LibrarySortOption(mode.labelRes(), mode) }
    }
    LibrarySettingsDialogContent(
        onDismissRequest = onDismissRequest,
        selectedFilter = selectedFilter,
        onFilterChange = onFilterChange,
        sortPage = {
            LibrarySortPage(
                options = sortOptions,
                selected = sortMode,
                descending = !sortAscending,
                onSelect = onSortModeChange,
                onToggleDirection = onToggleSortDirection,
            )
        },
        displayMode = displayMode,
        onDisplayModeChange = onDisplayModeChange,
        columns = columns,
        onColumnsChange = onColumnsChange,
    )
}
