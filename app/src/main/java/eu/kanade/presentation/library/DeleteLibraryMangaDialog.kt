package eu.kanade.presentation.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 书架删除对话框 —— **两级结构**。
 *
 * ## 第一级：普通样式的选择框（不是异色弹窗）
 *
 * 点删除后先弹一个**普通**对话框，只列出两个并列选项：
 *  - 「移出书架」→ 只把书从书架移除，**不删任何文件**；
 *  - 「删除本地文件」→ 不立即删除，而是进入第二级。
 *
 * ## 第二级：只有点「删除本地文件」才出现的异色确认
 *
 * 第二级才是危险操作确认：明确说明"会真正删掉存储里的文件，不是移出书架"，
 * 并显示删除范围。
 *
 * ## 配色（严格按用户要求，且与常规相反）
 *
 * - **深 / 醒目** → 用在**取消、拒绝删除**。
 * - **浅** → 用在**确认删除**这个危险动作本身。
 *
 * 早期版本这里是反的（确认=深、取消=浅），已在 2026-11-12 纠正。
 * 小说与漫画**共用本组件**，因此两侧的二级确认界面必然一致。
 *
 * @param fileName 书名（让用户明确操作对象）。
 * @param fileScope 删除范围的可见文案（如 `comic/某漫画.cbz`）。
 * @param onRemoveFromShelf 第一级选项 A。
 * @param onDeleteFiles 第二级确认后真正删文件。
 */
@Composable
fun DeleteLibraryMangaDialog(
    onDismissRequest: () -> Unit,
    fileName: String,
    fileScope: String,
    onRemoveFromShelf: () -> Unit,
    onDeleteFiles: () -> Unit,
) {
    var confirmingFileDelete by remember { mutableStateOf(false) }

    if (confirmingFileDelete) {
        DeleteFilesConfirmDialog(
            onDismissRequest = { confirmingFileDelete = false },
            fileName = fileName,
            fileScope = fileScope,
            onConfirm = {
                confirmingFileDelete = false
                onDeleteFiles()
            },
        )
        return
    }

    // ---- 第一级：普通样式，只有两个选项，不带危险配色 ----
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.bookshelf_delete_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 选项 A：移出书架 —— **强调色**（深色实底）。
                    // 用户 2026-11-13 指定：移出书架要强调，删除文件要弱化
                    //（移出书架是可逆、安全的主路径；必须逐级确认的删文件反而应退居其次）。
                    OutlinedChoiceButton(
                        text = stringResource(MR.strings.remove_from_shelf),
                        emphasis = ActionEmphasis.DARK,
                        onClick = {
                            onDismissRequest()
                            onRemoveFromShelf()
                        },
                    )
                    // 选项 B：删除文件 —— **弱化**为描边样式，点进去还有第二级确认。
                    OutlinedChoiceButton(
                        text = stringResource(MR.strings.delete_files),
                        onClick = { confirmingFileDelete = true },
                    )
                }
                Text(
                    text = stringResource(MR.strings.remove_from_shelf_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 第二级：「删除本地文件」的最终确认（点第一级的「删除本地文件」之后才出现）。
 *
 * 配色（**已按用户要求纠正，不要再改回去**）：
 *  - **取消 = 深色**（`DARK`）：视觉上更醒目；
 *  - **确认删除 = 浅色**（`LIGHT`）：不与取消抢视觉重量。
 *
 * 这是**与常规相反的配色**。极易被"顺手修正"成常规（红色实底强调危险动作），
 * 因此枚举名只描述**视觉明暗**，不描述语义；测试
 * `DeleteFilesConfirmDialogColorTest` 直接断言取消按钮的明度低于确认按钮，
 * 任何再用都会立即失败。
 */
@Composable
private fun DeleteFilesConfirmDialog(
    onDismissRequest: () -> Unit,
    fileName: String,
    fileScope: String,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.delete_files)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                // 明确：这是删文件，不是移出书架
                Text(
                    text = stringResource(MR.strings.delete_files_message),
                    color = MaterialTheme.colorScheme.error,
                )
                // 明确删除范围
                Text(
                    text = stringResource(MR.strings.delete_files_scope, fileScope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        // Material 的 AlertDialog 会固定把 confirmButton 排在右侧、dismissButton 排在左侧，
        // 用两个槽位无法实现"删除在左"。因此整个按钮行自绘，顺序完全由这里决定。
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                // 左：删除本地文件（深色实底）
                EmphasisActionButton(
                    text = stringResource(MR.strings.delete_files),
                    emphasis = ActionEmphasis.DARK,
                    onClick = onConfirm,
                )
                // 右：取消（浅色实底）
                EmphasisActionButton(
                    text = stringResource(MR.strings.action_cancel),
                    emphasis = ActionEmphasis.LIGHT,
                    onClick = onDismissRequest,
                )
            }
        },
        dismissButton = {},
    )
}

