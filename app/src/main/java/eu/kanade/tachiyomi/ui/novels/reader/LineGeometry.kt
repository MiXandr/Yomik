package eu.kanade.tachiyomi.ui.novels.reader

import tachiyomi.domain.novel.service.NovelUnderlineStyle
import kotlin.math.roundToInt

/**
 * 行距倍数的几何换算：**自然断行 → 实际像素几何**。
 *
 * ## 为什么单独抽出来
 *
 * 阅读器不再为"调行距"重建 `StaticLayout`，而是缓存一段文字在
 * `setLineSpacing(0f, 1f)` 下的**自然断行**，行距只作为倍数在绘制时换算。这套换算必须是
 * **精确的等式**，否则文字会错位、滚动位置会漂移（一章两百段，每段差 1px 就漂 200px）。
 *
 * 依据是 `StaticLayout` 的行距语义：`setLineSpacing(0f, mult)` 令每行高度乘 `mult`，
 * 而**行内文字的 baseline 相对行顶的偏移不变**。于是：
 *
 * ```
 * 实际行顶(i)   = mult × 自然行顶(i)
 * 实际行高(i)   = mult × 自然行高(i)          （= 实际行顶(i+1) − 实际行顶(i)）
 * 实际段高      = mult × 自然段高
 * 实际 baseline = 实际行顶(i) + (自然 baseline(i) − 自然行顶(i))
 * ```
 *
 * 抽成纯函数（不依赖 Android 的 `StaticLayout`）是为了能用 JVM 单测把这三条钉死——这是
 * 整个「行距近乎实时」优化的正确性前提。
 */
object LineGeometry {

    /**
     * 把自然高度换算成实际高度。
     *
     * 用 `roundToInt` 而不是 `toInt`：长段落里每段截断 1px，一章 200 段就会让整章矮 200px，
     * 表现为"调完行距后滚动位置莫名往下跳"。四舍五入把误差控制在 ±0.5px/段以内。
     */
    fun scaledHeight(
        naturalHeight: Int,
        mult: Float,
        extraPerLine: Float = 0f,
        lineCount: Int = 0,
    ): Int {
        if (naturalHeight <= 0) return 0
        val m = if (mult <= 0f || mult.isNaN()) 1f else mult
        val extra = if (extraPerLine > 0f && !extraPerLine.isNaN()) extraPerLine else 0f
        // The first line keeps its original top/baseline. Pinyin bands are inserted only
        // *between* body lines, so a one-line paragraph has exactly the same height as without
        // pinyin and toggling the annotation on never moves the first line of a paragraph.
        return (naturalHeight * m + extra * (lineCount - 1).coerceAtLeast(0)).roundToInt().coerceAtLeast(1)
    }

    /**
     * 自然行顶 → 实际行顶。
     *
     * When the pinyin band is enabled, every line **after the first** owns an extra annotation
     * band above its glyphs: line `i` starts at `naturalTop * mult + i * extraPerLine`. Line 0
     * is deliberately left untouched: its annotation sits in the paragraph's existing top gap
     * and the first body baseline stays exactly where it was before pinyin was enabled. The
     * segment height is `naturalHeight * mult + (lineCount - 1) * extraPerLine`; the first line
     * therefore never shifts down and a one-line paragraph does not grow at all. With the
     * default 0 this is exactly the original geometry used by all existing callers/tests.
     */
    fun scaledLineTop(
        naturalTop: Int,
        mult: Float,
        extraPerLine: Float = 0f,
        line: Int = 0,
    ): Float {
        val m = if (mult <= 0f || mult.isNaN()) 1f else mult
        val extra = if (extraPerLine > 0f && !extraPerLine.isNaN()) extraPerLine else 0f
        return naturalTop * m + extra * line.coerceAtLeast(0)
    }

    /** 自然 baseline → 实际 baseline（行内偏移不随 mult 变化）。 */
    fun scaledBaseline(
        naturalTop: Int,
        naturalBaseline: Int,
        mult: Float,
        extraPerLine: Float = 0f,
        line: Int = 0,
    ): Float =
        scaledLineTop(naturalTop, mult, extraPerLine, line) + (naturalBaseline - naturalTop)

    /**
     * 视口内的实际 y 偏移 → 自然坐标系 y（用于按行号裁剪与命中测试）。
     *
     * 与 [scaledLineTop] 互为逆运算；各段绘制、点击命中、阅读锚点都用它把"屏幕坐标"翻译回
     * "这行在自然 layout 里的哪一行"。
     */
    fun naturalFromScaled(scaledOffset: Float, mult: Float, naturalHeight: Int): Int {
        val m = if (mult <= 0f || mult.isNaN()) 1f else mult
        val raw = (scaledOffset / m).toInt()
        return raw.coerceIn(0, (naturalHeight - 1).coerceAtLeast(0))
    }

