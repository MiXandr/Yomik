package eu.kanade.presentation.library.components

import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.category.visualName
import tachiyomi.domain.category.model.Category
import tachiyomi.presentation.core.components.material.TabText

@Composable
internal fun LibraryTabs(
    categories: List<Category>,
    pagerState: PagerState,
    getItemCountForCategory: (Category) -> Int?,
    onTabItemClick: (Int) -> Unit,
) {
    val currentPageIndex = pagerState.currentPage.coerceIn(0, categories.lastIndex.coerceAtLeast(0))
    LibraryScrollableTabRow(
        titles = categories.map { it.visualName },
        selectedIndex = currentPageIndex,
        badgeCounts = categories.map { getItemCountForCategory(it) },
        onTabClick = onTabItemClick,
    )
}

/**
 * 漫画与小说共用的书库页签行：同一个 PrimaryScrollableTabRow / Tab / TabText，
 * 相同的选中条、未选中文字色、边缘与高度。调用方只提供标题、选中下标与点击映射。
 */
@Composable
fun LibraryScrollableTabRow(
    titles: List<String>,
    selectedIndex: Int,
    onTabClick: (Int) -> Unit,
    badgeCounts: List<Int?> = emptyList(),
) {
    if (titles.isEmpty()) return
    val currentPageIndex = selectedIndex.coerceIn(0, titles.lastIndex)
    PrimaryScrollableTabRow(
        selectedTabIndex = currentPageIndex,
        edgePadding = 0.dp,
    ) {
        titles.forEachIndexed { index, title ->
            Tab(
                selected = currentPageIndex == index,
                onClick = { onTabClick(index) },
                text = {
                    TabText(
                        text = title,
                        badgeCount = badgeCounts.getOrNull(index),
                    )
                },
                unselectedContentColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
