package eu.kanade.presentation.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 书籍文件管理菜单的四个动作（小说 / 漫画共用同一份菜单与文案）。
 *
 * 每个回调都针对**当前打开的这一本**书：调用方在构造时从当前 ViewModel / 当前状态取出 id，
 * 不在菜单内部保存任何全局书籍引用，避免快速切换或重组后误操作其它书。
 */
data class BookFileMenuActions(
    val onRescan: () -> Unit,
    val onOpenLocation: () -> Unit,
    val onResetProgress: () -> Unit,
    val onRemoveOrDelete: () -> Unit,
)

/**
 * 书籍文件管理按钮 + 下拉菜单（与小说详情页原有的 ⋮ 菜单完全同源）。
 *
 * 小说：位于详情页顶部工具栏；
 * 漫画：位于章节选择页右上角、切换视图按钮的左侧（见 MangaToolbar）。
 * 两处使用同一个组件、同一组四项动作与文案，确保交互一致。
 */
@Composable
fun BookFileMenuButton(
    actions: BookFileMenuActions,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = stringResource(MR.strings.action_more),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.novel_rescan)) },
                onClick = {
                    expanded = false
                    actions.onRescan()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.novel_open_location)) },
                onClick = {
                    expanded = false
                    actions.onOpenLocation()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.novel_reset_progress)) },
                onClick = {
                    expanded = false
                    actions.onResetProgress()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.novel_remove_or_delete)) },
                onClick = {
                    expanded = false
                    actions.onRemoveOrDelete()
                },
            )
        }
    }
}

/**
 * 「删除进度记录」确认框（小说原来的重置进度对话框抽出，漫画复用同一份）。
 * 确认后才真正清除阅读进度；取消不会改动任何数据。
 */
@Composable
fun ResetBookProgressDialog(
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.novel_reset_progress)) },
        text = { Text(stringResource(MR.strings.novel_reset_progress_message)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismissRequest()
                    onConfirm()
                },
            ) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}