    /**
     * 合成一个段落的有效行距倍数：**用户行距 × 本书 CSS 行高**。
     *
     * 两者都只是"行高倍数"（与断行无关），因此必须相乘后一次性作用于几何。旧实现把 CSS 行高
     * 塞进 `StaticLayout.setLineSpacing`、又在外层乘用户行距，等于把 CSS 行高放大了两次。
     */
    fun effectiveMultiplier(userMult: Float, cssLineHeightRatio: Float): Float {
        val u = if (userMult > 0f && !userMult.isNaN()) userMult else 1f
        val c = if (cssLineHeightRatio > 0f && !cssLineHeightRatio.isNaN()) cssLineHeightRatio else 1f
        return u * c
    }

    /**
     * 一行**墨迹**可能在行框之外多伸出的像素（外扩量）。
     *
     * 为什么要外扩：`StaticLayout` 的行框按字体声明度量，而汉字的撇/捺/竖钩在部分字体会
     * 略微超出 ascent/descent；行距又被压缩到 1.0 以下时，前一行的 descender 会落进本行
     * 行框顶部。绘制时若严格按行框裁剪，这几笔会被削掉 —— 用户看到的就是"字只显示一部分"。
     *
     * 行距越紧越需要外扩（相邻行墨迹越容易越界）。
     *
     * @param mult 当前行距倍数
     */
    fun inkPadFor(mult: Float): Int {
        // 行距越紧，相邻行的墨迹越可能越界，需要的外扩越大；1.0 以上按固定小值即可。
        val m = if (mult <= 0f || mult.isNaN()) 1f else mult
        val extra = when {
            m >= 1.2f -> 2
            m >= 1.0f -> 4
            m >= 0.92f -> 6
            else -> 10
        }
        return extra
    }

    /**
     * 一段文字在自然坐标下、按行框向外扩一圈的边界（行顶向上外扩）。
     *
     * 只保留为几何工具与单测口径；`drawDoc` 已不再按行框裁剪，改为真实绘制视口上下各约 2 行
     * 后由屏幕边界自然裁剪（见 [overscanLineRange]）。
     */
    fun clipTopNatural(layoutNaturalTop: Int, mult: Float): Float =
        (layoutNaturalTop - inkPadFor(mult)).toFloat()

    /** 一段文字在自然坐标下、按行框向外扩一圈的边界（行底向下外扩），用途见 [clipTopNatural]。 */
    fun clipBottomNatural(layoutNaturalBottom: Int, mult: Float): Float =
        (layoutNaturalBottom + inkPadFor(mult)).toFloat()

    /**
     * 真实绘制行窗口：把与视口相交的 [first]..[last] 行向上下各多取 [linesAbove]/[linesBelow] 行，
     * 并夹在 `0 until lineCount` 内。
     *
     * 这个窗口只决定「把哪些行真正交给 Canvas.drawText」；不负责裁掉视口外的行——视口外那几行
     * 由 View 按屏幕边界自然裁剪。旧实现只画 [first]..[last]，紧邻视口的两行根本没被绘制，
     * 而 `inkPadFor` 只是在同一组行上放宽裁剪边界，替代不了真正的 overscan。
     */
    fun overscanLineRange(
        first: Int,
        last: Int,
        lineCount: Int,
        linesAbove: Int,
        linesBelow: Int,
    ): IntRange {
        if (lineCount <= 0) return IntRange.EMPTY
        val maxLine = lineCount - 1
        val start = (first.coerceIn(0, maxLine) - linesAbove.coerceAtLeast(0)).coerceAtLeast(0)
        val end = (last.coerceIn(0, maxLine) + linesBelow.coerceAtLeast(0)).coerceAtMost(maxLine)
        return if (start <= end) start..end else IntRange.EMPTY
    }
}

/**
 * Geometry of the reader's decoration-only underline, read by **both** the renderer and the
 * selection highlight.
 *
 * `drawUnderlineSegment` used to inline these formulas while `selectionRects` only knew about
 * the line box. Any decoration drawn below `descent` (DOUBLE and WAVY do, especially on fonts
 * with a tight descent) could therefore sit outside the highlight. Sharing one source means
 * the decoration rectangle cannot drift from what is actually painted.
 */
object NovelUnderlineGeometry {

    /** Underline thickness in physical px; scales with the glyph but stays visible. */
    fun strokeWidth(textSize: Float): Float = maxOf(1.8f, textSize * 0.055f)

    /** Distance from the baseline to the middle of a single underline. */
    fun centerOffset(textSize: Float): Float = textSize * 0.17f

    /** Centre-to-centre separation of the DOUBLE pair (also the gap used by dashes). */
    fun rowGap(strokeWidth: Float, textSize: Float): Float = maxOf(strokeWidth * 1.7f, textSize * 0.10f)

