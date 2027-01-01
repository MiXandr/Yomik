package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `NovelPagedView` 触摸状态机的源码回归约束（2026-12-24 修复）。
 *
 * 这些是语句顺序/职责归属问题：
 *  - 已有选区时只有点在选区矩形内才准备扩句；点在选区外的文字/空白先记 pendingOutsideDismiss
 *    （不立即丢选区，以便滑动阅读），未移动的轻点在 ACTION_UP 才取消选区，拖动滚动保留选区；
 *  - 停止惯性、点选区外只收起/停住，不得翻页或选句；
 *  - 长按只能由实际 glyph 的 strict hit 启动。
 *
 * 真正的坐标命中、句子边界、缩进切片由 [NovelTextSelectionTest] 的纯函数测试覆盖；
 * 项目没有 Robolectric，这里不伪造 MotionEvent/StaticLayout 的运行结果。
 */
class NovelSelectionTapCopyTest {

    private fun viewSource(): String {
        val rel = "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelPagedView.kt"
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $rel")
    }

    private fun downBlock(src: String): String {
        val start = src.indexOf("MotionEvent.ACTION_DOWN ->")
        (start >= 0) shouldBe true
        val end = src.indexOf("MotionEvent.ACTION_MOVE ->", start)
        (end > start) shouldBe true
        return src.substring(start, end)
    }

    @Test
    fun `tapping inside the selection arms sentence expansion and never copy`() {
        val src = viewSource()
        val down = downBlock(src)

        // Existing selection + a tap inside the current selection: pending sentence expansion
        // (not copy). A tap on any other text must NOT reach this branch.
        down shouldContain "if (!stoppedInertia && tapInsideSelection(event.x, event.y))"
        down shouldContain "pendingSentenceSelection = true"
        down shouldNotContain "if (!stoppedInertia && hitTestText(event.x, event.y) != null)"
        down shouldNotContain "onCopySelection"
        down shouldNotContain "copySelectionToClipboard()"
        down shouldNotContain "copyCurrentSelection()"

        // The tap-copies-sentence implementation is gone completely.
        src shouldNotContain "pendingSentenceCopy"
        src shouldNotContain "copySentenceFromSelection"
    }

    @Test
    fun `a tap outside the selection clears on ACTION_UP only and never queues sentence selection`() {
        val src = viewSource()
        val down = downBlock(src)
        val handleBranch = down.substringAfter("val handle = handleAt(event.x, event.y)")
        val insideBranch = handleBranch.substringAfter("if (!stoppedInertia && tapInsideSelection(event.x, event.y))")

        // After the inside-selection branch returns, every other position (blank OR other text)
        // falls through to pendingOutsideDismiss + suppressTapForTouch WITHOUT clearing on DOWN;
        // there is no hitTestText / sentence-selection call on that path.
        val outsideBranch = insideBranch.substringAfter("return true", "")
        (outsideBranch.isNotEmpty()) shouldBe true
        outsideBranch shouldNotContain "clearSelection("
        outsideBranch shouldContain "pendingOutsideDismiss = !stoppedInertia"
        outsideBranch shouldContain "suppressTapForTouch = true"
        outsideBranch shouldNotContain "pendingSentenceSelection = true"
        outsideBranch shouldNotContain "hitTestText"
        outsideBranch shouldNotContain "selectSentenceAt"
        outsideBranch shouldNotContain "expandSelectionToSentenceAt"

        // MOVE past touchSlop turns into scrolling and cancels pending dismiss without clearing selection.
        val downIdx = src.indexOf("MotionEvent.ACTION_DOWN ->")
        val moveStart = src.indexOf("MotionEvent.ACTION_MOVE ->", downIdx)
        val moveEnd = src.indexOf("MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->", moveStart)
        (moveEnd > moveStart) shouldBe true
        val move = src.substring(moveStart, moveEnd)
        move shouldContain "pendingOutsideDismiss = false"
        move shouldNotContain "clearSelection("

        // ACTION_UP clears an un-moved non-inertia outside tap via clearSelection(reason = "tap_outside")
        // and suppresses page turn (suppressTapForTouch stays true until the common tail).
        val upStart = src.indexOf("MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->")
        val up = src.substring(upStart, src.indexOf("// --- 文本选择与复制", upStart))
        up shouldContain "if (pendingOutsideDismiss)"
        up shouldContain "clearSelection(reason = \"tap_outside\")"
    }

