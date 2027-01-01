package tachiyomi.domain.novel.annotation

import tachiyomi.domain.novel.service.NovelUnderlineStyle

/**
 * Pure interval splitter for combining note underlines with the global reader underline.
 *
 * All offsets are UTF-16 offsets in the same coordinate space as the run. Notes always win
 * over the global underline on covered sub-intervals and never use [NoteUnderlineResolver]'s
 * global color; when the global underline is [NovelUnderlineStyle.NONE] a note draws its own
 * [NovelUnderlineStyle.SINGLE] underline, otherwise it keeps the global style shape.
 */
object NoteUnderlineResolver {
    data class NoteSpan(
        val startUtf16: Int,      // 相对同一 rawText 的 UTF-16 起点（闭区间）
        val endUtf16: Int,        // 相对同一 rawText 的 UTF-16 终点（开区间）
        val colorArgb: Int,       // 已由调用方解析好非空颜色的 ARGB
        val noteId: String = "",
        val updatedAt: Long = 0L,
    )

    data class SegmentUnderline(
        val startUtf16: Int,      // 与 NoteSpan 同一坐标系
        val endUtf16: Int,
        val visible: Boolean,
        val style: NovelUnderlineStyle,
        val colorArgb: Int,
    )

    private data class ClippedSpan(
        val start: Int,
        val end: Int,
        val span: NoteSpan,
    )

    fun splitRunUnderline(
        runStartUtf16: Int,
        runEndUtf16: Int,
        globalStyle: NovelUnderlineStyle,
        globalColorArgb: Int,
        noteSpans: List<NoteSpan>,
    ): List<SegmentUnderline> {
        if (runStartUtf16 >= runEndUtf16) return emptyList()

        val clipped = noteSpans.mapNotNull { span ->
            if (span.endUtf16 <= span.startUtf16) return@mapNotNull null
            val s = maxOf(span.startUtf16, runStartUtf16)
            val e = minOf(span.endUtf16, runEndUtf16)
            if (e <= s) null else ClippedSpan(s, e, span)
        }

        val boundaries = sortedSetOf(runStartUtf16, runEndUtf16)
        for (c in clipped) {
            boundaries.add(c.start)
            boundaries.add(c.end)
        }
        val points = boundaries.toList()

        val result = ArrayList<SegmentUnderline>()
        val winnerComparator = compareBy<NoteSpan> { it.updatedAt }.thenBy { it.noteId }

        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            if (a >= b) continue

            var winner: NoteSpan? = null
            for (c in clipped) {
                if (c.start <= a && c.end >= b) {
                    val currentWinner = winner
                    if (currentWinner == null ||
                        winnerComparator.compare(c.span, currentWinner) > 0
                    ) {
                        winner = c.span
                    }
                }
            }

            val next = if (winner != null) {
                SegmentUnderline(
                    startUtf16 = a,
                    endUtf16 = b,
                    visible = true,
                    style = if (globalStyle != NovelUnderlineStyle.NONE) {
                        globalStyle
                    } else {
                        NovelUnderlineStyle.SINGLE
                    },
                    colorArgb = winner.colorArgb,
                )
            } else if (globalStyle != NovelUnderlineStyle.NONE) {
                SegmentUnderline(
                    startUtf16 = a,
                    endUtf16 = b,
                    visible = true,
                    style = globalStyle,
                    colorArgb = globalColorArgb,
                )
            } else {
                SegmentUnderline(
                    startUtf16 = a,
                    endUtf16 = b,
                    visible = false,
                    style = NovelUnderlineStyle.NONE,
                    colorArgb = globalColorArgb,
                )
            }

            val last = result.lastOrNull()
            if (last != null &&
                last.endUtf16 == next.startUtf16 &&
                last.visible == next.visible &&
                last.style == next.style &&
                last.colorArgb == next.colorArgb
            ) {
                result[result.lastIndex] = last.copy(endUtf16 = next.endUtf16)
            } else {
                result.add(next)
            }
        }

        return result
    }
}
