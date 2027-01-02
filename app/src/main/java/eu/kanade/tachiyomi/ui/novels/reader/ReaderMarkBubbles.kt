package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
private fun bubbleFieldColors(foreground: Color) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = foreground,
    unfocusedTextColor = foreground,
    cursorColor = foreground,
    focusedBorderColor = foreground.copy(alpha = 0.6f),
    unfocusedBorderColor = foreground.copy(alpha = 0.3f),
)

@Composable
private fun BubbleOverlayFrame(
    anchorBounds: NovelSelectionBounds,
    cardTestTag: String,
    closeTestTag: String,
    headerTitle: String,
    headerLeadingColor: Int?,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    uniformCenterX: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 10.dp.roundToPx() }
    val minTopPx = with(density) { 8.dp.roundToPx() }
    val minBottomPx = with(density) { 8.dp.roundToPx() }
    val imeMarginPx = with(density) { 4.dp.roundToPx() }
    val maxCardWidthDp = with(density) { 340.dp }
    val minCardWidthDp = with(density) { 260.dp }
    val safeDrawing = WindowInsets.safeDrawing
    val systemBars = WindowInsets.systemBars
    val ime = WindowInsets.ime

    val isLight = background.luminance() > 0.5f
    val containerColor = if (isLight) Color.White else bubbleLerpColor(background, Color.White, 0.14f)
    val outlineColor = foreground.copy(alpha = if (isLight) 0.16f else 0.24f)

    Box(modifier = Modifier.fillMaxSize()) {
        SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
            val vw = constraints.maxWidth
            val vh = constraints.maxHeight
            val safeTopPx = maxOf(safeDrawing.getTop(density), minTopPx)
            var safeBottomPx = (vh - maxOf(systemBars.getBottom(density), minBottomPx)).coerceAtLeast(safeTopPx)
            val imeBottomPx = ime.getBottom(density)
            if (imeBottomPx > 0) {
                safeBottomPx = minOf(safeBottomPx, (vh - imeBottomPx - imeMarginPx).coerceAtLeast(safeTopPx))
            }
            val availableHeightPx = (safeBottomPx - safeTopPx - gapPx * 2)
                .coerceAtLeast(96.dp.roundToPx())
            val maxCardWidthPx = (vw - edgeMarginPx * 2)
                .coerceAtLeast(1)
                .let { minOf(it, maxCardWidthDp.roundToPx()) }

            val card = subcompose("mark_bubble_card") {
                Surface(
                    modifier = Modifier
                        .widthIn(min = minCardWidthDp, max = maxCardWidthDp)
                        .testTag(cardTestTag)
                        .semantics { testTagsAsResourceId = true }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                    shape = RoundedCornerShape(16.dp),
                    color = containerColor,
                    contentColor = foreground,
                    tonalElevation = 0.dp,
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, outlineColor),
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (headerLeadingColor != null) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(headerLeadingColor)),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = headerTitle,
                                color = foreground,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onClose,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag(closeTestTag),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(MR.strings.novel_lookup_close),
                                    tint = foreground.copy(alpha = 0.8f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        content()
                    }
                }
            }.first().measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = maxCardWidthPx,
                    minHeight = 0,
                    maxHeight = availableHeightPx,
                ),
            )

            // 同一行不同批注点击时卡片水平位置保持一致（统一以屏幕中线为水平锚点，不再随左/右批注漂移）。
            val placementAnchor = if (uniformCenterX) {
                anchorBounds.copy(left = vw * 0.5f - 8f, right = vw * 0.5f + 8f)
            } else {
                anchorBounds
            }
            val pos = LookupCardPlacement.place(
                selection = placementAnchor,
                cardWidth = card.width,
                cardHeight = card.height,
                viewportWidth = vw,
                viewportHeight = vh,
                safeTop = safeTopPx,
                safeBottom = safeBottomPx,
                edgeMargin = edgeMarginPx,
                gap = gapPx,
            )
            layout(vw, vh) {
                card.place(pos.x, pos.y)
            }
        }
    }
}

