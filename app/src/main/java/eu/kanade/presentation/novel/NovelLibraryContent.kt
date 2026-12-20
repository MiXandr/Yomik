package eu.kanade.presentation.novel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.library.components.CommonMangaItemDefaults
import eu.kanade.presentation.library.components.LibraryLocateUi
import eu.kanade.presentation.library.components.LocateHighlightBox
import eu.kanade.presentation.library.components.MangaComfortableGridItemWithCover
import eu.kanade.presentation.library.components.MangaListItemWithCover
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.sharedCover
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelDisplayMode
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.util.plus

/**
 * 小说书架的网格 / 列表内容。
 *
 * ## 为什么改成复用漫画的 Compose 组件
 *
 * 此前小说端是一套**原生 RecyclerView**（`NativeNovelGrid` / `NativeNovelList`），
 * 自己画封面、自己排文字、自己算列宽，于是与漫画书架天然不一致：
 * 封面圆角/比例、标题字号与行高、内边距、列间距、选中态样式……"看起来像"
 * 但实际是两套独立实现，必然逐渐漂移（用户反馈的正是这个）。
 *
 * 现在复用漫画书架的同一批组件与同一批尺寸常量：
 *  - 容器：`FastScrollLazyVerticalGrid` / `FastScrollLazyColumn`
 *  - 条目：`MangaComfortableGridItemWithCover` / `MangaListItemWithCover`
 *    （与漫画用的 `MangaComfortableGridItem` / `MangaListItem` **共用同一个私有实现**，
 *      只是封面由调用方提供）
 *  - 尺寸：`CommonMangaItemDefaults`（4dp 间距 + 8dp 内边距 + 128dp 自适应列宽）
 *
 * 因此封面比例（2:3）、圆角（MangaCover 的 extraSmall）、标题字号（12sp / 18sp 行高）、
 * 内边距、列数、选中态外框全部由**同一份代码**决定，不可能再出现两侧不一致。
 *
 * 唯一的差异是封面**数据来源**：小说封面是本地 SAF 文件，不能走 `MangaCover`
 * 的 HTTP/缓存管线，所以用同一个 `MangaCover.Book` 比例容器 + 小说自己的位图源。
 */
@Composable
fun NovelLibraryContent(
    novels: List<Novel>,
    displayMode: NovelDisplayMode,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    rootUri: String,
    onOpenNovel: (Long) -> Unit,
    onToggleSelection: (Novel) -> Unit,
    onToggleRangeSelection: (Novel) -> Unit,
    /** Global-search "locate file" request: scroll to this novel and play the accent highlight. */
    locate: LibraryLocateUi? = null,
    modifier: Modifier = Modifier,
) {
    val selectionMode = selection.isNotEmpty()
    val onClick: (Novel) -> Unit = { novel ->
        if (selectionMode) onToggleSelection(novel) else onOpenNovel(novel.id)
    }
    val onLongClick: (Novel) -> Unit = { novel ->
        if (selectionMode) onToggleRangeSelection(novel) else onToggleSelection(novel)
    }

    when (displayMode) {
        NovelDisplayMode.GRID -> {
            val gridState = rememberLazyGridState()
            // Re-runs when the token or the visible list changes: after clearing a shelf search
            // the filtered list first shrinks and then contains the target again.
            LaunchedEffect(locate?.token, novels) {
                val target = locate ?: return@LaunchedEffect
                val index = novels.indexOfFirst { it.id == target.id }
                if (index >= 0) gridState.scrollToItem(index)
            }
            FastScrollLazyVerticalGrid(
                columns = if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns),
                modifier = modifier.fillMaxWidth(),
                state = gridState,
                contentPadding = contentPadding + PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
                horizontalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridHorizontalSpacer),
            ) {
                items(
                    items = novels,
                    key = { it.id },
                    contentType = { "novel_grid_item" },
                ) { novel ->
                    LocateHighlightBox(locate?.id == novel.id, locate?.token) {
                        MangaComfortableGridItemWithCover(
                            title = novel.title,
                            isSelected = novel.id in selection,
                            onClick = { onClick(novel) },
                            onLongClick = { onLongClick(novel) },
                            cover = {
                                NovelCoverInMangaShape(
                                    novel = novel,
                                    rootUri = rootUri,
                                    isSelected = novel.id in selection,
                                )
                            },
                        )
                    }
                }
            }
        }
        NovelDisplayMode.LIST -> {
            val listState = rememberLazyListState()
            LaunchedEffect(locate?.token, novels) {
                val target = locate ?: return@LaunchedEffect
                val index = novels.indexOfFirst { it.id == target.id }
                if (index >= 0) listState.scrollToItem(index)
            }
            FastScrollLazyColumn(
                modifier = modifier.fillMaxWidth(),
                state = listState,
                contentPadding = contentPadding + PaddingValues(vertical = 8.dp),
            ) {
                items(
                    items = novels,
                    key = { it.id },
                    contentType = { "novel_list_item" },
                ) { novel ->
                    LocateHighlightBox(locate?.id == novel.id, locate?.token) {
                        MangaListItemWithCover(
                            title = novel.title,
                            isSelected = novel.id in selection,
                            onClick = { onClick(novel) },
                            onLongClick = { onLongClick(novel) },
                            badge = {},
                            cover = {
                                NovelCover(
                                    novel = novel,
                                    rootUri = rootUri,
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .aspectRatio(MangaCover.Square.ratio)
                                        .clip(MaterialTheme.shapes.extraSmall),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 网格封面：**用漫画同款形状容器**（`MangaCover.Book` 的 2:3 比例 + extraSmall 圆角），
 * 内容由小说自己的封面解析器提供（内存 LRU → 磁盘缩略图 → 源文件解码）。
 *
 * 注意 [NovelCover] 内部不会自己撑满父级，必须显式给 `fillMaxSize()`；
 * 否则它在 `aspectRatio` 容器里高度塌陷为 0（表现为"封面一行变成小图标"）。
 * 这里由外层 Box 用 `aspectRatio` 定形状，内层 Image 用 `fillMaxSize()` 填满。
 */
@Composable
private fun NovelCoverInMangaShape(
    novel: Novel,
    rootUri: String,
    isSelected: Boolean,
) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(MangaCover.Book.ratio)
            .clip(MaterialTheme.shapes.extraSmall)
            // 共享元素（小说封面 → 小说详情页）的来源端；key 与 NovelDetailScreen 一致。
            .sharedCover("novel_${novel.id}")
            .alpha(if (isSelected) 0.76f else 1f),
    ) {
        NovelCover(
            novel = novel,
            rootUri = rootUri,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
