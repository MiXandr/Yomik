package eu.kanade.presentation.novel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import eu.kanade.presentation.library.components.GRID_SELECTED_COVER_ALPHA
import eu.kanade.presentation.library.components.LibraryCollection
import eu.kanade.presentation.library.components.LibraryLocateUi
import eu.kanade.presentation.manga.components.MangaCover
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.novel.model.Novel

/**
 * 小说书库的作品集合：布局、四套显示方式、封面比例、卡片间距、选中态、滚动与定位
 * 全部交给漫画也在用的 [LibraryCollection]；这里只负责把小说自己的封面源接进去。
 * 不再有小说专属的网格/列表分支。
 */
@Composable
fun NovelLibraryContent(
    novels: List<Novel>,
    displayMode: LibraryDisplayMode,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    rootUri: String,
    onOpenNovel: (Long) -> Unit,
    onToggleSelection: (Novel) -> Unit,
    onToggleRangeSelection: (Novel) -> Unit,
    locate: LibraryLocateUi? = null,
    searchQuery: String? = null,
    onGlobalSearchClicked: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val selectionMode = selection.isNotEmpty()
    LibraryCollection(
        items = novels,
        displayMode = displayMode,
        columns = columns,
        contentPadding = contentPadding,
        selection = selection,
        key = { it.id },
        title = { it.title },
        onClick = { novel ->
            if (selectionMode) onToggleSelection(novel) else onOpenNovel(novel.id)
        },
        onLongClick = { novel ->
            if (selectionMode) onToggleRangeSelection(novel) else onToggleSelection(novel)
        },
        gridCover = { novel, selected ->
            NovelCoverInMangaShape(novel = novel, rootUri = rootUri, isSelected = selected)
        },
        listCover = { novel ->
            NovelCover(
                novel = novel,
                rootUri = rootUri,
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(MangaCover.Square.ratio)
                    .clip(MaterialTheme.shapes.extraSmall),
            )
        },
        modifier = modifier,
        searchQuery = searchQuery,
        onGlobalSearchClicked = onGlobalSearchClicked,
        locateId = locate?.id,
        locateToken = locate?.token,
    )
}

/**
 * 小说网格封面：使用与漫画同一个 2:3 书本比例容器、圆角和选中透明度。
 * 只替换封面数据源（本地 SAF 文件），不复制卡片布局。
 */
@Composable
private fun NovelCoverInMangaShape(
    novel: Novel,
    rootUri: String,
    isSelected: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(MangaCover.Book.ratio)
            .clip(MaterialTheme.shapes.extraSmall)
            .alpha(if (isSelected) GRID_SELECTED_COVER_ALPHA else 1f),
    ) {
        NovelCover(
            novel = novel,
            rootUri = rootUri,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