private fun bubbleLerpColor(a: Color, b: Color, fraction: Float): Color = Color(
    red = a.red + (b.red - a.red) * fraction,
    green = a.green + (b.green - a.green) * fraction,
    blue = a.blue + (b.blue - a.blue) * fraction,
    alpha = a.alpha + (b.alpha - a.alpha) * fraction,
)

@Composable
private fun BubbleColorRow(
    selectedColorArgb: Int,
    onColorClick: (Int) -> Unit,
    onCustomColorClick: () -> Unit,
    tagPrefix: String,
    customTag: String,
    foreground: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ReaderAnnotationUiLogic.highlightPresets.forEach { c ->
            val isSelected = (selectedColorArgb and 0x00FFFFFF) == (c and 0x00FFFFFF)
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable { onColorClick(c) }
                    .testTag(tagPrefix + (c and 0xFFFFFF).toString(16)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) foreground else foreground.copy(alpha = 0.25f),
                            shape = CircleShape,
                        ),
                )
            }
        }
        TextButton(
            onClick = onCustomColorClick,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.testTag(customTag),
        ) {
            Text(
                text = stringResource(MR.strings.novel_selection_custom_color),
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
                maxLines = 1,
            )
        }
    }
}

private fun formatBubbleTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

@Composable
fun NoteBubbleCardOverlay(
    anchorBounds: NovelSelectionBounds,
    note: NovelNoteMark,
    defaultNoteColorArgb: Int,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    onSaveEdit: (text: String, colorArgb: Int?) -> Unit,
    onRecolor: (Int) -> Unit,
    onCustomColorClick: () -> Unit,
    onDelete: () -> Unit,
) {
    var editing by remember(note.id) { mutableStateOf(false) }
    var editText by remember(note.id) { mutableStateOf(note.noteText) }
    var editColor by remember(note.id) { mutableStateOf(note.colorArgb ?: defaultNoteColorArgb) }

    LaunchedEffect(note.id) {
        editing = false
        editText = note.noteText
        editColor = note.colorArgb ?: defaultNoteColorArgb
    }

    BubbleOverlayFrame(
        anchorBounds = anchorBounds,
        uniformCenterX = true,
        cardTestTag = "note_bubble_card",
        closeTestTag = "note_bubble_close",
        headerTitle = stringResource(MR.strings.novel_selection_note),
        headerLeadingColor = note.colorArgb ?: defaultNoteColorArgb,
        background = background,
        foreground = foreground,
        onClose = onClose,
    ) {
        Text(
            text = note.anchor.quoteText,
            color = foreground.copy(alpha = 0.72f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("note_bubble_quote"),
        )
        Spacer(modifier = Modifier.height(8.dp))

        if (editing) {
            OutlinedTextField(
                value = editText,
                onValueChange = { editText = it },
                minLines = 2,
                maxLines = 5,
                colors = bubbleFieldColors(foreground),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("note_bubble_input"),
            )
            Spacer(modifier = Modifier.height(6.dp))
            BubbleColorRow(
                selectedColorArgb = editColor,
                onColorClick = { editColor = it },
                onCustomColorClick = onCustomColorClick,
                tagPrefix = "note_bubble_color_",
                customTag = "note_bubble_custom_color",
                foreground = foreground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    enabled = editText.trim().isNotEmpty() && editText.trim().length <= 20000,
                    onClick = {
                        editing = false
                        onSaveEdit(editText.trim(), editColor)
                    },
                    modifier = Modifier.testTag("note_bubble_save"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_save), color = foreground)
                }
                TextButton(
                    onClick = { editing = false },
                    modifier = Modifier.testTag("note_bubble_cancel_edit"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
                }
            }
        } else {
            Text(
                text = note.noteText,
                color = foreground,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("note_bubble_text"),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = formatBubbleTime(note.createdAt),
                color = foreground.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.testTag("note_bubble_time"),
            )
            Spacer(modifier = Modifier.height(6.dp))
            BubbleColorRow(
                selectedColorArgb = note.colorArgb ?: defaultNoteColorArgb,
                onColorClick = onRecolor,
                onCustomColorClick = onCustomColorClick,
                tagPrefix = "note_bubble_color_",
                customTag = "note_bubble_custom_color",
                foreground = foreground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        editText = note.noteText
                        editColor = note.colorArgb ?: defaultNoteColorArgb
                        editing = true
                    },
                    modifier = Modifier.testTag("note_bubble_edit"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_edit), color = foreground)
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("note_bubble_delete"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_delete), color = foreground)
                }
            }
        }
    }
}

