package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 一级选择工具栏动作顺序（硬约束）：
 * 复制 → 查词 → 高亮 → 批注 → 书签；全选放在末尾 `⋮` 菜单里。
 */
internal val PrimarySelectionActions: List<String> =
    listOf("copy", "lookup", "highlight", "note", "bookmark")

/** 高亮色板预设色（ARGB）。 */
internal val SelectionHighlightPresetColors: List<Int> = listOf(
    0xFFFFE066.toInt(),
    0xFF8CE99A.toInt(),
    0xFF74C0FC.toInt(),
    0xFFFAA2C1.toInt(),
    0xFFD0BFFF.toInt(),
)

/**
 * 阅读器专属的文本选择悬浮工具栏。
 *
 * 一级顺序固定为「复制 → 查词 → 高亮 → 批注 → 书签」，末尾紧凑 `⋮` 菜单提供「全选」与
 * 「取消选择」。`highlightPanelExpanded` 展开时在同一容器第二行显示色板，整块合并测量后
 * 统一交给 [NovelSelectionToolbarPlacement] 定位，上下翻转时两行不分离。
 *
 * 窄屏或大字体下按钮行超过可用宽度时通过单行 `horizontalScroll` 兜底，保证按钮不被裁切或
 * 挤出屏幕；容器消费所有落在工具栏留白上的 pointer 事件，防止穿透到正文翻页/清选区。
 */
@Composable
fun NovelSelectionToolbarOverlay(
    selection: NovelSelectionUi,
    background: Color,
    foreground: Color,
    onCopy: () -> Unit,
    onLookup: () -> Unit,
    onHighlight: () -> Unit,
    onNote: () -> Unit,
    onBookmark: () -> Unit,
    onSelectAll: () -> Unit = {},
    onDismissSelection: () -> Unit = {},
    highlightPanelExpanded: Boolean = false,
    onHighlightColor: (Int) -> Unit = {},
    onRemoveHighlight: () -> Unit = {},
    hasOverlappingHighlight: Boolean = false,
    activeHighlightColor: Int? = null,
    onCustomColorClick: () -> Unit = {},
) {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 8.dp.roundToPx() }
    val gapPx = with(density) { 6.dp.roundToPx() }
    val safeTopPx = maxOf(WindowInsets.safeDrawing.getTop(density), edgeMarginPx)
    val safeBottomInsetPx = WindowInsets.safeDrawing.getBottom(density)

    SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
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
                onLookup = onLookup,
                onHighlight = onHighlight,
                onNote = onNote,
                onBookmark = onBookmark,
                onSelectAll = onSelectAll,
                onDismissSelection = onDismissSelection,
                highlightPanelExpanded = highlightPanelExpanded,
                onHighlightColor = onHighlightColor,
                onRemoveHighlight = onRemoveHighlight,
                hasOverlappingHighlight = hasOverlappingHighlight,
                activeHighlightColor = activeHighlightColor,
                onCustomColorClick = onCustomColorClick,
            )
        }.first().measure(
            Constraints(maxWidth = maxToolbarWidth, maxHeight = Constraints.Infinity),
        )
        // 起点手柄圆点位于选区字形带上方外侧（圆心约在 bounds.top 上方 18px、圆顶约上方 35px），
        // 给工具栏额外预留手柄净空，避免工具栏卡片盖住起点手柄圆盘。
        val handleClearancePx = with(density) { 14.dp.roundToPx() }
        val position = NovelSelectionToolbarPlacement.place(
            selection = selection.bounds.copy(top = selection.bounds.top - handleClearancePx),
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
    onLookup: () -> Unit,
    onHighlight: () -> Unit,
    onNote: () -> Unit,
    onBookmark: () -> Unit,
    onSelectAll: () -> Unit,
    onDismissSelection: () -> Unit,
    highlightPanelExpanded: Boolean,
    onHighlightColor: (Int) -> Unit,
    onRemoveHighlight: () -> Unit,
    hasOverlappingHighlight: Boolean,
    activeHighlightColor: Int?,
    onCustomColorClick: () -> Unit,
) {
    val isLight = background.luminance() > 0.5f
    val container = if (isLight) {
        lerp(background, Color.White, 0.72f)
    } else {
        lerp(background, Color.White, 0.10f)
    }
    val outline = foreground.copy(alpha = if (isLight) 0.16f else 0.20f)
    val separator = foreground.copy(alpha = if (isLight) 0.14f else 0.18f)
    val ink = foreground
    val shape = RoundedCornerShape(10.dp)
    var moreExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .clip(shape)
            // 吃掉落在工具栏留白上的触摸，避免穿透到正文触发翻页/取消选区。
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
        Column {
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectionToolbarAction(
                    label = stringResource(MR.strings.novel_selection_copy),
                    ink = ink,
                    emphasized = true,
                    onClick = onCopy,
                )
                SelectionToolbarDivider(separator)
                SelectionToolbarAction(
                    label = stringResource(MR.strings.novel_selection_lookup),
                    ink = ink,
                    emphasized = false,
                    onClick = onLookup,
                )
                SelectionToolbarDivider(separator)
                SelectionToolbarAction(
                    label = stringResource(MR.strings.novel_selection_highlight),
                    ink = ink,
                    emphasized = highlightPanelExpanded,
                    onClick = onHighlight,
                )
                SelectionToolbarDivider(separator)
                SelectionToolbarAction(
                    label = stringResource(MR.strings.novel_selection_note),
                    ink = ink,
                    emphasized = false,
                    onClick = onNote,
                )
                SelectionToolbarDivider(separator)
                SelectionToolbarAction(
                    label = stringResource(MR.strings.novel_selection_bookmark),
                    ink = ink,
                    emphasized = false,
                    onClick = onBookmark,
                )
                SelectionToolbarDivider(separator)

                val moreLabel = stringResource(MR.strings.novel_selection_more)
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 40.dp)
                        .clickable(role = Role.Button, onClick = { moreExpanded = true })
                        .semantics { contentDescription = moreLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "⋮",
                        color = ink,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    DropdownMenu(
                        expanded = moreExpanded,
                        onDismissRequest = { moreExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.novel_selection_select_all)) },
                            onClick = {
                                moreExpanded = false
                                onSelectAll()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.novel_selection_cancel_selection)) },
                            onClick = {
                                moreExpanded = false
                                onDismissSelection()
                            },
                        )
                    }
                }
            }

            if (highlightPanelExpanded) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SelectionHighlightPresetColors.forEach { colorArgb ->
                        val selected = activeHighlightColor == colorArgb
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = { onHighlightColor(colorArgb) }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (selected) 26.dp else 22.dp)
                                    .background(Color(colorArgb), CircleShape)
                                    .border(
                                        BorderStroke(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) ink else outline,
                                        ),
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                    SelectionToolbarAction(
                        label = stringResource(MR.strings.novel_selection_custom_color),
                        ink = ink,
                        emphasized = false,
                        horizontalPadding = 12.dp,
                        onClick = onCustomColorClick,
                    )
                    if (hasOverlappingHighlight) {
                        SelectionToolbarAction(
                            label = stringResource(MR.strings.novel_selection_remove_highlight),
                            ink = ink,
                            emphasized = false,
                            horizontalPadding = 12.dp,
                            onClick = onRemoveHighlight,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionToolbarDivider(color: Color) {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(18.dp)
            .background(color),
    )
}

@Composable
private fun SelectionToolbarAction(
    label: String,
    ink: Color,
    emphasized: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp = 15.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding),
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
