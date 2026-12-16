package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.novel.epub.NovelTocNode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Shared tree-table-of-contents UI used by BOTH the reader's TOC sheet and the novel home-page
 * chapter list, so the two surfaces behave identically:
 *
 * - rows are precomputed by [buildTocRows] from (tree, expanded set) only — independent of
 *   scroll position; each row is keyed by [TocRow.path] so folding only adds/removes the affected
 *   branch rows;
 * - indent reflects depth; nodes with children show an expand/collapse arrow (the arrow toggles,
 *   the row body opens the chapter); leaf chapters show no arrow;
 * - [onNodeClick] decides leaf-vs-group semantics per caller; [trailing] renders caller-specific
 *   state (reading progress / read checkmark).
 */
data class TocRow(val path: String, val depth: Int, val node: NovelTocNode)

/** Flattens a TOC tree into visible rows (preorder; children of collapsed branches are hidden). */
fun buildTocRows(roots: List<NovelTocNode>, expanded: Set<String>): List<TocRow> {
    val rows = mutableListOf<TocRow>()
    fun walk(nodes: List<NovelTocNode>, depth: Int) {
        for (node in nodes) {
            rows += TocRow(node.path, depth, node)
            if (node.children.isNotEmpty() && node.path in expanded) {
                walk(node.children, depth + 1)
            }
        }
    }
    walk(roots, 0)
    return rows
}

/**
 * One row of the shared TOC. The expand/collapse arrow (when the node has children) toggles the
 * branch independently; clicking the row body invokes [onNodeClick] so a node that has both a
 * reading target and children never jumps the chapter when the user only meant to fold it.
 */
@Composable
fun NovelTocRow(
    row: TocRow,
    expanded: Set<String>,
    isCurrent: Boolean,
    onToggle: (String) -> Unit,
    onNodeClick: (NovelTocNode) -> Unit,
    trailing: (@Composable (NovelTocNode) -> Unit)? = null,
) {
    val node = row.node
    val hasChildren = node.children.isNotEmpty()
    val isExpanded = node.path in expanded
    // 箭头旋转动画：展开/收缩从"瞬间换图标"变成有方向的过渡，用户能明确看到状态变了。
    val arrowTurn by animateFloatAsState(
        targetValue = if (isExpanded) 90f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "tocArrow",
    )
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 单击/双击统一由 detectTapGestures 判定（不叠两个互相冲突的 clickable）。
            //
            // 手势语义（按需求六，并消除歧义）：
            //   有子节点 —— 单击 = 展开/收缩；双击 = 进入该节点（若有阅读目标）。
            //   叶子节点 —— 单击 = 直接打开（不引入双击窗口延迟）。
            //
            // 两个关键点：
            //  1. detectTapGestures 在**提供了 onDoubleTap 时**已把 onTap 推迟到双击窗口
            //     结束才回调，所以这里绝不能再自己 delay 一次（那会双倍延迟、手感变钝）。
            //     双击到达时 onTap 根本不会被调用 → 不存在"先展开再跳转"的状态错乱。
            //  2. pointerInput 以 node.path 为 key：行切换即重建识别器，因此不同目录项
            //     之间的连续点击不会被合并成一次双击。滚动/长按由框架 slop 与长按判定处理。
            .pointerInput(node.path, hasChildren) {
                detectTapGestures(
                    onTap = {
                        if (hasChildren) onToggle(node.path) else onNodeClick(node)
                    },
                    onDoubleTap = {
                        // 只有"有子节点且有阅读目标"时双击才进入；纯分组节点双击无意义，
                        // 仍然当作展开/收缩，避免用户双击后什么都没发生。
                        if (hasChildren) {
                            if (node.chapterIndex != null || node.href != null) {
                                onNodeClick(node)
                            } else {
                                onToggle(node.path)
                            }
                        }
                    },
                )
            }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width((row.depth * 20).dp))
        if (hasChildren) {
            // 箭头**立即**响应展开/收缩（不经过双击窗口），这是"展开手感"的关键：
            // 行主体为了区分单击/双击必须等约 300ms 的双击窗口，而箭头没有双击语义，
            // 可以当场生效。两者互不冲突——箭头自带 onClick 会消费掉这次点击，
            // 不会再冒泡到行级 detectTapGestures，因此不会"点箭头展开两次"。
            IconButton(
                onClick = { onToggle(node.path) },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    // 统一用向右的箭头，靠旋转表达展开态：旋转动画比换图标更能传达"展开了"。
                    imageVector = Icons.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(
                        if (isExpanded) MR.strings.novel_toc_collapse else MR.strings.novel_toc_expand,
                    ),
                    tint = onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.rotate(arrowTurn),
                )
            }
        } else {
            // 叶子行占位与父节点行的箭头按钮同尺寸（32dp 见方）：只给宽度会让叶子行
            // 的高度只由文本决定，而父节点行被 32dp 图标按钮撑高，导致两类行高不一致
            // （用户看到"可展开条目与不可展开条目上下高度不一样"）。固定 32dp 高度后
            // 两行高度一致（由统一的行内元素尺寸决定），文字基线也因此对齐。
            Spacer(Modifier.size(32.dp))
        }
        Text(
            text = node.title.ifEmpty { "…" },
            color = if (isCurrent) primary else onSurface,
            fontWeight = if (isCurrent) FontWeight.Bold else null,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        trailing?.invoke(node)
    }
}
