package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.util.plus

/**
 * 漫画与小说书库共用的作品集合。
 *
 * 同一份代码处理：
 *  - 与漫画书库一致的四套显示方式（紧凑网格 / 舒适网格 / 封面网格 / 列表）；
 *  - FastScroll 容器、列间距、内容内边距、全局搜索入口；
 *  - 多选选中态、长按、定位滚动与高亮。
 *
 * 调用方只提供各自的数据映射（id/title/封面/角标来源），不重复实现布局。
 * 网格和列表都 `fillMaxSize()`：0 条、1 条或很多条都占据同一内容视口，不会反向撑高或压扁页面。
 */
@Composable
fun <T> LibraryCollection(
    items: List<T>,
    displayMode: LibraryDisplayMode,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    key: (T) -> Long,
    title: (T) -> String,
    onClick: (T) -> Unit,
    onLongClick: (T) -> Unit,
    gridCover: @Composable (item: T, selected: Boolean) -> Unit,
    listCover: @Composable (item: T) -> Unit,
    modifier: Modifier = Modifier,
    searchQuery: String? = null,
    onGlobalSearchClicked: (() -> Unit)? = null,
    locateId: Long? = null,
    locateToken: Long? = null,
    badge: @Composable RowScope.(T) -> Unit = {},
) {
    when (displayMode) {
        LibraryDisplayMode.List -> {
            val listState = rememberLazyListState()
            LaunchedEffect(locateToken, items) {
                val target = locateId ?: return@LaunchedEffect
                val index = items.indexOfFirst { key(it) == target }
                // 列表始终带一个可选的“全局搜索”前导槽位，与漫画书库的既定布局一致。
                if (index >= 0) listState.scrollToItem(index + 1)
            }
            FastScrollLazyColumn(
                modifier = modifier.fillMaxSize(),
                state = listState,
                contentPadding = contentPadding + PaddingValues(vertical = 8.dp),
            ) {
                item(contentType = "library_global_search_item") {
                    if (!searchQuery.isNullOrEmpty() && onGlobalSearchClicked != null) {
                        GlobalSearchItem(
                            searchQuery = searchQuery,
                            onClick = onGlobalSearchClicked,
                        )
                    }
                }
                items(
                    items = items,
                    key = { key(it) },
                    contentType = { "library_list_item" },
                ) { item ->
                    val id = key(item)
                    LocateHighlightBox(locateId == id, locateToken) {
                        MangaListItemWithCover(
                            title = title(item),
                            isSelected = id in selection,
                            onClick = { onClick(item) },
                            onLongClick = { onLongClick(item) },
                            badge = { badge(item) },
                            cover = { listCover(item) },
                        )
                    }
                }
            }
        }

        LibraryDisplayMode.CompactGrid, LibraryDisplayMode.CoverOnlyGrid -> {
            val showTitle = displayMode is LibraryDisplayMode.CompactGrid
            val showGlobalSearch = !searchQuery.isNullOrEmpty() && onGlobalSearchClicked != null
            val gridState = rememberLazyGridState()
            LaunchedEffect(locateToken, items) {
                val target = locateId ?: return@LaunchedEffect
                val index = items.indexOfFirst { key(it) == target }
                if (index >= 0) gridState.scrollToItem(index + if (showGlobalSearch) 1 else 0)
            }
            LazyLibraryGrid(
                modifier = modifier.fillMaxSize(),
                columns = columns,
                state = gridState,
                contentPadding = contentPadding,
            ) {
                if (showGlobalSearch) {
                    item(
                        span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) },
                        contentType = { "library_global_search_item" },
                    ) {
                        GlobalSearchItem(
                            searchQuery = searchQuery,
                            onClick = onGlobalSearchClicked,
                        )
                    }
                }
                items(
                    items = items,
                    key = { key(it) },
                    contentType = { "library_compact_grid_item" },
                ) { item ->
                    val id = key(item)
                    val selected = id in selection
                    LocateHighlightBox(locateId == id, locateToken) {
                        MangaCompactGridItemWithCover(
                            isSelected = selected,
                            title = title(item).takeIf { showTitle },
                            coverBadgeStart = { badge(item) },
                            cover = { gridCover(item, selected) },
                            onClick = { onClick(item) },
                            onLongClick = { onLongClick(item) },
                        )
                    }
                }
            }
        }

        LibraryDisplayMode.ComfortableGrid -> {
            val showGlobalSearch = !searchQuery.isNullOrEmpty() && onGlobalSearchClicked != null
            val gridState = rememberLazyGridState()
            LaunchedEffect(locateToken, items) {
                val target = locateId ?: return@LaunchedEffect
                val index = items.indexOfFirst { key(it) == target }
                if (index >= 0) gridState.scrollToItem(index + if (showGlobalSearch) 1 else 0)
            }
            LazyLibraryGrid(
                modifier = modifier.fillMaxSize(),
                columns = columns,
                state = gridState,
                contentPadding = contentPadding,
            ) {
                if (showGlobalSearch) {
                    item(
                        span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) },
                        contentType = { "library_global_search_item" },
                    ) {
                        GlobalSearchItem(
                            searchQuery = searchQuery,
                            onClick = onGlobalSearchClicked,
                        )
                    }
                }
                items(
                    items = items,
                    key = { key(it) },
                    contentType = { "library_comfortable_grid_item" },
                ) { item ->
                    val id = key(item)
                    val selected = id in selection
                    LocateHighlightBox(locateId == id, locateToken) {
                        MangaComfortableGridItemWithCover(
                            isSelected = selected,
                            title = title(item),
                            coverBadgeStart = { badge(item) },
                            cover = { gridCover(item, selected) },
                            onClick = { onClick(item) },
                            onLongClick = { onLongClick(item) },
                        )
                    }
                }
            }
        }
    }
}
