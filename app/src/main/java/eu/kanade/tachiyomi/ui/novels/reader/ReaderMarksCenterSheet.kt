package eu.kanade.tachiyomi.ui.novels.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderMarksCenterSheet(
    chapterKeysAndTitles: List<Pair<String, String>>, // 每个元素的 first = chapterKey，second = 章节标题，按章节顺序排列（可能空，非空时用于章节筛选下拉）
    highlights: List<NovelHighlight>,
    notes: List<NovelNoteMark>,
    bookmarks: List<NovelBookmarkMark>,
    defaultNoteColorArgb: Int,
    initialCategory: String = "all", // "all" / "highlights" / "notes" / "bookmarks"
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onJumpHighlight: (NovelHighlight) -> Unit,
    onJumpNote: (NovelNoteMark) -> Unit,
    onJumpBookmark: (NovelBookmarkMark) -> Unit,
    onEditNote: (NovelNoteMark) -> Unit,
    onEditBookmark: (NovelBookmarkMark) -> Unit,
    onRecolorHighlight: (String, Int) -> Unit,
    onDeleteHighlights: (List<String>) -> Unit,
    onDeleteNotes: (List<String>) -> Unit,
    onDeleteBookmarks: (List<String>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var category by remember { mutableStateOf(initialCategory) }
    var query by remember { mutableStateOf("") }
    var chapterFilter by remember { mutableStateOf<String?>(null) }
    var sortMode by remember { mutableStateOf(MarksSortMode.TIME_DESC) }
    var colorFilterRgb by remember { mutableStateOf<Int?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var chapterMenuOpen by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }

    val chapterOptions: List<Pair<String, String>> = remember(
        chapterKeysAndTitles,
        highlights,
        notes,
        bookmarks,
    ) {
        if (chapterKeysAndTitles.isNotEmpty()) {
            chapterKeysAndTitles.distinctBy { it.first }
        } else {
            val fromMarks = mutableListOf<Pair<String, String>>()
            highlights.forEach { a -> fromMarks += a.anchor.chapterKey to a.anchor.chapterTitleSnapshot }
            notes.forEach { a -> fromMarks += a.anchor.chapterKey to a.anchor.chapterTitleSnapshot }
            bookmarks.forEach { a -> fromMarks += a.anchor.chapterKey to a.anchor.chapterTitleSnapshot }
            fromMarks.map { (k, t) -> k to t.ifBlank { k } }.distinctBy { it.first }
        }
    }

    val allItems = remember(highlights, notes, bookmarks, defaultNoteColorArgb) {
        ReaderMarksCenterLogic.buildItems(highlights, notes, bookmarks, defaultNoteColorArgb)
    }
    val filtered = remember(
        allItems,
        category,
        query,
        chapterFilter,
        sortMode,
        colorFilterRgb,
        chapterKeysAndTitles,
    ) {
        ReaderMarksCenterLogic.filterAndSort(
            items = allItems,
            category = category,
            query = query,
            chapterFilterKey = chapterFilter,
            sortMode = sortMode,
            colorFilterRgb = colorFilterRgb,
            chapterIndexResolver = { item ->
                val idx = chapterKeysAndTitles.indexOfFirst { it.first == item.chapterKey }
                if (idx >= 0) idx else item.chapterIndexHint.coerceAtLeast(0)
            },
        )
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = foreground,
        unfocusedTextColor = foreground,
        cursorColor = foreground,
        focusedBorderColor = foreground.copy(alpha = 0.6f),
        unfocusedBorderColor = foreground.copy(alpha = 0.3f),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = background,
        contentColor = foreground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(540.dp)
                .semantics { testTagsAsResourceId = true },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(MR.strings.novel_mc_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = foreground,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectionMode) {
                    TextButton(
                        enabled = selectedIds.isNotEmpty(),
                        onClick = {
                            val selectedSet = selectedIds
                            val hlIds = allItems.filter { it.id in selectedSet && it.kind == MarkKind.HIGHLIGHT }
                                .map { it.id }
                            val noteIds = allItems.filter { it.id in selectedSet && it.kind == MarkKind.NOTE }
                                .map { it.id }
                            val bmIds = allItems.filter { it.id in selectedSet && it.kind == MarkKind.BOOKMARK }
                                .map { it.id }
                            if (hlIds.isNotEmpty()) onDeleteHighlights(hlIds)
                            if (noteIds.isNotEmpty()) onDeleteNotes(noteIds)
                            if (bmIds.isNotEmpty()) onDeleteBookmarks(bmIds)
                            selectedIds = emptySet()
                            selectionMode = false
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("marks_center_delete_selected"),
                    ) {
                        Text(
                            text = stringResource(MR.strings.novel_mc_delete_selected, selectedIds.size),
                            color = if (selectedIds.isNotEmpty()) foreground else foreground.copy(alpha = 0.4f),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
                TextButton(
                    onClick = {
                        selectionMode = !selectionMode
                        selectedIds = emptySet()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("marks_center_select_toggle"),
                ) {
                    Text(
                        text = stringResource(
                            if (selectionMode) MR.strings.novel_mc_done else MR.strings.novel_mc_select,
                        ),
                        color = foreground,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val categories = listOf(
                    "all" to MR.strings.novel_mc_cat_all,
                    "highlights" to MR.strings.novel_mc_cat_highlights,
                    "notes" to MR.strings.novel_mc_cat_notes,
                    "bookmarks" to MR.strings.novel_mc_cat_bookmarks,
                )
                categories.forEach { (key, labelRes) ->
                    val selected = category == key
                    TextButton(
                        onClick = {
                            category = key
                            selectedIds = emptySet()
                        },
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .background(
                                if (selected) foreground.copy(alpha = 0.14f) else Color.Transparent,
                                RoundedCornerShape(16.dp),
                            )
                            .testTag("marks_center_cat_$key"),
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            color = foreground,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(MR.strings.novel_mc_search_hint),
                        color = foreground.copy(alpha = 0.55f),
                        maxLines = 1,
                    )
                },
                colors = fieldColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("marks_center_search"),
            )

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    val currentChapterTitle = chapterOptions
                        .firstOrNull { it.first == chapterFilter }
                        ?.second
                        ?: stringResource(MR.strings.novel_mc_all_chapters)
                    TextButton(
                        onClick = { chapterMenuOpen = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("marks_center_chapter_filter"),
                    ) {
                        Text(
                            text = currentChapterTitle,
                            color = foreground,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(
                        expanded = chapterMenuOpen,
                        onDismissRequest = { chapterMenuOpen = false },
                        containerColor = background,
                        modifier = Modifier.semantics { testTagsAsResourceId = true },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(MR.strings.novel_mc_all_chapters), color = foreground)
                            },
                            onClick = {
                                chapterFilter = null
                                chapterMenuOpen = false
                            },
                            modifier = Modifier.testTag("marks_center_chapter_item_all"),
                        )
                        chapterOptions.forEachIndexed { index, pair ->
                            DropdownMenuItem(
                                text = { Text(pair.second, color = foreground, maxLines = 1) },
                                onClick = {
                                    chapterFilter = pair.first
                                    chapterMenuOpen = false
                                },
                                modifier = Modifier.testTag("marks_center_chapter_item_$index"),
                            )
                        }
                    }
                }

                Box {
                    val sortLabelRes = when (sortMode) {
                        MarksSortMode.TIME_DESC -> MR.strings.novel_mc_sort_time_desc
                        MarksSortMode.TIME_ASC -> MR.strings.novel_mc_sort_time_asc
                        MarksSortMode.CHAPTER_ORDER -> MR.strings.novel_mc_sort_chapter
                    }
                    TextButton(
                        onClick = { sortMenuOpen = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("marks_center_sort"),
                    ) {
                        Text(
                            text = stringResource(sortLabelRes),
                            color = foreground,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuOpen,
                        onDismissRequest = { sortMenuOpen = false },
                        containerColor = background,
                        modifier = Modifier.semantics { testTagsAsResourceId = true },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.novel_mc_sort_time_desc), color = foreground) },
                            onClick = {
                                sortMode = MarksSortMode.TIME_DESC
                                sortMenuOpen = false
                            },
                            modifier = Modifier.testTag("marks_center_sort_time_desc"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.novel_mc_sort_time_asc), color = foreground) },
                            onClick = {
                                sortMode = MarksSortMode.TIME_ASC
                                sortMenuOpen = false
                            },
                            modifier = Modifier.testTag("marks_center_sort_time_asc"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.novel_mc_sort_chapter), color = foreground) },
                            onClick = {
                                sortMode = MarksSortMode.CHAPTER_ORDER
                                sortMenuOpen = false
                            },
                            modifier = Modifier.testTag("marks_center_sort_chapter"),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.novel_mc_color_label),
                    color = foreground.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelMedium,
                )
                TextButton(
                    onClick = { colorFilterRgb = null },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("marks_center_color_all"),
                ) {
                    Text(
                        text = stringResource(MR.strings.novel_mc_color_all),
                        color = foreground,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
                ReaderAnnotationUiLogic.highlightPresets.forEach { c ->
                    val rgb = c and 0x00FFFFFF
                    val cf = colorFilterRgb
                    val isSelected = cf != null && (cf and 0x00FFFFFF) == rgb
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { colorFilterRgb = if (isSelected) null else rgb }
                            .testTag("marks_center_color_" + rgb.toString(16)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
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
            }

            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                if (filtered.isEmpty()) {
                    item(key = "marks_center_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(MR.strings.novel_mc_empty),
                                color = foreground.copy(alpha = 0.6f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                items(filtered, key = { it.kind.name + ":" + it.id }) { item ->
                    val checked = item.id in selectedIds
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (checked) foreground.copy(alpha = 0.08f) else Color.Transparent,
                            )
                            .clickable {
                                if (selectionMode) {
                                    selectedIds = ReaderMarksCenterLogic.toggleSelection(selectedIds, item.id)
                                } else {
                                    when (item.kind) {
                                        MarkKind.HIGHLIGHT -> item.highlight?.let(onJumpHighlight)
                                        MarkKind.NOTE -> item.note?.let(onJumpNote)
                                        MarkKind.BOOKMARK -> item.bookmark?.let(onJumpBookmark)
                                    }
                                }
                            }
                            .testTag("marks_center_row_" + item.id),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            if (selectionMode) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedIds = ReaderMarksCenterLogic.toggleSelection(selectedIds, item.id)
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = foreground,
                                        checkmarkColor = background,
                                        uncheckedColor = foreground.copy(alpha = 0.6f),
                                    ),
                                    modifier = Modifier
                                        .padding(end = 4.dp)
                                        .testTag("marks_center_check_" + item.id),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(Color(item.colorArgb)),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = item.chapterTitle,
                                        color = foreground.copy(alpha = 0.8f),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(
                                            when (item.kind) {
                                                MarkKind.HIGHLIGHT -> MR.strings.novel_mc_cat_highlights
                                                MarkKind.NOTE -> MR.strings.novel_mc_cat_notes
                                                MarkKind.BOOKMARK -> MR.strings.novel_mc_cat_bookmarks
                                            },
                                        ),
                                        color = foreground.copy(alpha = 0.65f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                            .format(Date(item.createdAt)),
                                        color = foreground.copy(alpha = 0.55f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = item.excerpt,
                                    color = foreground,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.bodyText.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = item.bodyText,
                                        color = foreground.copy(alpha = 0.88f),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (!selectionMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = 12.dp, bottom = 4.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                when (item.kind) {
                                    MarkKind.HIGHLIGHT -> {
                                        ReaderAnnotationUiLogic.highlightPresets.forEach { c ->
                                            Box(
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .clickable {
                                                        onRecolorHighlight(item.id, c)
                                                    }
                                                    .testTag(
                                                        "marks_center_hlcolor_" + item.id + "_" +
                                                            (c and 0xFFFFFF).toString(16),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(18.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(c)),
                                                )
                                            }
                                        }
                                        TextButton(
                                            onClick = { onDeleteHighlights(listOf(item.id)) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("marks_center_delete_" + item.id),
                                        ) {
                                            Text(
                                                stringResource(MR.strings.novel_mark_delete),
                                                color = foreground,
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                    MarkKind.NOTE -> {
                                        TextButton(
                                            onClick = { item.note?.let(onEditNote) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("marks_center_edit_" + item.id),
                                        ) {
                                            Text(
                                                stringResource(MR.strings.novel_mark_edit),
                                                color = foreground,
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                        TextButton(
                                            onClick = { onDeleteNotes(listOf(item.id)) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("marks_center_delete_" + item.id),
                                        ) {
                                            Text(
                                                stringResource(MR.strings.novel_mark_delete),
                                                color = foreground,
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                    MarkKind.BOOKMARK -> {
                                        TextButton(
                                            onClick = { item.bookmark?.let(onEditBookmark) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("marks_center_edit_" + item.id),
                                        ) {
                                            Text(
                                                stringResource(MR.strings.novel_mark_edit),
                                                color = foreground,
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                        TextButton(
                                            onClick = { onDeleteBookmarks(listOf(item.id)) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("marks_center_delete_" + item.id),
                                        ) {
                                            Text(
                                                stringResource(MR.strings.novel_mark_delete),
                                                color = foreground,
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = foreground.copy(alpha = 0.1f))
                }
            }
        }
    }
}