    @Test
    fun `ACTION_UP expands the current selection to its sentence without copying`() {
        val src = viewSource()
        val selectBlock = src.substringAfter("private fun expandSelectionToSentenceAt(").substringBefore("\n    }")

        selectBlock shouldContain "val current = selection?.normalized() ?: return false"
        selectBlock shouldContain "NovelSelectionMath.sentenceSelectionAt("
        selectBlock shouldContain "selection = current.union(sentence)"
        selectBlock shouldContain "publishSelectionUi()"
        selectBlock shouldNotContain "onCopySelection"
        selectBlock shouldNotContain "copyCurrentSelection"
        selectBlock shouldNotContain "clearSelection"

        // The ACTION_UP branch hands the tap to expandSelectionToSentenceAt, not to the clipboard.
        val upStart = src.indexOf("MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->")
        (upStart >= 0) shouldBe true
        val up = src.substring(upStart)
        up shouldContain "pendingSentenceSelection"
        up shouldContain "expandSelectionToSentenceAt(event.x, event.y)"
        up shouldNotContain "copySentenceFromSelection"
    }

    @Test
    fun `only the explicit toolbar copy action reaches the clipboard callback`() {
        val src = viewSource()
        val copyBlock = src.substringAfter("fun copySelectionToClipboard() {").substringBefore("\n    }")
        copyBlock shouldContain "if (copyCurrentSelection()) {"
        copyBlock shouldContain "clearSelection(reason = \"action\", notify = false)"

        // onCopySelection (the clipboard write in NovelReaderScreen) is invoked only from
        // copyCurrentSelection's body; sentence selection and touch handling never call it.
        val copyCurrent = src.substringAfter("private fun copyCurrentSelection(): Boolean {")
            .substringBefore("\n    }")
        copyCurrent shouldContain "val copy = onCopySelection ?: return false"
        copyCurrent shouldContain "copy(text)"

        // The copy path still copies only the current selection (no sentence expansion).
        copyCurrent shouldContain "selectionBlocks(sel)"
        copyCurrent shouldContain "NovelSelectionMath.copyText(blocks)"
    }

    @Test
    fun `blank tap and stopping a fling suppress tap actions instead of selecting or copying`() {
        val src = viewSource()
        val down = downBlock(src)
        down shouldContain "val stoppedInertia = flingActive"
        down shouldContain "if (selection != null)"
        down shouldContain "if (!stoppedInertia && tapInsideSelection(event.x, event.y))"
        down shouldContain "pendingOutsideDismiss = !stoppedInertia"
        down shouldContain "suppressTapForTouch = true"
        down shouldContain "if (stoppedInertia)"

        val upStart = src.indexOf("MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->")
        val up = src.substring(upStart, src.indexOf("// --- 文本选择与复制", upStart))
        up shouldContain "!suppressTapForTouch"
        up shouldContain "pendingSentenceSelection = false"
        up shouldContain "suppressTapForTouch = false"
    }

    @Test
    fun `long press requires a strict body glyph hit and visible attached view`() {
        val src = viewSource()
        val schedule = src.substringAfter("private fun scheduleSelectionLongPress(x: Float, y: Float) {")
            .substringBefore("private fun cancelSelectionLongPress()")
        schedule shouldContain "if (!isAttachedToWindow || windowVisibility != View.VISIBLE) return"
        schedule shouldContain "if (hitTestText(x, y) == null) return"
        schedule shouldContain
            "if (dragging || !isAttachedToWindow || windowVisibility != View.VISIBLE) return@Runnable"
        schedule shouldContain "val hit = hitTestText(x, y) ?: return@Runnable"
        schedule shouldContain "glyphSelectionAt(hit)"
        schedule shouldNotContain "wordSelectionAt"
        schedule shouldNotContain "onCopySelection"
    }

