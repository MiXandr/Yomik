package eu.kanade.tachiyomi.ui.novels.reader

import java.security.MessageDigest

/** Pure input view of one text segment for display→raw selection projection. */
internal data class SegmentRawInput(
    val segmentIndex: Int,
    val rawText: CharSequence,
    val bodyStart: Int,
    val displayLength: Int,
    /** False for absorbed (`natural == null`) or non-renderable segments. */
    val selectable: Boolean,
)

/** One valid selected slice inside a single segment's rawText. */
internal data class SegmentRawSlice(
    val segmentIndex: Int,
    val rawStart: Int,
    val rawEnd: Int,
    val text: String,
)

internal data class SelectionContextProjection(
    val selectedRawText: String,
    val contextText: String,
    val selectionStartInContext: Int,
    val selectionEndInContext: Int,
    val contextBefore: String,
    val contextAfter: String,
)

/**
 * Display-independent, Android-free projection helpers shared by `NovelPagedView` snapshots and
 * pure JVM tests.
 */
internal object NovelSelectionRawProjection {

    /** Snap an offset inside a UTF-16 surrogate pair forward to just after the pair. */
    fun snapStartToCodePoint(text: CharSequence, index: Int): Int {
        val i = index.coerceIn(0, text.length)
        return if (i > 0 && i < text.length &&
            Character.isHighSurrogate(text[i - 1]) && Character.isLowSurrogate(text[i])
        ) {
            i + 1
        } else {
            i
        }
    }

    /** Snap an offset inside a UTF-16 surrogate pair backward to just before the pair. */
    fun snapEndToCodePoint(text: CharSequence, index: Int): Int {
        val i = index.coerceIn(0, text.length)
        return if (i > 0 && i < text.length &&
            Character.isHighSurrogate(text[i - 1]) && Character.isLowSurrogate(text[i])
        ) {
            i - 1
        } else {
            i
        }
    }

    /** Keep at most [maxUnits] trailing UTF-16 units without leaving half a surrogate at the start. */
    fun takeLastUnitsSafe(text: CharSequence, maxUnits: Int): String {
        if (text.isEmpty() || maxUnits <= 0) return ""
        val start = snapStartToCodePoint(text, (text.length - maxUnits).coerceAtLeast(0))
        return text.subSequence(start.coerceAtMost(text.length), text.length).toString()
    }

    /** Keep at most [maxUnits] leading UTF-16 units without leaving half a surrogate at the end. */
    fun takeFirstUnitsSafe(text: CharSequence, maxUnits: Int): String {
        if (text.isEmpty() || maxUnits <= 0) return ""
        val end = snapEndToCodePoint(text, maxUnits.coerceAtMost(text.length))
        return text.subSequence(0, end.coerceAtLeast(0)).toString()
    }

    /**
     * Project normalized display selection onto each selectable segment's rawText.
     *
     * Formula per segment: display `[from, to]` (first: `max(startOffset, bodyStart)`, middle:
     * `bodyStart..displayLength`, last: `..endOffset`), then `raw = display - bodyStart` clamped to
     * `0..rawText.length` and snapped to code-point boundaries. Skips `natural == null` / empty raw.
     */
    fun projectSlices(
        selection: NovelSelection,
        inputAt: (Int) -> SegmentRawInput?,
    ): List<SegmentRawSlice> {
        val s = selection.normalized()
        if (s.isEmpty) return emptyList()
        if (s.endSegment < s.startSegment || s.endSegment - s.startSegment > 100_000) return emptyList()
        val out = ArrayList<SegmentRawSlice>()
        for (index in s.startSegment..s.endSegment) {
            val input = inputAt(index) ?: continue
            val raw = input.rawText
            if (!input.selectable || raw.isEmpty()) continue
            val bodyStart = input.bodyStart.coerceIn(0, input.displayLength)
            val fromDisp = (
                if (index == s.startSegment) maxOf(s.startOffset, bodyStart) else bodyStart
                ).coerceIn(0, input.displayLength)
            val toDisp = (
                if (index == s.endSegment) minOf(s.endOffset, input.displayLength) else input.displayLength
                ).coerceIn(0, input.displayLength)
            if (toDisp <= fromDisp) continue
            val rawStart = snapStartToCodePoint(
                raw,
                (fromDisp - bodyStart).coerceIn(0, raw.length),
            )
            val rawEnd = snapEndToCodePoint(
                raw,
                (toDisp - bodyStart).coerceIn(0, raw.length),
            )
            if (rawEnd <= rawStart) continue
            out += SegmentRawSlice(
                segmentIndex = index,
                rawStart = rawStart,
                rawEnd = rawEnd,
                text = raw.subSequence(rawStart, rawEnd).toString(),
            )
        }
        return out
    }

