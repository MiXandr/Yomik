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
 *  - 已有选区时点正文只准调用选句函数，不得调用复制回调；
 *  - 停止惯性、点空白只收起/停住，不得翻页或选句；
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
    fun `tapping actual text while a selection exists arms sentence selection and never copy`() {
        val src = viewSource()
        val down = downBlock(src)

        // Existing selection + a tap on a real glyph: pending sentence selection (not copy).
        down shouldContain "hitTestText(event.x, event.y) != null"
        down shouldContain "pendingSentenceSelection = true"
        down shouldNotContain "onCopySelection"
        down shouldNotContain "copySelectionToClipboard()"
        down shouldNotContain "copyCurrentSelection()"

        // The tap-copies-sentence implementation is gone completely.
        src shouldNotContain "pendingSentenceCopy"
        src shouldNotContain "copySentenceFromSelection"
    }

    @Test
    fun `ACTION_UP sentence selection only changes the selection so another tap can switch it`() {
        val src = viewSource()
        val selectBlock = src.substringAfter("private fun selectSentenceAt(").substringBefore("\n    }")

        selectBlock shouldContain "NovelSelectionMath.sentenceSelectionAt("
        selectBlock shouldContain "selection = sentence"
        selectBlock shouldContain "publishSelectionUi()"
        selectBlock shouldNotContain "onCopySelection"
        selectBlock shouldNotContain "copyCurrentSelection"
        selectBlock shouldNotContain "clearSelection"

        // The ACTION_UP branch hands the tap to selectSentenceAt, not to the clipboard.
        val upStart = src.indexOf("MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->")
        (upStart >= 0) shouldBe true
        val up = src.substring(upStart)
        up shouldContain "pendingSentenceSelection"
        up shouldContain "selectSentenceAt(event.x, event.y)"
        up shouldNotContain "copySentenceFromSelection"
    }

    @Test
    fun `only the explicit toolbar copy action reaches the clipboard callback`() {
        val src = viewSource()
        val copyBlock = src.substringAfter("fun copySelectionToClipboard() {").substringBefore("\n    }")
        copyBlock shouldContain "if (copyCurrentSelection()) {"
        copyBlock shouldContain "clearSelection(notify = false)"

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
        down shouldContain "if (!stoppedInertia && hitTestText(event.x, event.y) != null)"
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
        schedule shouldContain "wordSelectionAt(hit)"
        schedule shouldNotContain "onCopySelection"
    }

    @Test
    fun `selection hit test uses strict glyph bounds and clamps drags to the body prefix`() {
        val src = viewSource()
        val hitBlock = src.substringAfter("private fun hitInSegment(").substringBefore("private class TextHit")
        hitBlock shouldContain "strict: Boolean"
        hitBlock shouldContain "if (strict) {"
        hitBlock shouldContain "localX < lineLeft || localX > lineRight"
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
        val clearBlock = src.substringAfter("private fun clearSelection(notify: Boolean = true) {")
            .substringBefore("\n    }")
        clearBlock shouldContain "selection = null"
        clearBlock shouldContain "onSelectionUiChanged?.invoke(null)"
        clearBlock shouldContain "if (notify) onSelectionCleared?.invoke()"

        val dragBlock = src.substringAfter("private fun dragHandleTo(").substringBefore("private fun linkAt(")
        dragBlock shouldContain "val anchorX = fingerX - dragGrabOffsetX"
        dragBlock shouldContain "val anchorY = fingerY - dragGrabOffsetY"
        dragBlock shouldContain "hitTestTextForDrag(anchorX, anchorY - 0.5f)"
    }
}