    @Test
    fun `long press selects exactly the pressed glyph and stays out of layout prefixes`() {
        val src = viewSource()
        val glyphBlock = src.substringAfter("private fun glyphSelectionAt(").substringBefore("private fun selectionRects(")
        glyphBlock shouldContain "hit.segment.bodyStart"
        glyphBlock shouldContain "Character.codePointAt(text, start)"
        glyphBlock shouldContain "Character.charCount(codePoint)"
        glyphBlock shouldContain "NovelSelection(hit.segmentIndex, start, hit.segmentIndex, end)"
        glyphBlock shouldNotContain "BreakIterator"
        glyphBlock shouldNotContain "wordBoundaries"
        // Tapping inside the selection is the only path that expands the selection to a sentence.
        glyphBlock shouldNotContain "sentenceSelectionAt"
    }

    @Test
    fun `selection hit test uses strict glyph bounds and clamps drags to the body prefix`() {
        val src = viewSource()
        val hitBlock = src.substringAfter("private fun hitInSegment(").substringBefore("private class TextHit")
        hitBlock shouldContain "strict: Boolean"
        hitBlock shouldContain "if (strict) {"
        hitBlock shouldContain "if (localX < drawnLeft || localX > drawnRight) return null"
        hitBlock shouldNotContain "if (localX < lineLeft || localX > lineRight) return null"
        hitBlock shouldContain "localY < baseline + paint.ascent() || localY > baseline + paint.descent()"
        hitBlock shouldContain "NovelSelectionMath.isSelectableGlyphChar(layout.text, charIndex, seg.bodyStart)"
        hitBlock shouldContain "seg.bodyStart.coerceAtMost(lineEnd)"
        // The strict start path must not clamp a blank x/y into a nearby character.
        src shouldContain "strict = true"
        src shouldContain "strict = false"

        val selectionBlocks = src.substringAfter(
            "private fun selectionBlocks(",
        ).substringBefore("private fun copyCurrentSelection")
        selectionBlocks shouldContain "NovelSelectionMath.selectedBodyText(display, seg.bodyStart, from, to)"
        selectionBlocks shouldNotContain "display.length - seg.rawText.length"

        val selectAll = src.substringAfter(
            "private fun selectAllText() {",
        ).substringBefore("fun copySelectionToClipboard()")
        selectAll shouldContain "selection = NovelSelection(firstIndex, firstSeg.bodyStart, lastIndex, lastText.length)"
    }

    @Test
    fun `successful toolbar copy clears chrome without clearing the copied hint`() {
        val src = viewSource()
        val clearBlock = src.substringAfter("private fun clearSelection(reason: String = \"user\", notify: Boolean = true) {")
            .substringBefore("\n    }")
        clearBlock shouldContain "selection = null"
        clearBlock shouldContain "onSelectionUiChanged?.invoke(null)"
        clearBlock shouldContain "onSelectionEvent?.invoke(NovelSelectionEvent.Cleared(reason))"
        clearBlock shouldContain "if (notify) onSelectionCleared?.invoke()"

        val dragBlock = src.substringAfter("private fun dragHandleTo(").substringBefore("private fun linkAt(")
        dragBlock shouldContain "val anchorX = fingerX - dragGrabOffsetX"
        dragBlock shouldContain "val anchorY = fingerY - dragGrabOffsetY"
        dragBlock shouldContain "hitTestTextForDrag(anchorX, anchorY - 0.5f)"
    }

