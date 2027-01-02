package eu.kanade.tachiyomi.ui.novels.reader

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.novel.annotation.AnchorResolutionStatus
import tachiyomi.domain.novel.annotation.AnchorResolver
import tachiyomi.domain.novel.annotation.NovelAnnotationRepository
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.ResolvedAnchorResult
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

sealed interface ReaderOverlayUi {
    data object None : ReaderOverlayUi
    data object HighlightColors : ReaderOverlayUi
    data object Lookup : ReaderOverlayUi
    data object CustomColor : ReaderOverlayUi

    data class NoteEditor(
        val noteId: String?,
        val initialText: String,
        val quote: String,
        val initialColorArgb: Int?,
        val anchor: TextAnchorV1,
    ) : ReaderOverlayUi

    data class BookmarkEditor(
        val bookmarkId: String?, // null 表示新建书签（点保存后才真正落库出现）
        val initialTitle: String,
        val initialRemark: String,
        val initialColorArgb: Int = tachiyomi.domain.novel.annotation.DEFAULT_BOOKMARK_COLOR_ARGB,
        val quote: String = "",
        val anchor: TextAnchorV1? = null,
        val chapterTitleFallback: String = "",
    ) : ReaderOverlayUi

    data class Notebook(val initialTab: Int = 0) : ReaderOverlayUi

    data class NoteBubble(val noteId: String, val anchorBounds: NovelSelectionBounds) : ReaderOverlayUi
    data class HighlightBubble(val highlightId: String, val anchorBounds: NovelSelectionBounds) : ReaderOverlayUi
    data class BookmarkBubble(val bookmarkId: String, val anchorBounds: NovelSelectionBounds) : ReaderOverlayUi

    data class MarkColorPicker(
        val kind: String, // "note" / "highlight" / "bookmark"
        val targetId: String,
        val initialColorArgb: Int,
        val anchorBounds: NovelSelectionBounds,
    ) : ReaderOverlayUi

    data class MarksCenter(val initialCategory: String = "all") : ReaderOverlayUi
}

val DEFAULT_NOTE_COLOR_ARGB: Int = 0xFF1E88E5.toInt()

data class ChapterViewMarks(
    val highlights: List<SegmentRawRange>,
    val noteUnderlines: List<NoteUnderlineSpan>,
    val bookmarkMarkers: List<BookmarkMarkerSpan>,
)

data class FeedbackNotice(
    val id: Long,
    val message: String,
    val undoLabel: String? = null,
    val undoAction: (() -> Unit)? = null,
)

data class ExactJumpRequest(
    val token: Long,
    val chapterIndex: Int,
    val segmentIndex: Int,
    val rawOffsetInBody: Int,
    val flashSpans: List<SegmentRawRange>,
    val fallbackFraction: Float,
)

/**
 * Shared controller for highlights, notes, position bookmarks, lookup card state and selection session.
 * Lives in the reader ViewModel's coroutine scope so configuration changes do not orphan dialogs.
 */
