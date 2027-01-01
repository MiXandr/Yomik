package eu.kanade.tachiyomi.ui.novels.reader

import tachiyomi.domain.novel.annotation.TextAnchorV1

/**
 * Immutable snapshot of a temporary reader text selection (or a point bookmark landing).
 *
 * - [startSegment] / [startOffset] / [endSegment] / [endOffset] are **display-text** coordinates
 *   (same space as `NovelSelection` and `Layout`).
 * - [anchor] (`TextAnchorV1`) carries **raw body** UTF-16 coordinates (`startBlock`/`startUtf16`
 *   relative to `TextSegment.rawText`, without layout prefix).
 * - Hard invariant for lookup/pinyin disambiguation:
 *   `contextText.substring(selectionStartInContext, selectionEndInContext) == selectedRawText`
 *   (non-point selections; for point bookmark snapshots the selected slice is also exact).
 */
data class NovelSelectionSnapshot(
    val version: Long,
    val chapterIndex: Int,
    val startSegment: Int,
    val startOffset: Int,
    val endSegment: Int,
    val endOffset: Int,
    val anchor: TextAnchorV1,
    val selectedRawText: String,
    val selectedDisplayText: String,
    val contextText: String,
    val selectionStartInContext: Int,
    val selectionEndInContext: Int,
    val chapterKey: String,
    val contentRef: String? = null,
    val chapterTitle: String = "",
    val fallbackFraction: Float = 0f,
    val sourceSize: Long = 0L,
    val sourceMtime: Long = 0L,
    val bounds: NovelSelectionBounds,
)

sealed interface NovelSelectionEvent {
    data class Updated(val snapshot: NovelSelectionSnapshot) : NovelSelectionEvent
    data class HandleDragging(val version: Long) : NovelSelectionEvent
    data class Cleared(val reason: String) : NovelSelectionEvent
}

/** Display-independent persistent mark range expressed in block rawText UTF-16 offsets. */
data class SegmentRawRange(
    val segmentIndex: Int,
    val rawStart: Int,
    val rawEnd: Int,
    val colorArgb: Int,
    val markId: String = "",
)

/** 批注下划线范围（rawText UTF-16 半开区间），colorArgb 已由宿主解析为非空批注色。 */
data class NoteUnderlineSpan(
    val noteId: String,
    val segmentIndex: Int,
    val rawStart: Int,
    val rawEnd: Int,
    val colorArgb: Int,
    val updatedAt: Long = 0L,
)

/** 正文右侧边缘书签图标锚点（rawText UTF-16 位置）。 */
data class BookmarkMarkerSpan(
    val bookmarkId: String,
    val segmentIndex: Int,
    val rawOffset: Int,
    val colorArgb: Int,
)

/** 用户直接点击正文已有标记（下划线 / 高亮背景 / 书签图标）时回调给宿主。 */
sealed interface ReaderMarkTap {
    data class NoteUnderline(val noteId: String, val anchorBounds: NovelSelectionBounds) : ReaderMarkTap
    data class HighlightBody(val highlightId: String, val anchorBounds: NovelSelectionBounds) : ReaderMarkTap
    data class BookmarkIcon(val bookmarkId: String, val anchorBounds: NovelSelectionBounds) : ReaderMarkTap
}
