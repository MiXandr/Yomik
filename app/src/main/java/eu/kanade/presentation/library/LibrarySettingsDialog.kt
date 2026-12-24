package eu.kanade.presentation.library

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import eu.kanade.tachiyomi.ui.library.LibrarySettingsViewModel
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.model.toLibraryReadingFilter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.util.collectAsState

/**
 * 漫画书库设置面板：只负责把漫画的排序/每行列数绑定到共享面板。
 * 面板外观、筛选三选一、显示模式与滑杆由 [LibrarySettingsDialogContent] 与小说共用。
 */
@Composable
fun LibrarySettingsDialog(
    onDismissRequest: () -> Unit,
    viewModel: LibrarySettingsViewModel,
    category: Category?,
) {
    val selectedFilter by viewModel.libraryPreferences.readingFilter.collectAsState()
    val displayMode by viewModel.libraryPreferences.displayMode.collectAsState()
    val configuration = LocalConfiguration.current
    val columnPreference = remember(configuration.orientation) {
        if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            viewModel.libraryPreferences.landscapeColumns
        } else {
            viewModel.libraryPreferences.portraitColumns
        }
    }
    val columns by columnPreference.collectAsState()

    val sortingMode = category.sort.type
    val sortDescending = !category.sort.isAscending
    val sortOptions = remember {
        listOf(
            LibrarySortOption(MR.strings.action_sort_alpha, LibrarySort.Type.Alphabetical),
            LibrarySortOption(MR.strings.action_sort_total, LibrarySort.Type.TotalChapters),
            LibrarySortOption(MR.strings.action_sort_last_read, LibrarySort.Type.LastRead),
            LibrarySortOption(MR.strings.action_sort_unread_count, LibrarySort.Type.UnreadCount),
            LibrarySortOption(
                MR.strings.action_sort_random,
                LibrarySort.Type.Random,
                refreshIconWhenSelected = true,
            ),
        )
    }

    LibrarySettingsDialogContent(
        onDismissRequest = onDismissRequest,
        selectedFilter = selectedFilter.toLibraryReadingFilter(),
        onFilterChange = viewModel::setReadingFilter,
        sortPage = {
            LibrarySortPage(
                options = sortOptions,
                selected = sortingMode,
                descending = sortDescending,
                onSelect = { mode ->
                    // 随机排序沿用既有行为：每次进入随机都从升序起点重新洗牌。
                    // 其他选项保留当前方向，只有再次点击已选项才翻转。
                    val direction = if (mode == LibrarySort.Type.Random) {
                        LibrarySort.Direction.Ascending
                    } else if (sortDescending) {
                        LibrarySort.Direction.Descending
                    } else {
                        LibrarySort.Direction.Ascending
                    }
                    viewModel.setSort(category, mode, direction)
                },
                onToggleDirection = {
                    viewModel.setSort(
                        category,
                        sortingMode,
                        if (sortDescending) LibrarySort.Direction.Ascending else LibrarySort.Direction.Descending,
                    )
                },
            )
        },
        displayMode = displayMode,
        onDisplayModeChange = viewModel::setDisplayMode,
        columns = columns,
        onColumnsChange = columnPreference::set,
    )
}