@Composable
fun HighlightBubbleCardOverlay(
    anchorBounds: NovelSelectionBounds,
    highlight: NovelHighlight,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    onRecolor: (Int) -> Unit,
    onCustomColorClick: () -> Unit,
    onAddNote: () -> Unit,
    onAddBookmark: () -> Unit,
    onCopyText: () -> Unit,
    onDelete: () -> Unit,
) {
    BubbleOverlayFrame(
        anchorBounds = anchorBounds,
        cardTestTag = "highlight_bubble_card",
        closeTestTag = "highlight_bubble_close",
        headerTitle = stringResource(MR.strings.novel_selection_highlight),
        headerLeadingColor = highlight.colorArgb,
        background = background,
        foreground = foreground,
        onClose = onClose,
    ) {
        Text(
            text = highlight.anchor.quoteText,
            color = foreground,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("highlight_bubble_quote"),
        )
        Spacer(modifier = Modifier.height(8.dp))
        BubbleColorRow(
            selectedColorArgb = highlight.colorArgb,
            onColorClick = onRecolor,
            onCustomColorClick = onCustomColorClick,
            tagPrefix = "highlight_bubble_color_",
            customTag = "highlight_bubble_custom_color",
            foreground = foreground,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            TextButton(
                onClick = onAddNote,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("highlight_bubble_add_note"),
            ) {
                Text(
                    stringResource(MR.strings.novel_selection_note),
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onAddBookmark,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("highlight_bubble_add_bookmark"),
            ) {
                Text(
                    stringResource(MR.strings.novel_selection_bookmark),
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            TextButton(
                onClick = onCopyText,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("highlight_bubble_copy"),
            ) {
                Text(
                    stringResource(MR.strings.novel_selection_copy),
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onDelete,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("highlight_bubble_delete"),
            ) {
                Text(
                    stringResource(MR.strings.novel_mark_delete),
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun BookmarkBubbleCardOverlay(
    anchorBounds: NovelSelectionBounds,
    bookmark: NovelBookmarkMark,
    chapterTitle: String,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    onSaveRemark: (String) -> Unit,
    onRecolor: (Int) -> Unit,
    onCustomColorClick: () -> Unit,
    onJump: () -> Unit,
    onDelete: () -> Unit,
) {
    var editing by remember(bookmark.id) { mutableStateOf(false) }
    var remarkText by remember(bookmark.id) { mutableStateOf(bookmark.remark) }

    LaunchedEffect(bookmark.id) {
        editing = false
        remarkText = bookmark.remark
    }

    BubbleOverlayFrame(
        anchorBounds = anchorBounds,
        cardTestTag = "bookmark_bubble_card",
        closeTestTag = "bookmark_bubble_close",
        headerTitle = stringResource(MR.strings.novel_selection_bookmark),
        headerLeadingColor = bookmark.colorArgb,
        background = background,
        foreground = foreground,
        onClose = onClose,
    ) {
        Text(
            text = chapterTitle,
            color = foreground.copy(alpha = 0.85f),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bookmark_bubble_chapter"),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = bookmark.anchor.quoteText,
            color = foreground.copy(alpha = 0.72f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bookmark_bubble_quote"),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = formatBubbleTime(bookmark.createdAt),
                color = foreground.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.testTag("bookmark_bubble_time"),
            )
            Text(
                text = String.format(
                    Locale.getDefault(),
                    "%.1f%%",
                    bookmark.anchor.fallbackFraction.coerceIn(0f, 1f) * 100,
                ),
                color = foreground.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.testTag("bookmark_bubble_position"),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        BubbleColorRow(
            selectedColorArgb = bookmark.colorArgb,
            onColorClick = onRecolor,
            onCustomColorClick = onCustomColorClick,
            tagPrefix = "bookmark_bubble_color_",
            customTag = "bookmark_bubble_custom_color",
            foreground = foreground,
        )
        if (editing) {
            OutlinedTextField(
                value = remarkText,
                onValueChange = { remarkText = it },
                minLines = 2,
                maxLines = 5,
                label = { Text(stringResource(MR.strings.novel_bookmark_remark_hint)) },
                colors = bubbleFieldColors(foreground),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bookmark_bubble_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        editing = false
                        onSaveRemark(remarkText.trim())
                    },
                    modifier = Modifier.testTag("bookmark_bubble_save"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_save), color = foreground)
                }
                TextButton(
                    onClick = { editing = false },
                    modifier = Modifier.testTag("bookmark_bubble_cancel"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
                }
            }
        } else {
            val hasRemark = bookmark.remark.isNotBlank()
            Text(
                text = if (hasRemark) bookmark.remark else stringResource(MR.strings.novel_bubble_no_remark),
                color = if (hasRemark) foreground else foreground.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bookmark_bubble_remark"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = {
                        remarkText = bookmark.remark
                        editing = true
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("bookmark_bubble_edit"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_edit), color = foreground, maxLines = 1)
                }
                TextButton(
                    onClick = onJump,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("bookmark_bubble_jump"),
                ) {
                    Text(stringResource(MR.strings.novel_bubble_jump), color = foreground, maxLines = 1)
                }
                TextButton(
                    onClick = onDelete,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("bookmark_bubble_delete"),
                ) {
                    Text(stringResource(MR.strings.novel_mark_delete), color = foreground, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun ReaderHexColorPickerDialog(
    title: String,
    initialColorArgb: Int,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var hex by remember(initialColorArgb) { mutableStateOf(ReaderAnnotationUiLogic.formatHexColor(initialColorArgb)) }
    val parsed = ReaderAnnotationUiLogic.parseHexColor(hex)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = foreground,
        textContentColor = foreground,
        title = { Text(title, color = foreground) },
        text = {
            Column(
                modifier = Modifier
                    .semantics { testTagsAsResourceId = true }
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(parsed?.let { Color(it) } ?: Color.Gray)
                            .border(1.dp, foreground.copy(alpha = 0.2f), RoundedCornerShape(8.dp)),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    OutlinedTextField(
                        value = hex,
                        onValueChange = { hex = it.take(8) },
                        singleLine = true,
                        isError = parsed == null,
                        placeholder = { Text(stringResource(MR.strings.novel_custom_color_hex_hint)) },
                        colors = bubbleFieldColors(foreground),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("color_picker_hex_input"),
                    )
                }
                if (parsed == null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(MR.strings.novel_custom_color_invalid),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                ReaderAnnotationUiLogic.extendedPalette.chunked(6).forEach { rowColors ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        rowColors.forEach { c ->
                            val selected = parsed != null && (parsed and 0xFFFFFF) == (c and 0xFFFFFF)
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable { hex = ReaderAnnotationUiLogic.formatHexColor(c) }
                                    .testTag("color_picker_swatch_" + (c and 0xFFFFFF).toString(16)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color(c))
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) foreground else foreground.copy(alpha = 0.2f),
                                            shape = CircleShape,
                                        ),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = { parsed?.let(onConfirm) },
                modifier = Modifier
                    .semantics { testTagsAsResourceId = true }
                    .testTag("color_picker_confirm"),
            ) {
                Text(stringResource(MR.strings.novel_mark_save), color = foreground)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .semantics { testTagsAsResourceId = true }
                    .testTag("color_picker_cancel"),
            ) {
                Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
            }
        },
    )
}
