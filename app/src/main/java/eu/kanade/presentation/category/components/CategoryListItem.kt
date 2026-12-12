package eu.kanade.presentation.category.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import sh.calvin.reorderable.ReorderableCollectionItemScope
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 分类列表项。
 *
 * 隐藏空间（系统分类）在本页**只是显示出来**，完全不可操作：
 *  - 不可点击（没有 onClick）；
 *  - 不可拖拽排序（没有拖拽手柄、不挂 draggableHandle）；
 *  - 没有删除、重命名按钮。
 *
 * 进入隐藏空间只能通过书架/小说书架左上角连续点击 6 次。
 *
 * 默认分类（id=0）已在本页被过滤掉，不会显示。
 * 这是 UI 层的第一道保护；DB 层的 `system_category_delete_trigger` /
 * `system_category_rename_trigger` 是第二道保护（即使 UI 有 bug 也删不掉、改不了名）。
 */
@Composable
fun ReorderableCollectionItemScope.CategoryListItem(
    category: Category,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 只有用户自建分类才可编辑；隐藏空间等系统分类一律只读展示。
    val editable = category.isEditable
    ElevatedCard(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (editable) Modifier.clickable(onClick = onRename) else Modifier)
                .padding(vertical = MaterialTheme.padding.small)
                .padding(
                    start = MaterialTheme.padding.small,
                    end = MaterialTheme.padding.medium,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (editable) {
                Icon(
                    imageVector = Icons.Outlined.DragHandle,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(MaterialTheme.padding.medium)
                        .draggableHandle(),
                )
            } else {
                // 系统分类：只显示一个静态图标，不可拖拽。
                Icon(
                    imageVector = Icons.Outlined.VisibilityOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(MaterialTheme.padding.medium),
                )
            }
            Text(
                text = category.displayName(),
                modifier = Modifier.weight(1f),
                // 系统分类用弱化颜色，视觉上明确"这不是可编辑项"。
                color = if (editable) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (editable) {
                IconButton(onClick = onRename) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = stringResource(MR.strings.action_rename_category),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(MR.strings.action_delete),
                    )
                }
            }
        }
    }
}

/**
 * 分类的展示名称。
 *
 * 系统分类在数据库里 name 为空串（与默认分类同一套做法），由 UI 本地化显示：
 *  - 隐藏空间 → 「隐藏空间」（小说侧 / 漫画侧各自一份，语义独立）；
 *  - 默认分类 → 「默认」（本页已过滤，仅防御性保留）。
 */
@Composable
internal fun Category.displayName(): String = when {
    isComicHiddenSpace || isNovelHiddenSpace -> stringResource(MR.strings.hidden_space)
    isDefaultCategory -> stringResource(MR.strings.label_default)
    else -> name
}
