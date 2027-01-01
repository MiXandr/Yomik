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
)
