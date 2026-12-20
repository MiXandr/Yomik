package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 阅读器专属的文本选择悬浮工具栏。
 *
 * 不是系统 ActionMode 菜单：容器、圆角、描边、分隔线、按钮层级与颜色全部由本组件
 * 按阅读器当前的背景/前景色（纸色、暗色、AMOLED、自定义主题）推导，因此在任意
 * 阅读主题下都保持同一套克制的视觉语言。当前阶段只提供「复制」「全选」两个操作，
 * 不包含划线、笔记、释义、设置等入口。
 *
 * 布局由 [NovelSelectionToolbarPlacement] 负责：优先选区上方，上方不足转下方，
 * 水平按选区中心对齐并夹在安全边距内，始终以当前选区为定位依据。
 */
@Composable
fun NovelSelectionToolbarOverlay(
    selection: NovelSelectionUi,
    background: Color,
    foreground: Color,
    onCopy: () -> Unit,
    onSelectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 8.dp.roundToPx() }
    val gapPx = with(density) { 6.dp.roundToPx() }
    val safeTopPx = maxOf(WindowInsets.safeDrawing.getTop(density), edgeMarginPx)
    val safeBottomInsetPx = WindowInsets.safeDrawing.getBottom(density)

    SubcomposeLayout(modifier = modifier.fillMaxSize()) { constraints ->
        val viewportWidth = constraints.maxWidth
        val viewportHeight = constraints.maxHeight
        if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            return@SubcomposeLayout layout(0, 0) {}
        }
        val maxToolbarWidth = (viewportWidth - edgeMarginPx * 2).coerceAtLeast(0)
        val toolbar = subcompose("novel_selection_toolbar") {
            NovelSelectionToolbarSurface(
                background = background,
                foreground = foreground,
                onCopy = onCopy,
                onSelectAll = onSelectAll,
            )
        }.first().measure(
            Constraints(maxWidth = maxToolbarWidth, maxHeight = Constraints.Infinity),
        )
        val position = NovelSelectionToolbarPlacement.place(
            selection = selection.bounds,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarWidth = toolbar.width,
            toolbarHeight = toolbar.height,
            safeTop = safeTopPx,
            safeBottom = viewportHeight - maxOf(safeBottomInsetPx, edgeMarginPx),
            edgeMargin = edgeMarginPx,
            gap = gapPx,
        )
        layout(viewportWidth, viewportHeight) {
            toolbar.place(position.x, position.y)
        }
    }
}

@Composable
private fun NovelSelectionToolbarSurface(
    background: Color,
    foreground: Color,
    onCopy: () -> Unit,
    onSelectAll: () -> Unit,
) {
    val isLight = background.luminance() > 0.5f
    // 阅读器自定义主题的容器色：浅色上下贴近纸色（不刺眼），深色上比正文背景略抬一层。
    val container = if (isLight) {
        lerp(background, Color.White, 0.72f)
    } else {
        lerp(background, Color.White, 0.10f)
    }
    val outline = foreground.copy(alpha = if (isLight) 0.16f else 0.20f)
    val separator = foreground.copy(alpha = if (isLight) 0.14f else 0.18f)
    val ink = foreground
    val shape = RoundedCornerShape(10.dp)

    Surface(
        modifier = Modifier
            .height(40.dp)
            .clip(shape)
            // 吃掉落在工具栏留白上的触摸，避免穿透到正文触发翻页/选区复制。
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        shape = shape,
        color = container,
        contentColor = ink,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, outline),
    ) {
        Row(
            modifier = Modifier.fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SelectionToolbarAction(
                label = stringResource(MR.strings.novel_selection_copy),
                ink = ink,
                emphasized = true,
                onClick = onCopy,
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(18.dp)
                    .background(separator),
            )
            SelectionToolbarAction(
                label = stringResource(MR.strings.novel_selection_select_all),
                ink = ink,
                emphasized = false,
                onClick = onSelectAll,
            )
        }
    }
}

@Composable
private fun SelectionToolbarAction(
    label: String,
    ink: Color,
    emphasized: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = ink,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}