class ReaderAnnotationController(
    private val novelId: Long,
    private val scope: CoroutineScope,
    private val context: Context,
    private val repository: NovelAnnotationRepository = Injekt.get(),
) {
    val highlights: StateFlow<List<NovelHighlight>> =
        repository.observeHighlights(novelId).stateIn(scope, SharingStarted.Eagerly, emptyList())
    val notes: StateFlow<List<NovelNoteMark>> =
        repository.observeNotes(novelId).stateIn(scope, SharingStarted.Eagerly, emptyList())
    val bookmarks: StateFlow<List<NovelBookmarkMark>> =
        repository.observeBookmarks(novelId).stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _selection = MutableStateFlow<NovelSelectionSnapshot?>(null)
    val selection: StateFlow<NovelSelectionSnapshot?> = _selection.asStateFlow()

    private val _handleDragging = MutableStateFlow(false)
    val handleDragging: StateFlow<Boolean> = _handleDragging.asStateFlow()

    private val _overlay = MutableStateFlow<ReaderOverlayUi>(ReaderOverlayUi.None)
    val overlay: StateFlow<ReaderOverlayUi> = _overlay.asStateFlow()

    private val _lookupState = MutableStateFlow(LookupCardUiState())
    val lookupState: StateFlow<LookupCardUiState> = _lookupState.asStateFlow()

    private val _feedback = MutableStateFlow<FeedbackNotice?>(null)
    val feedback: StateFlow<FeedbackNotice?> = _feedback.asStateFlow()

    private val _pendingJump = MutableStateFlow<ExactJumpRequest?>(null)
    val pendingJump: StateFlow<ExactJumpRequest?> = _pendingJump.asStateFlow()

    val lastHighlightColor = MutableStateFlow(ReaderAnnotationUiLogic.highlightPresets.first())

    private var lookupJob: Job? = null
    private var lookupSeq: Long = 0L
    private var feedbackSeq: Long = 0L
    private var jumpSeq: Long = 0L
    private val actionMutex = Mutex()

    fun onSelectionEvent(event: NovelSelectionEvent) {
        when (event) {
            is NovelSelectionEvent.Updated -> {
                _selection.value = event.snapshot
                _handleDragging.value = false
                if (_overlay.value is ReaderOverlayUi.Lookup) {
                    startLookupFor(event.snapshot)
                }
            }
            is NovelSelectionEvent.HandleDragging -> {
                _handleDragging.value = true
            }
            is NovelSelectionEvent.Cleared -> {
                _selection.value = null
                _handleDragging.value = false
                if (_overlay.value is ReaderOverlayUi.Lookup || _overlay.value is ReaderOverlayUi.HighlightColors) {
                    _overlay.value = ReaderOverlayUi.None
                }
            }
        }
    }

    fun openLookup(freshSnapshot: NovelSelectionSnapshot?) {
        val snap = freshSnapshot ?: return
        _selection.value = snap
        _overlay.value = ReaderOverlayUi.Lookup
        startLookupFor(snap)
    }

    private fun startLookupFor(snapshot: NovelSelectionSnapshot) {
        lookupJob?.cancel()
        val seq = ++lookupSeq
        val raw = snapshot.selectedRawText.take(4000)
        val safeStart = snapshot.selectionStartInContext.coerceIn(0, snapshot.contextText.length)
        val safeEnd = snapshot.selectionEndInContext.coerceIn(safeStart, snapshot.contextText.length)
        val before = snapshot.contextText.substring(0, safeStart).takeLast(160)
        val after = snapshot.contextText.substring(safeEnd).take(160)
        _lookupState.value = LookupCardUiState(
            loading = true,
            selectedText = raw,
            hasHan = raw.any { isHanCodePoint(it.code) },
        )
        lookupJob = scope.launch(Dispatchers.Default) {
            try {
                val result = eu.kanade.tachiyomi.ui.novels.reader.pinyin.NovelPinyinEngine.lookupPinyin(
                    text = raw,
                    contextBefore = before,
                    contextAfter = after,
                    maxHanTokens = 200,
                )
                if (seq == lookupSeq) {
                    _lookupState.value = LookupCardUiState(
                        loading = false,
                        pinyin = result.displayPinyin,
                        selectedText = raw,
                        hasHan = result.hasHan,
                        truncated = result.truncated,
                    )
                }
            } catch (_: Throwable) {
                if (seq == lookupSeq) {
                    _lookupState.value = LookupCardUiState(
                        loading = false,
                        pinyin = "",
                        selectedText = raw,
                        hasHan = false,
                    )
                }
            }
        }
    }

    private fun isHanCodePoint(cp: Int): Boolean =
        cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xF900..0xFAFF || cp in 0x20000..0x323AF

    fun toggleHighlightColors() {
        _overlay.value = if (_overlay.value is ReaderOverlayUi.HighlightColors) {
            ReaderOverlayUi.None
        } else {
            ReaderOverlayUi.HighlightColors
        }
    }

    fun openCustomColorDialog() {
        _overlay.value = ReaderOverlayUi.CustomColor
    }

    fun closeCustomColorDialog() {
        _overlay.value = ReaderOverlayUi.HighlightColors
    }

    /** General close for transient cards: returns to selection toolbar when selection is still alive. */
    fun closeTransientOverlay() {
        lookupJob?.cancel()
        _overlay.value = ReaderOverlayUi.None
    }

    fun dismissEverythingTransient() {
        lookupJob?.cancel()
        _overlay.value = ReaderOverlayUi.None
    }

    var defaultNoteColorArgb: Int = DEFAULT_NOTE_COLOR_ARGB

    fun openAnnotationNotebook(category: String = "all") {
        val normalizedCategory = when (category) {
            "all", "highlights", "notes", "bookmarks" -> category
            else -> "all"
        }
        _overlay.value = ReaderOverlayUi.MarksCenter(initialCategory = normalizedCategory)
    }

    fun openNewNote(snapshot: NovelSelectionSnapshot?) {
        if (snapshot == null) return
        _overlay.value = ReaderOverlayUi.NoteEditor(
            noteId = null,
            initialText = "",
            quote = snapshot.selectedRawText,
            initialColorArgb = null,
            anchor = snapshot.anchor,
        )
    }

    fun openEditNote(item: NovelNoteMark) {
        _overlay.value = ReaderOverlayUi.NoteEditor(
            noteId = item.id,
            initialText = item.noteText,
            quote = item.anchor.quoteText,
            initialColorArgb = item.colorArgb,
            anchor = item.anchor,
        )
    }

    suspend fun saveNote(text: String, colorArgb: Int?): Boolean {
        val current = _overlay.value as? ReaderOverlayUi.NoteEditor ?: return false
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 20_000) return false
        return actionMutex.withLock {
            try {
                val existing = current.noteId?.let { id -> notes.value.firstOrNull { it.id == id } }
                val now = System.currentTimeMillis()
                val id = current.noteId ?: UUID.randomUUID().toString()
                repository.upsertNote(
                    NovelNoteMark(
                        id = id,
                        novelId = novelId,
                        anchor = current.anchor,
                        noteText = trimmed,
                        colorArgb = colorArgb,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now,
                    ),
                )
                _overlay.value = ReaderOverlayUi.None
                emitFeedback(context.stringResource(MR.strings.novel_note_saved)) {
                    scope.launch { repository.deleteNote(id) }
                }
                true
            } catch (e: Exception) {
                emitFeedback(e.message ?: context.stringResource(MR.strings.novel_note_empty_error))
                false
            }
        }
    }

    suspend fun deleteNoteById(id: String) {
        repository.deleteNote(id)
    }

    fun openNewBookmark(snapshot: NovelSelectionSnapshot?, fallbackDefaultTitle: String) {
        if (snapshot == null) return
        saveBookmarkFromSnapshot(snapshot.anchor, title = "", fallbackTitle = fallbackDefaultTitle)
    }

    /** 工具栏「书签」入口：先打开自定义方形编辑卡（颜色/自定义色 + 可空备注），保存后才创建书签。 */
    fun openNewBookmarkEditor(snapshot: NovelSelectionSnapshot?, fallbackDefaultTitle: String) {
        if (snapshot == null) return
        _overlay.value = ReaderOverlayUi.BookmarkEditor(
            bookmarkId = null,
            initialTitle = "",
            initialRemark = "",
            initialColorArgb = tachiyomi.domain.novel.annotation.DEFAULT_BOOKMARK_COLOR_ARGB,
            quote = snapshot.selectedRawText,
            anchor = snapshot.anchor,
            chapterTitleFallback = fallbackDefaultTitle,
        )
    }

    suspend fun saveBookmarkEditor(title: String, remark: String, colorArgb: Int) {
        val current = _overlay.value as? ReaderOverlayUi.BookmarkEditor ?: return
        try {
            val now = System.currentTimeMillis()
            if (current.bookmarkId == null) {
                val a = current.anchor ?: return
                val point = a.copy(endBlock = a.startBlock, endUtf16 = a.startUtf16)
                repository.upsertBookmark(
                    NovelBookmarkMark(
                        id = UUID.randomUUID().toString(),
                        novelId = novelId,
                        anchor = point,
                        title = title.trim(),
                        remark = remark.trim(),
                        colorArgb = colorArgb,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            } else {
                val existing = bookmarks.value.firstOrNull { it.id == current.bookmarkId } ?: return
                repository.upsertBookmark(
                    existing.copy(
                        title = title.trim(),
                        remark = remark.trim(),
                        colorArgb = colorArgb,
                        updatedAt = now,
                    ),
                )
            }
            // 保存成功直接关闭方形卡片，书签图标立即出现，不再弹出突兀的白色椭圆提示框。
            _overlay.value = ReaderOverlayUi.None
        } catch (e: Exception) {
            emitFeedback(e.message.orEmpty())
        }
    }

    private fun saveBookmarkFromSnapshot(anchor: TextAnchorV1, title: String, fallbackTitle: String) {
        scope.launch {
            actionMutex.withLock {
                try {
                    val now = System.currentTimeMillis()
                    val point = anchor.copy(
                        endBlock = anchor.startBlock,
                        endUtf16 = anchor.startUtf16,
                    )
                    repository.upsertBookmark(
                        NovelBookmarkMark(
                            id = UUID.randomUUID().toString(),
                            novelId = novelId,
                            anchor = point,
                            title = title,
                            remark = "",
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    emitFeedback(context.stringResource(MR.strings.novel_bookmark_added))
                } catch (e: Exception) {
                    emitFeedback(e.message ?: "")
                }
            }
        }
    }

    fun openEditBookmark(item: NovelBookmarkMark) {
        _overlay.value = ReaderOverlayUi.BookmarkEditor(
            bookmarkId = item.id,
            initialTitle = item.title,
            initialRemark = item.remark,
            initialColorArgb = item.colorArgb,
            quote = item.anchor.quoteText,
        )
    }

    suspend fun saveEditedBookmark(title: String, remark: String) {
        val current = _overlay.value as? ReaderOverlayUi.BookmarkEditor ?: return
        val existing = bookmarks.value.firstOrNull { it.id == current.bookmarkId } ?: return
        repository.upsertBookmark(
            existing.copy(title = title, remark = remark, updatedAt = System.currentTimeMillis()),
        )
        _overlay.value = ReaderOverlayUi.None
    }

    fun deleteBookmarkById(id: String) {
        scope.launch { repository.deleteBookmark(id) }
    }

    suspend fun saveHighlightFromSelection(
        snapshot: NovelSelectionSnapshot?,
        colorArgb: Int,
        chapterBlocks: List<tachiyomi.domain.novel.annotation.AnchorBlock> = emptyList(),
    ) {
        if (snapshot == null) return
        actionMutex.withLock {
            try {
                lastHighlightColor.value = colorArgb
                val now = System.currentTimeMillis()
                repository.saveHighlight(
                    NovelHighlight(
                        id = UUID.randomUUID().toString(),
                        novelId = novelId,
                        anchor = snapshot.anchor,
                        colorArgb = colorArgb,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    chapterBlocks = chapterBlocks,
                )
                _overlay.value = ReaderOverlayUi.None
                emitFeedback(context.stringResource(MR.strings.novel_highlight_added))
            } catch (e: Exception) {
                emitFeedback(e.message ?: "")
            }
        }
    }

    suspend fun deleteHighlightsIntersectingSelection(snapshot: NovelSelectionSnapshot?) {
        if (snapshot == null) return
        repository.deleteHighlightsIntersecting(novelId, snapshot.anchor)
        _overlay.value = ReaderOverlayUi.None
    }

    suspend fun updateHighlightColorById(id: String, colorArgb: Int) {
        lastHighlightColor.value = colorArgb
        repository.updateHighlightColor(id, colorArgb)
    }

    fun deleteHighlightById(id: String) {
        scope.launch { repository.deleteHighlights(listOf(id)) }
    }

    fun overlappingHighlightFor(snapshot: NovelSelectionSnapshot?): NovelHighlight? {
        if (snapshot == null) return null
        return highlights.value.firstOrNull { h ->
            h.anchor.chapterKey == snapshot.anchor.chapterKey &&
                rangesOverlap(h.anchor, snapshot.anchor)
        } ?: highlights.value.firstOrNull { h ->
            h.anchor.chapterIndexHint == snapshot.chapterIndex &&
                h.anchor.chapterKey.startsWith("txt-") &&
                rangesOverlap(h.anchor, snapshot.anchor)
        }
    }

    private fun comparePos(b1: Int, o1: Int, b2: Int, o2: Int): Int = if (b1 != b2) b1.compareTo(b2) else o1.compareTo(o2)

    private fun rangesOverlap(a: TextAnchorV1, b: TextAnchorV1): Boolean {
        val aBeforeB = comparePos(a.endBlock, a.endUtf16, b.startBlock, b.startUtf16) <= 0
        val bBeforeA = comparePos(b.endBlock, b.endUtf16, a.startBlock, a.startUtf16) <= 0
        return !aBeforeB && !bBeforeA
    }

    fun emitFeedback(message: String, undo: (() -> Unit)? = null) {
        if (message.isBlank()) return
        _feedback.value = FeedbackNotice(
            id = ++feedbackSeq,
            message = message,
            undoLabel = if (undo != null) context.stringResource(MR.strings.novel_mark_undo) else null,
            undoAction = undo,
        )
    }

    fun clearFeedback(id: Long) {
        if (_feedback.value?.id == id) _feedback.value = null
    }

    fun postJump(request: ExactJumpRequest) {
        _pendingJump.value = request.copy(token = ++jumpSeq)
    }

    fun consumeJump(token: Long) {
        if (_pendingJump.value?.token == token) _pendingJump.value = null
    }

    /** Pure resolution wrapper executed off the main thread for both View spans and list jumps. */
    suspend fun resolveOne(anchor: TextAnchorV1, spec: ChapterSpec?): ResolvedAnchorResult =
        withContext(Dispatchers.Default) {
            AnchorResolver.resolve(anchor, ReaderAnnotationUiLogic.anchorBlocksForSpec(spec))
        }

    suspend fun resolveChapterMarks(
        spec: ChapterSpec?,
        chapterIndex: Int,
        novel: Novel?,
        chapters: List<ReaderChapter>,
        allHighlights: List<NovelHighlight>,
        allNotes: List<NovelNoteMark>,
        allBookmarks: List<NovelBookmarkMark>,
    ): ChapterViewMarks = withContext(Dispatchers.Default) {
        if (spec == null || novel == null || chapterIndex !in chapters.indices) {
            return@withContext ChapterViewMarks(emptyList(), emptyList(), emptyList())
        }
        val chapter = chapters[chapterIndex]
        val currentKey = ReaderAnnotationUiLogic.chapterKeyFor(
            format = novel.format,
            type = novel.type,
            internalHref = chapter.internalHref,
            filePath = chapter.filePath,
            byteStart = chapter.startOffset,
            fallbackIndex = chapterIndex,
        )
        val currentContentRef = ReaderAnnotationUiLogic.contentRefFor(chapter.internalHref)
        val blocks = ReaderAnnotationUiLogic.anchorBlocksForSpec(spec)
        val validSegmentOrdinals = blocks.mapTo(HashSet()) { it.ordinal }
        fun candidateAnchor(a: TextAnchorV1): Boolean =
            a.chapterKey == currentKey ||
                (!a.contentRef.isNullOrBlank() && a.contentRef == currentContentRef) ||
                a.chapterIndexHint == chapterIndex

        val hlSpans = ArrayList<SegmentRawRange>()
        for (item in allHighlights) {
            if (!candidateAnchor(item.anchor)) continue
            val res = AnchorResolver.resolve(item.anchor, blocks)
            if (res.status != AnchorResolutionStatus.ORPHANED) {
                hlSpans += ReaderAnnotationUiLogic.toViewRanges(res.ranges, item.colorArgb, markId = item.id)
            }
        }
        val noteSpans = ArrayList<NoteUnderlineSpan>()
        for (item in allNotes) {
            if (!candidateAnchor(item.anchor)) continue
            val res = AnchorResolver.resolve(item.anchor, blocks)
            if (res.status != AnchorResolutionStatus.ORPHANED) {
                val color = item.colorArgb ?: defaultNoteColorArgb
                for (r in res.ranges) {
                    if (r.rawEnd <= r.rawStart) continue
                    noteSpans += NoteUnderlineSpan(
                        noteId = item.id,
                        segmentIndex = r.block,
                        rawStart = r.rawStart,
                        rawEnd = r.rawEnd,
                        colorArgb = color,
                        updatedAt = item.updatedAt,
                    )
                }
            }
        }
        val bookmarkIcons = ArrayList<BookmarkMarkerSpan>()
        for (item in allBookmarks) {
            val a = item.anchor
            if (!candidateAnchor(a)) continue
            if (a.startBlock !in validSegmentOrdinals) continue
            bookmarkIcons += BookmarkMarkerSpan(
                bookmarkId = item.id,
                segmentIndex = a.startBlock,
                rawOffset = a.startUtf16.coerceAtLeast(0),
                colorArgb = item.colorArgb,
            )
        }
        ChapterViewMarks(hlSpans, noteSpans, bookmarkIcons)
    }

    private fun defaultSheetBubbleBounds(): NovelSelectionBounds {
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        return NovelSelectionBounds(left = w * 0.2f, top = h * 0.2f, right = w * 0.8f, bottom = h * 0.24f)
    }

    fun openNoteBubbleForItem(noteId: String) {
        _overlay.value = ReaderOverlayUi.NoteBubble(noteId, defaultSheetBubbleBounds())
    }

    fun openBookmarkBubbleForItem(bookmarkId: String) {
        _overlay.value = ReaderOverlayUi.BookmarkBubble(bookmarkId, defaultSheetBubbleBounds())
    }

    fun onMarkTap(tap: ReaderMarkTap) {
        when (tap) {
            is ReaderMarkTap.NoteUnderline -> {
                if (notes.value.none { it.id == tap.noteId }) return
                _overlay.value = ReaderOverlayUi.NoteBubble(noteId = tap.noteId, anchorBounds = tap.anchorBounds)
            }
            is ReaderMarkTap.HighlightBody -> {
                if (highlights.value.none { it.id == tap.highlightId }) return
                _overlay.value = ReaderOverlayUi.HighlightBubble(highlightId = tap.highlightId, anchorBounds = tap.anchorBounds)
            }
            is ReaderMarkTap.BookmarkIcon -> {
                if (bookmarks.value.none { it.id == tap.bookmarkId }) return
                _overlay.value = ReaderOverlayUi.BookmarkBubble(bookmarkId = tap.bookmarkId, anchorBounds = tap.anchorBounds)
            }
        }
    }

    suspend fun updateNoteInline(noteId: String, text: String, colorArgb: Int?): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 20_000) return false
        val existing = notes.value.firstOrNull { it.id == noteId } ?: return false
        return try {
            repository.upsertNote(
                existing.copy(noteText = trimmed, colorArgb = colorArgb, updatedAt = System.currentTimeMillis()),
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun recolorNote(noteId: String, colorArgb: Int) {
        val existing = notes.value.firstOrNull { it.id == noteId } ?: return
        repository.upsertNote(existing.copy(colorArgb = colorArgb, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteNoteWithUndo(noteId: String) {
        val existing = notes.value.firstOrNull { it.id == noteId } ?: return
        repository.deleteNote(noteId)
        if (_overlay.value is ReaderOverlayUi.NoteBubble) _overlay.value = ReaderOverlayUi.None
        emitFeedback(context.stringResource(MR.strings.novel_mark_delete)) {
            scope.launch { repository.upsertNote(existing) }
        }
    }

    suspend fun updateBookmarkRemark(bookmarkId: String, remark: String) {
        val existing = bookmarks.value.firstOrNull { it.id == bookmarkId } ?: return
        repository.upsertBookmark(existing.copy(remark = remark, updatedAt = System.currentTimeMillis()))
    }

    suspend fun recolorBookmark(bookmarkId: String, colorArgb: Int) {
        val existing = bookmarks.value.firstOrNull { it.id == bookmarkId } ?: return
        repository.upsertBookmark(existing.copy(colorArgb = colorArgb, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteBookmarkWithUndo(bookmarkId: String) {
        val existing = bookmarks.value.firstOrNull { it.id == bookmarkId } ?: return
        repository.deleteBookmark(bookmarkId)
        if (_overlay.value is ReaderOverlayUi.BookmarkBubble) _overlay.value = ReaderOverlayUi.None
        emitFeedback(context.stringResource(MR.strings.novel_mark_delete)) {
            scope.launch { repository.upsertBookmark(existing) }
        }
    }

    suspend fun deleteHighlightWithUndo(highlightId: String) {
        val existing = highlights.value.firstOrNull { it.id == highlightId } ?: return
        repository.deleteHighlights(listOf(highlightId))
        if (_overlay.value is ReaderOverlayUi.HighlightBubble) _overlay.value = ReaderOverlayUi.None
        emitFeedback(context.stringResource(MR.strings.novel_mark_delete)) {
            scope.launch { repository.saveHighlight(existing) }
        }
    }

    fun openNewNoteForHighlight(hl: NovelHighlight) {
        _overlay.value = ReaderOverlayUi.NoteEditor(
            noteId = null,
            initialText = "",
            quote = hl.anchor.quoteText,
            initialColorArgb = null,
            anchor = hl.anchor,
        )
    }

    fun addBookmarkForHighlight(hl: NovelHighlight) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val point = hl.anchor.copy(
                    endBlock = hl.anchor.startBlock,
                    endUtf16 = hl.anchor.startUtf16,
                )
                repository.upsertBookmark(
                    NovelBookmarkMark(
                        id = UUID.randomUUID().toString(),
                        novelId = novelId,
                        anchor = point,
                        title = "",
                        remark = "",
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                emitFeedback(context.stringResource(MR.strings.novel_bookmark_added))
            } catch (e: Exception) {
                emitFeedback(e.message.orEmpty())
            }
        }
    }

    fun copyHighlightText(hl: NovelHighlight) {
        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Yomik", hl.anchor.quoteText))
        _overlay.value = ReaderOverlayUi.None
        emitFeedback(context.stringResource(MR.strings.novel_copied))
    }

    fun openMarkColorPicker(kind: String, targetId: String, currentColor: Int, bounds: NovelSelectionBounds) {
        _overlay.value = ReaderOverlayUi.MarkColorPicker(
            kind = kind,
            targetId = targetId,
            initialColorArgb = currentColor,
            anchorBounds = bounds,
        )
    }

    fun applyMarkColorFromPicker(kind: String, targetId: String, colorArgb: Int) {
        scope.launch {
            when (kind) {
                "note" -> recolorNote(targetId, colorArgb)
                "highlight" -> updateHighlightColorById(targetId, colorArgb)
                "bookmark" -> recolorBookmark(targetId, colorArgb)
            }
        }
        _overlay.value = ReaderOverlayUi.None
    }

    fun deleteMarksByKindBatch(
        highlightIds: List<String>,
        noteIds: List<String>,
        bookmarkIds: List<String>,
    ) {
        scope.launch {
            try {
                if (highlightIds.isNotEmpty()) repository.deleteHighlights(highlightIds)
                for (id in noteIds) repository.deleteNote(id)
                for (id in bookmarkIds) repository.deleteBookmark(id)
            } catch (e: Exception) {
                emitFeedback(e.message.orEmpty())
            }
        }
    }
}