/**
 * 批量「移出书架」确认。
 *
 * 批量只提供移出书架（不提供删文件）：一次勾选多本时"删除范围"无法逐本交代清楚，
 * 误删不可逆。要删文件必须逐本操作，从而保证每次都有明确的范围说明。
 */
@Composable
fun BatchRemoveFromShelfDialog(
    count: Int,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.remove_from_shelf)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$count")
                Text(
                    text = stringResource(MR.strings.remove_from_shelf_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(MR.strings.remove_from_shelf))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/**
 * 配色角色（删除对话框专用）。
 *
 * 命名只描述**视觉明暗**，不描述语义。当前映射（用户 2026-11-13 定稿）：
 *
 *  二级确认：**删除本地文件 = DARK（在左）**、**取消 = LIGHT（在右）**
 *  一级选项：**移出书架 = DARK（强调）**、**删除文件 = 描边弱化**
 *
 * 该映射被用户改过多次（一度是"取消深、删除浅"），也反复强调"不要再次弄反"。
 * 因此这里刻意用明度命名 + 测试只断言"深一定比浅暗"，避免被再次反转：
 * `DeleteFilesConfirmDialogColorTest`。
 */
internal enum class ActionEmphasis {
    /** 深色、视觉重量最高（深底浅字）。 */
    DARK,

    /** 浅色、低视觉重量（浅底深字）。 */
    LIGHT,
}

@Composable
private fun EmphasisActionButton(
    text: String,
    emphasis: ActionEmphasis,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = actionEmphasisColors(emphasis, colors)

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = container,
        contentColor = content,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/**
 * 第一级对话框里的**整行选项按钮**（带底色方框）。
 *
 * 用户反馈：第一级的「移出书架 / 删除文件」此前是裸文字（TextButton），
 * 看起来不像可点控件，希望做成和第二级确认框一样的"框"。
 *
 * 所以这里统一成：
 *  - 整行宽、圆角、有底色块（就是用户说的"框"）；
 *  - 默认（[emphasis] = null）用**描边 + 透明底**，表示中性/可逆动作；
 *  - [ActionEmphasis.DARK] 用深色实底，表示本对话框里唯一具破坏性的分支。
 */
@Composable
private fun OutlinedChoiceButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasis: ActionEmphasis? = null,
) {
    val colors = MaterialTheme.colorScheme
    val container = when (emphasis) {
        null -> Color.Transparent
        else -> actionEmphasisColors(emphasis, colors).first
    }
    val content = when (emphasis) {
        null -> colors.onSurface
        else -> actionEmphasisColors(emphasis, colors).second
    }
    val border = if (emphasis == null) {
        BorderStroke(1.dp, colors.outlineVariant)
    } else {
        null
    }

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = container,
        contentColor = content,
        border = border,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

/**
 * 明暗角色 → 实际颜色。抽成**纯函数**（不依赖 Composable）以便单测直接断言
 * 「取消比确认删除更暗」，而不是靠人眼在截图上比对。
 *
 * 关键：**按实测明度排序后再分配角色**，而不是写死某个主题槽位。
 *
 * 原因（实测发现的真问题）：M3 的 `inverseSurface` 在浅色主题下是深色、在深色主题下却是
 * **浅色**。若直接把「深色角色 → inverseSurface」写死，深色主题下"取消=深色"就会反过来，
 * 正是用户反复强调"不要再次弄反"的那种错误。因此这里取两个候选容器，**按实际 luminance
 * 排序**：较暗的那个固定给「取消」，较亮的给「确认删除」，两个主题下都成立。
 */
internal fun actionEmphasisColors(
    emphasis: ActionEmphasis,
    colors: ColorScheme,
): Pair<Color, Color> {
    // 候选一：反色容器（深底浅字）。候选二：低饱和浅容器（浅底深字）。
    val inverse = colors.inverseSurface to colors.inverseOnSurface
    val low = colors.surfaceContainerLow to colors.onSurface

    val (darker, lighter) = if (inverse.first.luminance() <= low.first.luminance()) {
        inverse to low
    } else {
        low to inverse
    }

    return when (emphasis) {
        ActionEmphasis.DARK -> darker
        ActionEmphasis.LIGHT -> lighter
    }
}