    /**
     * Build `selectedRawText` and a lookup context window guaranteeing
     * `contextText.substring(start, end) == selectedRawText`.
     *
     * Window takes `first.rawStart - beforeWindow` .. `first.rawEnd + afterWindow` margins from the
     * surrounding raw segments (±128 UTF-16 units by default) around the joined selected text, so
     * single-segment selections get true left/right in-paragraph context and multi-segment
     * selections still satisfy the exact substring invariant.
     */
    fun buildContextProjection(
        slices: List<SegmentRawSlice>,
        contextWindowUnits: Int = 128,
        quoteContextUnits: Int = 64,
        inputAt: (Int) -> SegmentRawInput?,
    ): SelectionContextProjection {
        if (slices.isEmpty()) {
            return SelectionContextProjection("", "", 0, 0, "", "")
        }
        val selectedRawText = slices.joinToString("\n") { it.text }
        val first = slices.first()
        val last = slices.last()
        val firstRaw = inputAt(first.segmentIndex)?.rawText ?: first.text
        val lastRaw = inputAt(last.segmentIndex)?.rawText ?: last.text

        val prefixStart = snapStartToCodePoint(
            firstRaw,
            (first.rawStart - contextWindowUnits).coerceIn(0, first.rawStart),
        )
        val prefix = firstRaw.subSequence(
            prefixStart.coerceIn(0, first.rawStart),
            first.rawStart.coerceIn(0, firstRaw.length),
        ).toString()
        val suffixEnd = snapEndToCodePoint(
            lastRaw,
            (last.rawEnd + contextWindowUnits).coerceIn(last.rawEnd, lastRaw.length),
        ).coerceAtLeast(last.rawEnd)
        val suffix = lastRaw.subSequence(
            last.rawEnd.coerceIn(0, lastRaw.length),
            suffixEnd.coerceIn(0, lastRaw.length),
        ).toString()

        val contextText = prefix + selectedRawText + suffix
        val contextStart = prefix.length
        val contextEnd = contextStart + selectedRawText.length

        // contextBefore for the persistent anchor: up to 64 units before selection start, joined by \n.
        val beforeBuilder = StringBuilder(prefix)
        var idx = first.segmentIndex - 1
        var guard = 0
        while (beforeBuilder.length < quoteContextUnits && idx >= 0 && guard++ < 1000) {
            val input = inputAt(idx)
            if (input != null && input.selectable && input.rawText.isNotEmpty()) {
                beforeBuilder.insert(0, "\n")
                beforeBuilder.insert(0, input.rawText)
            }
            idx--
        }
        val contextBefore = takeLastUnitsSafe(beforeBuilder, quoteContextUnits)

        val afterBuilder = StringBuilder(suffix)
        idx = last.segmentIndex + 1
        guard = 0
        while (afterBuilder.length < quoteContextUnits && guard++ < 1000) {
            val input = inputAt(idx) ?: break
            if (input.selectable && input.rawText.isNotEmpty()) {
                afterBuilder.append('\n').append(input.rawText)
            }
            idx++
        }
        val contextAfter = takeFirstUnitsSafe(afterBuilder, quoteContextUnits)

        return SelectionContextProjection(
            selectedRawText = selectedRawText,
            contextText = contextText,
            selectionStartInContext = contextStart,
            selectionEndInContext = contextEnd,
            contextBefore = contextBefore,
            contextAfter = contextAfter,
        )
    }

    fun quoteTailFor(selectedRawText: String): String =
        if (selectedRawText.length > 2048) takeLastUnitsSafe(selectedRawText, 128) else ""

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(Character.forDigit(v ushr 4, 16))
            sb.append(Character.forDigit(v and 0xF, 16))
        }
        return sb.toString()
    }

    /**
     * Pre-blend a highlight color with an opaque background into an opaque paint color (alpha=255)
     * so overlapping highlight rects never accumulate dirty semi-transparent bands.
     * Pure bit math — no `android.graphics.Color` so JVM tests can call it directly.
     */
    fun blendOpaqueHighlight(background: Int, colorArgb: Int): Int {
        val bgR = (background ushr 16) and 0xFF
        val bgG = (background ushr 8) and 0xFF
        val bgB = background and 0xFF
        val sr = ((background ushr 16) and 0xFF) / 255.0
        val sg = ((background ushr 8) and 0xFF) / 255.0
        val sb = (background and 0xFF) / 255.0
        fun lin(c: Double): Double = if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        val luminance = 0.2126 * lin(sr) + 0.7152 * lin(sg) + 0.0722 * lin(sb)
        val baseMix = if (luminance > 0.5) 0.38f else 0.30f
        val srcAlpha = ((colorArgb ushr 24) and 0xFF) / 255f
        val ratio = (baseMix * srcAlpha).coerceIn(0f, 1f)
        val cr = (colorArgb ushr 16) and 0xFF
        val cg = (colorArgb ushr 8) and 0xFF
        val cb = colorArgb and 0xFF
        val r = (bgR + (cr - bgR) * ratio).toInt().coerceIn(0, 255)
        val g = (bgG + (cg - bgG) * ratio).toInt().coerceIn(0, 255)
        val b = (bgB + (cb - bgB) * ratio).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
