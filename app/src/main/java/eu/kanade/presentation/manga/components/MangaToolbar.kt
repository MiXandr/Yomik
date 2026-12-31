package eu.kanade.presentation.manga.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.BookFileMenuActions
import eu.kanade.presentation.components.BookFileMenuButton
import eu.kanade.presentation.components.BookSwitchButton
import eu.kanade.presentation.components.BookSwitchTarget
import eu.kanade.presentation.manga.ChapterViewMode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active

@Composable
fun MangaToolbar(
    title: String,
    hasFilters: Boolean,
    navigateUp: () -> Unit,
    onClickFilter: (() -> Unit)?,
    onClickShare: (() -> Unit)?,
    onClickEditCategory: (() -> Unit)?,
    onClickRefresh: (() -> Unit)?,

    // For action mode
    actionModeCounter: Int,
    onCancelActionMode: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,

    // 章节选择页视图模式切换（本地漫画章节网格）：null 时不显示切换按钮。
    chapterViewMode: ChapterViewMode? = null,
    onToggleChapterViewMode: (() -> Unit)? = null,

    // 书籍文件管理菜单（与小说详情页同一个 BookFileMenuButton）：null 时不显示按钮。
    // 位置固定在视图模式切换按钮左侧（actions 里先于 AppBarActions 渲染）。
    fileMenuActions: BookFileMenuActions? = null,

    // 同名作品快速切换：固定放在动作区最右侧（AppBarActions 之后），action mode 下隐藏。
    // 与小说详情页工具栏共用同一个 BookSwitchButton（48dp 图标按钮）。
    switchTarget: BookSwitchTarget? = null,
    onSwitchTarget: (() -> Unit)? = null,

    titleAlphaProvider: () -> Float,
    backgroundAlphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val isActionMode = actionModeCounter > 0
    AppBar(
        titleContent = {
            if (isActionMode) {
                AppBarTitle(actionModeCounter.toString())
            } else {
                AppBarTitle(title, modifier = Modifier.alpha(titleAlphaProvider()))
            }
        },
        modifier = modifier,
        backgroundColor = MaterialTheme.colorScheme
            .surfaceColorAtElevation(3.dp)
            .copy(alpha = if (isActionMode) 1f else backgroundAlphaProvider()),
        navigateUp = navigateUp,
        actions = {
            val filterTint = if (hasFilters) MaterialTheme.colorScheme.active else LocalContentColor.current
            // 文件管理按钮必须位于视图切换按钮的**左侧**；AppBarActions 自己的 ⋮（网络漫画
            // 的刷新/编辑分类/分享）仍在其后，互不合并。action mode 下不显示文件管理按钮。
            if (!isActionMode && fileMenuActions != null) {
                BookFileMenuButton(actions = fileMenuActions)
            }
            AppBarActions(
                actions = buildList {
                    if (isActionMode) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_all),
                                icon = Icons.Outlined.SelectAll,
                                onClick = onSelectAll,
                            ),
                        )
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_inverse),
                                icon = Icons.Outlined.FlipToBack,
                                onClick = onInvertSelection,
                            ),
                        )
                        return@buildList
                    }
                    // 本地漫画不显示「筛选」入口（章节页筛选是网络漫画功能）
                    if (onClickFilter != null) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_filter),
                                icon = Icons.Outlined.FilterList,
                                iconTint = filterTint,
                                onClick = onClickFilter,
                            ),
                        )
                    }
                    // 章节选择页视图模式切换：图标/描述 = 点击后切换到的目标模式
                    // （文字列表 → 显示网格图标；图片网格 → 显示列表图标）。
                    val viewMode = chapterViewMode
                    val toggleViewMode = onToggleChapterViewMode
                    if (viewMode != null && toggleViewMode != null) {
                        add(
                            AppBar.Action(
                                title = stringResource(
                                    if (viewMode == ChapterViewMode.LIST) {
                                        MR.strings.action_display_grid
                                    } else {
                                        MR.strings.action_display_list
                                    },
                                ),
                                icon = if (viewMode == ChapterViewMode.LIST) {
                                    Icons.Filled.ViewModule
                                } else {
                                    Icons.AutoMirrored.Filled.ViewList
                                },
                                onClick = toggleViewMode,
                            ),
                        )
                    }
                    if (onClickRefresh != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_webview_refresh),
                                onClick = onClickRefresh,
                            ),
                        )
                    }
                    if (onClickEditCategory != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_edit_categories),
                                onClick = onClickEditCategory,
                            ),
                        )
                    }
                    if (onClickShare != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_share),
                                onClick = onClickShare,
                            ),
                        )
                    }
                },
            )
            switchTarget?.let { target ->
                onSwitchTarget?.let { action ->
                    if (!isActionMode) {
                        BookSwitchButton(target = target, onClick = action)
                    }
                }
            }
        },
        isActionMode = isActionMode,
        onCancelActionMode = onCancelActionMode,
    )
}