    fun dashLength(strokeWidth: Float, textSize: Float): Float = maxOf(strokeWidth * 2.8f, textSize * 0.18f)

    fun wavePeriod(strokeWidth: Float, textSize: Float): Float = maxOf(strokeWidth * 4f, textSize * 0.34f)

    fun waveAmplitude(strokeWidth: Float, textSize: Float): Float = maxOf(strokeWidth * 0.9f, textSize * 0.05f)

    fun waveStep(textSize: Float): Float = maxOf(1.5f, textSize * 0.045f)

    /**
     * The farthest below-baseline ink of [style], in px relative to the baseline.
     *
     * The stroke is centred on its path, so half of [strokeWidth] is part of the painted ink.
     * DOUBLE and WAVY reach further down than the single rule; all four styles are derived from
     * the same formulas `drawUnderlineSegment` uses, never from a guessed fixed height.
     */
    fun lowestInkOffset(textSize: Float, style: NovelUnderlineStyle): Float {
        if (style == NovelUnderlineStyle.NONE) return 0f
        val stroke = strokeWidth(textSize)
        val half = stroke * 0.5f
        val centre = centerOffset(textSize)
        return when (style) {
            NovelUnderlineStyle.SINGLE, NovelUnderlineStyle.DASHED -> centre + half
            NovelUnderlineStyle.DOUBLE, NovelUnderlineStyle.DOUBLE_DASHED -> centre + rowGap(stroke, textSize) + half
            NovelUnderlineStyle.WAVY -> centre + waveAmplitude(stroke, textSize) + half
            NovelUnderlineStyle.NONE -> 0f
        }
    }
}

/** One line's selection band in the coordinate space it was computed for. */
data class NovelTextBand(val top: Float, val bottom: Float)

/**
 * The **rendered** vertical band of body glyphs, used as the selection highlight's top/bottom.
 *
 * Root cause of the old oversized highlight: `selectionRects` used
 * `Layout.getLineTop/getLineBottom` after applying this reader's line-spacing multiplier. The
 * reader's line spacing is implemented by multiplying the natural line box while keeping the
 * baseline offset fixed, so **all** of the extra leading appears below the baseline. Using that
 * scaled line box made the highlight cover the entire gap between the current and next line.
 *
 * `Paint.FontMetrics.ascent/descent` describe the glyph area itself, independent of line
 * spacing. The baseline is already positioned by [LineGeometry.scaledBaseline], so a band built
 * from `baseline + ascent` .. `baseline + descent` stays glued to the text at every multiplier,
 * font size, scale and typeface. If the selected slice really contains a drawn underline, the
 * bottom is extended by [NovelUnderlineGeometry.lowestInkOffset] so DOUBLE/WAVY rules cannot
 * fall outside the highlight. No fixed height and no clipping are involved.
 */
object NovelTextBandGeometry {

    fun of(
        baseline: Float,
        ascent: Float,
        descent: Float,
        textSize: Float,
        underlineStyle: NovelUnderlineStyle,
        underlineDrawn: Boolean,
    ): NovelTextBand {
        val glyphBottom = baseline + descent
        val bottom = if (underlineDrawn) {
            maxOf(glyphBottom, baseline + NovelUnderlineGeometry.lowestInkOffset(textSize, underlineStyle))
        } else {
            glyphBottom
        }
        return NovelTextBand(baseline + ascent, bottom)
    }

    /**
     * Unions the measured glyph ink bounds (relative to the same baseline) into [band].
     *
     * `Paint.getTextBounds` rounds its integer bounds outward, so a real glyph can paint a
     * fraction of a pixel past the (float) ascent/descent on some font/size combinations.
     * Unioning — never shrinking — keeps the footer band as tight as the metrics while
     * guaranteeing that every actually painted glyph stays inside the selection highlight.
     * An empty ink rect (whitespace-only slice) leaves the band unchanged.
     */
    fun includeInk(
        band: NovelTextBand,
        baseline: Float,
        inkTop: Float,
        inkBottom: Float,
    ): NovelTextBand {
        if (inkBottom <= inkTop) return band
        return NovelTextBand(
            top = minOf(band.top, baseline + inkTop),
            bottom = maxOf(band.bottom, baseline + inkBottom),
        )
    }

    /**
     * Whether the drawn slice `[from, to)` contains at least one decorated (non-whitespace)
     * glyph. Mirrors `drawInlineDecoration`, which paints no underline for whitespace, so a
     * whitespace-only selection does not reserve space for an underline that is never drawn.
     */
    fun hasUnderlineInk(text: CharSequence, from: Int, to: Int): Boolean {
        val start = from.coerceIn(0, text.length)
        val end = to.coerceIn(start, text.length)
        var i = start
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }
}
