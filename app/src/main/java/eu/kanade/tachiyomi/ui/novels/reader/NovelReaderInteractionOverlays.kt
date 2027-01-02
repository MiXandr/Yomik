package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.i18n.MR

data class LookupCardUiState(
    val loading: Boolean = false,
    val pinyin: String = "",
    val selectedText: String = "",
    val hasHan: Boolean = false,
    val truncated: Boolean = false,
)

/**
 * Non-modal pinyin card. Position is always computed from the latest selection bounds:
 * prefer BELOW the selected line -> ABOVE if below has insufficient room -> safe-area clamp.
 */
@Composable
fun LookupPinyinOverlay(
    selectionBounds: NovelSelectionBounds,
    state: LookupCardUiState,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 10.dp.roundToPx() }
    val systemBars = WindowInsets.systemBars
    val cutout = WindowInsets.displayCutout
    val safeTopPx = maxOf(systemBars.getTop(density), cutout.getTop(density), edgeMarginPx)
    val safeBottomInsetPx = maxOf(systemBars.getBottom(density), edgeMarginPx)

    // No full-screen pointer interceptor here: taps and scroll drags outside the card reach the
    // reader View directly (the View's outside-tap of a selection suppresses page-turn and emits
    // Cleared("tap_outside"), which the controller turns into closing this card). Scrolling with
    // the card open therefore moves the selection bounds and repositions the card live.
    Box(modifier = modifier.fillMaxSize()) {
        SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
            val vw = constraints.maxWidth
            val vh = constraints.maxHeight
            val safeBottomPx = (vh - safeBottomInsetPx).coerceAtLeast(safeTopPx)
            val availableHeightPx = (safeBottomPx - safeTopPx - gapPx * 2).coerceAtLeast(96.dp.roundToPx())
            val maxCardWidthPx = (vw - edgeMarginPx * 2).coerceAtLeast(0).let {
                minOf(it, with(density) { 440.dp.roundToPx() })
            }
            val card = subcompose("lookup_pinyin_card") {
                LookupPinyinCardSurface(
                    state = state,
                    background = background,
                    foreground = foreground,
                    onClose = onClose,
                    modifier = Modifier.widthIn(max = with(density) { 440.dp }),
                )
            }.first().measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = maxCardWidthPx.coerceAtLeast(1),
                    minHeight = 0,
                    maxHeight = availableHeightPx,
                ),
            )
            val pos = LookupCardPlacement.place(
                selection = selectionBounds,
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

@Composable
private fun LookupPinyinCardSurface(
    state: LookupCardUiState,
    background: Color,
    foreground: Color,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = background.luminance() > 0.5f
    val container = if (isLight) {
        Color.White
    } else {
        lerpColor(background, Color.White, 0.14f)
    }
    val outline = foreground.copy(alpha = if (isLight) 0.18f else 0.24f)
    val displayPinyin = when {
        state.loading -> "…"
        state.pinyin.isBlank() -> "—"
        else -> state.pinyin
    }
    Surface(
        modifier = modifier
            .testTag("lookup_pinyin_card")
            .pointerInput(Unit) {
                // Consume non-button taps on the card itself without propagating to the reader View.
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        shape = RoundedCornerShape(18.dp),
        color = container,
        contentColor = foreground,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, outline),
    ) {
        Box {
            // Strict order required by product: layer 1 pinyin, layer 2 selected original text.
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
            ) {
                Text(
                    text = displayPinyin,
                    color = foreground,
                    fontSize = 28.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 24.dp)
                        .testTag("lookup_pinyin_value"),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = state.selectedText,
                    color = foreground.copy(alpha = 0.78f),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lookup_pinyin_source"),
                )
                if (state.truncated) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(MR.strings.novel_pinyin_truncated, 200),
                        color = foreground.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                // Definition extension point: intentionally renders nothing when no licensed dictionary is installed.
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(40.dp)
                    .testTag("lookup_pinyin_close"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(MR.strings.novel_lookup_close),
                    tint = foreground.copy(alpha = 0.8f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private fun lerpColor(a: Color, b: Color, fraction: Float): Color = Color(
    red = a.red + (b.red - a.red) * fraction,
    green = a.green + (b.green - a.green) * fraction,
    blue = a.blue + (b.blue - a.blue) * fraction,
    alpha = a.alpha + (b.alpha - a.alpha) * fraction,
)

@Composable
private fun noteFieldColors(foreground: Color) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = foreground,
    unfocusedTextColor = foreground,
    cursorColor = foreground,
    focusedBorderColor = foreground,
    unfocusedBorderColor = foreground.copy(alpha = 0.4f),
    focusedLabelColor = foreground,
    unfocusedLabelColor = foreground.copy(alpha = 0.7f),
)

@Composable
fun ReaderNoteEditorDialog(
    titleText: String,
    initialText: String,
    quote: String,
    initialColorArgb: Int?,
    defaultMarkerColor: Int,
    isNew: Boolean,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onSave: suspend (text: String, colorArgb: Int?) -> Boolean,
    onDelete: (suspend () -> Unit)?,
) {
    var text by remember { mutableStateOf(initialText) }
    var markerColor by remember { mutableStateOf(initialColorArgb) }
    var saving by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showCustomColorPicker by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val markerChoices = listOf(defaultMarkerColor, 0xFF74C0FC.toInt(), 0xFF8CE99A.toInt(), 0xFFD0BFFF.toInt(), 0xFFF783AC.toInt())

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = background,
        titleContentColor = foreground,
        textContentColor = foreground,
        title = { Text(titleText, color = foreground) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .semantics { testTagsAsResourceId = true },
            ) {
                if (quote.isNotBlank()) {
                    Text(
                        text = quote,
                        color = foreground.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(foreground.copy(alpha = 0.07f))
                            .padding(10.dp),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= 20_000) text = it },
                    minLines = 3,
                    maxLines = 8,
                    label = { Text(stringResource(MR.strings.novel_note_input_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    colors = noteFieldColors(foreground),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("note_editor_input"),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    markerChoices.forEachIndexed { index, c ->
                        val selected = if (index == 0) markerColor == null || markerColor == c else markerColor == c
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .padding(5.dp)
                                .clip(CircleShape)
                                .background(Color(c))
                                .border(
                                    width = if (selected) 2.dp else 0.dp,
                                    color = if (selected) foreground else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { markerColor = if (index == 0) null else c },
                        )
                    }
                }
                // 新建/编辑批注时即可直接选自定义颜色，不必先保存再进二级气泡改色。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showCustomColorPicker = true }
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                        .testTag("note_editor_custom_color"),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(markerColor ?: defaultMarkerColor))
                            .border(1.dp, foreground.copy(alpha = 0.35f), CircleShape),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(MR.strings.novel_selection_custom_color),
                        style = MaterialTheme.typography.bodyMedium,
                        color = foreground,
                    )
                }
                if (text.length > 18_000) {
                    Text(
                        text = "${text.length}/20000",
                        style = MaterialTheme.typography.labelSmall,
                        color = foreground.copy(alpha = 0.6f),
                    )
                }
                if (confirmDelete && onDelete != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            scope.launch {
                                saving = true
                                onDelete()
                            }
                        },
                    ) { Text(stringResource(MR.strings.novel_mark_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            Row {
                if (!isNew && onDelete != null) {
                    TextButton(
                        enabled = !saving,
                        onClick = { confirmDelete = !confirmDelete },
                    ) { Text(stringResource(MR.strings.novel_mark_delete), color = foreground) }
                }
                TextButton(
                    enabled = text.isNotBlank() && text.length <= 20_000 && !saving,
                    onClick = {
                        scope.launch {
                            saving = true
                            onSave(text.trim(), markerColor)
                            saving = false
                        }
                    },
                    modifier = Modifier.testTag("note_editor_save"),
                ) {
                    Text(if (saving) "…" else stringResource(MR.strings.novel_mark_save), color = foreground)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
            }
        },
    )
    if (showCustomColorPicker) {
        ReaderHexColorPickerDialog(
            title = stringResource(MR.strings.novel_selection_custom_color),
            initialColorArgb = markerColor ?: defaultMarkerColor,
            background = background,
            foreground = foreground,
            onDismiss = { showCustomColorPicker = false },
            onConfirm = { pickedColor ->
                markerColor = pickedColor
                showCustomColorPicker = false
            },
        )
    }
}

@Composable
fun ReaderBookmarkEditorDialog(
    initialTitle: String,
    initialRemark: String,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onSave: (String, String, Int) -> Unit,
    initialColorArgb: Int = tachiyomi.domain.novel.annotation.DEFAULT_BOOKMARK_COLOR_ARGB,
    quote: String = "",
) {
    var title by remember { mutableStateOf(initialTitle) }
    var remark by remember { mutableStateOf(initialRemark) }
    var bookmarkColor by remember { mutableStateOf(initialColorArgb) }
    var showCustomColorPicker by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(12.dp),
        containerColor = background,
        titleContentColor = foreground,
        textContentColor = foreground,
        title = { Text(stringResource(MR.strings.novel_selection_bookmark), color = foreground) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .semantics { testTagsAsResourceId = true },
            ) {
                if (quote.isNotBlank()) {
                    Text(
                        text = quote,
                        color = foreground.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(foreground.copy(alpha = 0.07f))
                            .padding(10.dp),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 200) title = it },
                    singleLine = true,
                    label = { Text(stringResource(MR.strings.novel_bookmark_name_hint)) },
                    colors = noteFieldColors(foreground),
                    modifier = Modifier.fillMaxWidth().testTag("bookmark_title_input"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = remark,
                    onValueChange = { if (it.length <= 4_000) remark = it },
                    minLines = 2,
                    maxLines = 4,
                    label = { Text(stringResource(MR.strings.novel_bookmark_remark_hint)) },
                    colors = noteFieldColors(foreground),
                    modifier = Modifier.fillMaxWidth().testTag("bookmark_editor_remark_input"),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ReaderAnnotationUiLogic.highlightPresets.forEach { c ->
                        val selected = (bookmarkColor and 0x00FFFFFF) == (c and 0x00FFFFFF)
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .padding(4.dp)
                                .clip(CircleShape)
                                .background(Color(c))
                                .border(
                                    width = if (selected) 2.dp else 0.dp,
                                    color = if (selected) foreground else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { bookmarkColor = c }
                                .testTag("bookmark_editor_color_" + (c and 0xFFFFFF).toString(16)),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showCustomColorPicker = true }
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                        .testTag("bookmark_editor_custom_color"),
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(bookmarkColor))
                            .border(1.dp, foreground.copy(alpha = 0.35f), CircleShape),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(MR.strings.novel_selection_custom_color),
                        style = MaterialTheme.typography.bodyMedium,
                        color = foreground,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.length <= 200 && remark.length <= 4_000,
                onClick = { onSave(title.trim(), remark.trim(), bookmarkColor) },
                modifier = Modifier.testTag("bookmark_editor_save"),
            ) {
                Text(stringResource(MR.strings.novel_mark_save), color = foreground)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
            }
        },
    )
    if (showCustomColorPicker) {
        ReaderHexColorPickerDialog(
            title = stringResource(MR.strings.novel_selection_custom_color),
            initialColorArgb = bookmarkColor,
            background = background,
            foreground = foreground,
            onDismiss = { showCustomColorPicker = false },
            onConfirm = { picked ->
                bookmarkColor = picked
                showCustomColorPicker = false
            },
        )
    }
}

@Composable
fun ReaderCustomColorDialog(
    initialColorArgb: Int,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    var hex by remember { mutableStateOf(ReaderAnnotationUiLogic.formatHexColor(initialColorArgb)) }
    val parsed = ReaderAnnotationUiLogic.parseHexColor(hex)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = foreground,
        title = { Text(stringResource(MR.strings.novel_selection_custom_color), color = foreground) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(parsed?.let { Color(it) } ?: Color.Gray),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    OutlinedTextField(
                        value = hex,
                        onValueChange = { hex = it.take(7) },
                        singleLine = true,
                        isError = parsed == null,
                        placeholder = { Text(stringResource(MR.strings.novel_custom_color_hex_hint)) },
                        colors = noteFieldColors(foreground),
                        modifier = Modifier.weight(1f).testTag("custom_color_hex_input"),
                    )
                }
                if (parsed == null) {
                    Text(
                        stringResource(MR.strings.novel_custom_color_invalid),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                ReaderAnnotationUiLogic.extendedPalette.chunked(6).forEach { row ->
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        row.forEach { c ->
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .padding(3.dp)
                                    .clip(CircleShape)
                                    .background(Color(c))
                                    .clickable {
                                        hex = ReaderAnnotationUiLogic.formatHexColor(c)
                                    },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = { parsed?.let(onApply) },
                modifier = Modifier.testTag("custom_color_apply"),
            ) { Text(stringResource(MR.strings.novel_mark_save), color = foreground) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.novel_mark_cancel), color = foreground)
            }
        },
    )
}

@Composable
fun NovelAnnotationNotebookSheet(
    initialTab: Int,
    highlights: List<NovelHighlight>,
    notes: List<NovelNoteMark>,
    bookmarks: List<NovelBookmarkMark>,
    currentChapterIndex: Int,
    chapterIndexForKey: (String, Int) -> Int,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onJumpBookmark: (NovelBookmarkMark) -> Unit,
    onEditBookmark: (NovelBookmarkMark) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onJumpHighlight: (NovelHighlight) -> Unit,
    onRecolorHighlight: (String, Int) -> Unit,
    onDeleteHighlight: (String) -> Unit,
    onJumpNote: (NovelNoteMark) -> Unit,
    onEditNote: (NovelNoteMark) -> Unit,
    onDeleteNote: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableStateOf(initialTab.coerceIn(0, 2)) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = background,
        contentColor = foreground,
    ) {
        Column(modifier = Modifier.fillMaxWidth().height(480.dp)) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = background,
                contentColor = foreground,
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(stringResource(MR.strings.novel_bookmark_list_title), color = foreground) },
                    modifier = Modifier.testTag("notebook_tab_bookmarks"),
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text(stringResource(MR.strings.novel_highlight_list_title), color = foreground) },
                    modifier = Modifier.testTag("notebook_tab_highlights"),
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text(stringResource(MR.strings.novel_note_list_title), color = foreground) },
                    modifier = Modifier.testTag("notebook_tab_notes"),
                )
            }
            HorizontalDivider(color = foreground.copy(alpha = 0.12f))
            when (selectedTab) {
                0 -> {
                    val sorted = bookmarks.sortedWith(
                        compareBy<NovelBookmarkMark>(
                            { chapterIndexForKey(it.anchor.chapterKey, it.anchor.chapterIndexHint) },
                            { it.anchor.startBlock },
                            { it.anchor.startUtf16 },
                        ),
                    )
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        items(sorted, key = { it.id }) { bm ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onJumpBookmark(bm) }
                                    .padding(horizontal = 20.dp, vertical = 10.dp)
                                    .testTag("bookmark_item_${bm.id}"),
                            ) {
                                val title = bm.title.ifBlank {
                                    bm.anchor.chapterTitleSnapshot.ifBlank {
                                        bm.anchor.quoteText.take(24).ifBlank { bm.anchor.chapterKey }
                                    }
                                }
                                Text(title, color = foreground, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (bm.anchor.quoteText.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(bm.anchor.quoteText, color = foreground.copy(alpha = 0.72f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (bm.remark.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(bm.remark, color = foreground.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Row {
                                    TextButton(onClick = { onEditBookmark(bm) }) { Text(stringResource(MR.strings.novel_mark_edit), color = foreground) }
                                    TextButton(onClick = { onDeleteBookmark(bm.id) }) { Text(stringResource(MR.strings.novel_mark_delete), color = foreground.copy(alpha = 0.8f)) }
                                }
                            }
                            HorizontalDivider(color = foreground.copy(alpha = 0.08f))
                        }
                    }
                }
                1 -> {
                    val sorted = highlights.sortedByDescending { it.updatedAt }
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        items(sorted, key = { it.id }) { hl ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = hl.anchor.quoteText.ifBlank { hl.anchor.chapterTitleSnapshot },
                                    color = foreground,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().clickable { onJumpHighlight(hl) },
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ReaderAnnotationUiLogic.highlightPresets.forEach { c ->
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .padding(5.dp)
                                                .clip(CircleShape)
                                                .background(Color(c))
                                                .border(
                                                    width = if (hl.colorArgb and 0x00FFFFFF == c and 0x00FFFFFF) 2.dp else 0.dp,
                                                    color = foreground,
                                                    shape = CircleShape,
                                                )
                                                .clickable { onRecolorHighlight(hl.id, c) }
                                                .testTag("highlight_swatch_${hl.id}_${c and 0xFFFFFF}"),
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    TextButton(onClick = { onJumpHighlight(hl) }) { Text(stringResource(MR.strings.novel_jump_to_source), color = foreground) }
                                    TextButton(onClick = { onDeleteHighlight(hl.id) }, modifier = Modifier.testTag("highlight_delete_${hl.id}")) {
                                        Text(stringResource(MR.strings.novel_mark_delete), color = foreground)
                                    }
                                }
                            }
                            HorizontalDivider(color = foreground.copy(alpha = 0.08f))
                        }
                    }
                }
                else -> {
                    val sorted = notes.sortedByDescending { it.updatedAt }
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        items(sorted, key = { it.id }) { note ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = note.noteText,
                                    color = foreground,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().clickable { onEditNote(note) },
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = note.anchor.quoteText,
                                    color = foreground.copy(alpha = 0.65f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row {
                                    TextButton(onClick = { onJumpNote(note) }) { Text(stringResource(MR.strings.novel_jump_to_source), color = foreground) }
                                    TextButton(onClick = { onEditNote(note) }, modifier = Modifier.testTag("note_edit_${note.id}")) {
                                        Text(stringResource(MR.strings.novel_mark_edit), color = foreground)
                                    }
                                    TextButton(onClick = { onDeleteNote(note.id) }) { Text(stringResource(MR.strings.novel_mark_delete), color = foreground) }
                                }
                            }
                            HorizontalDivider(color = foreground.copy(alpha = 0.08f))
                        }
                    }
                }
            }
        }
    }
}
