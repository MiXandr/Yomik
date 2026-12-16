package eu.kanade.presentation.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import eu.kanade.presentation.category.components.CategoryFloatingActionButton
import eu.kanade.presentation.category.components.CategoryListItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.category.CategoryScreenState
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus

@Composable
fun CategoryScreen(
    state: CategoryScreenState.Success,
    onClickCreate: () -> Unit,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    onSelectKind: (CategoryKind) -> Unit,
    navigateUp: () -> Unit,
) {
    val lazyListState = rememberLazyListState()
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.action_edit_categories),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            CategoryFloatingActionButton(
                lazyListState = lazyListState,
                onCreate = onClickCreate,
            )
        },
    ) { paddingValues ->
        // 注意：外层 Column 必须自己消费 contentPadding（Scaffold 的 contentPadding 不会自动
        // 施加到子布局上）。此前漏了这一步 → 顶部「小说 / 漫画」切换被画到 AppBar 底下的
        // y≈21..147 区域，视觉上"看得见"但点不到（点击事件被 AppBar 吃掉）。
        Column(
            Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            // 顶部「小说 / 漫画」切换：切换的是真实数据源（ViewModel 按 kind 重新订阅），
            // 不是只换显示文字。新建分类默认归属当前这一侧。
            CategoryKindSwitch(
                selected = state.kind,
                onSelect = onSelectKind,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium)
                    .padding(top = MaterialTheme.padding.small),
            )

            // 空态判定必须基于**实际列表**，不能用 state.isEmpty（它把系统分类排除在外）。
            // 隐藏空间是软件自带系统分类，它在列表里时列表就不算空 —— 否则用户没建过
            // 分类时，整页被空状态替换，看不到隐藏空间（用户报告的就是这个现象）。
            if (state.categories.isEmpty()) {
                EmptyScreen(stringRes = MR.strings.information_empty_category)
            } else {
                CategoryContent(
                    categories = state.categories,
                    lazyListState = lazyListState,
                    paddingValues = PaddingValues(),
                    showEmptyHint = state.isEmpty,
                    onClickRename = onClickRename,
                    onClickDelete = onClickDelete,
                    onChangeOrder = onChangeOrder,
                )
            }
        }
    }
}

@Composable
private fun CategoryKindSwitch(
    selected: CategoryKind,
    onSelect: (CategoryKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        val options = listOf(
            CategoryKind.NOVEL to stringResource(MR.strings.library_kind_novel),
            CategoryKind.COMIC to stringResource(MR.strings.library_kind_comic),
        )
        options.forEachIndexed { index, (kind, label) ->
            SegmentedButton(
                colors = AppControlDefaults.segmentedButtonColors(),
                selected = selected == kind,
                onClick = { onSelect(kind) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun CategoryContent(
    categories: List<Category>,
    lazyListState: LazyListState,
    paddingValues: PaddingValues,
    showEmptyHint: Boolean,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
) {
    val categoriesState = remember { categories.toMutableStateList() }
    val reorderableState = rememberReorderableLazyListState(lazyListState, paddingValues) { from, to ->
        val item = categoriesState.removeAt(from.index)
        categoriesState.add(to.index, item)
        onChangeOrder(item, to.index)
    }

    LaunchedEffect(categories) {
        if (!reorderableState.isAnyItemDragging) {
            categoriesState.clear()
            categoriesState.addAll(categories)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = lazyListState,
        contentPadding = paddingValues +
            topSmallPaddingValues +
            PaddingValues(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        items(
            items = categoriesState,
            key = { category -> category.key },
        ) { category ->
            ReorderableItem(reorderableState, category.key) {
                CategoryListItem(
                    modifier = Modifier.animateItem(),
                    category = category,
                    onRename = { onClickRename(category) },
                    onDelete = { onClickDelete(category) },
                )
            }
        }

        // 用户还没建过任何分类时，在隐藏空间下方补一行弱化提示，
        // 说明"可以点右下角 + 新建"，而不是把整页替换成空状态（那会连隐藏空间一起隐藏）。
        if (showEmptyHint) {
            item(key = "empty-hint") {
                Text(
                    text = stringResource(MR.strings.information_empty_category),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        horizontal = MaterialTheme.padding.medium,
                        vertical = MaterialTheme.padding.small,
                    ),
                )
            }
        }
    }
}

private val Category.key inline get() = "category-$id"