    @Test
    fun `selection rectangles use the glyph band and share underline geometry with the renderer`() {
        val src = viewSource()
        val rectBlock = src.substringAfter("private fun selectionRects(")
            .substringBefore("private fun selectionBand(")
        // The highlight must be anchored to the real baseline + paint metrics, not the scaled
        // line box (the old bug made it cover the leading below the text).
        rectBlock shouldContain "val band = selectionBand(seg, layout, line, selStart, visualEnd)"
        rectBlock shouldContain "bandBase + band.top"
        rectBlock shouldContain "bandBase + band.bottom"
        rectBlock shouldNotContain "scaledLineTop"
        rectBlock shouldNotContain "getLineBottom(line)"
        rectBlock shouldNotContain "getLineHeight("

        val bandBlock = src.substringAfter("private fun selectionBand(")
            .substringBefore("private fun handlePositions(")
        bandBlock shouldContain "NovelTextBandGeometry.of("
        bandBlock shouldContain "ascent = segPaint.ascent()"
        bandBlock shouldContain "descent = segPaint.descent()"
        bandBlock shouldContain "textSize = segPaint.textSize"
        bandBlock shouldContain "LineGeometry.scaledBaseline("
        bandBlock shouldContain "NovelTextBandGeometry.hasUnderlineInk(layout.text, selStart, visualEnd)"
        bandBlock shouldContain "segPaint.getTextBounds(inkText, selStart, visualEnd, ink)"
        bandBlock shouldContain
            "NovelTextBandGeometry.includeInk(band, baseline, ink.top.toFloat(), ink.bottom.toFloat())"

        // One geometry source: the renderer and the band must never disagree on how far the
        // underline reaches below the baseline. All styles are drawn as one run per line.
        val underlineBlock = src.substringAfter("private fun drawUnderlineRun(")
            .substringBefore("private fun drawDoc(")
        underlineBlock shouldContain "NovelUnderlineGeometry.strokeWidth(textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.centerOffset(textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.rowGap(stroke, textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.dashLength(stroke, textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.dashGap(stroke, textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.dashCount(runWidth, dash, dashGap)"
        underlineBlock shouldContain "NovelUnderlineGeometry.wavePeriod(stroke, textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.waveAmplitude(stroke, textSize)"
        underlineBlock shouldContain "NovelUnderlineGeometry.waveStep(textSize)"
        underlineBlock shouldContain "repeat(count)"
        underlineBlock shouldNotContain "drawUnderlineSegment"
        underlineBlock shouldNotContain "minOf(x + dash, right)"
        underlineBlock shouldNotContain "textSize * 0.17f"
        underlineBlock shouldNotContain "textSize * 0.055f"

        // Underlines are accumulated over the complete line run (spaces included) and painted
        // once; the legacy per-glyph decoration path must not return.
        val pinyinBlock = src.substringAfter("private fun drawPinyin(")
            .substringBefore("Paints one underline style")
        pinyinBlock shouldNotContain "underline"
        src shouldNotContain "private fun drawUnderlineSegment("
        src shouldContain "drawUnderlineRun(canvas, underlineLeft, underlineRight, baseline, paint.textSize, underlineStyle)"

        // Handles stay attached to the selection band instead of the old scaled line bottom.
        val handleBlock = src.substringAfter("private fun handlePositions(")
            .substringBefore("private fun drawSelection(")
        handleBlock shouldContain "selectionBand(seg, layout, line, sliceStart, sliceEnd)"
        handleBlock shouldContain "val y = topPad + seg.docY - viewTop + band.bottom"
    }

    @Test
    fun `strict selection hit testing accepts the drawn stretched right edge`() {
        val src = viewSource()
        val hitBlock = src.substringAfter("private fun hitInSegment(")
            .substringBefore("private class TextHit")
        // A justified line is drawn wider than Layout.getLineRight(): hit testing must use the
        // same stretched extent, otherwise the right-most glyph cannot be long-pressed or tapped
        // directly and can only be reached by a forgiving handle drag from below.
        hitBlock shouldContain "val drawnLeft = stretched?.first() ?: lineLeft"
        hitBlock shouldContain "val drawnRight = stretched?.last() ?: lineRight"
        hitBlock shouldContain "if (localX < drawnLeft || localX > drawnRight) return null"
        hitBlock shouldNotContain "if (localX < lineLeft || localX > lineRight) return null"
        hitBlock shouldContain "if (localX < stretched[k] || localX > stretched[k + 1]) return null"
    }
}
