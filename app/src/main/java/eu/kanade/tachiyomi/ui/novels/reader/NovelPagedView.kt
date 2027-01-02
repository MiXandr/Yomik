package eu.kanade.tachiyomi.ui.novels.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import eu.kanade.tachiyomi.data.novel.epub.BlockType
import eu.kanade.tachiyomi.data.novel.epub.EpubTextStyle
import eu.kanade.tachiyomi.data.novel.epub.TextLink
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.content.NovelChapterTitles
import tachiyomi.domain.novel.content.NovelTitleParts
import tachiyomi.domain.novel.service.NovelConversionMode
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import tachiyomi.domain.novel.service.NovelTypography
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pinyin glyphs are ~45% of the corresponding Han font, leaving a clear line-height band. */
private const val PinyinSizeRatio = 0.45f

/**
 * A renderable text run; laid out once into a [StaticLayout] for its own style/paint/width.
 *
 * [text] is the DISPLAY text: list marker + first-line indent prefix + the paragraph's own text.
 * [rawText] is the paragraph's content as the parser produced it (no layout prefixes). Search
 * compares its quoted prefix against [rawText], so keeping both is what lets a hit land on the
 * exact paragraph even when the reader is indenting or the block has a list marker.
 */
class TextSegment(
    var text: CharSequence,
    val rawText: CharSequence = text,
) {
    /**
     * **已废弃：永远为 null。** 段落的排版结果现在保存在 [natural]（自然断行，与行距无关），
     * 行距作为倍数在绘制时换算。
     *
     * 保留此字段的唯一原因是"被标题块吸收"的段需要一个显式的"没有排版结果"标记——那些段
     * 保持 `layout = null` 且 `natural = null`，任何绘制/命中测试都会跳过它们。
     * 新代码请用 [natural]，不要读写本字段。
     */
    @Deprecated("Use natural (NaturalLineGeometry); this is always null")
    var layout: StaticLayout? = null
    var docY: Int = 0
    var height: Int = 0
    var isHeading: Boolean = false
    var headingLevel: Int = 0

    /**
     * True when this block belongs to the chapter's own leading heading run (the chapter-number /
     * title / subtitle block). Such a block never draws the heading divider: the chapter title
     * area is rule-free by explicit user requirement, and a content heading in the middle of the
     * chapter keeps its divider.
     */
    var isChapterHead: Boolean = false
    var blockType: BlockType = BlockType.PARAGRAPH
    var listMarker: String? = null
    var indentLevel: Int = 0

    /** Anchor ids of this block (jump targets; offsets map to the block's top). */
    var anchors: List<String> = emptyList()

    /** Clickable ranges, offsets relative to the laid-out [text] (prefixes already applied). */
    var links: List<TextLink> = emptyList()

    /** Paint used for both layout and drawing (derived per block from the reader base paint). */
    var paint: TextPaint? = null

    /**
     * 本书 CSS 声明的原始前景色（null = 未声明）。保存它是为了让"换主题"能只刷新
     * [paint].color 而不重建 `StaticLayout` —— 见 `recolorSegments()`。
     */
    var cssColorArgb: Int? = null

    /**
     * 「自然断行」缓存：`setLineSpacing(0f, 1f)` 下的排版结果，**与行距无关**。
     *
     * 行距变化时直接用它换算几何（见 [NaturalLineGeometry]），不需要重新测量文字；
     * 只有字号 / 字宽 / 字体 / 对齐 / 字间距这些**真正影响断行**的参数变化时才会失效重建。
     */
    var natural: NaturalLineGeometry? = null

    /** 当前段实际使用的行距倍数（决定 [height] 与绘制时的几何换算）。 */
    var lineSpacingMult: Float = 1f

    /** Reading-display pinyin aligned 1:1 with layout.text; null entries are non-Han/prefix. */
    var pinyin: Array<String?>? = null
    var pinyinSizePx: Float = 0f

    /** Extra band above every line after the first; zero when pinyin is off. */
    var pinyinLineExtraPx: Float = 0f

    /** Decoration-only underline; never represented as text marks/annotations. */
    var underlineStyle: NovelUnderlineStyle = NovelUnderlineStyle.NONE

    /**
     * First layout offset that belongs to actual body text; everything before it is the
     * layout-only list marker + first-line indent prefix. Decorations, text hit-testing,
     * selection expansion and clipboard slicing all use this explicit boundary instead of
     * inferring "whitespace = indentation" or relying on display/raw length differences.
     */
    var bodyStart: Int = 0

    /**
     * 本书 CSS 声明的 line-height 倍数（无声明时为 1）。
     *
     * 它和用户行距**相乘**得到 [lineSpacingMult]，因此"只重算几何"的快速路径必须能重新组合
     * 出这个乘积，否则调行距时 CSS 行高会被丢掉。
     */
    var cssLineHeightRatio: Float = 1f

    /**
     * 本段底部空白的来源，记录 [ChapterDoc.build] 当时实际采用的规则。
     *
     * - [BottomGap.Paragraph]：正文段，空白 = 阅读器段落间距
     * - [BottomGap.Heading]：标题，空白 = 标题间距
     * - [BottomGap.Css]：本书 CSS 声明了更大的下边距，空白 = `max(CSS, 段落间距)`
     *
     * 之所以记下来而不是在复算时重新推断：CSS 下边距依赖像素换算，重算容易与 build 产生
     * 细微差异，进而让滚动位置漂移。记录"当时用了哪条规则 + CSS 的像素值"最可靠。
     */
    var bottomGapKind: BottomGap = BottomGap.Paragraph

    /** [BottomGap.Css] 时 CSS 下边距的像素值（build 时算好）。 */
    var cssBottomGapPx: Float = 0f

    /** 本段所在文档的 CSS 间距上限（build 时算好，后台重排时按同一上限截断）。 */
    var maxCssGapPx: Int = 0

    /** 有可绘制的断行缓存（被标题块吸收的段为 false）。 */
    fun layoutAvailable(): Boolean = natural != null

    /** 按当前参数算出本段下方应加的空白（与 [ChapterDoc.build] 的 bottomSpace 完全一致）。 */
    fun bottomGapFor(paragraphSpacing: Int, headingSpacing: Int): Int = when (bottomGapKind) {
        BottomGap.Heading -> headingSpacing
        BottomGap.Css -> maxOf(cssBottomGapPx, paragraphSpacing.toFloat()).toInt()
        BottomGap.Paragraph -> paragraphSpacing
    }

    /** 底部空白的来源类型（见 [bottomGapKind]）。 */
    enum class BottomGap { Paragraph, Heading, Css }

    /** Extra left indent (list/quote nesting + CSS margin-left), in px. */
    var indentLeftPx: Int = 0

    /**
     * True when this block's text begins with [prefix] (search-landing disambiguation).
     *
     * The prefix comes from the search subsystem's *content* text (`paragraphText`, i.e. no layout
     * prefixes), while [text] is the display text and may start with a list marker or up to four
     * U+3000 first-line-indent characters. Both sides are therefore compared with their **leading**
     * whitespace trimmed, and both forms are accepted:
     *
     * - trimming only the leading edge keeps the comparison meaningful (a paragraph that itself
     *   begins with whitespace still matches, because the search prefix was already trimmed);
     * - indent characters and list markers are pure layout product, never content, so a hit must
     *   not be lost just because the reader indents paragraphs.
     *
     * A blank prefix matches anything: it means "this ordinal is enough" (e.g. a hit at the very
     * start of a paragraph whose prefix could not be extracted).
     */
    fun textStartsWith(prefix: String): Boolean {
        if (prefix.isEmpty()) return true
        val p = prefix.trimStart(' ', '\u3000', '\t')
        if (p.isEmpty()) return true
        return text.trimStart(' ', '\u3000', '\t').startsWith(p) ||
            rawText.trimStart(' ', '\u3000', '\t').startsWith(p)
    }
}

/** A full-content-width image block; aspect ratio preserved from intrinsic dimensions. */
class ImageBlock(val bitmap: Bitmap?, val intrinsicW: Int, val intrinsicH: Int) {
    var docY: Int = 0
    var width: Int = 0
    var height: Int = 0
}

/**
 * 一段文字的**自然断行**（`setLineSpacing(0f, 1f)` 下的排版结果），与「行距」无关。
 *
 * ## 为什么需要它
 *
 * 行距只改变"行与行之间的距离"，**不改变文字怎么断行**。但旧实现每次调行距都把整章所有
 * `StaticLayout` 重建一遍——重新测量每个字、重新断行——而这些结果和之前**完全一样**。
 * 一章 100+ 段的重排因此白花 ~36ms，滑块只能靠节流勉强跟手。
 *
 * 这里把「断行结果」与「行距」拆开：断行只由（文本、字号、字宽、字体、字间距、对齐）决定，
 * 缓存一次；行距变化时只用算术把几何换算过去。
 *
 * ## 换算为什么是精确的
 *
 * `StaticLayout.setLineSpacing(0f, mult)` 的语义是每行高度乘 `mult`，于是
 *
 * ```
 * 实际 top(i)  = Σ_{k<i} (自然行高(k) × mult) = mult × 自然 top(i)
 * 实际 height  = mult × 自然 height
 * ```
 *
 * 行内文字位置（baseline 相对行顶的偏移）不随 mult 变化，所以
 * `实际 baseline(i) = mult × 自然 top(i) + (自然 baseline(i) − 自然 top(i))`。
 *
 * 这三条是**等式而非近似**，因此行距调整后不会出现文字错位或高度漂移。
 */
class NaturalLineGeometry(
    val layout: StaticLayout,
    /** 自然行数（断行结果，与行距无关）。 */
    val lineCount: Int,
) {
    /** 自然行高合计（= layout.height at mult 1）。 */
    val naturalHeight: Int = layout.height

    /** 自然状态下第 [line] 行顶部相对本段顶的偏移。 */
    fun naturalTop(line: Int): Int = layout.getLineTop(line)
}

/** A horizontal rule block (`<hr/>`), drawn as a divider line across the text column. */
class HrBlock {
    var docY: Int = 0
    var height: Int = 1
}

// ---- title-block metrics ----------------------------------------------------
// Every value is expressed in em of the body font size F (or a fraction of the element's own size),
// so the whole title block scales with the reader's 字号 setting and stays proportionally identical
// at any density or screen width.
//
// Sizes were derived from the reference screenshots by measuring the CJK **advance**, which for an
// ideograph equals the em — the only unbiased way to read a font size out of a JPEG:
//   ref2 (body em 59.5px): kicker advance 74 = 1.24 F, main 93 = 1.56 F, subtitle cap-height → 1.30 F
//   ref1 (body em 75.0px): kicker ~88 = 1.17 F,    main 117 = 1.56 F, subtitle → 1.30 F
// The vertical rhythm is the reference's "underlined label" pattern: the hairline sits essentially
// at its element's layout-box edge (0.06-0.14 F below), and all the air opens AFTER the rule.

/** Size of the kicker row relative to the body font (refs: 1.17-1.24). */
private const val TITLE_KICKER_SIZE_EM = 1.20f

/** Main title size relative to the body font. Both refs measure 1.56 F by advance. */
private const val TITLE_MAIN_SIZE_EM = 1.56f

/** Size of the Latin subtitle relative to the body font (refs: ~1.30 by cap-height). */
private const val TITLE_SUBTITLE_SIZE_EM = 1.30f

/** Kicker is a quiet label: fg at 0.72 alpha (visibly dimmer than the main title in both refs). */
private const val TITLE_KICKER_ALPHA = 0.72f

/** Subtitle is quieter still. */
private const val TITLE_SUBTITLE_ALPHA = 0.58f

/** Wide tracking on the kicker (0.18 em). */
private const val TITLE_KICKER_TRACKING_EM = 0.18f

/** Wider tracking on the Latin subtitle (0.22 em), per the reference's airy transliteration. */
private const val TITLE_SUBTITLE_TRACKING_EM = 0.22f

/** Gap from the top of the content area to the kicker (1.60 F). */
private const val TITLE_START_GAP_EM = 1.60f

/**
 * Vertical rhythm, now carrying the separation that the hairlines used to provide.
 *
 * The rules were removed by explicit user request ("去掉章节标题区域的横向分隔线… 更喜欢没有横线的
 * 版本，更大气、简洁、沉浸"). Removing them without compensating would make the block read cramped,
 * so each former `gapBeforeRule + ruleThickness + gapAfterRule` has been folded into ONE pure
 * whitespace gap (and slightly reduced, because contiguous white space reads larger than the same
 * distance split by a line). The values stay proportional to the body font F.
 */
private const val TITLE_KICKER_TO_MAIN_GAP_EM = 2.10f

/** Main title to subtitle (0.0 when the subtitle is absent — see the build code). */
private const val TITLE_MAIN_TO_SUBTITLE_GAP_EM = 1.30f

/** Last title row into the body **when a subtitle exists**. */
private const val TITLE_SUBTITLE_TO_BODY_GAP_EM = 2.90f

/** Last title row into the body **when the title has no subtitle** (compensates the missing row). */
private const val TITLE_MAIN_TO_BODY_GAP_EM = 3.30f

/**
 * How many leading heading blocks are considered part of the chapter head (marker + title +
 * Latin subtitle). Bounded so a malformed chapter cannot make the resolver scan its whole body.
 */
private const val MAX_LEADING_HEADINGS = 3

/**
 * Lower bound for the subtitle's shrink-to-fit, in em of the body font.
 *
 * A transliteration subtitle must stay on ONE line (a two-line orphan reads as a broken header),
 * so the row shrinks instead of wrapping. 0.72 F is the floor: below that the subtitle would stop
 * being subordinate-but-legible and start competing with the body text for attention.
 */
private const val TITLE_MIN_SHRINK_EM = 0.72f

/**
 * A laid-out chapter title block: kicker / main title / Latin subtitle, separated purely by
 * whitespace (the hairlines were removed by user request). Every row is its own [StaticLayout]
 * centred on the body text column; all rows live in the SAME document-Y space as the chapter's text
 * segments. [rules] is retained as an always-empty list so existing call sites stay valid.
 *
 * All geometry derives from the body font size F (`basePaint.textSize`), so the block scales with
 * the reader's font-size setting and stays proportionally correct at any density/screen width. The
 * exact per-element metrics are the `Title*` constants at the top of this file, together with the
 * reference measurements they were derived from.
 */
class TitleBlock {
    /** One text row (kicker / main / subtitle): a centred [StaticLayout] drawn like a segment. */
    class Row {
        var layout: StaticLayout? = null
        var paint: TextPaint? = null

        /** Document Y of the row's top (the layout's own top: no extra padding). */
        var docY: Int = 0

        /** Row height = `layout.height`. */
        var height: Int = 0

        /** Left edge of the laid-out column (document X); rows are centred inside it. */
        var columnLeft: Float = 0f

        /** Width of the laid-out column; StaticLayout centres the line box inside it. */
        var columnWidth: Int = 0
    }

    /** One horizontal hairline. Rules span exactly the body text column (`hPad .. width - hPad`). */
    class Rule {
        var docY: Int = 0
        var thickness: Int = 1
        var left: Float = 0f
        var right: Float = 0f
    }

    val rows = mutableListOf<Row>()
    val rules = mutableListOf<Rule>()

    /** Offset of this block's first pixel in document Y, and its total extent. */
    var docY: Int = 0
    var height: Int = 0

    /** Document-Y top of the main-title row (0 when there is none); the absorb target for search. */
    var mainRowTop: Int? = null

    /** The parts this block renders (may be the chapter title's own parts, or an absorbed heading's). */
    var parts: NovelTitleParts = NovelTitleParts(kicker = null, main = "", subtitle = null)
}

/**
 * Landing target for a character range in this chapter (full-text search "open at this hit").
 *
 * [ordinal] indexes [ChapterDoc.segments] (text-block ordinal, the contract shared with the search
 * subsystem); [textPrefix] disambiguates it (the segment's text must start with it, so a re-parsed
 * chapter whose block count shifted does not silently land on the wrong paragraph);
 * [fallbackFraction] is the plain within-chapter position used when neither the ordinal nor the
 * prefix matches.
 */
data class SegmentLanding(
    val ordinal: Int,
    val textPrefix: String,
    val fallbackFraction: Float,
)

/**
 * Immutable render spec for one chapter, produced by the ViewModel (bitmaps decoded on IO).
 * [BlockSpec.Text] carries the structured XHTML block (heading level, semantic kind, CSS style,
 * anchors, clickable links) so [ChapterDoc] can render headings with real level differences and
 * apply the book's CSS on top of the reader's global settings.
 *
 * [titleParts] is the chapter title pre-split by `NovelChapterTitles.split` in the ViewModel. It is
 * optional: when null the document derives the parts from [title] itself, so a call site that has
 * not been updated yet still renders a correct title block.
 */
data class ChapterSpec(
    val index: Int,
    val title: String,
    val prevTitle: String?,
    val nextTitle: String?,
    val blocks: List<BlockSpec>,
    val titleParts: NovelTitleParts? = null,
) {
    sealed interface BlockSpec {
        data class Text(
            val text: CharSequence,
            val isHeading: Boolean = false,
            val headingLevel: Int = if (isHeading) 1 else 0,
            val style: EpubTextStyle = EpubTextStyle.NONE,
            val blockType: BlockType = if (isHeading) BlockType.HEADING else BlockType.PARAGRAPH,
            val listMarker: String? = null,
            val indentLevel: Int = 0,
            val anchors: List<String> = emptyList(),
            val links: List<TextLink> = emptyList(),
        ) : BlockSpec
        data class Image(val bitmap: Bitmap?, val intrinsicW: Int, val intrinsicH: Int) : BlockSpec
        object Hr : BlockSpec
    }
}

/**
 * Laid-out document for one chapter: title block + text segments + full-width images + rules. All
 * coordinates live in ONE document space:
 *
 * ```
 * docY: [title block][content: segments+images+rules]
 *        0 .. contentHeight
 * ```
 * `scrollOffset` lives in `[0, maxScroll]`; pushing past either end triggers a chapter switch
 * exactly once per gesture (see [NovelPagedView]). No transition band between chapters: crossing
 * is a hard cut (user preference, 0.20.4.15).
 *
 * **Title-block invariant (required by full-text search).** Every chapter renders a [TitleBlock]
 * above its content. When the chapter's own opening text block is a heading that merely repeats the
 * chapter title (`<h1>第一章 剑来</h1>` as the first block of chapter "第一章 剑来"), that block is
 * *absorbed*: it keeps its index in [segments] (so search/landing ordinals never shift) but gets
 * `height = 0` and a [TextSegment.docY] pointing at the title block's main-title row — it contributes
 * no visible band, and [TitleBlock] supplies the visuals. `segments.size` is therefore unchanged by
 * title rendering, which is what the search subsystem's ordinal contract relies on.
 */
class ChapterDoc {
    val segments = mutableListOf<TextSegment>()
    val images = mutableListOf<ImageBlock>()
    val rules = mutableListOf<HrBlock>()

    /**
     * build 时的**块顺序**：文字段（含被标题块吸收的空段）、图片、分隔线、空元素 spacer。
     *
     * 「只重算几何」的快速路径必须按这个顺序重放，才能同时正确累加文字高度、图片高度、
     * 分隔线上下间距——否则有图/有空段的章节会算出不同的高度，表现为滚动位置漂移。
     */
    internal val flow = mutableListOf<FlowItem>()

    /** [flow] 的一项。 */
    internal sealed interface FlowItem {
        /** 文字段：按 [maxGap] 截断底部空白（与 build 中 `coerceAtMost(maxCssGapPx)` 一致）。 */
        data class Text(val maxGap: Int) : FlowItem

        /** 图片块，[index] 指向 [images]。 */
        data class Image(val index: Int) : FlowItem

        /** 分隔线，[index] 指向 [rules]。 */
        data class Rule(val index: Int) : FlowItem

        /** 空元素 spacer：固定高度，不随行距/段距变化。 */
        data class Space(val height: Int) : FlowItem
    }

    /** Rendered chapter title (always present after [build]; may hold absorbed-heading parts). */
    var title: TitleBlock? = null

    /** anchor id -> document Y of the block's top (landing offset for anchor jumps). */
    val anchorOffsets = mutableMapOf<String, Int>()
    var contentHeight: Int = 0
    var minScroll: Int = 0
    var maxScroll: Int = 0
    var ready: Boolean = false
    private var viewportHint: Int = 0

    /**
     * Last fraction requested through [offsetForFraction]; reported by [fractionAt] when the
     * chapter has no scroll range at all (short chapters — see [fractionAt]).
     */
    private var fractionHint: Float = 0f

    /**
     * 渐进排版的游标：下一个待排的块索引，以及当前累积的文档高度。
     *
     * 见 [beginBuild] / [buildStep]：排版可以**分帧继续**，因此任何一帧都不会被整章
     * 逐段 `StaticLayout` 阻塞。
     */
    private var cursorBlock: Int = 0
    private var cursorY: Int = 0

    /** 本次渐进排版是否已把最后一个块排完（true 才能标 ready）。 */
    var buildComplete: Boolean = false
        private set

    /**
     * 这份文档当前的排版任务指纹（`null` = 还没有排版任务）。
     *
     * **必须包含所有影响断行的输入**，不只是章索引：字号、字体、内容宽度（左右边距）、
     * 对齐、首行缩进、字间距。只比章索引是不够的 —— 同一章里改字号时索引不变，
     * 于是文档不会被重建，绘制却用新的列宽去翻译旧断行，文字就整体移出屏幕。
     */
    internal var layoutToken: String? = null

    /** 已完成的块数 / 总块数（调试与自检用）。 */
    val buildProgress: Pair<Int, Int>
        get() = cursorBlock to (buildSpecBlocks ?: 0)

    private var buildSpecBlocks: Int? = null

    /**
     * 一次性完整排版。语义与历史版本完全一致（供 `buildDoc` 同步路径使用）。
     *
     * 内部就是"一次 buildStep 把预算给到无限"，因此两条路径的排版结果**逐字节相同**，
     * 不存在"渐进版和一次性版排版不一样"的风险。
     */
    fun build(
        spec: ChapterSpec,
        basePaint: TextPaint,
        contentWidth: Int,
        viewWidth: Int,
        viewportHeight: Int,
        paragraphSpacing: Int,
        headingSpacing: Int,
        lineSpacingMult: Float,
        defaultAlignment: Layout.Alignment,
        firstLineIndentCount: Int,
        background: Int,
        foreground: Int,
        startSpacerPx: Int,
        endSpacerPx: Int,
        /**
         * Band the title block must keep free above its first row, so the chapter-pull indicator
         * ("上一章 · 卡塞尔之门" + progress line + badge) — which is anchored to the seam exactly at
         * this document's top and paints *downwards* into it — can never touch the title. Computed
         * from the indicator's real geometry; see [ChapterPullIndicatorGeometry.titleTopInsetPx].
         */
        titleTopInsetPx: Int,
        density: Float,
        underlineStyle: NovelUnderlineStyle = NovelUnderlineStyle.NONE,
        conversionMode: NovelConversionMode = NovelConversionMode.ORIGINAL,
        pinyinEnabled: Boolean = false,
    ) {
        beginBuild(
            spec, basePaint, contentWidth, viewWidth, viewportHeight, paragraphSpacing,
            headingSpacing, lineSpacingMult, defaultAlignment, firstLineIndentCount,
            background, foreground, startSpacerPx, endSpacerPx, titleTopInsetPx, density,
            underlineStyle, conversionMode, pinyinEnabled,
        )
        // 不设预算上限：一次排完（与历史行为一致）。
        buildStep(Long.MAX_VALUE)
    }

    /** 一次渐进排版的全部输入（[beginBuild] 与 [buildStep] 之间传递）。 */
    private class BuildJob(
        val spec: ChapterSpec,
        val basePaint: TextPaint,
        val contentWidth: Int,
        val viewWidth: Int,
        val viewportHeight: Int,
        val paragraphSpacing: Int,
        val headingSpacing: Int,
        val lineSpacingMult: Float,
        val defaultAlignment: Layout.Alignment,
        val firstLineIndentCount: Int,
        val background: Int,
        val foreground: Int,
        val startSpacerPx: Int,
        val endSpacerPx: Int,
        val titleTopInsetPx: Int,
        val density: Float,
        val underlineStyle: NovelUnderlineStyle,
        val conversionMode: NovelConversionMode,
        val pinyinEnabled: Boolean,
    )

    private var buildJob: BuildJob? = null

    /** 与排版输入一起保存的派生量（beginBuild 时算好，buildStep 复用）。 */
    private var jobBaseFontPx: Float = 0f
    private var jobMaxCssGapPx: Int = 0
    private var jobAbsorbedRanges: Set<Int> = emptySet()
    private var jobChapterHeadIndices: Set<Int> = emptySet()

    /**
     * **开始一次可中断的排版**：只做"零块"的部分（清空 + 标题块 + 起始留白），
     * 正文块留给 [buildStep] 分帧推进。
     *
     * 这样即使调用方在本帧只给它极小预算，屏幕上也已经有正确的章末/标题几何，
     * 不会出现"什么都不知道"的中间态。
     */
    fun beginBuild(
        spec: ChapterSpec,
        basePaint: TextPaint,
        contentWidth: Int,
        viewWidth: Int,
        viewportHeight: Int,
        paragraphSpacing: Int,
        headingSpacing: Int,
        lineSpacingMult: Float,
        defaultAlignment: Layout.Alignment,
        firstLineIndentCount: Int,
        background: Int,
        foreground: Int,
        startSpacerPx: Int,
        endSpacerPx: Int,
        titleTopInsetPx: Int,
        density: Float,
        underlineStyle: NovelUnderlineStyle = NovelUnderlineStyle.NONE,
        conversionMode: NovelConversionMode = NovelConversionMode.ORIGINAL,
        pinyinEnabled: Boolean = false,
    ) {
        buildJob = BuildJob(
            spec, basePaint, contentWidth, viewWidth, viewportHeight, paragraphSpacing,
            headingSpacing, lineSpacingMult, defaultAlignment, firstLineIndentCount,
            background, foreground, startSpacerPx, endSpacerPx, titleTopInsetPx, density,
            underlineStyle, conversionMode, pinyinEnabled,
        )
        segments.clear()
        images.clear()
        rules.clear()
        flow.clear()
        anchorOffsets.clear()
        buildComplete = false
        cursorBlock = 0
        cursorY = 0
        viewportHint = viewportHeight
        minScroll = 0
        maxScroll = 0
        ready = false
        // A rebuild must not inherit the previous layout's fraction position: the caller re-applies
        // the real position (deferred fraction / oldFraction / anchor) right after building.
        fractionHint = 0f
        val baseFontPx = basePaint.textSize
        // 单块 CSS 上下间距/空元素 spacer 的最大高度上限（约 12 行），防止病态样式
        // （如 margin:100em）制造整屏空白页；正常书籍的 margin/padding 远小于此值。
        val maxCssGapPx = (baseFontPx * 12f).toInt().coerceAtLeast(24)
        jobBaseFontPx = baseFontPx
        jobMaxCssGapPx = maxCssGapPx
        buildSpecBlocks = spec.blocks.size

        // ---- title block ---------------------------------------------------
        // Every chapter renders its title here, before any content. The chapter's own leading
        // heading run repeats the title (`<h3>第二十幕</h3><h1>漆黑之日</h1><h2>Dark Night</h2>` is
        // exactly how the user's EPUB marks a chapter head): that whole run is resolved into the
        // title block's three rows and *absorbed* — each block keeps its index in segments (so
        // search/landing ordinals never shift) but gets height 0, so it is never drawn twice.
        val leading = leadingHeadingRun(spec)
        val resolved = NovelChapterTitles.resolve(spec.title, leading.blocks)
        val parts = resolved.parts
        val absorbedRanges = resolved.absorbedIndices
            ?.mapNotNull { leading.blockIndices.getOrNull(it) }
            .orEmpty()
            .toSet()
        val chapterHeadIndices = leading.blockIndices.toSet()
        jobAbsorbedRanges = absorbedRanges
        jobChapterHeadIndices = chapterHeadIndices
        val titleBlock = TitleBlock()
        layoutTitleBlock(
            title = titleBlock,
            parts = parts,
            basePaint = basePaint,
            hPad = (viewWidth - contentWidth) / 2,
            contentWidth = contentWidth,
            background = background,
            foreground = foreground,
            topInsetPx = titleTopInsetPx,
            density = density,
        )
        title = titleBlock
        cursorY = titleBlock.height

        // Empty zone above the first line (text-only chapters; a chapter that opens with an image
        // keeps the image flush to the top, e.g. the merged cover page): the backward chapter-pull
        // indicator lives there instead of on top of the first line. The title block now occupies
        // the top of the document, so this zone (and its indicator) sits between the title block
        // and the first line of body text.
        if (spec.blocks.firstOrNull() is ChapterSpec.BlockSpec.Text) cursorY += startSpacerPx
    }

    /**
     * **继续排版，直到用完 [budgetNanos] 时间预算**（或整章排完）。
     *
     * 这是"滑动时文字不会迟到"的核心机制：排版工作可以被切成任意小的片，
     * 因此**没有任何一帧需要把整章 100+ 段 `StaticLayout` 一次做完**。
     *
     * @param budgetNanos 本帧允许花在排版上的纳秒数。用 `Long.MAX_VALUE` 表示"一次排完"。
     * @return true 表示整章已排完（`buildComplete`）；false 表示还有剩余块，调用方应尽快再调一次。
     */
    fun buildStep(budgetNanos: Long): Boolean {
        val job = buildJob ?: return true
        if (buildComplete) return true
        val startedAt = System.nanoTime()

        // 每排完一个块检查一次预算：单块排版 ≤ 一两毫秒，这个粒度足以把误差控制在预算附近。
        fun budgetLeft(): Boolean = budgetNanos == Long.MAX_VALUE ||
            System.nanoTime() - startedAt < budgetNanos
        val spec = job.spec
        val basePaint = job.basePaint
        val baseFontPx = jobBaseFontPx
        val maxCssGapPx = jobMaxCssGapPx
        val absorbedRanges = jobAbsorbedRanges
        val chapterHeadIndices = jobChapterHeadIndices
        val titleBlock = title ?: return true
        val startSpacerPx = job.startSpacerPx
        val endSpacerPx = job.endSpacerPx
        val paragraphSpacing = job.paragraphSpacing
        val headingSpacing = job.headingSpacing
        val lineSpacingMult = job.lineSpacingMult
        val firstLineIndentCount = job.firstLineIndentCount
        val defaultAlignment = job.defaultAlignment
        val background = job.background
        val foreground = job.foreground
        val contentWidth = job.contentWidth
        val viewWidth = job.viewWidth
        val viewportHeight = job.viewportHeight
        val conversionMode = job.conversionMode
        val pinyinEnabled = job.pinyinEnabled
        val underlineStyle = job.underlineStyle
        while (cursorBlock < spec.blocks.size) {
            if (!budgetLeft()) {
                // 预算用完：把当前几何作为"到此为止"的有效文档（可绘制、可滚动），
                // 下一帧继续。**绝不**在这里把整章排完 —— 这正是"滑动到边界才突然出现
                // 下一段文字"的根因。
                contentHeight = cursorY
                maxScroll = maxOf(0, contentHeight - viewportHint)
                ready = true
                return false
            }
            val blockIndex = cursorBlock
            val block = spec.blocks[blockIndex]
            when (block) {
                is ChapterSpec.BlockSpec.Text -> {
                    // 空元素 spacer（<p></p> / &nbsp; / spacer div）：只占垂直间距，不产生文本行。
                    if (block.blockType == BlockType.SPACE) {
                        val gap = (
                            (block.style.marginTopRatio ?: 0f) +
                                (block.style.marginBottomRatio ?: 0f) +
                                (block.style.paddingTopRatio ?: 0f) +
                                (block.style.paddingBottomRatio ?: 0f)
                            ) * baseFontPx
                        // 上限保护：病态的 margin:100em 不应制造整屏空白页。
                        val space = if (gap > 0f) {
                            gap.toInt().coerceAtMost(maxCssGapPx)
                        } else {
                            paragraphSpacing.coerceAtLeast(4)
                        }
                        flow += FlowItem.Space(space)
                        cursorY += space
                        cursorBlock++
                        continue
                    }
                    // CSS margin-top / padding-top 在块**之前**（正文前的分隔间距正确落在块上方）。
                    val topSpace = (
                        (block.style.marginTopRatio ?: 0f) + (block.style.paddingTopRatio ?: 0f)
                        ) * baseFontPx
                    val topSpacePx = topSpace.toInt().coerceAtMost(maxCssGapPx)
                    if (topSpacePx > 0) {
                        // CSS 上边距与文字语义无关（不随行距/段距变化），记为固定高度项，
                        // 让快速路径按同样顺序累加。
                        flow += FlowItem.Space(topSpacePx)
                        cursorY += topSpacePx
                    }

                    // Compose the laid-out text: list marker + first-line indent (reader global or
                    // the book's CSS text-indent) precede the raw text; link offsets shift by the
                    // prefix length so hit-testing matches the laid-out characters.
                    val marker = block.listMarker
                    // **用户设置优先于本书 CSS**（实测修复）。
                    //
                    // 旧逻辑是 `if (css != null) 用 CSS else 用全局设置`：只要书里写了
                    // `p { text-indent: 2em }`，阅读器面板上的「首行缩进」就完全失效 ——
                    // 用户看到的现象正是"首行缩进怎么调都没反应"（实测 indent 0 与 4 渲染
                    // 逐像素相同）。
                    //
                    // 缩进属于**阅读器偏好**（用户的），不属于书。因此：
                    //   · 普通值(0..4)：始终按用户设置缩进；
                    //   · -1 = "跟随本书"：才采用 CSS 的 text-indent。
                    val cssIndent = block.style.textIndentRatio
                    val indentCount = if (cssIndent != null && firstLineIndentCount < 0) {
                        cssIndent.roundToInt()
                    } else {
                        firstLineIndentCount
                    }
                    val indentSpaces = if (!block.isHeading && block.blockType != BlockType.LIST_ITEM) {
                        if (indentCount > 0) "\u3000".repeat(indentCount.coerceIn(0, 8)) else ""
                    } else {
                        ""
                    }
                    val prefix = (marker?.let { "$it  " } ?: "") + indentSpaces
                    val display = if (prefix.isEmpty()) {
                        block.text
                    } else {
                        SpannableStringBuilder().append(prefix).append(block.text)
                    }
                    val prefixLen = display.length - block.text.length
                    // assigned to the segment once it is created below

                    val seg = TextSegment(display, block.text)
                    seg.bodyStart = prefixLen
                    seg.isHeading = block.isHeading
                    seg.headingLevel = block.headingLevel
                    seg.isChapterHead = blockIndex in chapterHeadIndices
                    seg.blockType = block.blockType
                    seg.listMarker = block.listMarker
                    seg.indentLevel = block.indentLevel
                    seg.anchors = block.anchors
                    seg.links = block.links.map { TextLink(it.start + prefixLen, it.end + prefixLen, it.href) }
                    seg.indentLeftPx = (
                        block.indentLevel * baseFontPx * 1.5f +
                            (block.style.marginLeftRatio ?: 0f) * baseFontPx +
                            (block.style.paddingLeftRatio ?: 0f) * baseFontPx
                        ).toInt()

                    // Absorbed heading (see the ChapterDoc invariant): the block keeps its ordinal
                    // and its text, but occupies no vertical space — the title block already draws
                    // exactly these parts. `height = 0` keeps it out of every draw/hit-test window,
                    // and `layout = null` makes sure nothing can render it even if a window test
                    // ever admits the zero band. `docY` points at the title block's main row so a
                    // search hit on this ordinal lands on the visible title, not on empty space.
                    if (blockIndex in absorbedRanges) {
                        seg.layout = null
                        seg.paint = null
                        seg.docY = titleBlock.docY + (titleBlock.mainRowTop ?: 0)
                        seg.height = 0
                        block.anchors.forEach { anchorOffsets[it] = seg.docY }
                        segments += seg
                        // 记录在 flow 里（占位、零高度），保证快速路径的段索引与 build 完全对齐。
                        flow += FlowItem.Text(maxCssGapPx)
                        cursorBlock++
                        continue
                    }

                    // Per-block paint derived from the reader base paint: CSS/UA heading sizes,
                    // weight, italics, family and (contrast-gated) color on top of the reader's
                    // global font size / theme.
                    val segPaint = TextPaint(basePaint)
                    val ratio = (block.style.fontSizeRatio ?: 1f).coerceIn(0.5f, 2.5f)
                    segPaint.textSize = baseFontPx * ratio
                    val bold = block.style.bold
                    val italic = block.style.italic
                    val styleMask = when {
                        bold == true && italic == true -> Typeface.BOLD_ITALIC
                        bold == true -> Typeface.BOLD
                        italic == true -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                    val baseFace = basePaint.typeface ?: Typeface.DEFAULT
                    segPaint.typeface = when (block.style.fontFamily) {
                        "serif" -> Typeface.create(Typeface.SERIF, styleMask)
                        "monospace" -> Typeface.create(Typeface.MONOSPACE, styleMask)
                        "sans-serif" -> Typeface.create(Typeface.SANS_SERIF, styleMask)
                        else -> Typeface.create(baseFace, styleMask)
                    }
                    seg.cssColorArgb = block.style.colorArgb
                    segPaint.color = readableColor(block.style.colorArgb, background, foreground)
                    seg.paint = segPaint

                    // Display-only transformations happen after the block's paint exists (pinyin
                    // scales with this block's real font size) and before StaticLayout is built.
                    // rawText stays the ORIGINAL parser text for search/selection semantics.
                    val decorated = NovelTextDecorator.decorate(
                        display = display,
                        prefixLen = prefixLen,
                        mode = conversionMode,
                        pinyinEnabled = pinyinEnabled,
                        pinyinSizePx = segPaint.textSize * PinyinSizeRatio,
                    )
                    seg.text = decorated.text
                    seg.pinyin = decorated.pinyin
                    seg.pinyinSizePx = decorated.pinyinSizePx
                    seg.pinyinLineExtraPx = decorated.pinyinLineExtraPx
                    seg.underlineStyle = underlineStyle

                    val layoutWidth = (contentWidth - seg.indentLeftPx).coerceAtLeast(1)
                    val segAlignment = when (block.style.textAlign) {
                        "center" -> Layout.Alignment.ALIGN_CENTER
                        "right" -> Layout.Alignment.ALIGN_OPPOSITE
                        else -> defaultAlignment
                    }
                    // **自然断行缓存**：layout 一律用 setLineSpacing(0f, 1f) 建 —— 行距（无论来自
                    // 用户设置还是本书 CSS）都**不进** StaticLayout。
                    //
                    // 关键事实：`StaticLayout` 的 lineSpacing 只改变行高，**不改变断行**（每行放几个字
                    // 由 Paint 度量与宽度决定，与行高无关）。所以这份测量结果在行距变化时可以完整
                    // 复用，调整行距只需按倍数换算几何（见 NaturalLineGeometry），
                    // 一次文字测量都不用重做 —— 这就是「行距近乎实时」的来源。
                    //
                    // 本书 CSS 的 line-height 是"这本书的排版语义"，同样只是一个倍数；它和用户
                    // 行距相乘后一并作用于几何，因此**不需要**分别进 StaticLayout（那样会重复放大）。
                    val naturalLayout = StaticLayout.Builder
                        .obtain(seg.text, 0, seg.text.length, segPaint, layoutWidth)
                        .setLineSpacing(0f, 1f)
                        .setAlignment(segAlignment)
                        .setIncludePad(false)
                        .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                        .build()
                    val naturalGeo = NaturalLineGeometry(naturalLayout, naturalLayout.lineCount)
                    seg.natural = naturalGeo
                    seg.layout = null
                    // 用户行距 × 本书 CSS 行高：两者都只是"行高倍数"，合成一个 mult。
                    seg.cssLineHeightRatio = block.style.lineHeightRatio ?: 1f
                    val effectiveMult = lineSpacingMult * seg.cssLineHeightRatio
                    seg.lineSpacingMult = effectiveMult
                    seg.height = scaledLineHeight(
                        naturalGeo.naturalHeight,
                        effectiveMult,
                        seg.pinyinLineExtraPx,
                        naturalGeo.lineCount,
                    )
                    // 记录断行几何：后台渐进重排（字号变化）时需要据此精确重算本段高度，
                    // 避免"整章一次性重排"。
                    seg.maxCssGapPx = maxCssGapPx
                    seg.docY = cursorY
                    block.anchors.forEach { anchorOffsets[it] = cursorY }
                    segments += seg
                    cursorY += seg.height
                    // 块下间距。**标题**用标题间距；**正文段落**取「阅读器全局段距」与「本书 CSS
                    // 声明的外边距」中更大的一个 —— 这一点是踩过的坑：很多书的样式表写着
                    // `.main-text p { margin: 0; padding: 0 }` 只为「段间不留额外空白」，
                    // 旧实现把这条声明当成「段距 = 0」直接覆盖掉阅读器的段落间距，
                    // 于是正文段落贴在一起（段间视觉间隔甚至小于行距），用户侧表现就是
                    // 「段落粘连、分不清段落」。CSS 只应**增大**间距，不应抹掉阅读器的设置。
                    val cssBottom = if (block.style.marginBottomRatio != null ||
                        block.style.paddingBottomRatio != null
                    ) {
                        (
                            (block.style.marginBottomRatio ?: 0f) + (block.style.paddingBottomRatio ?: 0f)
                            ) * baseFontPx
                    } else {
                        null
                    }
                    val bottomSpace = when {
                        block.isHeading -> headingSpacing.toFloat()
                        cssBottom != null -> maxOf(cssBottom, paragraphSpacing.toFloat())
                        else -> paragraphSpacing.toFloat()
                    }
                    // 记录本条规则的来源，让「只重算几何」的快速路径（relayoutVertically）
                    // 与这里逐字一致，不可能算出不同的段间距。
                    seg.bottomGapKind = when {
                        block.isHeading -> TextSegment.BottomGap.Heading
                        cssBottom != null -> TextSegment.BottomGap.Css
                        else -> TextSegment.BottomGap.Paragraph
                    }
                    seg.cssBottomGapPx = cssBottom ?: 0f
                    // 记录块顺序：快速路径据此按同一顺序累加，段索引与 build 严格对齐。
                    flow += FlowItem.Text(maxCssGapPx)
                    cursorY += bottomSpace.toInt().coerceAtMost(maxCssGapPx)
                }
                is ChapterSpec.BlockSpec.Image -> {
                    val img = ImageBlock(block.bitmap, block.intrinsicW, block.intrinsicH)
                    // Images span the full view width edge-to-edge (manga-strip style); text keeps
                    // its horizontal padding.
                    img.width = viewWidth
                    img.height = if (block.intrinsicW > 0 && block.intrinsicH > 0) {
                        (viewWidth.toLong() * block.intrinsicH / block.intrinsicW).toInt().coerceAtLeast(1)
                    } else {
                        (viewWidth * 3 / 4).coerceAtLeast(1)
                    }
                    img.docY = cursorY
                    images += img
                    flow += FlowItem.Image(images.size - 1)
                    cursorY += img.height
                }
                is ChapterSpec.BlockSpec.Hr -> {
                    val rule = HrBlock()
                    cursorY += paragraphSpacing.coerceAtLeast(6)
                    rule.docY = cursorY
                    rule.height = 1
                    rules += rule
                    flow += FlowItem.Rule(rules.size - 1)
                    cursorY += rule.height + paragraphSpacing.coerceAtLeast(6)
                }
            }
            cursorBlock++
        }
        // 全部块排完：补章末留白并标 ready。
        if (spec.blocks.isNotEmpty()) cursorY += endSpacerPx
        contentHeight = cursorY
        maxScroll = maxOf(0, contentHeight - viewportHint)
        ready = true
        buildComplete = true
        return true
    }

    /**
     * 把自然高度按行距倍数换算成实际高度。
     *
     * 换算口径统一在 [LineGeometry]（纯函数、有 JVM 单测），这里只做转发，避免"绘制用一套、
     * 布局用另一套"导致文字错位。
     */
    private fun scaledLineHeight(
        naturalHeight: Int,
        mult: Float,
        extraPerLine: Float = 0f,
        lineCount: Int = 0,
    ): Int = LineGeometry.scaledHeight(naturalHeight, mult, extraPerLine, lineCount)

    /**
     * **只重算垂直几何，不重新测量任何文字。**
     *
     * 这是「行距 / 段落间距近乎实时」的核心：两者都不改变断行，所以每段的 `natural` 断行缓存
     * 依然有效，只需用新参数把各段的 `docY` / `height` 与段间空白重算一遍——纯算术，一章
     * 两百段也只是微秒级，可以每帧都做。
     *
     * 只对**纯行距/段距变化**生效；字号、字宽、字体、对齐、字间距这些影响断行的参数必须走
     * [build]（判定见 [TypographyChangeKind.classify]）。
     *
     * @return true 表示成功按新参数重算；false 表示缓存不可用，调用方必须 [build]。
     */
    fun relayoutVertically(
        paragraphSpacing: Int,
        headingSpacing: Int,
        lineSpacingMult: Float,
        startSpacerPx: Int,
        endSpacerPx: Int,
        /** 首块是否为文字（决定是否加起始留白，与 build 的判断逐字一致）。 */
        firstBlockIsText: Boolean,
        /** 章内是否有任何内容块（决定是否加末尾留白，与 build 判断一致）。 */
        hasBlocks: Boolean,
    ): Boolean {
        if (!ready) return false
        val t = title ?: return false
        if (flow.isEmpty()) return false
        var y = t.height
        if (firstBlockIsText) y += startSpacerPx

        // **按 build 时的原始块顺序重放垂直布局**：文字段与图片/分隔线是交错的，只遍历
        // segments 会把图片高度漏掉（整章会变矮、滚动位置漂移）。flow 记录了当时的顺序。
        var textIndex = 0
        for (item in flow) {
            when (item) {
                is FlowItem.Text -> {
                    val seg = segments.getOrNull(textIndex) ?: return false
                    textIndex++
                    if (seg.natural == null) {
                        // 被标题块吸收的段：不占垂直空间，docY 指向标题主行（与 build 一致）。
                        continue
                    }
                    // 与 build 相同：用户行距 × 本书 CSS 行高。
                    val effectiveMult = lineSpacingMult * seg.cssLineHeightRatio
                    seg.lineSpacingMult = effectiveMult
                    seg.height = scaledLineHeight(
                        seg.natural!!.naturalHeight,
                        effectiveMult,
                        seg.pinyinLineExtraPx,
                        seg.natural!!.lineCount,
                    )
                    seg.docY = y
                    y += seg.height
                    // 底部空白：与 build 完全同源（bottomGapFor），并同样按 maxCssGapPx 截断。
                    val gap = seg.bottomGapFor(paragraphSpacing, headingSpacing)
                    y += gap.coerceAtMost(item.maxGap)
                }
                is FlowItem.Image -> {
                    val img = images.getOrNull(item.index) ?: return false
                    img.docY = y
                    y += img.height
                }
                is FlowItem.Rule -> {
                    val rule = rules.getOrNull(item.index) ?: return false
                    // 与 build 一致：分隔线上下各留 paragraphSpacing（下限 6）。
                    y += paragraphSpacing.coerceAtLeast(6)
                    rule.docY = y
                    y += rule.height + paragraphSpacing.coerceAtLeast(6)
                }
                is FlowItem.Space -> y += item.height
            }
        }
        if (hasBlocks) y += endSpacerPx
        contentHeight = y
        maxScroll = maxOf(0, contentHeight - viewportHint)
        // 重新对齐 anchor：它们指向段顶（被吸收的段指向标题主行，build 里已写好，不动）。
        for (seg in segments) {
            if (seg.natural == null) continue
            seg.anchors.forEach { anchorOffsets[it] = seg.docY }
        }
        return true
    }

    // ---- 标题块 --------------------------------------------------------------

    /**
     * The chapter's opening title run: the blocks that may be repeating the chapter title.
     *
     * Collected from the very first content block, stopping at the first block that cannot be part
     * of it:
     * - EPUB chapters mark their head with `<h1>`..`<h6>` headings — those are collected wherever
     *   they are, because the markup itself vouches for them;
     * - TXT chapters have no such markup and open with a plain paragraph that repeats the parsed
     *   title verbatim (`第一章 元老 Old Head`). Only that **first** block is offered, and only its
     *   exact text match is used (see `NovelChapterTitles.resolve`), so no body text is at risk.
     *
     * [blockIndices] maps each collected entry back to its index in [ChapterSpec.blocks], which is
     * what the absorption step needs: an absorbed block MUST keep its ordinal, because the
     * full-text search subsystem addresses paragraphs by that index.
     */
    private class LeadingRun(
        val blocks: List<NovelChapterTitles.LeadingBlock>,
        val blockIndices: List<Int>,
    )

    private fun leadingHeadingRun(spec: ChapterSpec): LeadingRun {
        val blocks = mutableListOf<NovelChapterTitles.LeadingBlock>()
        val indices = mutableListOf<Int>()
        for ((index, block) in spec.blocks.withIndex()) {
            val text = block as? ChapterSpec.BlockSpec.Text ?: break
            if (text.blockType == BlockType.SPACE || text.blockType == BlockType.HR) break
            // The chapter's first block may be a plain paragraph (TXT); any later block must be an
            // actual heading to stay part of the run.
            if (!text.isHeading && blocks.isNotEmpty()) break
            blocks += NovelChapterTitles.LeadingBlock(text.text.toString().trim(), text.isHeading)
            indices += index
            // A chapter head is at most marker + title + subtitle; never scan the whole chapter.
            if (blocks.size >= MAX_LEADING_HEADINGS) break
        }
        return LeadingRun(blocks, indices)
    }

    /**
     * Lays out [parts] as a centred title block starting at document Y 0 (the block is always the
     * first thing in the chapter, so its [TitleBlock.docY] is 0).
     *
     * Metric derivation (all from the body font size F, so the block scales with 字号):
     *
     * | element  | size    | weight | colour          | letterSpacing | vertical gap above           |
     * |----------|---------|--------|-----------------|---------------|------------------------------|
     * | kicker   | 1.10 F  | normal | fg @ 0.72 alpha | 0.18 em       | 1.60 F (block top)           |
     * | rule 1   | 1dp     | —      | blend(bg,fg,.26)| —            | 0.75 F after kicker          |
     * | main     | 1.60 F  | bold   | fg (full)       | —             | 1.00 F after rule            |
     * | rule 2   | 1dp     | —      | blend(bg,fg,.26)| —            | 0.85 F after main            |
     * | subtitle | 1.00 F  | normal | fg @ 0.58 alpha | 0.22 em       | 0.85 F after rule            |
     * | rule 3   | 1dp     | —      | blend(bg,fg,.26)| —            | 0.60 F after subtitle        |
     * | body     | F       | —      | fg              | —             | 1.60 F after the closing rule|
     *
     * Rules span exactly the body text column (`hPad .. width - hPad`, i.e. the same `contentWidth`
     * the body paragraphs are laid out in) and every row is centred on the same column axis as the
     * body text, which is what makes the block read as one system with the prose below it.
     *
     * When there is no subtitle the closing rule still follows [parts] `.main` (with the 1.60 F gap
     * into the body), so the area always reads as a closed system rather than an unfinished header.
     *
     * [topInsetPx] is the **minimum** band above the first row: the block takes whichever is larger,
     * the design gap ([TITLE_START_GAP_EM]) or the space the chapter-pull indicator needs (see
     * [ChapterPullIndicatorGeometry.titleTopInsetPx]). The title block therefore grows with the
     * reader's font size and with the indicator's real extent instead of relying on one fixed
     * offset that happened to look right in one screenshot — which is exactly what used to make the
     * "上一章 · …" pill cover the kicker row.
     */
    private fun layoutTitleBlock(
        title: TitleBlock,
        parts: NovelTitleParts,
        basePaint: TextPaint,
        hPad: Int,
        contentWidth: Int,
        background: Int,
        foreground: Int,
        topInsetPx: Int,
        density: Float,
    ) {
        title.parts = parts
        title.docY = 0
        // Design gap (proportional to the body font) vs. the band the pull indicator actually
        // occupies. The larger wins; nothing is ever clipped, shrunk or hidden.
        val designTopGapPx = (basePaint.textSize * TITLE_START_GAP_EM).roundToInt()
        var y = maxOf(designTopGapPx, topInsetPx)

        // Hairlines removed by user request: no rule geometry is derived any more, and `title.rules`
        // stays empty for every chapter. The drawing loop still handles an empty list, so no other
        // code needed to change.

        fun addRow(
            text: String,
            sizeEm: Float,
            bold: Boolean,
            colorArgB: Int,
            letterSpacingEm: Float,
            fitToOneLine: Boolean = false,
        ) {
            val paint = TextPaint(basePaint)
            paint.textSize = basePaint.textSize * sizeEm
            paint.typeface =
                Typeface.create(basePaint.typeface ?: Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            paint.color = colorArgB
            paint.letterSpacing = letterSpacingEm
            if (fitToOneLine) {
                // Shrink to fit instead of wrapping. A transliteration subtitle that breaks into a
                // two-line orphan (`Bai Di` / `Cheng`) reads as a broken header, and the reference
                // never does it; the floor keeps it legible rather than microscopic.
                val limit = contentWidth.coerceAtLeast(1).toFloat()
                var guard = 0
                while (paint.measureText(text) > limit && paint.textSize > basePaint.textSize * TITLE_MIN_SHRINK_EM &&
                    guard++ < 32
                ) {
                    paint.textSize *= 0.96f
                }
            }
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, contentWidth.coerceAtLeast(1))
                .setLineSpacing(0f, 1f)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
            val row = TitleBlock.Row()
            row.paint = paint
            row.layout = layout
            row.docY = y
            row.height = layout.height
            row.columnLeft = hPad.toFloat()
            row.columnWidth = contentWidth
            title.rows += row
            if (text == parts.main && title.mainRowTop == null) title.mainRowTop = y
            y += layout.height
        }

        val kicker = parts.kicker
        if (kicker != null) {
            addRow(
                kicker,
                TITLE_KICKER_SIZE_EM,
                bold = false,
                alphaColor(foreground, TITLE_KICKER_ALPHA),
                TITLE_KICKER_TRACKING_EM,
            )
            y += (basePaint.textSize * TITLE_KICKER_TO_MAIN_GAP_EM).roundToInt()
        }
        val hasSubtitle = !parts.subtitle.isNullOrBlank()
        if (parts.main.isNotBlank()) {
            addRow(parts.main, TITLE_MAIN_SIZE_EM, bold = true, foreground, 0f)
            // No rules any more: the gap to whatever follows carries the separation. A title with a
            // subtitle keeps a tighter gap to it; a subtitle-less title opens straight into the body
            // with a slightly LARGER gap, so it still reads as a finished block rather than a header
            // that is missing something.
            y += (basePaint.textSize * if (hasSubtitle) TITLE_MAIN_TO_SUBTITLE_GAP_EM else TITLE_MAIN_TO_BODY_GAP_EM)
                .roundToInt()
        }
        val subtitle = parts.subtitle
        if (subtitle != null) {
            addRow(
                subtitle,
                TITLE_SUBTITLE_SIZE_EM,
                bold = false,
                alphaColor(foreground, TITLE_SUBTITLE_ALPHA),
                TITLE_SUBTITLE_TRACKING_EM,
                fitToOneLine = true,
            )
            y += (basePaint.textSize * TITLE_SUBTITLE_TO_BODY_GAP_EM).roundToInt()
        }
        title.height = y
    }

    /** [color]'s RGB at [alpha] (0..1), preserving the source colour, for title-block text. */
    private fun alphaColor(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0x00FFFFFF)
    }

    /**
     * Resolves the book CSS color against the theme: applied only when it stays readable on the
     * current page background (relative-luminance contrast >= 2.0), so a dark/colored chapter
     * style never renders invisible text on the user's chosen reading theme.
     */
    private fun readableColor(cssColor: Int?, background: Int, foreground: Int): Int {
        if (cssColor == null) return foreground
        val l1 = luminance(cssColor)
        val l2 = luminance(background)
        val contrast = (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
        return if (contrast >= 2.0f) cssColor else foreground
    }

    private fun luminance(argb: Int): Float {
        fun lin(c: Int): Float {
            val s = c / 255f
            return if (s <= 0.03928f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
        }
        return 0.2126f * lin(Color.red(argb)) + 0.7152f * lin(Color.green(argb)) + 0.0722f * lin(Color.blue(argb))
    }

    /**
     * 用新的主题色刷新本 doc 内**所有已排好的段**的绘制颜色，不重建任何 `StaticLayout`。
     *
     * 颜色变化（切换阅读主题 / 自定义前景背景）只影响绘制，不影响断行与行高 —— 不需要重新
     * 测量文字。旧实现把 background/foreground 放进 `layoutTokenFor` 指纹，于是换一次主题
     * 就等于三章全量重建；现在只做纯算术重着色（每段一次 `luminance`）。
     *
     * @return 是否有任何颜色真的变了。
     */
    fun recolor(background: Int, foreground: Int): Boolean {
        var changed = false
        for (seg in segments) {
            val p = seg.paint ?: continue
            val wanted = readableColor(seg.cssColorArgb, background, foreground)
            if (p.color != wanted) {
                p.color = wanted
                changed = true
            }
        }
        title?.let { t ->
            for (row in t.rows) {
                val p = row.paint ?: continue
                if (p.color != foreground) {
                    p.color = foreground
                    changed = true
                }
            }
        }
        return changed
    }

    /**
     * 下划线只影响绘制，不参与断行或行高。切换样式时直接更新已经排好的正文段，
     * 下一次 `invalidate()` 即生效；不重建 StaticLayout、不清选择、不动滚动位置。
     * 标题行不参与正文下划线，保持原样。
     */
    fun updateUnderlineStyle(style: NovelUnderlineStyle): Boolean {
        var changed = false
        for (seg in segments) {
            if (seg.underlineStyle != style) {
                seg.underlineStyle = style
                changed = true
            }
        }
        return changed
    }

    /**
     * Scroll offset for a within-content fraction (0..1); transitions excluded.
     *
     * A chapter that fits entirely on screen has no scroll range, so the fraction cannot be
     * recovered from the offset alone. The request is remembered in [fractionHint] so
     * [fractionAt] can still report it (see that function).
     */
    fun offsetForFraction(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        fractionHint = f
        val scrollable = maxOf(0, contentHeight - viewportHint)
        return if (scrollable > 0) {
            minScroll + (f * scrollable).roundToInt()
        } else {
            minScroll
        }
    }

    /**
     * Within-content fraction at [offset].
     *
     * When the chapter fits on one screen there is nothing to scroll, so the position is the last
     * requested fraction (see [offsetForFraction]) rather than a hard 0: the whole chapter is on
     * screen, which for a *deliberate* 100% jump means "you have seen all of it". Without this,
     * `offsetForFraction(1f)` on a short last chapter came back as 0 and overall progress could
     * never reach 100%.
     */
    fun fractionAt(offset: Int): Float {
        val scrollable = maxOf(0, contentHeight - viewportHint)
        if (scrollable <= 0) return fractionHint
        val clamped = (offset - minScroll).coerceIn(0, scrollable)
        return (clamped.toFloat() / scrollable).coerceIn(0f, 1f)
    }

    /** Document Y of the block containing anchor [id], or null when the anchor is missing. */
    fun anchorOffset(id: String): Int? = anchorOffsets[id]
}

/**
 * Self-drawn continuous reader view.
 *
 * - Each chapter becomes a [ChapterDoc] (text segments + full-width image blocks in one
 *   document-Y space). No transition band between chapters: crossing a boundary is a hard cut
 *   (user preference, 0.20.4.15).
 * - Documents for the current and both adjacent chapters are pre-built from the adjacent
 *   [ChapterSpec]s, so crossing a boundary swaps instantly (same frame, no decode/IO wait);
 *   if a neighbor document is not ready (fast fling / preload lag), [onChapterRequested] asks
 *   the ViewModel to load that chapter and land at its start/end.
 * - A chapter switch fires exactly once per gesture (never per MOVE event).
 * - Every frame draws only the visible region: per text segment only its visible line range;
 *   per image only the intersecting band. Scrolling only mutates [scrollOffset].
 *
 * Vertical chapter-pull gesture (see [ChapterGestureController]): once the document is scrolled to
 * a chapter boundary, continuing to drag in the reading direction no longer hard-cuts to the
 * neighbour. Instead the boundary resists with a progressive rubber-band, a threshold indicator
 * appears in the seam between the two chapters, the already-laid-out neighbour document is dragged
 * in continuously, and releasing past the threshold (or with a fast flick) plays a spatial chapter
 * transition; releasing below it springs back. At the first/last chapter the boundary only bounces.
 */

/**
 * Maps a scaled Y offset back to a line without assuming a uniform line height. Pinyin adds a
 * per-line band above glyphs, so the old `offset / mult` inverse is no longer valid when pinyin
 * is on. Binary search is O(log lines) and is shared by drawing, anchors, hit-testing and links.
 */
private fun lineAtScaledOffset(
    layout: Layout,
    mult: Float,
    extraPerLine: Float,
    scaledOffset: Float,
): Int {
    val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
    var low = 0
    var high = lastLine
    while (low < high) {
        val mid = (low + high + 1) ushr 1
        val top = LineGeometry.scaledLineTop(
            layout.getLineTop(mid),
            mult,
            extraPerLine,
            mid,
        )
        if (top <= scaledOffset) low = mid else high = mid - 1
    }
    return low.coerceIn(0, lastLine)
}

class NovelPagedView(
    context: Context,
    private val onPositionChange: (index: Int, fraction: Float) -> Unit,
    private val onToggleControls: () -> Unit,
    private val onChapterRequested: (index: Int, forward: Boolean) -> Unit,
    private val onLinkClick: (href: String) -> Unit = {},
    private val gestureConfig: ChapterGestureConfig = ChapterGestureConfig(),
) : View(context) {

    private var currentSpec: ChapterSpec? = null
    private var prevSpec: ChapterSpec? = null
    private var nextSpec: ChapterSpec? = null

    private var underlineStyle: NovelUnderlineStyle = NovelUnderlineStyle.NONE
    private var conversionMode: NovelConversionMode = NovelConversionMode.ORIGINAL
    private var pinyinEnabled: Boolean = false

    private val docs = mutableMapOf<Int, ChapterDoc>()

    /**
     * 章节索引集合：**已知有文档但需要按当前排版参数重建**的章节。
     *
     * 注意（审计 R18 结论）：当前实现里参数变化时 `setContent` 会对三章都调用 `startDocLayout`
     * （分帧推进），并用 `layoutTokenFor` 指纹判定是否需要重排，所以本集合**目前不会被填充**；
     * `docFor` 仍然检查它，是为了在将来恢复"只重建当前章、邻章延后"的策略时不必改调用方。
     * 真正保证"永远不画旧排版"的是 [layoutTokenFor] 指纹（见 `setContent`）。
     */
    private val staleDocs = mutableSetOf<Int>()

    private var activeIndex: Int = -1
    private val chapterScrolls = mutableMapOf<Int, Int>()

    /**
     * Position request received while the view was still unmeasured (see the size guard in
     * [setContent]). Consumed exactly once by [onSizeChanged]; `null` means "no explicit request".
     */
    private var deferredInitialFraction: Float? = null
    private var deferredInitialAnchor: String? = null

    /**
     * Search landing request received while unmeasured (same lifecycle as
     * [deferredInitialFraction]): consumed exactly once by [onSizeChanged].
     */
    private var deferredInitialLanding: SegmentLanding? = null

    /**
     * 「排版参数变化 → 屏幕外重排当前章 → 排完换入并还原位置」的待办（P1-1）。
     *
     * 为什么不能原地重排：`startDocLayout` 会 `beginBuild` 清空 `segments`，而
     * `restoreReadingAnchor` 紧接着就要用 `segments[anchor.segmentIndex]` 定位 —— 半成品里
     * 那个段通常还没排到，于是退化成用半成品 `contentHeight` 换算的 `offsetForFraction`，
     * 落点既不是原来那一行也不是原来的比例。屏幕外重排让"换入"和"还原"同时发生，
     * 屏幕上始终保持一份**完整**文档（不闪白、不跳动）。
     */
    private val pendingRelayout = PendingRelayout()

    /** 屏幕外正在重排的当前章文档：换入前绝不绘制，也不参与滚动/手势计算。 */
    private var stagingDoc: ChapterDoc? = null

    /**
     * 待还原的阅读位置（**只消费一次**）。
     *
     * 参数变化时从**完整**的旧文档上捕获，等新文档排完（`buildComplete`）再消费；
     * 中途再次变化/换章则整体丢弃，绝不把过期锚点套到新几何上。
     */
    private var pendingPositionRestore: PendingPositionRestore? = null

    private class PendingPositionRestore(
        val chapterIndex: Int,
        val anchor: ReadingAnchor?,
        val oldFraction: Float,
    )


    /** 用户纹理背景主题（[NovelReaderTheme.TEXTURE]）；独占背景绘制。 */
    private var themeBackdrop: Boolean = false

    private var background: Int = 0xFF000000.toInt()
    private var foreground: Int = 0xFFFFFFFF.toInt()
    private var hPad: Int = 0
    private var topPad: Int = 0
    private var bottomPad: Int = 0
    private var lineSpacingMult: Float = 1f
    private var paragraphSpacingPx: Int = 0

    /** Letter spacing in em; applied to [paint] so layout and drawing agree. */
    private var letterSpacingEm: Float = 0f

    /**
     * 两端对齐开关：绘制时把**除了段落最后一行之外**的行拉伸到满列宽。
     *
     * Android 的 `Layout.Alignment` 没有两端对齐选项，所以它必须由绘制端实现。
     * 只拉伸行内**字间距**（不缩放字形），这样文字形状不变形，只是行尾被推到列右边界。
     */
    private var justifyText: Boolean = false
    private var alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    private var firstLineIndentCount: Int = 0
    private var lastTextSize: Float = 0f
    private var lastTypeface: Typeface? = null

    /**
     * **物理安全下限**：当前字体/字号下"相邻行不重叠"的最小行距倍数。
     *
     * 逻辑刻度已经把最紧的一端限制在 0.86×，但不同字体的墨迹占行框比例并不相同
     * （实测本机默认字体：行框 80px、代表字墨迹 64px，比例 0.80；衬线/等宽字体各不相同）。
     * 所以绘制前再按真实度量夹一次，保证"任何允许的逻辑值 + 任何字体"都不会重叠。
     *
     * 只在字号/字体真正变化时重算（缓存），不进入每帧路径。
     */
    private var safeLineSpacingFloor: Float = 1f
    private var safeFloorKey: Pair<Float, Typeface?>? = null

    /** 正文自然行框高度（px，行距倍数 = 1），由 [refreshSafeLineSpacingFloor] 的真实排版探针给出。 */
    private var naturalBodyLineBoxPx: Float = 0f

    /** 按 [paint] 的真实度量算出安全下限（带缓存）。 */
    private fun refreshSafeLineSpacingFloor() {
        val key = paint.textSize to paint.typeface
        if (key == safeFloorKey) return
        safeFloorKey = key
        // 行框高：用真实 StaticLayout 量（26sp 下 80px），比 ascent/descent 之和更接近实际行高。
        val probe = StaticLayout.Builder
            .obtain("汉字国永", 0, 4, paint, 800)
            .setLineSpacing(0f, 1f)
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        val lineBox = probe.getLineTop(1).toFloat()
        naturalBodyLineBoxPx = lineBox
        // 墨迹高：取一组"上下都伸得最远"的汉字（含下沉的竖钩与上伸的撇）实测边界盒。
        val bounds = Rect()
        paint.getTextBounds("国永夏簿", 0, 4, bounds)
        safeLineSpacingFloor = NovelTypography.minSafeLineSpacingMultiplier(
            lineBoxHeightPx = lineBox,
            inkHeightPx = bounds.height().toFloat(),
        )
    }

    /** 把用户行距倍数夹到物理安全下限之上（**只夹下限**，上限交给逻辑刻度）。 */
    private fun safeLineSpacingMultiplier(requested: Float): Float {
        refreshSafeLineSpacingFloor()
        return if (requested.isNaN() || requested <= 0f) 1f else requested.coerceAtLeast(safeLineSpacingFloor)
    }

    /**
     * 真正参与几何的行距倍数 = 逻辑刻度给出的倍数，再按本机字体度量夹住安全下限。
     *
     * 所有排版/绘制路径都必须用它 —— 这样"逻辑值 -3"在任何字体下都不会让相邻行重叠。
     * 字段 [lineSpacingMult] 保留**用户请求的原始倍数**，只用于变化检测。
     */
    private val effectiveLineSpacingMult: Float
        get() = safeLineSpacingMultiplier(lineSpacingMult)

    private var contentId: Int = -1

    // --- gestures -----------------------------------------------------------

    private var lastY: Float = 0f
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingMinVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
    private val flingMaxVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private var velocityTracker: VelocityTracker? = null
    private var flingActive = false

    /**
     * Platform inertia integrator (`android.widget.OverScroller`, the same physics ScrollView and
     * RecyclerView use). Time-based, frame-rate independent, with a continuous decay curve; it is
     * also given the chapter's scroll range so the coast stops exactly at the boundary.
     */
    private val scroller = OverScroller(context)

    /** One chapter per gesture: cleared on ACTION_DOWN, set when an edge switch fires. */
    private var edgeConsumedInGesture = false

    /**
     * Largest raw pull (px) a single touch event may contribute towards arming the chapter-pull.
     *
     * A fast swipe can push past the chapter boundary by more than the arm threshold in one MOVE
     * event (finger travels hundreds of px between frames). Seeding the pull with the full leftover
     * — or letting a few fast MOVE events accumulate the whole distance — would start the pull
     * already ARMED, so releasing the quick swipe switches chapters without the user deliberately
     * pulling the indicator to the threshold ("快速滑动直接跳过页面"). Capping both the seed and
     * each per-event drag step means arming requires a *sustained* drag past the boundary: a flick
     * springs back, a deliberate pull fills the ring and switches. Fast swipes still scroll fast
     * within the chapter (the fling is preserved); only unintended chapter jumps are prevented.
     */
    private fun maxPullStepPx(): Float =
        viewportHeight() * gestureConfig.triggerThresholdFraction * 0.25f

    // --- vertical chapter-pull gesture --------------------------------------

    private val gesture = ChapterGestureController(gestureConfig)

    /** Chapter being pulled in while [gesture] is active (documents live in [docs]). */
    private var gestureTargetIndex = -1
    private var gestureTargetSnapshot: ChapterDoc? = null
    private var gestureTargetTitle: String? = null
    private var gestureFrameNanos = 0L

    /** Theme accent for the threshold indicator; defaults to the reader foreground colour. */
    private var accentColor: Int = 0xFFFFFFFF.toInt()
    private var nextLabelPrefix: String = ""
    private var prevLabelPrefix: String = ""

    /**
     * 点击两侧翻页：开启时点击屏幕左/右区域翻上一页/下一页（保持原有行为）；
     * 关闭时点击两侧不再翻页，任意位置点击都只切换控制栏。
     */
    private var tapPageTurn: Boolean = true

    /** ACTION_DOWN 时刻（毫秒），用于把长按排除在点击翻页之外。 */
    private var downTimeMs: Long = 0L

    /** 长按判定阈值（毫秒），来自系统 ViewConfiguration（静态 getLongPressTimeout）。 */
    private var longPressTimeoutMs: Int = ViewConfiguration.getLongPressTimeout()

    /**
     * 边界确认震动去重：一次滑动（一次边界确认）只震一次；拉回阈值以下或新的触摸后允许再次触发。
     */
    private var pullHapticFired = false

    private val paint = TextPaint().apply { isAntiAlias = true }
    private val pinyinPaint = TextPaint().apply {
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
    }
    private val underlinePaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val imagePaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }
    private val transitionPaint = Paint()

    // --- 文本选择与复制（0.0.2 需求 5）----------------------------------------

    /**
     * 当前选择（null = 没有选择）。坐标是「段索引 + 显示文本字符偏移」，
     * 见 [NovelSelection]。重排/横竖屏变化后仍指向同一批文字，绘制时按新几何重算矩形。
     */
    private var selection: NovelSelection? = null

    /**
     * 选择手柄的按下状态。拖动手柄时禁止滚动/翻页/切章，直到抬手。
     *
     * 这是「不要让单击、长按、拖动、再次点击之间产生操作冲突」的核心闸门：
     * 手柄的拖动**不是**阅读滚动，必须与滚动彻底分开处理。
     */
    private var draggingHandle: NovelSelectionHandle? = null

    /**
     * 按下手柄时手指相对「文字行底锚点」的偏移（px）。
     *
     * 手柄的圆形握点并不在文字行底上：起点手柄在行底上方、终点手柄在行底下方。
     * 拖动时必须先减掉这个抓取偏移，回到与左右手柄完全一致的行底锚点，再映射到文本行；
     * 否则右手柄向下的那一段偏移会被 [hitTestText] 当成「下一行」，这正是旧版右手柄
     * 一跳就选中下一行的根因。左右手柄共用同一套锚点/行内探针，行为因此对称。
     */
    private var dragGrabOffsetX: Float = 0f
    private var dragGrabOffsetY: Float = 0f

    /** 长按已触发选择后，同一次触摸里后续的 MOVE 不能再被解释成滚动。 */
    private var longPressConsumed = false

    /**
     * 已有选区时，ACTION_DOWN 落在实际正文文字上：抬手若仍是一次没有移动的轻点，
     * 就把选区切换到**点击位置**对应的完整句子。它只改选区，绝不调用复制回调。
     * 每次 ACTION_DOWN 先复位。
     */
    private var pendingSentenceSelection = false

    /**
     * 本次触摸只用于停止惯性/收起旧选区，不得在 ACTION_UP 继续解释成翻页或控制栏点击。
     * 每次 ACTION_DOWN 复位。
     */
    private var suppressTapForTouch = false

    /** 本次 ACTION_DOWN 是否已判定为长按（用于 ACTION_UP 时区分"点击"与"长按结束"）。 */
    private var longPressFired = false

    /** 长按/拖动的识别用 Runnable（超时即进入选择模式）。 */
    private var selectionLongPressRunnable: Runnable? = null

    /** 选择高亮色（正文前景色低透明度）与手柄色，由 [setSelectionSupport] 下发。 */
    private var selectionHighlightColor: Int = 0x332196F3
    private var selectionHandleColor: Int = 0xFF2196F3.toInt()

    /** 选择高亮/手柄的绘制 Paint（复用，避免每帧分配）。 */
    private val selectionPaint = Paint().apply { isAntiAlias = true }
    private val selectionBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val selectionInkTmpRect = android.graphics.Rect()
    private val underlineMeasureRect = Rect()
    private val underlinePhaseMatrix = android.graphics.Matrix()
    private val underlinePhaseValues = FloatArray(9)

    /** 复制后的回调（宿主负责弹 Snackbar/Toast 并写剪贴板）。 */
    private var onCopySelection: ((String) -> Unit)? = null

    /**
     * 宿主的工具栏状态回调。null = 没有选择或正在拖手柄（暂时隐藏工具栏）。
     *
     * 文本选区的唯一事实来源仍然是本 View 的 [selection]；这里只把它的屏幕包围盒
     * 投影给 Compose，不引入第二份偏移/选区状态。
     */
    private var onSelectionUiChanged: ((NovelSelectionUi?) -> Unit)? = null

    /** 每次选区变化、清空或发布新快照时递增，供宿主 Compose 做状态 key。 */
    var selectionVersion: Long = 0L
        private set

    private var onSelectionEvent: (NovelSelectionEvent) -> Unit = {}

    /**
     * 已有选区时点按选区外：不在 DOWN 立刻清选区（否则想滑动阅读会先丢选区），而是先记此标记，
     * MOVE 超过 touchSlop 变滚动则撤销；未移动的非惯性轻点在 ACTION_UP 才按 tap_outside 清除。
     */
    private var pendingOutsideDismiss: Boolean = false

    // 章节锚点上下文（由宿主在 AndroidView.update 中通过 setChapterAnchorContext 下发）。
    private var chapterAnchorKey: String? = null
    private var chapterAnchorContentRef: String? = null
    private var chapterAnchorTitle: String = ""
    private var chapterAnchorSourceSize: Long = 0L
    private var chapterAnchorSourceMtime: Long = 0L

    // 持久高亮 / 批注下划线 / 书签图标标记（按 segmentIndex 分桶，绘制时只查当前段，绝不每段扫全表）。
    private var persistentHighlightBuckets: Map<Int, List<SegmentRawRange>> = emptyMap()
    private var noteUnderlineBuckets: Map<Int, List<NoteUnderlineSpan>> = emptyMap()
    private var noteUnderlineResolverBuckets: Map<Int, List<tachiyomi.domain.novel.annotation.NoteUnderlineResolver.NoteSpan>> = emptyMap()
    private var bookmarkMarkerBuckets: Map<Int, List<BookmarkMarkerSpan>> = emptyMap()
    private val bookmarkIconScreenRects = ArrayList<Pair<String, android.graphics.RectF>>()
    private var lastNoteUnderlineSpans: List<NoteUnderlineSpan> = emptyList()
    private var lastBookmarkMarkers: List<BookmarkMarkerSpan> = emptyList()

    // 三级文字选择状态（无选择 / 自动选词 / 自动选句 / 手动调整）
    private var selectionStage: ThreeLevelStage = ThreeLevelStage.NONE
    private val icuWordBreakIterator: android.icu.text.BreakIterator by lazy {
        android.icu.text.BreakIterator.getWordInstance(java.util.Locale.getDefault())
    }
    private var transientBubbleOpen: Boolean = false
    private var onTransientBubbleOutsideTap: (() -> Unit)? = null
    var onMarkTapListener: ((ReaderMarkTap) -> Unit)? = null
    private var marksVersion: Int = 0
    private val markHighlightPaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
        alpha = 255
    }

    private val markBookmarkPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.FILL
        alpha = 240
    }
    private val bookmarkIconPath = android.graphics.Path()
    private val markXBuf = FloatArray(2)
    private val segmentMarkBandCache = HashMap<TextSegment, SegmentMarkBandCache>()

    private class SegmentMarkBandCache(
        val layout: Layout,
        val mult: Float,
        val extra: Float,
        val marksVersion: Int,
        val background: Int,
        /** 每行两个 float：[baseline+ascent, baseline+descent]（段局部 y）。 */
        val bands: FloatArray,
    )

    // 精确定位与闪烁高亮（不写入永久高亮，不重复触发位置回调）。
    private class PendingExactLanding(
        val segmentIndex: Int,
        val rawOffsetInBody: Int,
        val flashSpans: List<SegmentRawRange>,
        val fallbackFraction: Float,
        val deadlineUptimeMs: Long,
    )

    private var pendingExactLanding: PendingExactLanding? = null
    private var exactLandingPolling: Boolean = false
    private val exactLandingRunnable = Runnable { pollExactLanding() }

    private var activeFlashSpans: List<SegmentRawRange> = emptyList()
    private var flashStartUptimeMs: Long = 0L
    private var flashEndUptimeMs: Long = 0L
    private var flashAnimating: Boolean = false
    private val flashFillPaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val flashStrokePaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
    }
    private val flashRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (activeFlashSpans.isEmpty() || now >= flashEndUptimeMs) {
                activeFlashSpans = emptyList()
                flashAnimating = false
                invalidate()
            } else {
                invalidate()
                postOnAnimation(this)
            }
        }
    }

    // 滚动中节流一次的选区 bounds / snapshot 同步（每帧最多一次，不每像素重算）。
    private var selectionScrollSyncPosted: Boolean = false
    private val selectionScrollSyncRunnable = Runnable {
        selectionScrollSyncPosted = false
        syncSelectionAfterGeometryChange()
    }

    /** 手柄视觉半径（px），由密度换算。 */
    private val handleRadiusPx: Float get() = 6f * resources.displayMetrics.density

    /** 手柄杆长度（px），起点向上、终点向下。 */
    private val handleStemPx: Float get() = handleRadiusPx * 1.2f

    /** 手柄触摸热区半径（px）：以**实际圆形握点**为圆心，而不是以行底锚点为圆心。 */
    private val handleTouchRadiusPx: Float get() = handleRadiusPx * 2.0f

    /** 圆点握点到行底锚点的纵向偏移：起点为负（上方），终点为正（下方）。 */
    private fun handleKnobCenter(anchor: PointF, handle: NovelSelectionHandle): PointF {
        val stem = handleStemPx
        return PointF(
            anchor.x,
            if (handle == NovelSelectionHandle.START) anchor.y - stem else anchor.y + stem,
        )
    }

    /** Reused per-frame draw rects for image bands (avoids per-frame allocations while scrolling). */
    private val imageSrcRect = Rect()
    private val imageDstRect = Rect()

    // Threshold indicator paints/geometry (allocated once; the gesture only mutates values).
    private val gesturePaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.FILL
    }
    private val gestureRingPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
    }
    private val gestureLabelPaint = TextPaint().apply { isAntiAlias = true }
    private val gestureArcRect = RectF()
    private val gestureLabelRect = RectF()
    private val gestureDensity = context.resources.displayMetrics.density

    /**
     * Single source of the pull indicator's vertical metrics: the drawing code below and the
     * chapter title block's top inset both read it, so the two can never drift apart again (the
     * "上一章 · …" pill overlapping the first title row was exactly such a drift).
     */
    private val indicatorGeometry = ChapterPullIndicatorGeometry(gestureConfig, gestureDensity)

    /**
     * Bridging layer to `ExploreByTouchHelper`'s protected `createNodeForChild`.
     *
     * `ExploreByTouchHelper` enables accessibility focus movement, so it cannot be replaced by a
     * plain node-info override.
     */
    private inner class PageAccessibilityHelper : ExploreByTouchHelper(this) {
        private val virtualIdToOrdinal = HashMap<Int, Int>()
        private val ordinalToVirtualId = HashMap<Int, Int>()
        private var cachedKey: String? = null
        private var cachedNodes: List<NovelAccessibilityBlocks.Node> = emptyList()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val nodes = currentNodes()
            if (nodes.isEmpty()) return HOST_ID
            val docY = (y - topPad).toInt() + scrollOffset()
            val hit = nodes.firstOrNull { docY >= it.top && docY < it.bottom } ?: return HOST_ID
            return virtualIdFor(hit.ordinal)
        }

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            currentNodes().forEach { virtualViewIds += virtualIdFor(it.ordinal) }
        }

        override fun onPopulateNodeForVirtualView(
            virtualViewId: Int,
            node: AccessibilityNodeInfoCompat,
        ) {
            val ordinal = virtualIdToOrdinal[virtualViewId]
            val block = currentNodes().firstOrNull { it.ordinal == ordinal }
            if (block == null) {
                // The helper requires a non-empty text/bounds pair; report an empty node that is
                // immediately excluded so a stale id never produces a bogus announcement.
                node.contentDescription = ""
                node.setBoundsInParent(android.graphics.Rect(0, 0, 1, 1))
                return
            }
            node.contentDescription = block.text
            node.className = "android.widget.TextView"
            node.isFocusable = true
            node.isEnabled = true
            node.isVisibleToUser = true
            val top = block.top - scrollOffset() + topPad
            val bottom = block.bottom - scrollOffset() + topPad
            node.setBoundsInParent(
                android.graphics.Rect(hPad, top, width - hPad, bottom.coerceAtLeast(top + 1)),
            )
        }

        override fun onPerformActionForVirtualView(
            virtualViewId: Int,
            action: Int,
            arguments: android.os.Bundle?,
        ): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                // A click on a paragraph moves the reading position there and re-announces it, so
                // talk-back users can navigate the chapter paragraph by paragraph.
                val ordinal = virtualIdToOrdinal[virtualViewId] ?: return false
                val block = currentNodes().firstOrNull { it.ordinal == ordinal } ?: return false
                scrollToDocumentOffset(block.top)
                sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_FOCUSED)
                return true
            }
            return false
        }

        /** Visible blocks for the current scroll/typo state, recomputed only when the page moves. */
        fun currentNodes(): List<NovelAccessibilityBlocks.Node> {
            val doc = activeDoc() ?: return emptyList()
            val key = "$activeIndex:${scrollOffset()}:${doc.contentHeight}:${doc.segments.size}:${width}x$height"
            if (key == cachedKey) return cachedNodes
            val scrolled = scrollOffset()
            val blocks = buildList {
                doc.segments.forEachIndexed { ordinal, seg ->
                    val text = NovelAccessibilityBlocks.announceableText(seg.text) ?: return@forEachIndexed
                    add(
                        NovelAccessibilityBlocks.Node(
                            ordinal = ordinal,
                            top = seg.docY,
                            bottom = seg.docY + seg.height,
                            text = text,
                            isHeading = seg.isHeading,
                        ),
                    )
                }
            }
            cachedNodes = NovelAccessibilityBlocks.visible(
                blocks = blocks,
                viewportTop = scrolled,
                viewportHeight = viewportHeight(),
                overscanPx = viewportHeight() / 4,
            )
            cachedKey = key
            return cachedNodes
        }

        fun virtualIdFor(ordinal: Int): Int {
            ordinalToVirtualId[ordinal]?.let { return it }
            val id = ordinalToVirtualId.size + 1
            ordinalToVirtualId[ordinal] = id
            virtualIdToOrdinal[id] = ordinal
            return id
        }

        /** Drops geometry caches after a chapter switch or typography change. */
        fun invalidateNodes() {
            cachedKey = null
            cachedNodes = emptyList()
            ordinalToVirtualId.clear()
            virtualIdToOrdinal.clear()
        }
    }

    private val pageAccessibilityHelper = PageAccessibilityHelper()

    /** Scrolls so [docY] sits near the top of the viewport (used by accessibility paragraph taps). */
    private fun scrollToDocumentOffset(docY: Int) {
        val d = activeDoc() ?: return
        setScrollOffset(docY.coerceIn(d.minScroll, d.maxScroll))
        invalidate()
    }

    init {
        isFocusableInTouchMode = true
        // The chapter is drawn with StaticLayout and has no child views, so TalkBack would otherwise
        // see a single opaque node. ExploreByTouchHelper publishes the blocks that are actually on
        // screen as virtual nodes (paragraph granularity), which is the accessibility layer the
        // audit asked for — without adding View children or changing the drawing path.
        ViewCompat.setAccessibilityDelegate(this, pageAccessibilityHelper)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestFocus()
        if (pendingExactLanding != null && !exactLandingPolling) {
            exactLandingPolling = true
            postOnAnimation(exactLandingRunnable)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                pageUp()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                pageDown()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    // --- auto scroll / page -------------------------------------------------

    private var autoMode: Int = AUTO_OFF
    private var autoSpeedPx: Int = 30

    /**
     * 自动滚动的小数像素累积量。
     *
     * ## 为什么必须累积（不能直接把速度取整）
     *
     * 速度刻度改成 1.0..10.0 档（见 [NovelAutoScroll]）后，最低档的每帧位移只有 **0.6px**。
     * `advanceBy(delta: Int)` 只接受整数，若每帧传 `0.6.toInt()` = 0，画面**完全不动**；
     * 若四舍五入成 1，则最慢档又被钉死在 1px/帧，用户要求的"更慢"就无法实现。
     *
     * 因此这里保留浮点累积：每帧把 `autoSpeedPxExact` 加到 [autoScrollAccumulator]，
     * 满 1px 才真正滚动一次，余数留到下一帧。这样平均速度**精确**等于设定值，
     * 且位移在时间上是均匀的（不会出现"攒 2 帧跳 1px"这种可感知的顿挫，因为 16ms 的
     * 间隔下 1px 的跳动肉眼不可见）。
     */
    private var autoSpeedPxExact: Float = 30f
    private var autoScrollAccumulator: Float = 0f

    private var autoIntervalMs: Long = 8000L
    private val autoRunnable = object : Runnable {
        override fun run() {
            if (autoMode == AUTO_SCROLL) {
                // 浮点累积 → 整数位移，余数保留到下一帧（见 autoSpeedPxExact 的说明）。
                autoScrollAccumulator += autoSpeedPxExact
                val step = autoScrollAccumulator.toInt()
                if (step > 0) {
                    autoScrollAccumulator -= step
                    if (!advanceBy(step)) {
                        // reached the forward edge: auto-advance chapters (allowed to chain).
                        edgeConsumedInGesture = false
                        switchChapter(1)
                    }
                }
                postDelayed(this, 16L)
            } else if (autoMode == AUTO_PAGE) {
                pageDown()
                postDelayed(this, autoIntervalMs)
            }
        }
    }

    /**
     * 启动自动滚动。
     *
     * @param speedPx 每帧滚动像素（**浮点**）。调用方应传入
     *   `NovelAutoScroll.pixelsPerFrame(stored)` 的结果，而不是存储的档位值 ——
     *   档位（1..10）与像素速度是两套刻度，直接把档位当像素会让最低档几乎静止。
     *   保留 `Float` 重载是为了让"档位 → 像素"的换算**只发生在一处**。
     */
    fun startAutoScroll(speedPx: Float) {
        stopFling()
        autoMode = AUTO_SCROLL
        autoSpeedPxExact = speedPx.coerceAtLeast(MIN_AUTO_SCROLL_PX_PER_FRAME)
        autoSpeedPx = autoSpeedPxExact.toInt()
        autoScrollAccumulator = 0f
        removeCallbacks(autoRunnable)
        postDelayed(autoRunnable, 16L)
    }

    /** 兼容旧调用点的整数重载：语义是「每帧像素」，不是「档位」。 */
    fun startAutoScroll(speedPx: Int) = startAutoScroll(speedPx.toFloat())

    fun startAutoPage(intervalMs: Long) {
        stopFling()
        autoMode = AUTO_PAGE
        autoIntervalMs = intervalMs.coerceAtLeast(1000L)
        removeCallbacks(autoRunnable)
        postDelayed(autoRunnable, autoIntervalMs)
    }

    fun stopAuto() {
        autoMode = AUTO_OFF
        removeCallbacks(autoRunnable)
    }

    /**
     * Indicator styling: theme accent colour plus the localized "next/previous chapter" prefixes
     * drawn next to the threshold indicator (reuses the existing reader strings).
     */
    fun setGestureStyle(accentColor: Int, nextLabel: String, previousLabel: String) {
        this.accentColor = accentColor
        this.nextLabelPrefix = nextLabel
        this.prevLabelPrefix = previousLabel
    }

    /** Enables/disables tap-to-turn-pages (点击左右区域翻页). When off, taps only toggle the controls. */
    fun setTapPageTurn(enabled: Boolean) {
        this.tapPageTurn = enabled
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(autoRunnable)
        // 预排版泵也是自续的帧回调：detach 后必须停掉，否则"离开阅读器时仍在排版"，
        // 既多付一次排版成本，也延长 View 的生命周期（runnable 一直持有它）。
        removeCallbacks(layoutPumpRunnable)
        layoutPumpActive = false
        stopFling()
        cancelGesture()
        cancelSelectionLongPress()
        draggingHandle = null
        dragging = false
        longPressConsumed = false
        longPressFired = false
        pendingSentenceSelection = false
        suppressTapForTouch = false
        pendingOutsideDismiss = false
        removeCallbacks(selectionScrollSyncRunnable)
        selectionScrollSyncPosted = false
        removeCallbacks(exactLandingRunnable)
        exactLandingPolling = false
        removeCallbacks(flashRunnable)
        flashAnimating = false
        activeFlashSpans = emptyList()
        clearSelection(reason = "detach", notify = false)
        velocityTracker?.recycle()
        velocityTracker = null
    }

    /**
     * 窗口不可见时（Activity 进入后台 / 被其它页面覆盖）暂停一切自驱动画。
     *
     * `onDetachedFromWindow` 只在真正离开视图树时触发，而 App 退到后台时 View 仍然 attached。
     * 若不在这里停，自动滚动/自动翻页会在用户看不见的情况下继续推进章节、持续写阅读进度，
     * 甚至解析与解码后续章节（后台耗电 + 阅读位置被推走）。
     */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            removeCallbacks(autoRunnable)
            removeCallbacks(layoutPumpRunnable)
            layoutPumpActive = false
            stopFling()
            cancelSelectionLongPress()
            // A view that became invisible cannot receive the matching ACTION_UP/CANCEL.
            // Drop the transient touch state instead of letting a stale callback select later.
            draggingHandle = null
            pendingSentenceSelection = false
            suppressTapForTouch = false
            pendingOutsideDismiss = false
            removeCallbacks(selectionScrollSyncRunnable)
            selectionScrollSyncPosted = false
            removeCallbacks(flashRunnable)
            flashAnimating = false
            activeFlashSpans = emptyList()
            clearSelection(reason = "window_hidden", notify = false)
            longPressConsumed = false
            longPressFired = false
        }
    }

    companion object {
        private const val AUTO_OFF = 0
        private const val AUTO_SCROLL = 1
        private const val AUTO_PAGE = 2

        /**
         * 自动滚动的物理下限（每帧像素）。
         *
         * 0.6px/帧 ≈ 36px/s，约 50 秒滚过一屏 —— 这是"最慢但仍能感知到在动"的量级。
         * 低于它用户会以为自动滚动坏了。由 [NovelAutoScroll.pixelsPerFrame] 保证下限，
         * 这里再兜一次，防止外部调用传入 0 或负数导致完全不动。
         */
        private const val MIN_AUTO_SCROLL_PX_PER_FRAME = 0.6f

        /**
         * 预排版泵每帧的时间预算（纳秒）。
         *
         * 3ms 的依据：模拟器/中端机 60fps 的一帧是 16.6ms，本视图的绘制实测约 1ms，
         * 所以 3ms 排版预算约占一帧的 18%，即使它和滚动动画挤在同一帧也不会掉帧；
         * 而整章（165 章的书，典型 100~200 段）排版约 20~40ms，因此一屏之外的章
         * 大约 10 帧内就能排完 —— 远早于用户滑到它。
         */
        private const val LAYOUT_BUDGET_NANOS = 3_000_000L

        /** [ChapterDoc.buildStep] 内层单片预算：比外层的帧预算更细，便于均匀分配。 */
        private const val LAYOUT_STEP_NANOS = 1_500_000L

        /**
         * 视口上下各预留的**预渲染缓冲行数**（0.0.2 需求 1）。
         *
         * ## 为什么需要它
         *
         * 文档是**逐块**渐进排版的（`ChapterDoc.buildStep`），而 `maxScroll` 由"已排到的高度"
         * 决定。旧实现在手势期间让排版泵完全让位（`pumpLayout` 里 `dragging` 直接 return），
         * 只有 `onDraw` 里那 1.5ms 的零碎推进 —— 于是手指往下拖时，**已排区域刚好追着视口跑**：
         * 视口底部那一两行还没排出来，拖动越过了"已排到的高度"就没有内容可画，
         * 等排版赶上（或手指抬起后泵恢复）那一片文字才成块冒出来 ——
         * 用户看到的就是"滑到一半左右，文字突然出现"，而不是随手指连续上移。
         *
         * 现在改为：每帧绘制前，先保证「当前滚动位 + 视口高 + 缓冲」这一段**已经排完**，
         * 才画这一帧。缓冲取 2 行，于是文字在**进入可视区之前**就已经有完整几何，
         * 手指移动时它只是被平移进视口（像素级连续），不会再"迟到"。
         *
         * ## 为什么是 2 行
         *
         * 需求要求"约 1～2 行"。取 2 行（下限）覆盖了：行距被压到最紧时的行高、
         * 以及单次 MOVE 事件可能一次跳过的距离。再多就会让每帧的排版预算无谓变大，
         * 而排版本身是逐块推进的，多留的缓冲对观感没有额外收益。
         */
        private const val PRERENDER_BUFFER_LINES = 2

        /**
         * 向上滚动的缓冲上限（行）：向上时文字**已经**排好（排版是从文档顶部顺序推进的），
         * 所以这个缓冲只为"半行进入视口时墨迹完整"服务，不需要像向下那样大。
         * 与 [PRERENDER_BUFFER_LINES] 取同一个值，保证上下滚动观感一致（需求 1 第 4 条）。
         */
        private const val PRERENDER_BUFFER_LINES_UP = PRERENDER_BUFFER_LINES

        /** Exact landing pending slot timeout before fraction fallback (4 s, spec). */
        private const val EXACT_LANDING_TIMEOUT_MS = 4_000L

        /** Temporary landing flash highlight duration (ms). */
        private const val FLASH_DURATION_MS = 2800L
    }

    private fun viewportHeight(): Int = (height - topPad - bottomPad).coerceAtLeast(1)

    private fun contentWidth(): Int = (width - 2 * hPad).coerceAtLeast(1)

    /**
     * 预渲染缓冲的高度（像素），见 [PRERENDER_BUFFER_LINES]。
     *
     * 用**真实正文行框 × 当前有效行距倍数**换算，而不是写死像素，也不用字号近似：
     * 字号/行距改过之后缓冲仍等价于"约 2 行"。自然行框来自与安全下限同一个真实
     * StaticLayout 探针（[naturalBodyLineBoxPx]），探针尚未建立时退回 `textSize × 1.2`。
     * 下限 1px 防止除零/零缓冲。
     */
    private fun prerenderBufferPx(): Int {
        val naturalLineBox = if (naturalBodyLineBoxPx > 0f) naturalBodyLineBoxPx else paint.textSize * 1.2f
        val lineHeight = (naturalLineBox * effectiveLineSpacingMult).roundToInt().coerceAtLeast(1)
        return lineHeight * PRERENDER_BUFFER_LINES
    }

    /**
     * **把排版推进到「视口底部 + 缓冲」之外**，再交给绘制（0.0.2 需求 1）。
     *
     * ## 为什么必须在这里做，而不是只靠预排版泵
     *
     * [pumpLayout] 在 `dragging` / fling / 手势进行中会**主动让位**（避免和滚动抢主线程），
     * 而文档的 `maxScroll` 由"已排到的高度"决定（见 `ChapterDoc.buildStep` 里
     * `contentHeight = cursorY` 的提交）。于是手指往下拖时存在一条确定的链路：
     *
     *  1. 视口滚到"已排高度的边缘"，`setScrollOffset` 被 `maxScroll` 夹住；
     *  2. 屏幕底部因此是**空白**（内容还没排出来）；
     *  3. 等排版赶上（或手指抬起后泵恢复），那一片文字**成块**出现。
     *
     * 这就是用户描述的"滑到一半左右，文字突然出现"。修法是在**每一帧绘制之前**
     * 先保证「滚动位 + 视口高 + 缓冲」这一段已有完整几何：文字因此总是提前排好，
     * 手指移动时它只是被平移进视口 —— 像素级连续，不会迟到。
     *
     * 向上滚动不需要同样的处理：排版是从文档顶部顺序推进的，视口上方的文字**必然**
     * 已经排好；这里仍留一份缓冲，只为"半行进入视口时墨迹不被裁掉"。
     *
     * 预算：只在"确实落后"时才花时间。但这里**必须排到** `viewTop + vh + 缓冲` 才返回，
     * 不能像预排版泵那样到 3ms 就提前退出：否则回退到旧行为——视口边缘或缓冲带里的行
     * 还没排出来，这一帧自然画不出它们，等后续帧补上时就又出现"文字突然冒出来"。
     * 正常情况下缓冲早已排好（`contentHeight` 直接满足，一次循环都不进），不会增加每帧负担；
     * 只有手指/惯性真正追上未排区域时才在这里同步补齐，并且逐块可中断（长章不会一次整章排完）。
     * 这与"必须真实排好、不能延迟加载"的要求一致：排版可以分批，但任何即将被绘制的帧
     * 都不允许缺少视口及其上下缓冲行的几何。
     */
    private fun ensurePrerendered(d: ChapterDoc, viewTop: Int) {
        if (d.buildComplete) return
        val needed = viewTop + viewportHeight() + prerenderBufferPx()
        if (d.contentHeight >= needed) return
        while (!d.buildComplete && d.contentHeight < needed) {
            // 每次只排一块左右；contentHeight 在每块结束后提交，所以循环条件检查的是
            // "已经排到的块边界"确实覆盖了视口和缓冲。
            d.buildStep(LAYOUT_STEP_NANOS)
        }
        // 尚未整章排完（正常，长章按需求分帧）：让预排版泵在后续帧继续提前排。
        if (!d.buildComplete) kickLayoutPump()
    }

    /**
     * The document for [index], rebuilt on demand when it was invalidated by a typography change.
     *
     * @param budgetNanos 本帧允许花在排版上的时间。默认 [LAYOUT_STEP_NANOS]（约 1.5ms）：
     *   **绘制 / 触摸 / 滚动路径一律给有限预算**，因为 `buildStep` 在预算用完时会把"到此为止"
     *   的几何提交为可绘制文档（见其 KDoc），所以半成品也能正确画出来，下一帧继续。
     *   只有"必须立刻拿到完整几何"的少数场景（翻章提交、`onSizeChanged` 的 fraction 换算）
     *   才传 [Long.MAX_VALUE] 一次性排完。
     *
     * 历史缺陷（本轮修）：本函数曾在**所有**调用点用 `Long.MAX_VALUE` 整章同步排版，而它位于
     * `onDraw` / `onTouchEvent` MOVE / `setScrollOffset` 等热路径上；配合 `pumpLayout` 在
     * 手势/fling 期间主动让位，存在一条确定的"把整章 StaticLayout 塞进绘制帧"的路径。
     *
     * Returns null when the spec for [index] is not known yet (neighbour preload lag).
     */
    private fun docFor(index: Int, budgetNanos: Long = LAYOUT_STEP_NANOS): ChapterDoc? {
        // 已存在但还没排完的文档：在给定预算内往前推一片。
        if (index !in staleDocs) {
            val d = docs[index]
            if (d != null && !d.buildComplete) {
                d.buildStep(budgetNanos)
                // 还有剩余工作 → 让预排版泵在后续帧继续（它会在排完后自行停止）。
                if (!d.buildComplete) kickLayoutPump()
            }
            return d
        }
        val spec = specOf(index) ?: run {
            staleDocs -= index
            docs.remove(index)
            return null
        }
        staleDocs -= index
        // 作废的文档必须立刻用当前参数重建；先只做"零块"部分（标题/起始几何）+ 一片正文，
        // 余下交给预排版泵分帧推进 —— 绝不在绘制帧里排完整章。
        return ChapterDoc().also {
            startDocLayout(it, spec)
            docs[index] = it
        }
    }

    /** [index] 对应的 spec（当前章 / 前后邻章之一），未知时 null。 */
    private fun specOf(index: Int): ChapterSpec? = when (index) {
        currentSpec?.index -> currentSpec
        prevSpec?.index -> prevSpec
        nextSpec?.index -> nextSpec
        else -> null
    }

    /**
     * **预排版泵**：把还没排完的章（当前章优先，其次前后邻章）用固定时间预算往前推进。
     *
     * ## 为什么需要它（用户的第二个问题）
     *
     * 旧实现只在"真的要用某章文档"时才 build（绘制、触摸 MOVE、翻章），而 build 是**整章**
     * 逐段 `StaticLayout`。于是快滑到章边界、或刚改过排版参数再切章时，那一帧要临时排一整章，
     * 视觉上就是"滑到某个位置，下一段文字才突然冒出来"。
     *
     * 现在改成两段式：
     * 1. `beginBuild` + `buildStep` 把排版切成可按帧推进的片；
     * 2. 本方法在**每帧动画回调**里用 [LAYOUT_BUDGET_NANOS] 预算推进，当前章排完就排邻章。
     *
     * 因此用户看到的那一屏，以及下一屏会被用到的文字，**在进入可视区域之前就已完成排版**。
     * 预算固定 + 只在帧回调里跑 ⇒ 不会为了"提前排"而拖垮滚动帧率或内存
     * （同时只保留 current±1 三章文档，见 [setContent] 的 docs 裁剪）。
     *
     * 触摸进行中（`dragging`/手势中/fling 中）暂停：手势优先，避免和滚动抢主线程。
     *
     * @return true 表示还有活要干（调用方应继续排下一帧）。
     */
    private fun pumpLayout(): Boolean {
        if (width <= 1 || height <= 1) return false
        // 手势期间不抢主线程：滚动流畅度优先，排版在手指离开后的帧里补齐。
        if (dragging || flingActive || gesture.state != ChapterGestureState.IDLE) return false
        val deadline = System.nanoTime() + LAYOUT_BUDGET_NANOS
        // 优先级：当前章（屏幕上正在读）→ 下一章 → 上一章。
        val order = listOfNotNull(
            activeIndex.takeIf { it >= 0 },
            activeIndex + 1,
            activeIndex - 1,
        )
        for (index in order) {
            if (System.nanoTime() >= deadline) return true
            val spec = specOf(index) ?: continue
            val token = layoutTokenFor(spec)
            // **当前章的屏幕外重排优先**（P1-1）：在换入之前，屏幕上那份完整文档绝不能动，
            // 否则用户会看到半成品版式（甚至空白）—— 这正是旧实现"调字号位置跳动"的成因。
            // 必须先于下面的 buildComplete 跳过判断，否则已经完整（但版式过期）的旧文档会让
            // 循环直接 `continue`，屏幕外文档永远得不到推进。
            val staging = stagingDoc
            if (staging != null && index == activeIndex) {
                if (pendingRelayout.isArmedFor(index, token)) {
                    while (!staging.buildStep(LAYOUT_STEP_NANOS)) {
                        if (System.nanoTime() >= deadline) return true
                    }
                    commitStaging(staging, index, token)
                    continue
                }
                // 屏幕外文档已不对应当前排版指纹（理论上 setContent 会先整对作废，
                // 这里是兜底）：直接丢弃，避免排版泵为了它持续空转。
                discardPendingRelayout()
            }
            if (index !in staleDocs && docs[index]?.buildComplete == true) continue
            val doc = docs[index] ?: ChapterDoc().also { docs[index] = it }
            if (doc.buildComplete) continue
            if (doc.layoutToken != token) {
                // 还没有（或不再对应）这次排版任务：从头开始（同样只是"开始"，随后分帧推进）。
                startDocLayout(doc, spec, token)
            }
            while (!doc.buildStep(LAYOUT_STEP_NANOS)) {
                if (System.nanoTime() >= deadline) {
                    // 让"半成品"也能正确绘制：几何已经按到此为止的块算好（buildStep 内部处理）。
                    invalidate()
                    return true
                }
            }
            // 排完了：这一章不再是 stale，并且它现在有完整几何。
            staleDocs -= index
            if (index == activeIndex) {
                // 当前章排版推进后，百分比/位置要跟上（纯算术）。
                // 若本轮是"参数变化后的重排"，待还原的位置**只在这里**消费一次。
                val restored = consumePendingPositionRestore()
                notifyPosition()
                if (selection != null) syncSelectionAfterGeometryChange()
                tryConsumeExactLanding()
                if (restored) invalidate()
            }
            invalidate()
        }
        // 屏幕外重排还没排完（可能因为本帧预算用尽而提前 return 已覆盖，这里兜底）：
        // 必须让泵继续跑，否则"参数变化"会永远停在旧版式上（用户会以为字号没生效）。
        return stagingDoc?.buildComplete == false
    }

    /**
     * 把屏幕外排完的当前章文档换入并**在完整几何上**还原阅读位置（P1-1 的唯一同步点）。
     *
     * 换入条件由 [PendingRelayout.tryConsume] 判定：章节索引与排版指纹都必须仍是当前值，
     * 因此"排版途中又改了参数/换了章"的过期结果绝不会被换入（要求 7）。
     */
    private fun commitStaging(doc: ChapterDoc, index: Int, token: String) {
        val currentToken = specOf(index)?.let { layoutTokenFor(it) }
        if (currentToken == null || !pendingRelayout.tryConsume(index, token, currentToken)) {
            // 过期结果：整对丢弃（文档 + 待还原位置），绝不换入、也不还原到过期版式。
            discardPendingRelayout()
            return
        }
        stagingDoc = null
        docs[index] = doc
        staleDocs -= index
        val restored = consumePendingPositionRestore()
        if (!restored) {
            // 没有可还原的锚点（例如锚点源文档当时还不完整）：至少保证滚动位落在新几何的
            // 合法区间内，绝不让旧版式的像素偏移把视图推到空白处。
            chapterScrolls[index] = chapterScrolls[index]
                ?.coerceIn(doc.minScroll, doc.maxScroll) ?: 0
        }
        notifyPosition()
        if (selection != null) syncSelectionAfterGeometryChange()
        tryConsumeExactLanding()
        invalidate()
        kickLayoutPump()
    }

    /**
     * 排版任务指纹：**所有影响断行/几何的输入**都必须在里面。
     *
     * 这曾经是一个真实缺陷（本轮修）：指纹只含章索引，于是改字号/字体/左右边距/对齐/
     * 首行缩进/字间距时文档不重建，绘制却用新参数去翻译旧断行 —— 表现为"字号调不动、
     * 边距把整行文字移出屏幕、对齐和缩进完全没反应"。
     */
    private fun layoutTokenFor(spec: ChapterSpec): String = buildString {
        append(spec.index).append('|')
        append(spec.blocks.size).append('|')
        append(paint.textSize).append('|')
        append(fontFamilyKey).append('|')
        append(typefaceKeyOf(paint.typeface)).append('|')
        append(paint.letterSpacing).append('|')
        append(contentWidth()).append('|')
        append(topPad).append('|')
        append(bottomPad).append('|')
        append(alignment).append('|')
        append(justifyText).append('|')
        append(firstLineIndentCount).append('|')
        append(lineSpacingMult).append('|')
        append(paragraphSpacingPx).append('|')
        append(conversionMode.name).append('|')
        append(pinyinEnabled)
        // 注意：**不要**把 background / foreground 放进指纹。
        // 颜色只影响绘制（readableColor 的对比度门控与 blend 装饰），不影响 StaticLayout 的
        // 断行与行高。放进来会让"切换主题"变成三章全量重建 —— 现在改由 setContent 的
        // "只重着色"快速路径处理（recolorSegments）。
    }

    /**
     * 一个 [Typeface] 的**稳定标识**。
     *
     * `Typeface.create()` 每次返回新对象，`==`/`hashCode` 都不是"同一字体"的可靠判据，
     * 而 `toString()` 是 `Object` 默认实现（形如 `android.graphics.Typeface@bb3a13a0`），
     * 每次都不一样 —— 用它们判断"字体是否变了"会永远得到"变了"。
     *
     * 更关键的是：`Typeface.create(SERIF/DEFAULT/SANS_SERIF, NORMAL)` 的 style/bold/italic
     * **完全相同**（实测 tfKey 都等于 `0:00`），所以这三个标志根本无法区分字体族！
     * 真正可靠的判据是调用方传进来的**族名**（[fontFamilyKey]），这里只做兜底。
     */
    private fun typefaceKeyOf(t: Typeface?): String {
        val face = t ?: return "none"
        return "s${face.style}b${if (face.isBold) 1 else 0}i${if (face.isItalic) 1 else 0}"
    }

    /**
     * 当前字体族的名字（由 `setContent` 传入，例如 "" / serif / monospace / sans-serif）。
     *
     * 这是判断"字体是否真的换了"的唯一可靠依据 —— 见 [typefaceKeyOf] 的说明。
     */
    private var fontFamilyKey: String = ""

    /**
     * [TypographyChangeKind] 用的**稳定**字体标识：族名 + style 位。
     *
     * 为什么不用 `Typeface.toString()`：那是 `Object` 默认实现，形如
     * `android.graphics.Typeface@bb3a13a0`，其是否稳定完全取决于平台有没有缓存 `Typeface`
     * 实例（`Typeface.create(Typeface, int)` 在 style 相同时会提前返回同一实例，但这属于
     * 实现细节，跨版本/跨厂商不保证）。一旦它不稳定，`TypographyChangeKind` 就会恒判
     * `FULL_RELAYOUT`，「只重算几何」的快速路径永久关闭 —— 那正是本架构要消除的
     * 每次调行距重建整章。族名（用户/调用方明确选择的族）与 style 位是确定的。
     */
    private fun stableTypefaceId(familyKey: String, t: Typeface?): String =
        "$familyKey/${typefaceKeyOf(t)}"

    /**
     * **开始**一章的排版（不排完）：只做标题块与起始几何，正文块留给 [ChapterDoc.buildStep]。
     *
     * 这样事件回调（`setContent` / `onSizeChanged`）永远不会被整章 `StaticLayout` 阻塞，
     * 排版成本被摊到后续帧里（由 [pumpLayout] 推进）。
     */
    private fun startDocLayout(doc: ChapterDoc, spec: ChapterSpec, token: String? = null) {
        val cw = contentWidth()
        val vh = viewportHeight()
        val mult = effectiveLineSpacingMult
        val headingSpacing = (paint.textSize * mult * 1.3f).toInt()
        val startSpacer = (gestureConfig.chapterStartSpacerDp * gestureDensity).toInt()
        val endSpacer = (gestureConfig.chapterEndSpacerDp * gestureDensity).toInt()
        val titleTopInset = indicatorGeometry.titleTopInsetPx(paint.textSize)
        val paragraphSpacingScaled = NovelTypography.paragraphGapPx(paragraphSpacingPx, paint.textSize)
        doc.beginBuild(
            spec, paint, cw, width, vh,
            paragraphSpacingScaled, headingSpacing, mult, alignment,
            firstLineIndentCount, background, foreground, startSpacer, endSpacer,
            titleTopInset, gestureDensity, underlineStyle, conversionMode, pinyinEnabled,
        )
        doc.layoutToken = token ?: layoutTokenFor(spec)
        // 立刻推进一小片：让首帧就有一批可画的块，同时保证不占用太多主线程时间。
        doc.buildStep(LAYOUT_STEP_NANOS)
        kickLayoutPump()
    }

    /**
     * 在**屏幕外**开始一份当前章的重排（P1-1）。
     *
     * 与 [startDocLayout] 的唯一区别是它不换入：`docs[activeIndex]` 保持为完整旧文档，
     * 因此屏幕上不会出现半成品版式；排完由 [commitStaging] 一次性换入并还原阅读位置。
     */
    private fun startStagingLayout(doc: ChapterDoc, spec: ChapterSpec, token: String) {
        startDocLayout(doc, spec, token)
    }

    /**
     * 作废"屏幕外重排 + 待还原位置"这一对状态（换章 / 尺寸变化 / 参数再次变化时调用）。
     *
     * 两步必须一起丢弃：只丢文档会把旧锚点套到新几何上，只丢锚点会让过期文档被换入。
     */
    private fun discardPendingRelayout() {
        if (stagingDoc != null || pendingRelayout.isArmed) pendingRelayout.discard()
        stagingDoc = null
        pendingPositionRestore = null
    }

    private fun activeDoc(): ChapterDoc? = docFor(activeIndex)

    private fun scrollOffset(): Int = chapterScrolls[activeIndex] ?: 0

    private fun setScrollOffset(v: Int) {
        val d = activeDoc() ?: return
        // **滚动前先把目标位置需要的文字排好**（0.0.2 需求 1）。
        //
        // 这里是所有滚动路径的唯一汇聚点（手指 MOVE、fling、自动滚动、翻页、跳转），
        // 因此在这一处保证预渲染，就覆盖了全部"文字还没排好就已经被滚进视口"的情况。
        // 只在 `contentHeight` 确实不够时才花时间，正常滚动一次判断都不花。
        ensurePrerendered(d, v)
        val newOffset = v.coerceIn(d.minScroll, d.maxScroll)
        val changed = chapterScrolls[activeIndex] != newOffset
        chapterScrolls[activeIndex] = newOffset
        // 纯滚动不清选区：选区矩形按新滚动位重算；仍在屏内则实时发布新 bounds 与快照
        // （每帧节流一次），完全滚出视口才发 Cleared("scrolled_offscreen")。
        if (changed && selection != null && !selectionScrollSyncPosted) {
            selectionScrollSyncPosted = true
            postOnAnimation(selectionScrollSyncRunnable)
        }
    }

    private fun fraction(): Float {
        val d = activeDoc() ?: return 0f
        return d.fractionAt(scrollOffset())
    }

    /**
     * 记录当前屏幕顶端的**阅读锚点**：哪一段、段内第几行、该行行首字符偏移。
     *
     * 参数变化后如果只按像素位移还原，段落高度变了就会落到别的段落里（用户会看到"跳"）。
     * 用「段索引 + 行索引 + 行首字符偏移」定位，即使行距/字号变化也能回到同一个字的附近。
     */
    private class ReadingAnchor(
        val segmentIndex: Int,
        /** 锚点行的行首字符偏移（跨字号也能定位到同一处文字）。 */
        val charOffset: Int,
        /**
         * 锚点行的行顶相对视口顶的偏移（px）。
         *
         * 记录它是为了让"位置还原"精确到行内：正常情况锚点行就是视口里的第一条完整行，
         * 该值 ≈ 0；若首段本身已跨过视口顶（行顶在视口之上），这个值会是负数，必须原样保留，
         * 否则重排后会把整段往下推，表现为"阅读位置整体位移"。
         */
        val lineTopFromViewTop: Int,
    )

    private fun captureReadingAnchor(d: ChapterDoc, viewTop: Int): ReadingAnchor? {
        for ((index, seg) in d.segments.withIndex()) {
            val natural = seg.natural ?: continue
            val segBottom = seg.docY + seg.height
            if (segBottom <= viewTop) continue
            val layout = natural.layout
            val mult = seg.lineSpacingMult.coerceAtLeast(0.01f)
            val extra = seg.pinyinLineExtraPx

            if (seg.docY > viewTop) {
                // 视口顶部落在两段之间的空白里：这一段的第 0 行就是屏幕上的第一行文字。
                return anchorForLine(seg, index, 0, viewTop)
            }

            // 段顶在视口之上：找到第一条**行顶不高于视口顶之下**的完整行。
            // 用 getLineForVertical 配合逐个回退更稳：natY 恰好落在行间空白时，
            // getLineForVertical 会返回**上一行**，直接拿来当锚点会整体偏一行。
            var line = lineAtScaledOffset(layout, mult, extra, (viewTop - seg.docY).toFloat())
            // 跳过所有"行底仍在视口顶之上"的行（即完全滚出屏幕的行）。
            while (line < natural.lineCount - 1 &&
                LineGeometry.scaledLineTop(layout.getLineBottom(line), mult, extra, line) + seg.docY <= viewTop
            ) {
                line++
            }
            // 回退语义：如果这一行的**行顶**还在视口顶之上（行被截断），说明它是"部分可见"的
            // 第一行。用户实际在读的是它，保留它的行顶偏移（负值），还原时才能回到同一位置。
            return anchorForLine(seg, index, line, viewTop)
        }
        return null
    }

    /** 用段 [seg] 的第 [line] 行构造阅读锚点。 */
    private fun anchorForLine(seg: TextSegment, index: Int, line: Int, viewTop: Int): ReadingAnchor? {
        val natural = seg.natural ?: return null
        val layout = natural.layout
        val safeLine = line.coerceIn(0, (natural.lineCount - 1).coerceAtLeast(0))
        val lineTopScaled = LineGeometry.scaledLineTop(
            layout.getLineTop(safeLine),
            seg.lineSpacingMult,
            seg.pinyinLineExtraPx,
            safeLine,
        )
        return ReadingAnchor(
            segmentIndex = index,
            charOffset = layout.getLineStart(safeLine),
            // 锚点行顶相对视口顶的偏移：正常 ≈ 0，被截断时为负。
            lineTopFromViewTop = (seg.docY + lineTopScaled - viewTop).toInt(),
        )
    }

    /**
     * 参数变化后把滚动位置还原到 [anchor] 指向的那一行行首。
     *
     * **只接受完整几何**（P1-1）：`ChapterDoc.segments` 是逐块增长的，`contentHeight` 在
     * `buildStep` 预算用完时会被提交成一个"到此为止"的中间值。在那种半成品上取
     * `segments[anchor.segmentIndex]` 多半取不到（退化成 `offsetForFraction(oldFraction)`），
     * 而 `offsetForFraction` 又用半成品的 `contentHeight` 换算 —— 两者都算不出用户原来那一行，
     * 于是"调完字号，内容窜一屏"。
     *
     * 因此这里分两步：
     * - 文档完整 → 立刻按完整几何还原（[restoreReadingAnchorNow]）；
     * - 文档还在排 → 只登记 [pendingPositionRestore]，由 [consumePendingPositionRestore]
     *   在这一章**排完之后**消费一次。锚点只消费一次，反复恢复不会累积漂移。
     *
     * 找不到锚点（或它已越界）时退化为按 fraction 还原，保证任何情况下阅读位置都不会乱跳。
     */
    private fun restoreReadingAnchor(anchor: ReadingAnchor?, oldFraction: Float) {
        val d = docs[activeIndex] ?: return
        if (!d.buildComplete) {
            pendingPositionRestore = PendingPositionRestore(activeIndex, anchor, oldFraction)
            return
        }
        restoreReadingAnchorNow(d, anchor, oldFraction)
    }

    /**
     * 消费待还原的阅读位置（**最多一次**）。
     *
     * 只在该章文档 `buildComplete` 之后调用：这是"排版重建"与"锚点还原"之间唯一的同步点。
     * 消费后立刻清空槽位，因此后续帧（pumpLayout 继续推进邻章、普通绘制）绝不会再次还原，
     * 也就不会出现"反复恢复导致越跳越远"。
     *
     * @return true 表示本次真的还原了位置（调用方需要重新 `notifyPosition()`）。
     */
    private fun consumePendingPositionRestore(): Boolean {
        val pending = pendingPositionRestore ?: return false
        if (pending.chapterIndex != activeIndex) {
            // 已经换章：旧锚点对新章毫无意义，直接作废。
            pendingPositionRestore = null
            return false
        }
        val d = docs[activeIndex] ?: return false
        if (!d.buildComplete) return false
        pendingPositionRestore = null
        restoreReadingAnchorNow(d, pending.anchor, pending.oldFraction)
        return true
    }

    /**
     * 在**已完整排版**的 [d] 上还原阅读位置。
     *
     * 调用方必须保证 `d.buildComplete`（见 [restoreReadingAnchor] 的说明）。
     */
    private fun restoreReadingAnchorNow(d: ChapterDoc, anchor: ReadingAnchor?, oldFraction: Float) {
        if (anchor == null) {
            chapterScrolls[activeIndex] = d.offsetForFraction(oldFraction)
            return
        }
        val seg = d.segments.getOrNull(anchor.segmentIndex)
        val natural = seg?.natural
        if (seg == null || natural == null) {
            chapterScrolls[activeIndex] = d.offsetForFraction(oldFraction)
            return
        }
        // 在新几何下，把锚点行的行顶放回它原来相对视口顶的位置：
        //   新滚动位 = 段顶 + 自然行顶 × 新行距倍数 − 锚点行顶相对视口顶的偏移
        //
        // 减号不能省：`lineTopFromViewTop` 记录的是"锚点行顶比视口顶低了/高了多少"。
        // 正常情况它 ≈0（锚点行就是第一条完整行）；当锚点行本身被视口顶截断时它是负数，
        // 表示这一行有一部分在视口之上，还原时必须把它推回去同样的量，否则每次调参数
        // 都会把整段往下推，表现为"阅读位置系统性位移"。
        val layout = natural.layout
        val targetLine = layout.getLineForOffset(
            anchor.charOffset.coerceIn(0, layout.text.length),
        )
        val newLineTop = LineGeometry.scaledLineTop(
            layout.getLineTop(targetLine),
            seg.lineSpacingMult,
            seg.pinyinLineExtraPx,
            targetLine,
        )
        chapterScrolls[activeIndex] = ReadingAnchorMath.restoreScroll(
            newSegmentDocY = seg.docY,
            newLineTop = newLineTop,
            lineTopFromViewTop = anchor.lineTopFromViewTop,
            minScroll = d.minScroll,
            maxScroll = d.maxScroll,
        )
    }

    /**
     * Updates content + parameters. [contentId] identifies a chapter open/seek so the initial
     * position is applied only then; font/size changes re-layout in place. [initialAnchor] is an
     * XHTML anchor id to land at on open/seek (TOC fragment or internal link); it wins over
     * [initialFraction] when the target exists, and degrades to the fraction position otherwise.
     */
    fun setContent(
        contentId: Int,
        current: ChapterSpec?,
        prev: ChapterSpec?,
        next: ChapterSpec?,
        textPaint: TextPaint,
        backgroundColor: Int,
        textColor: Int,
        horizontalPadding: Int,
        topPadding: Int,
        bottomPadding: Int,
        lineSpacingMultiple: Float,
        paragraphSpacing: Int,
        alignment: Layout.Alignment,
        firstLineIndentCount: Int,
        /** Letter spacing in em (0f = none). Scales with font size, so it stays constant with 字号. */
        letterSpacingEm: Float,
        /**
         * 当前字体族的名字（"" = 系统默认）。用于判断"字体是否真的换了"：
         * `Typeface` 的 style/bold/italic 无法区分 serif/默认/无衬线（实测三者完全相同），
         * 只有族名才是可靠判据。
         */
        fontFamilyName: String = "",
        /**
         * 两端对齐：绘制时把**除段落最后一行之外**的每一行拉伸到满列宽。
         *
         * 为什么不在 `StaticLayout` 里做：Android 的 `Layout.Alignment` 只有
         * NORMAL/CENTER/OPPOSITE 三种，**没有两端对齐**。旧实现把 JUSTIFY 映射成 NORMAL，
         * 于是"左对齐"和"两端对齐"完全一样 —— 这正是用户反馈"三个选项一个样子"的原因。
         */
        justify: Boolean = false,
        initialFraction: Float?,
        initialAnchor: String?,
        initialLanding: SegmentLanding? = null,
        underlineStyle: NovelUnderlineStyle = NovelUnderlineStyle.NONE,
        conversionMode: NovelConversionMode = NovelConversionMode.ORIGINAL,
        pinyinEnabled: Boolean = false,
    ) {
        val chapterChanged = contentId != this.contentId
        this.contentId = contentId
        if (chapterChanged && gesture.state != ChapterGestureState.IDLE) {
            // External chapter open/seek while a pull was in flight: drop the pull so a stale
            // target document can never be committed.
            cancelGesture()
        }
        val fontChanged = textPaint.textSize != lastTextSize ||
            fontFamilyName != fontFamilyKey ||
            typefaceKeyOf(textPaint.typeface) != typefaceKeyOf(lastTypeface)
        val underlineChanged = underlineStyle != this.underlineStyle
        val pinyinChanged = pinyinEnabled != this.pinyinEnabled
        val conversionChanged = conversionMode != this.conversionMode
        val colorChanged = backgroundColor != background || textColor != foreground
        // 下划线是纯绘制装饰：正常情况下不进入重排判定。只有当前章已有一份旧下划线样式的
        // 屏幕外重排在进行时，才退回完整重排路径，避免稍后换入的新文档把样式改回旧值。
        val underlineNeedsRelayout = underlineChanged && pendingRelayout.isArmed
        val paramsChanged = fontChanged || horizontalPadding != hPad || topPadding != topPad ||
            bottomPadding != bottomPad || lineSpacingMultiple != lineSpacingMult ||
            paragraphSpacing != paragraphSpacingPx || alignment != this.alignment ||
            firstLineIndentCount != this.firstLineIndentCount ||
            letterSpacingEm != this.letterSpacingEm ||
            underlineNeedsRelayout || pinyinChanged || conversionChanged

        // ---------------------------------------------------------------
        // **判定是否只需重算几何**（必须在下面把新参数写进字段之前算，否则会变成"自己和自己比"，
        // 导致字号变化也被误判成几何变化 → 用旧断行画新字号，文字会重叠/错位）。
        //
        // 只有"不影响断行"的参数变化才走快速路径：
        //   · lineSpacingMultiple（行距）—— 只改行高，不改每行放几个字
        //   · paragraphSpacing（段距）—— 只改段间空白
        // 其余（字号、字体、宽度、对齐、缩进、字间距）都会改变断行，必须完整重建。
        // ---------------------------------------------------------------
        val breaksLinesChanged = fontChanged ||
            horizontalPadding != hPad ||
            alignment != this.alignment ||
            firstLineIndentCount != this.firstLineIndentCount ||
            letterSpacingEm != this.letterSpacingEm ||
            pinyinChanged || conversionChanged || underlineChanged
        val lineSpacingChanged = lineSpacingMultiple != this.lineSpacingMult
        val paragraphSpacingChanged = paragraphSpacing != paragraphSpacingPx
        // 颜色（主题/自定义前景背景）只影响绘制，不影响断行 —— 单独识别出来走"只重着色"路径。
        val colorOnlyChanged = (backgroundColor != background || textColor != foreground) &&
            !fontChanged &&
            horizontalPadding == hPad && topPadding == topPad &&
            bottomPadding == bottomPad && !lineSpacingChanged && !paragraphSpacingChanged &&
            alignment == this.alignment &&
            firstLineIndentCount == this.firstLineIndentCount &&
            letterSpacingEm == this.letterSpacingEm &&
            !pinyinChanged && !conversionChanged
        val specs = listOfNotNull(prev, current, next)
        // 用与单测同一套判据（TypographyChangeKind），避免这里手写的条件与测试脱节。
        val changeKind = TypographyChangeKind.classify(
            old = TypographyChangeKind.LayoutParams(
                fontPx = lastTextSize,
                typefaceId = stableTypefaceId(fontFamilyKey, lastTypeface),
                contentWidth = 0, // 宽度变化由 onSizeChanged 全量重建处理，这里不参与判定
                alignment = this.alignment.name,
                firstLineIndent = this.firstLineIndentCount,
                letterSpacingEm = this.letterSpacingEm,
                lineSpacing = this.lineSpacingMult,
                paragraphSpacing = this.paragraphSpacingPx,
            ),
            new = TypographyChangeKind.LayoutParams(
                fontPx = textPaint.textSize,
                // 用**稳定标识**（族名 + style 位），不用 `Typeface.toString()`：
                // 后者是 Object 默认实现（`android.graphics.Typeface@bb3a13a0`），其稳定性取决于
                // 平台是否缓存 Typeface 实例；一旦某版本/厂商返回新实例，这里就会恒判"字体变了"，
                // 从而永久关闭「只重算几何」的快速路径。族名 + style 位才是本文件自己定义的可靠判据。
                typefaceId = stableTypefaceId(fontFamilyName, textPaint.typeface),
                contentWidth = 0,
                alignment = alignment.name,
                firstLineIndent = firstLineIndentCount,
                letterSpacingEm = letterSpacingEm,
                lineSpacing = lineSpacingMultiple,
                paragraphSpacing = paragraphSpacing,
            ),
        )
        val geometryOnlyChange = changeKind == TypographyChangeKind.Kind.GEOMETRY_ONLY &&
            !breaksLinesChanged &&
            (lineSpacingChanged || paragraphSpacingChanged) &&
            !specs.any { it.index !in docs } &&
            current?.index == activeIndex && prev == prevSpec && next == nextSpec

        // 选区坐标是「段序号 + 显示文本偏移」，行距/段距/字号/边距等版式变化并不改变文字本身，
        // 因此不再清选区：只重算几何并在新几何生效后重发 snapshot/bounds（屏幕外 staging 文档
        // 未换入前仍按屏幕上完整旧文档计算，绝不用半成品坐标）。真正切章（章序号改变）才清旧选区。
        val chapterIndexChanged = current != null && activeIndex >= 0 && current.index != activeIndex
        if (selection != null && chapterIndexChanged) {
            clearSelection(reason = "chapter_changed")
        }

        this.background = backgroundColor
        this.foreground = textColor
        this.hPad = horizontalPadding
        this.topPad = topPadding
        this.bottomPad = bottomPadding
        this.lineSpacingMult = lineSpacingMultiple
        this.letterSpacingEm = letterSpacingEm
        this.justifyText = justify
        this.fontFamilyKey = fontFamilyName
        this.paragraphSpacingPx = paragraphSpacing
        this.firstLineIndentCount = firstLineIndentCount
        this.underlineStyle = underlineStyle
        this.conversionMode = conversionMode
        this.pinyinEnabled = pinyinEnabled
        // 对齐方式必须写回字段：参数与同名字段重名，参数在函数体内遮蔽字段，漏掉这一行会让
        // 排版路径（buildDoc / startDocLayout 都读字段）永远停在 ALIGN_NORMAL ——
        // 用户选「居中」完全无效，并且因为 `alignment != this.alignment` 恒为 true，
        // 连「只重算几何」的快速路径也会被永久关闭（拖行距/段距退化为每帧重建三章）。
        // 必须放在上面 1955/1946 的比较之后，否则会变成"自己和自己比"。
        this.alignment = alignment
        paint.textSize = textPaint.textSize
        paint.typeface = textPaint.typeface
        paint.color = foreground
        // 字间距：Paint.letterSpacing 以 em 为单位，随字号等比缩放，因此"每字呼吸感"
        // 不随用户调整字号而失真。绘制与 StaticLayout 排版共用同一 paint，断行位置一致。
        paint.letterSpacing = letterSpacingEm
        if (fontChanged) {
            lastTextSize = textPaint.textSize
            lastTypeface = textPaint.typeface
        }

        // **首帧尺寸守卫（实测修复）**：`AndroidView.update` 在视图完成测量之前就会调用本方法，
        // 此时 width/height == 0，`contentWidth()/viewportHeight()` 退化成 1px。
        // 实测证据（emulator-5554，121 段章节，`NOVELPERF` 日志）：
        //   setContent(w=0,h=0) → DOCBUILD ch=0 **3163ms**（主线程）
        //   onSizeChanged(w=1080,h=2400) → 同一章重建 **36ms**
        // 即首开白等 3.1 秒，**而那一版文档立刻被 `docs.clear()` 丢弃**。这是"长篇小说打开很卡"
        // 的主要可感知来源之一（解析在 IO 线程，这一段在主线程）。
        // 修复：未测量时只记录 spec 与目标章，不建文档；`onSizeChanged` 拿到真实尺寸后会无条件
        // 全量重建（current/prev/next），因此不会漏建。0 与 1px 都视为未测量。
        if (width <= 1 || height <= 1) {
            this.prevSpec = prev
            this.nextSpec = next
            this.currentSpec = current
            if (activeIndex < 0 && current != null) activeIndex = current.index
            // The position request must survive the deferral: `onSizeChanged` restores from
            // these instead of `fraction()` (which is 0 while no document exists yet, so
            // dropping them would silently lose the saved reading progress on every open).
            if (chapterChanged) {
                deferredInitialFraction = initialFraction
                deferredInitialAnchor = initialAnchor
                deferredInitialLanding = initialLanding
            }
            invalidate()
            return
        }

        // ---------------------------------------------------------------
        // **快速路径：只变下划线样式和/或颜色 → 纯绘制更新，不重排任何文字**
        //
        // 下划线由 drawUnderlineRun 在正文基线下方绘制，不参与 StaticLayout 的断行、
        // 行高和阅读锚点。以前把 underlineChanged 放进 paramsChanged 会触发三章重排；
        // 现在直接刷新已排好正文段的 seg.underlineStyle，同一帧 invalidate 即显示，
        // 阅读位置、选区、滚动偏移都保持原样。
        // ---------------------------------------------------------------
        val drawOnlyChange = !paramsChanged && !chapterChanged &&
            current?.index == activeIndex && prev == prevSpec && next == nextSpec &&
            specs.none { it.index !in docs || it.index in staleDocs }
        if (drawOnlyChange && (colorChanged || underlineChanged)) {
            if (colorChanged) {
                for (doc in docs.values) doc.recolor(background, foreground)
            }
            if (underlineChanged) {
                for (doc in docs.values) doc.updateUnderlineStyle(underlineStyle)
            }
            invalidate()
            return
        }

        // (re)build docs for the three specs when specs or layout params change
        val specsChanged = specs.any { it.index !in docs } ||
            current?.index != activeIndex || prev != prevSpec || next != nextSpec ||
            paramsChanged

        // ---------------------------------------------------------------
        // **快速路径 0：只变了颜色 → 只刷新每段 paint.color，不重排任何文字**
        //
        // 主题切换（SYSTEM/WHITE/DARK/SEPIA/AMOLED/TEXTURE）只改 background/foreground，
        // 它们只影响绘制颜色（readableColor 的对比度门控），**不影响断行与行高**。
        // 旧实现对颜色变化也走整章重建（因为 background/foreground 曾经在 layoutToken 指纹里），
        // 换一次主题 = 三章 StaticLayout 全量重建。现在只做纯算术重着色。
        // ---------------------------------------------------------------
        if (!specsChanged && colorOnlyChanged) {
            for (doc in docs.values) doc.recolor(background, foreground)
            notifyPosition()
            invalidate()
            return
        }

        // ---------------------------------------------------------------
        // **快速路径：只变行距 / 段距 → 不重排文字，只重算几何**
        //
        // 行距与段落间距都不改变断行，所以每段缓存的「自然断行」依然有效，只需要按新参数把
        // 各段的 docY / height 与段间空白重算一遍（纯算术）。一章两百段也只是微秒级，因此
        // 这两个滑块可以每帧都真正更新正文，而不需要节流。
        // （判定见上面的 geometryOnlyChange，已在写入字段前算好。）
        // ---------------------------------------------------------------
        if (geometryOnlyChange && !pendingRelayout.isArmed) {
            val geomMult = safeLineSpacingMultiplier(lineSpacingMultiple)
            val headingSpacing = (paint.textSize * geomMult * 1.3f).toInt()
            val startSpacer = (gestureConfig.chapterStartSpacerDp * gestureDensity).toInt()
            val endSpacer = (gestureConfig.chapterEndSpacerDp * gestureDensity).toInt()
            val paraGap = NovelTypography.paragraphGapPx(paragraphSpacingPx, paint.textSize)
            val oldFraction = fraction()
            // **先捕获阅读锚点再重排**：锚点引用的是"旧几何 + 旧行距"，重排后旧坐标不再有意义。
            val anchor = docs[activeIndex]?.let { captureReadingAnchor(it, chapterScrolls[activeIndex] ?: 0) }
            var allOk = true
            for (s in specs) {
                val doc = docs[s.index] ?: continue
                val sIsText = s.blocks.firstOrNull() is ChapterSpec.BlockSpec.Text
                val sHasBlocks = s.blocks.isNotEmpty()
                if (!doc.relayoutVertically(
                        paraGap,
                        headingSpacing,
                        geomMult,
                        startSpacer,
                        endSpacer,
                        firstBlockIsText = sIsText,
                        hasBlocks = sHasBlocks,
                    )
                ) {
                    allOk = false
                    break
                }
            }
            if (allOk) {
                restoreReadingAnchor(anchor, oldFraction)
                staleDocs.clear()
                if (selection != null) syncSelectionAfterGeometryChange()
                tryConsumeExactLanding()
                notifyPosition()
                kickLayoutPump()
                invalidate()
                return
            }
            // 缓存不可用（例如有图片/分隔线的章节）：落到完整重建路径。
        }

        if (specsChanged) {
            prevSpec = prev
            nextSpec = next
            currentSpec = current
            val oldFraction = fraction()
            // **字号等"会改变断行"的参数变化时，必须先捕获阅读锚点**：这类变化会让整章高度
            // 整体改变，若只按 fraction（比例位置）还原，用户看到的那一行会漂到别处。
            // 锚点 = (段索引, 行首字符偏移)，还原时能精确回到同一个字所在的行。
            //
            // 注意锚点必须从**完整**的旧文档上捕获：半成品文档里锚点段可能还没排到，
            // 捕出来的锚点本身就是错的。
            val activeDocBefore = docs[activeIndex]
            // 只有**完整**的旧文档才能给出可信锚点：半成品的 segments 是残缺的，
            // 捕出来的 (段索引, 字符偏移) 可能指向不存在的段（P1-1）。
            val anchorSourceIsComplete = activeDocBefore != null && activeDocBefore.buildComplete
            val paramChangeAnchor = if (paramsChanged && !chapterChanged && anchorSourceIsComplete) {
                captureReadingAnchor(activeDocBefore!!, chapterScrolls[activeIndex] ?: 0)
            } else {
                null
            }
            if (chapterChanged) {
                // 换章：屏幕外那份文档与待还原锚点都属于**上一章**，必须一起作废，
                // 否则会把上一章的锚点套到新章的新几何上（跳章即跳动）。
                discardPendingRelayout()
            }
            // **排版参数变化时不再同步整章重建**：行距 / 段间距 / 字号这类改动过去会把
            // 「当前章 + 前一章 + 后一章」三份文档全部重排一遍（StaticLayout 逐段重建），
            // 实测单次提交要 ~630ms，松手后有明显顿挫。
            //
            // 现在：
            //   · **当前章**（P1-1）：在**屏幕外**重排一份新文档，屏幕上继续显示完整旧版式；
            //     排完后在 pumpLayout 里换入并还原阅读位置。这样"重建"与"锚点还原"之间
            //     不再存在半成品窗口 —— 旧实现在这里原地 beginBuild，锚点还原必然读到半成品
            //     的 contentHeight，于是"调完字号内容窜一屏"。
            //   · 相邻章：同样只"开始"排版，由 pumpLayout 在后续帧里用预算补齐，
            //     用户滑到它们之前就已经排好（它们不在屏幕上，原地重建不会造成可见跳动）。
            //
            // 正确性由 `layoutTokenFor` 指纹保证：任何影响断行/几何的输入变化都会让指纹失配，
            // 从而触发重建（见该函数说明）。
            for (s in specs) {
                val token = layoutTokenFor(s)
                if (s.index == activeIndex && activeDocBefore != null && activeDocBefore.buildComplete) {
                    if (activeDocBefore.layoutToken == token) {
                        // 指纹没变：这份文档就是当前版式，不需要重排。
                        // 若之前登记过（参数改过又改回来），同样作废，避免换入等价版式时
                        // 多做一次锚点还原（那会让位置"闪一下"）。
                        if (pendingRelayout.isArmed) discardPendingRelayout()
                        continue
                    }
                    // 版式过期但文档完整：登记一次屏幕外重排（重复 setContent 幂等）。
                    // 若之前已按**旧指纹**登记过（用户连续拖拽导致参数又变了），先整对作废，
                    // 再用"屏幕上这份完整文档"重新捕获锚点 —— 过期结果绝不换入（要求 7）。
                    if (!pendingRelayout.isArmedFor(s.index, token)) {
                        discardPendingRelayout()
                        pendingRelayout.arm(s.index, token)
                        pendingPositionRestore = PendingPositionRestore(s.index, paramChangeAnchor, oldFraction)
                        stagingDoc = ChapterDoc().also { startStagingLayout(it, s, token) }
                    }
                    continue
                }
                val existing = docs[s.index]
                if (existing == null) {
                    docs[s.index] = ChapterDoc().also { startDocLayout(it, s, token) }
                } else if (existing.layoutToken != token) {
                    // 章内容或**任何排版输入**变了（字号/字体/边距/对齐/缩进/字间距/行距/段距）：
                    // 必须从头排版，旧几何立刻失效。
                    startDocLayout(existing, s, token)
                }
            }
            // 当前章还没建好（例如首次进入且 activeIndex 尚未对齐）：以 current 为准立即补齐，
            // 否则屏幕上会短暂没有内容。
            if (activeIndex !in docs && current != null) {
                docs[current.index] = ChapterDoc().also { startDocLayout(it, current) }
                staleDocs -= current.index
            }
            staleDocs.retainAll { it in specs.map { s -> s.index }.toSet() }
            if (chapterChanged) {
                // External open/resume: the ViewModel bumped the content id and wants the
                // position at [initialFraction] (see also the chapterChanged-only branch below).
                activeIndex = current?.index ?: activeIndex
                val f = initialFraction ?: oldFraction
                chapterScrolls[activeIndex] = activeDoc()?.offsetForFraction(f) ?: 0
                // Precedence on open: anchor > landing > fraction (see setContent's doc).
                if (!applyInitialAnchor(initialAnchor)) applyInitialLanding(initialLanding)
            } else if (activeIndex < 0 && current != null) {
                activeIndex = current.index
                chapterScrolls[activeIndex] = activeDoc()?.offsetForFraction(initialFraction ?: 0f) ?: 0
                if (!applyInitialAnchor(initialAnchor)) applyInitialLanding(initialLanding)
            } else if (paramChangeAnchor != null) {
                // 纯排版参数变化（字号/边距/字体等）：按阅读锚点还原位置，保证"正在读的那一行
                // 还在原来的位置"，不会因为整章高度变化而跳动。
                // 若当前章已登记屏幕外重排（P1-1），这里**不还原** —— 屏幕上那份文档仍是旧版式，
                // 换入前先动滚动位只会让内容先跳一次；还原统一由 commitStaging 在换入时完成。
                if (!pendingRelayout.isArmed) restoreReadingAnchor(paramChangeAnchor, oldFraction)
            }
            // drop docs far outside the window to bound memory
            val keep = specs.map { it.index }.toSet()
            docs.keys.retainAll { it in keep }
        } else if (chapterChanged) {
            // Within-chapter seek (e.g. dragging the chapter-scoped progress slider, or an
            // internal anchor jump inside the same file): the specs are unchanged (same
            // chapter/layout), so only the content id changed. The position must still be
            // re-applied, otherwise the slider never moves the content.
            activeIndex = current?.index ?: activeIndex
            val f = initialFraction ?: fraction()
            chapterScrolls[activeIndex] = activeDoc()?.offsetForFraction(f) ?: 0
            if (!applyInitialAnchor(initialAnchor)) applyInitialLanding(initialLanding)
        }
        if (specsChanged || chapterChanged) {
            notifyPosition()
        }
        if (selection != null && (paramsChanged || chapterChanged)) {
            syncSelectionAfterGeometryChange()
        }
        tryConsumeExactLanding()
        invalidate()
    }

    /**
     * 锚点落点（anchor id -> document Y 的定位目标）。第一次 setContent 在视图完成布局前
     * 执行（宽度尚未确定，按 1px 布局的文档偏移无效），因此这里只记录锚点，真正的落点在
     * [onSizeChanged] 用真实尺寸重建文档后应用（[applyInitialAnchor] 也会尝试即时应用，
     * 用于同章 seek/已有真实尺寸的场景）。
     */
    private var pendingAnchorLanding: String? = null

    /**
     * Lands the current chapter at [anchor]'s block top when the anchor exists (else keeps the
     * fraction position). Returns true when the anchor actually placed the view, which is what
     * gives the documented precedence: anchor > landing > fraction.
     */
    private fun applyInitialAnchor(anchor: String?): Boolean {
        if (anchor == null) return false
        pendingAnchorLanding = anchor
        val d = activeDoc() ?: return false
        val offset = d.anchorOffset(anchor) ?: return false
        chapterScrolls[activeIndex] = offset.coerceIn(d.minScroll, d.maxScroll)
        return true
    }

    /**
     * Lands the current chapter at [landing]'s segment top (full-text-search hit): scrolls so that
     * the segment's top edge is at the viewport top.
     *
     * Resolution order is ordinal first, then a text-prefix scan, then [SegmentLanding.fallbackFraction];
     * the prefix check makes a stale ordinal harmless (a re-parsed chapter whose block count shifted
     * lands by text instead of at a random paragraph). Returns true when a segment was found.
     */
    private fun applyInitialLanding(landing: SegmentLanding?): Boolean {
        val request = landing ?: return false
        val d = activeDoc() ?: run {
            // No document yet (first open before a real size is known): keep the request in the one
            // deferral slot, so `onSizeChanged` consumes it exactly once together with the deferred
            // anchor/fraction and clears it. A single slot means a stale landing can never survive a
            // second size change (e.g. a rotation right after a search jump).
            deferredInitialLanding = request
            return false
        }
        val direct = d.segments.getOrNull(request.ordinal)
        val seg = if (direct != null && direct.textStartsWith(request.textPrefix)) {
            direct
        } else {
            d.segments.firstOrNull { it.textStartsWith(request.textPrefix) }
        }
        if (seg == null) {
            // No match at all: fall back to the plain fraction (never leave the view where a
            // previous chapter left it).
            chapterScrolls[activeIndex] = d.offsetForFraction(request.fallbackFraction)
            return false
        }
        chapterScrolls[activeIndex] = seg.docY.coerceIn(d.minScroll, d.maxScroll)
        return true
    }

    private fun buildDoc(doc: ChapterDoc, spec: ChapterSpec) {
        val cw = contentWidth()
        val vh = viewportHeight()
        // Heading spacing: ~1.3x the (body) line height, per the 1.2-1.5x guideline.
        val mult = effectiveLineSpacingMult
        val headingSpacing = (paint.textSize * mult * 1.3f).toInt()
        val startSpacer = (gestureConfig.chapterStartSpacerDp * gestureDensity).toInt()
        val endSpacer = (gestureConfig.chapterEndSpacerDp * gestureDensity).toInt()
        // Band the title block must keep free above its first row so the backward chapter-pull
        // indicator (progress line + badge + "上一章 · …" pill, anchored to this document's top)
        // can never overlap the title. Derived from the indicator's real geometry and the body
        // font size, so it stays correct for every 字号 / density / title length.
        val titleTopInset = indicatorGeometry.titleTopInsetPx(paint.textSize)
        // 段落间距改为**只依赖字号**的绝对像素（见 NovelTypography.paragraphGapPx）：
        // 旧实现是 `字号 × 行距 × paragraphSpacing/10`，把行距混进了段间距 —— 这正是
        // 「调行距时段间距跟着变、调段间距时段内行高也像变了」的根因。现在行距只作用于
        // StaticLayout 的行框，段间距只作用于块与块之间，两者正交。
        val paragraphSpacingScaled = NovelTypography.paragraphGapPx(paragraphSpacingPx, paint.textSize)
        doc.build(
            spec, paint, cw, width, vh,
            paragraphSpacingScaled, headingSpacing, mult, alignment,
            firstLineIndentCount, background, foreground, startSpacer, endSpacer,
            titleTopInset, gestureDensity, underlineStyle, conversionMode, pinyinEnabled,
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        // 尺寸变化（旋转/分屏）重建断行：选区段/字符坐标仍然有效，重排完成后按新几何重算矩形。
        // A size change invalidates the viewport-relative threshold and every laid-out document:
        // drop any in-flight pull so a stale offset can never survive a configuration change.
        cancelGesture()
        val oldFraction = fraction()
        // **横竖屏切换必须按「文本位置」还原，而不是按像素或比例**（0.0.2 需求 2）。
        //
        // 旧实现只保存 `oldFraction`（章内可滚动比例）。旋转后列宽变了 → 断行变了 →
        // 整章高度变了，同一个比例对应的**文字**已经不是原来那一段（尤其章节里图片多、
        // 段落长短不一时偏移很明显，用户看到的就是"转回竖屏后位置跑了一大截"）。
        // 这里在重建之前先按「段索引 + 行首字符偏移」捕获阅读锚点（与调字号用的是同一套
        // 机制，见 captureReadingAnchor / restoreReadingAnchorNow），重建后用它在**新几何**
        // 上定位同一行文字，因此横竖屏来回切换都能回到同一处。
        val rotationAnchor = docs[activeIndex]?.let { d ->
            if (d.buildComplete) captureReadingAnchor(d, chapterScrolls[activeIndex] ?: 0) else null
        }
        val pendingAnchor = pendingAnchorLanding
        // 尺寸变化会重建所有文档：屏幕外那份（按旧视口高度排的）与待还原锚点都已失效，
        // 必须一起丢弃，否则会在新尺寸下用旧视口几何还原位置（旋转即跳动）。
        discardPendingRelayout()
        docs.clear()
        // Size changes rebuild every document below, so nothing is stale any more. Clearing this
        // set is what keeps `docFor` from trying to rebuild an index whose documents were dropped.
        staleDocs.clear()
        // 尺寸变化必须重新排版（断行变了）。当前章**一次排完**：下面的 anchor / fraction →
        // offset 换算需要完整几何（`maxScroll`、`anchorOffset` 依赖整章高度），若只排一半，
        // 旋转/分屏后落点会算错，用户会看到阅读位置跳动。相邻章交给预排版泵分帧推进。
        //
        // 已知代价（审计记录 N-03）：段落极多的章节 + 旋转屏幕时，这一帧是整章排版。
        // 不改的理由：改成"分帧排完再定位"会让落点延迟到后续帧，期间的 anchor 依赖
        // `deferred*` 槽位（只有一个槽位，旋转紧接着搜索跳转时会覆盖），风险高于收益。
        for (spec in listOfNotNull(currentSpec, prevSpec, nextSpec)) {
            docs[spec.index] = ChapterDoc()
        }
        activeIndex = currentSpec?.index ?: activeIndex
        currentSpec?.let { spec ->
            docs[spec.index]?.let { doc ->
                buildDoc(doc, spec)
                doc.layoutToken = layoutTokenFor(spec)
            }
        }
        for (spec in listOfNotNull(prevSpec, nextSpec)) {
            if (spec.index == activeIndex) continue
            docs[spec.index]?.let { doc -> startDocLayout(doc, spec) }
        }
        if (activeIndex in docs) {
            val d = docs[activeIndex] ?: return
            // 首次布局：第一次 setContent 时视图尺寸未定（1px 布局的锚点偏移无效），
            // 这里用真实尺寸重建后重新应用锚点落点；无锚点时按原 fraction 恢复。
            //
            // 尺寸守卫生效时 `deferred*` 才是权威请求（`oldFraction` 此时恒为 0）。用完之后
            // 必须清空，否则下次旋转屏幕/尺寸变化会把旧位置再应用一次，覆盖用户已读到的位置。
            val anchor = pendingAnchor ?: deferredInitialAnchor
            val requestedFraction = if (deferredInitialFraction != null) {
                deferredInitialFraction!!
            } else {
                oldFraction
            }
            val anchorOffset = anchor?.let { d.anchorOffset(it) }
            if (anchorOffset != null) {
                chapterScrolls[activeIndex] = anchorOffset.coerceIn(d.minScroll, d.maxScroll)
                pendingAnchorLanding = null
            } else if (rotationAnchor != null) {
                // 横竖屏切换：用旋转前捕获的文本锚点在新几何上重新定位（优先于 fraction）。
                restoreReadingAnchorNow(d, rotationAnchor, requestedFraction)
            } else {
                chapterScrolls[activeIndex] = d.offsetForFraction(requestedFraction)
            }
            // Landing applies only when the anchor did not place the view (anchor > landing > fraction).
            if (anchorOffset == null) {
                applyInitialLanding(deferredInitialLanding)
            }
            deferredInitialFraction = null
            deferredInitialAnchor = null
            deferredInitialLanding = null
        }
        if (selection != null) syncSelectionAfterGeometryChange()
        tryConsumeExactLanding()
        notifyPosition()
        invalidate()
    }

    /**
     * Paints the page background from the selected theme only: a flat theme colour, or a
     * full-bleed picture for the TEXTURE theme. There is no independent grain overlay toggle;
     * background styling is controlled exclusively by the theme setting.
     */
    private fun drawBackground(canvas: Canvas) {
        // 用户自绘纹理主题：一整张等比铺满的图片，由主题设置选中时才生效。
        if (themeBackdrop) {
            val coverPaint = NovelThemeBackdrop.paintFor(resources, width, height)
            if (coverPaint != null) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), coverPaint)
                return
            }
            // 资源不可用：退回图片主色纯色，绝不闪白/留空。
            canvas.drawColor(NovelThemeBackdrop.FALLBACK_BACKGROUND)
            return
        }
        canvas.drawColor(background)
    }

    /**
     * 切换到「用户纹理背景」主题（[NovelReaderTheme.TEXTURE]）。
     */
    fun setThemeBackdrop(enabled: Boolean) {
        if (themeBackdrop == enabled) return
        themeBackdrop = enabled
        invalidate()
    }

    // --- drawing ------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        drawBackground(canvas)
        val d = activeDoc() ?: return
        if (!d.ready) {
            // 当前章还没排到第一批块（理论上只在极端的首帧发生）：立刻推进一片并请求下一帧，
            // 而不是画一张空白页。
            if (!d.buildStep(LAYOUT_STEP_NANOS)) postInvalidateOnAnimation()
            if (!d.ready) return
        }
        // **预渲染缓冲（0.0.2 需求 1）**：画之前先保证「视口 + 上下各约 2 行」已经排好。
        // 否则手指往下拖时，视口底部那一段还没排出来，等排版赶上时文字会成块冒出
        // （用户描述的"滑到一半文字突然出现"）。见 ensurePrerendered 的完整说明。
        ensurePrerendered(d, scrollOffset())
        if (!d.buildComplete) {
            // 当前章还有块没排完：继续按预算推进（**不是**整章一次排完）。
            postInvalidateOnAnimation()
            kickLayoutPump()
        }
        val pulling = gesture.state == ChapterGestureState.DRAGGING ||
            gesture.state == ChapterGestureState.ARMED ||
            gesture.state == ChapterGestureState.RETURNING
        val transitioning = gesture.state == ChapterGestureState.TRANSITIONING
        val e = when {
            pulling -> gesture.effectiveDrag
            transitioning -> gesture.transitionOffset
            else -> 0f
        }
        if (e <= 0f || (!pulling && !transitioning)) {
            drawDoc(canvas, d, scrollOffset())
            // 选择高亮与手柄压在正文之上（需求 5）。只在有选择时执行，零成本。
            drawSelection(canvas)
            return
        }
        // 翻章拉动/过渡帧里正文整体平移了 e：此时绝不画未平移的选区高亮，避免画在错位文字上。
        // Chapter pull in flight: only the current chapter is displaced (rubber-band). The seam
        // that opens below (forward) or above (backward) stays plain background while the finger
        // is down — the neighbouring chapter is *not* revealed during the drag. It enters only
        // once the finger is released past the threshold, when the spatial transition slides it
        // in from the seam side (continuous hand-over, no flash).
        val seamY: Float
        if (gesture.direction >= 0) {
            drawDoc(canvas, d, scrollOffset() + e.roundToInt())
            if (transitioning) {
                gestureTarget()?.let { drawDoc(canvas, it, (e - viewportHeight()).roundToInt()) }
            }
            // Seam = the current chapter's content bottom after the pull. For chapters shorter
            // than the viewport this is `contentHeight`, not the viewport, so the indicator
            // always hugs the actual content instead of floating in empty space. When a short
            // chapter has been pulled completely past the top edge, the indicator stays pinned
            // to the top so the armed state never disappears mid-pull.
            seamY = (topPad + d.contentHeight.coerceAtMost(viewportHeight()) - e)
                .coerceAtLeast(topPad.toFloat())
        } else {
            drawDoc(canvas, d, scrollOffset() - e.roundToInt())
            if (transitioning) {
                gestureTarget()?.let { drawDoc(canvas, it, (it.contentHeight - e).roundToInt()) }
            }
            seamY = topPad + e
        }
        val fade = if (transitioning) {
            1f - gesture.transitionProgress
        } else {
            smoothStep(0f, 0.45f, gesture.progress)
        }
        drawGestureIndicator(canvas, seamY, fade)
    }

    /**
     * 画一行**两端对齐**的文字：把这一行按字符均匀拉伸到 [Layout.getWidth] 满宽。
     *
     * 做法是逐字绘制并累加额外间距（不改字形、不缩放），因此：
     * - 文字形状完全不变，只是字间空隙略微变大（这正是两端对齐的视觉效果）；
     * - 行尾正好贴到列右边界，右边缘变得整齐；
     * - 只在"还没有满行"的行上调用（段落最后一行保持自然长度）。
     *
     * 整行本来就填满列宽时（中文常态）额外间距为 0，绘制结果与左对齐完全一致 ——
     * 所以打开两端对齐不会让中文正文变丑，只会让原本参差的右边缘变整齐。
     *
     * 性能：每个可见未满行每帧都要执行一次。旧实现逐字符 `measureText`（每字符一次 JNI，
     * 一屏约数百次）+ 逐字符 drawText；现在字符宽度用一次 `getTextWidths` 批量取回
     * （1 次 JNI），drawText 保持逐字符（按 x 逐字定位必须如此）。批量宽度与逐字符
     * measureText 在 CJK 上逐字相同；西文带 kerning 的字体里批量宽度来自整行 shaping，
     * 与 `natural`（也是整行 measure）严格一致，字符落点反而更准（累积宽度恰好等于
     * natural，行尾精确贴边）。
     */
    private fun drawJustifiedLine(
        canvas: Canvas,
        layout: StaticLayout,
        line: Int,
        start: Int,
        end: Int,
        baseline: Float,
        paint: TextPaint,
    ) {
        // 行尾的换行符不参与宽度计算（否则会多算一格空白）。
        var last = end
        while (last > start && (layout.text[last - 1] == '\n' || layout.text[last - 1] == ' ')) last--
        if (last <= start) {
            canvas.drawText(layout.text, start, end, layout.getLineLeft(line), baseline, paint)
            return
        }
        val natural = paint.measureText(layout.text, start, last)
        val avail = layout.width - layout.getLineLeft(line)
        val extra = avail - natural
        // 只有"明显没满"的行才拉伸；已经基本满行时保持原样，避免无意义的亚像素抖动。
        if (extra < paint.textSize * 0.5f) {
            canvas.drawText(layout.text, start, end, layout.getLineLeft(line), baseline, paint)
            return
        }
        val gaps = (last - start - 1).coerceAtLeast(1)
        val step = extra / gaps
        val count = last - start
        // 复用缓冲，避免滚动期间每行每帧都分配（跨行/跨帧共享，同一帧内逐行覆盖）。
        if (justifiedWidthsBuf.size < count) {
            justifiedWidthsBuf = FloatArray(count.coerceAtLeast(128))
        }
        paint.getTextWidths(layout.text, start, last, justifiedWidthsBuf)
        var x = layout.getLineLeft(line)
        var i = start
        var w = 0
        while (i < last) {
            canvas.drawText(layout.text, i, i + 1, x, baseline, paint)
            x += justifiedWidthsBuf[w] + step
            i++
            w++
        }
    }

    /** 两端对齐行的字符宽度复用缓冲（见 [drawJustifiedLine]）。仅主线程访问。 */
    private var justifiedWidthsBuf: FloatArray = FloatArray(128)

    /**
     * Draws one laid-out body line and its optional reading decorations.
     *
     * Justification and decoration share the same per-glyph run so underline lengths and pinyin
     * centres follow the *actual* stretched positions, not the natural (unstretched) layout. When
     * both options are off this has exactly the original drawText path.
     */
    private fun drawBodyLine(
        canvas: Canvas,
        layout: Layout,
        line: Int,
        start: Int,
        end: Int,
        baseline: Float,
        lineTop: Float,
        paint: TextPaint,
        seg: TextSegment,
        segmentIndex: Int,
        justify: Boolean,
    ) {
        val text = layout.text
        var last = end
        while (last > start && (text[last - 1] == '\n' || text[last - 1] == ' ')) last--
        if (last <= start) {
            canvas.drawText(text, start, end, layout.getLineLeft(line), baseline, paint)
            return
        }
        val naturalWidth = paint.measureText(text, start, last)
        val extra = layout.width - layout.getLineLeft(line) - naturalWidth
        // Keep this decision identical to justifiedGlyphStarts()/NovelGlyphGeometry so the
        // renderer, hit-testing, selection rectangles and handles share one glyph geometry.
        val stretch = NovelGlyphGeometry.shouldStretch(
            justify = justify,
            layoutWidth = layout.width,
            lineLeft = layout.getLineLeft(line),
            naturalWidth = naturalWidth,
            textSize = paint.textSize,
        )

        if (!stretch) {
            canvas.drawText(text, start, end, layout.getLineLeft(line), baseline, paint)
            drawDecorationsByLayout(
                canvas, layout, line, maxOf(start, seg.bodyStart), last, baseline, lineTop, paint, seg,
            )
            drawUnifiedLineUnderlines(canvas, layout, line, baseline, paint, seg, segmentIndex)
            return
        }

        val count = last - start
        val step = NovelGlyphGeometry.step(extra, count)
        if (justifiedWidthsBuf.size < count) {
            justifiedWidthsBuf = FloatArray(count.coerceAtLeast(128))
        }
        paint.getTextWidths(text, start, last, justifiedWidthsBuf)
        var x = layout.getLineLeft(line)
        var i = start
        var w = 0
        while (i < last) {
            val charWidth = justifiedWidthsBuf[w]
            canvas.drawText(text, i, i + 1, x, baseline, paint)
            if (i >= seg.bodyStart) {
                drawPinyin(
                    canvas = canvas,
                    seg = seg,
                    paint = paint,
                    startX = x,
                    endX = x + charWidth,
                    lineTop = lineTop,
                    pinyin = seg.pinyin?.getOrNull(i),
                )
            }
            x += charWidth + step
            i++
            w++
        }
        drawUnifiedLineUnderlines(canvas, layout, line, baseline, paint, seg, segmentIndex)
    }

    /**
     * 全局下划线与批注下划线共用的唯一渲染入口：
     * - 形态由全局下划线样式决定；批注范围内只替换颜色（全局未开启时画批注色的 SINGLE 单实线）；
     * - 批注覆盖范围与周围无批注范围按 [NoteUnderlineResolver] 切分为互不重叠的区间，逐段画一次线，
     *   绝不叠加第二条线，也不会再退化成小圆点。
     */
    private fun drawUnifiedLineUnderlines(
        canvas: Canvas,
        layout: Layout,
        line: Int,
        baseline: Float,
        paint: TextPaint,
        seg: TextSegment,
        segmentIndex: Int,
    ) {
        val lineStart = layout.getLineStart(line)
        var lineEnd = layout.getLineEnd(line)
        while (lineEnd > lineStart && (layout.text[lineEnd - 1] == '\n' || layout.text[lineEnd - 1] == '\r')) lineEnd--
        // 不能用 lineStart 夹 bodyStart：首行 lineStart 常为 0（小于排版前缀 bodyStart），会把 bodyStart 压成 0，
        // 使 raw 偏移映射 display 偏移时漏掉首行缩进长度，导致下划线左移且宽度缩水。
        val bodyStart = seg.bodyStart.coerceIn(0, layout.text.length)
        val runStart = maxOf(lineStart, bodyStart)
        if (lineEnd <= runStart || seg.rawText.isEmpty()) return
        val noteSpans = noteUnderlineResolverBuckets[segmentIndex]
        val hasNotes = !noteSpans.isNullOrEmpty()
        val globalStyle = seg.underlineStyle
        if (globalStyle == NovelUnderlineStyle.NONE && !hasNotes) return

        val rawStart = (runStart - bodyStart).coerceIn(0, seg.rawText.length)
        val rawEnd = (lineEnd - bodyStart).coerceIn(rawStart, seg.rawText.length)
        if (rawEnd <= rawStart) return
        val defaultGlobalColor = withAlpha(paint.color, 0.88f)
        // 以屏幕左缘（canvas 当前坐标系下映射到 screenX=0 的局部坐标）作为整行统一的虚线相位原点：
        // 不同分段 / 空格两侧 / 批注内外所有切片共享同一绝对相位网格，虚线严格等长等距、跨段不错位。
        canvas.getMatrix(underlinePhaseMatrix)
        underlinePhaseMatrix.getValues(underlinePhaseValues)
        val phaseScale = underlinePhaseValues[android.graphics.Matrix.MSCALE_X].takeIf { kotlin.math.abs(it) > 1e-4f } ?: 1f
        val localPhaseOriginX = (0f - underlinePhaseValues[android.graphics.Matrix.MTRANS_X]) / phaseScale
        val resolved = tachiyomi.domain.novel.annotation.NoteUnderlineResolver.splitRunUnderline(
            runStartUtf16 = rawStart,
            runEndUtf16 = rawEnd,
            globalStyle = globalStyle,
            globalColorArgb = defaultGlobalColor,
            noteSpans = noteSpans.orEmpty(),
        )
        for (part in resolved) {
            if (!part.visible) continue
            val fromDisp = (part.startUtf16 + bodyStart).coerceIn(runStart, lineEnd)
            val toDisp = (part.endUtf16 + bodyStart).coerceIn(fromDisp, lineEnd)
            if (toDisp <= fromDisp) continue
            if (!computeMarkX(seg, layout, line, fromDisp, toDisp)) continue
            val left = markXBuf[0]
            val right = markXBuf[1]
            val overlapsNote = hasNotes && noteSpans!!.any {
                part.startUtf16 < it.endUtf16 && part.endUtf16 > it.startUtf16
            }
            drawUnderlineRun(
                canvas = canvas,
                startX = left,
                endX = right,
                baseline = baseline,
                textSize = paint.textSize,
                style = part.style,
                colorOverride = if (overlapsNote) part.colorArgb else null,
                dashPhaseOriginX = localPhaseOriginX,
                placement = underlineLinePlacement(seg, layout, line, part.style),
            )
        }
    }

    private fun drawDecorationsByLayout(
        canvas: Canvas,
        layout: Layout,
        line: Int,
        start: Int,
        last: Int,
        baseline: Float,
        lineTop: Float,
        paint: TextPaint,
        seg: TextSegment,
    ) {
        val pinyin = seg.pinyin ?: return
        val text = layout.text
        val lineEnd = layout.getLineEnd(line)
        var i = start
        while (i < last) {
            val cp = Character.codePointAt(text, i)
            val n = Character.charCount(cp)
            val a = layout.getPrimaryHorizontal(i)
            val next = (i + n).coerceAtMost(text.length)
            val b = if (next >= lineEnd) {
                a + paint.measureText(text, i, next)
            } else {
                layout.getPrimaryHorizontal(next)
            }
            drawPinyin(
                canvas = canvas,
                seg = seg,
                paint = paint,
                startX = minOf(a, b),
                endX = maxOf(a, b),
                lineTop = lineTop,
                pinyin = pinyin.getOrNull(i),
            )
            i += n
        }
    }

    private fun drawPinyin(
        canvas: Canvas,
        seg: TextSegment,
        paint: TextPaint,
        startX: Float,
        endX: Float,
        lineTop: Float,
        pinyin: String?,
    ) {
        if (pinyin == null) return
        pinyinPaint.textSize = seg.pinyinSizePx
        pinyinPaint.typeface = paint.typeface
        pinyinPaint.color = withAlpha(paint.color, 0.80f)
        // The scaled line top includes this line's annotation band for lines after the
        // first (see LineGeometry); the band spans the space just ABOVE lineTop, so draw
        // the syllable there, never over the Han glyph. Line 0 uses the paragraph's top
        // gap; its body baseline is unchanged, so toggling pinyin never shifts the text.
        val pinyinBaseline = lineTop - seg.pinyinLineExtraPx + seg.pinyinSizePx
        canvas.drawText(pinyin, (startX + endX) / 2f, pinyinBaseline, pinyinPaint)
    }

    /**
     * Paints one underline style for one contiguous non-whitespace run on one line.
     *
     * All styles now use the real left/right glyph edges accumulated by the caller: a single
     * rule (or one dashed/wavy pattern) spans from the first body glyph to the last one and
     * crosses spaces without restarting at glyph boundaries. Line wrapping is naturally handled
     * one line at a time by [drawBodyLine]; no underline can bridge two lines or paragraphs.
     *
     * Dashed styles use equal, full-length dashes and a fixed horizontal gap. The pattern is
     * centred in the run and never draws a clipped partial dash, so no dash looks shorter than
     * another and the pattern is independent of character widths or spaces.
     */
    private fun drawUnderlineRun(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        baseline: Float,
        textSize: Float,
        style: NovelUnderlineStyle,
        colorOverride: Int? = null,
        dashPhaseOriginX: Float? = null,
        placement: NovelUnderlineGeometry.RulePlacement,
    ) {
        if (endX - startX <= 0.01f) return
        underlinePaint.color = if (colorOverride != null) {
            colorOverride or 0xFF000000.toInt()
        } else {
            withAlpha(paint.color, 0.88f)
        }
        val stroke = NovelUnderlineGeometry.strokeWidth(textSize)
        val y = baseline + placement.center
        underlinePaint.strokeWidth = stroke
        // Flat dash ends are the common dashed-underline look and make the nominal dash/gap
        // lengths match the painted ink; a round cap would extend each dash into its gap.
        underlinePaint.strokeCap = if (style.isDashed) {
            Paint.Cap.BUTT
        } else {
            Paint.Cap.ROUND
        }
        when (style) {
            NovelUnderlineStyle.SINGLE -> canvas.drawLine(startX, y, endX, y, underlinePaint)
            NovelUnderlineStyle.DOUBLE -> {
                val gap = placement.rowGap
                canvas.drawLine(startX, y - gap, endX, y - gap, underlinePaint)
                canvas.drawLine(startX, y + gap, endX, y + gap, underlinePaint)
            }
            NovelUnderlineStyle.DASHED, NovelUnderlineStyle.DOUBLE_DASHED -> {
                val dash = NovelUnderlineGeometry.dashLength(stroke, textSize)
                val dashGap = NovelUnderlineGeometry.dashGap(stroke, textSize)
                val origin = dashPhaseOriginX ?: startX
                val intervals = NovelUnderlineGeometry.dashIntervalsInRange(startX, endX, origin, dash, dashGap)
                val rowGap = if (style == NovelUnderlineStyle.DOUBLE_DASHED) placement.rowGap else 0f
                for ((sx, ex) in intervals) {
                    if (rowGap > 0f) {
                        // Both rows of DOUBLE_DASHED use the exact same dash x-extents.
                        canvas.drawLine(sx, y - rowGap, ex, y - rowGap, underlinePaint)
                        canvas.drawLine(sx, y + rowGap, ex, y + rowGap, underlinePaint)
                    } else {
                        canvas.drawLine(sx, y, ex, y, underlinePaint)
                    }
                }
            }
            NovelUnderlineStyle.WAVY -> {
                val period = NovelUnderlineGeometry.wavePeriod(stroke, textSize)
                val amplitude = placement.rowGap
                val step = NovelUnderlineGeometry.waveStep(textSize)
                // One continuous wave across the whole line run (spaces included), with a
                // stable phase from the first body glyph instead of restarting per character.
                var x = startX
                var prevY = y
                while (x < endX) {
                    val nextX = minOf(x + step, endX)
                    val nextY = y + kotlin.math.sin(((nextX - startX) / period) * (2.0 * kotlin.math.PI))
                        .toFloat() * amplitude
                    canvas.drawLine(x, prevY, nextX, nextY, underlinePaint)
                    x = nextX
                    prevY = nextY
                }
            }
            NovelUnderlineStyle.NONE -> Unit
        }
    }

    /** Draws one chapter document with its content scrolled to [viewTop] (may be negative). */
    private fun drawDoc(canvas: Canvas, d: ChapterDoc, viewTop: Int) {
        val vh = viewportHeight()
        val viewBottom = viewTop + vh

        // 0) title block: kicker / main / subtitle + the hairline rules between them. Rows are
        //    centred StaticLayouts over the body text column, so they use the same translate-then-
        //    draw shape as the segments below (one canvas.save/restore per row, no allocation).
        d.title?.let { title ->
            val overscanPx = prerenderBufferPx()
            for (row in title.rows) {
                val layout = row.layout ?: continue
                if (row.docY + row.height <= viewTop - overscanPx || row.docY >= viewBottom + overscanPx) continue
                val rowPaint = row.paint ?: paint
                val first = layout.getLineForVertical((viewTop - row.docY).coerceAtLeast(0))
                val last = layout.getLineForVertical(
                    (viewTop - row.docY + vh).coerceAtMost(layout.height - 1).coerceAtLeast(0),
                )
                val lines = LineGeometry.overscanLineRange(
                    first,
                    last,
                    layout.lineCount,
                    PRERENDER_BUFFER_LINES_UP,
                    PRERENDER_BUFFER_LINES,
                )
                if (lines.isEmpty()) continue
                canvas.save()
                canvas.translate(row.columnLeft, (topPad + row.docY - viewTop).toFloat())
                // 不按行框裁剪：标题字号最大、超出行的墨迹最多，行框裁剪会削掉 ascender/serif。
                // 视口上下各约 2 行也真实绘制，只由屏幕（View）边界自然裁剪。
                for (line in lines) {
                    canvas.drawText(
                        layout.text,
                        layout.getLineStart(line),
                        layout.getLineEnd(line),
                        layout.getLineLeft(line),
                        layout.getLineBaseline(line).toFloat(),
                        rowPaint,
                    )
                }
                canvas.restore()
            }
            // No hairlines: the title block is pure typography + whitespace (user request).
        }

        // 1) 文字段：逐行窗口绘制。
        //
        // 这里**不使用 StaticLayout 的行距功能**：段内保存的是「自然断行」（mult=1）的 layout，
        // 行距作为倍数在绘制时换算（见 NaturalLineGeometry）。好处是行距变化完全不需要重排，
        // 而且几何与 setLineSpacing 的语义精确一致：
        //   实际行顶 = mult × 自然行顶；行内文字偏移不变。
        val overscanPx = prerenderBufferPx()
        bookmarkIconScreenRects.clear()
        for ((segmentIndex, seg) in d.segments.withIndex()) {
            val segBottom = seg.docY + seg.height
            // 视口外但落在上下缓冲带里的段也要进入窗口：它们的边缘行会被绘制，只是被屏幕边界裁掉。
            if (segBottom <= viewTop - overscanPx || seg.docY >= viewBottom + overscanPx) continue
            val natural = seg.natural ?: continue
            val layout = natural.layout
            val segPaint = seg.paint ?: paint
            val leftEdge = hPad + seg.indentLeftPx
            val mult = seg.lineSpacingMult
            val extra = seg.pinyinLineExtraPx
            // 视口行窗口必须按带 pinyin band 的真实几何反查，不能再用 offset / mult 的旧逆运算。
            val first = lineAtScaledOffset(
                layout,
                mult,
                extra,
                (viewTop - seg.docY).toFloat(),
            )
            val last = lineAtScaledOffset(
                layout,
                mult,
                extra,
                (viewTop - seg.docY + vh).toFloat(),
            )
            // 真实 overscan：视口上下各多画约 2 行（用真实行数，而不是估算像素）。
            val lines = LineGeometry.overscanLineRange(
                first,
                last,
                layout.lineCount,
                PRERENDER_BUFFER_LINES_UP,
                PRERENDER_BUFFER_LINES,
            )
            if (lines.isEmpty()) continue
            canvas.save()
            // document Y (seg.docY) -> screen Y (topPad) after scrolling by [viewTop]
            canvas.translate(leftEdge.toFloat(), (topPad + seg.docY - viewTop).toFloat())
            // 不按行框裁剪：窗口内所有行都真实绘制。屏幕外的部分由 View 按屏幕边界自然裁剪，
            // 屏幕内边缘处的下伸笔画/ascender 也因此不会被行框或旧的行窗口削掉。
            if (persistentHighlightBuckets.isNotEmpty() ||
                bookmarkMarkerBuckets.isNotEmpty() ||
                activeFlashSpans.isNotEmpty()
            ) {
                // 持久高亮与批注标记画在正文 drawBodyLine 之前（段局部坐标），临时选区仍最后最上层。
                drawSegmentMarks(canvas, segmentIndex, seg, layout, lines, mult, extra)
            }
            for (line in lines) {
                val ls = layout.getLineStart(line)
                val le = layout.getLineEnd(line)
                // 行顶按 mult 换算；行内 baseline 相对行顶的偏移不随 mult 变化。
                val baseline = LineGeometry.scaledBaseline(
                    layout.getLineTop(line),
                    layout.getLineBaseline(line),
                    mult,
                    extra,
                    line,
                )
                val lineTop = LineGeometry.scaledLineTop(layout.getLineTop(line), mult, extra, line)
                // 两端对齐：段落**最后一行**不拉伸（那是段尾，本来就该短），其余行拉满列宽。
                val isLastLine = layout.getLineEnd(line) >= layout.text.length ||
                    layout.getLineStart(line + 1) >= layout.text.length ||
                    layout.text.getOrNull((layout.getLineEnd(line) - 1).coerceAtLeast(0)) == '\n'
                drawBodyLine(
                    canvas = canvas,
                    layout = layout,
                    line = line,
                    start = ls,
                    end = le,
                    baseline = baseline,
                    lineTop = lineTop,
                    paint = segPaint,
                    seg = seg,
                    segmentIndex = segmentIndex,
                    justify = justifyText && !isLastLine,
                )
            }
            canvas.restore()
            // Heading divider: kept for genuine *content* headings (a scene title inside the
            // chapter). The chapter's own leading heading run is excluded — that run is the
            // chapter title area, and the user requires it to carry no decorative rules at all
            // (it is normally absorbed by the title block anyway; this guard covers the case where
            // a chapter head is rendered but not absorbed, so no line can ever reappear there).
            if (seg.isHeading && !seg.isChapterHead) {
                val dividerY = (topPad + seg.docY + seg.height - viewTop).toFloat()
                if (dividerY >= topPad.toFloat() && dividerY <= (topPad + vh).toFloat()) {
                    transitionPaint.color = blend(background, foreground, 0.30f)
                    canvas.drawRect(
                        (hPad + seg.indentLeftPx).toFloat(),
                        dividerY,
                        (width - hPad).toFloat(),
                        dividerY + 1.5f,
                        transitionPaint,
                    )
                }
            }
        }

        // 1.5) horizontal rules (`<hr/>`): a divider line across the text column
        for (rule in d.rules) {
            if (rule.docY > viewBottom || rule.docY + rule.height < viewTop) continue
            val y = (topPad + rule.docY - viewTop).toFloat()
            transitionPaint.color = blend(background, foreground, 0.30f)
            canvas.drawRect(
                hPad.toFloat(),
                y,
                (width - hPad).toFloat(),
                y + rule.height.toFloat(),
                transitionPaint,
            )
        }

        // 2) images: full content width, aspect preserved
        for (img in d.images) {
            val imgBottom = img.docY + img.height
            if (imgBottom <= viewTop || img.docY >= viewBottom) continue
            val bmp = img.bitmap
            // Draw only the visible band of the image (src/dst sub-rects): for a tall full-page
            // image this cuts per-frame scaling work to ~one viewport, instead of the whole bitmap.
            val bandTop = maxOf(img.docY, viewTop)
            val bandBottom = minOf(imgBottom, viewBottom)
            val dstTop = (bandTop - viewTop + topPad).toFloat()
            val dstBottom = (bandBottom - viewTop + topPad).toFloat()
            if (bmp != null) {
                // Map the visible band into the bitmap's own coordinates (aspect is preserved by
                // inSampleSize decoding, so this is an exact proportional slice).
                val srcTop = ((bandTop - img.docY).toLong() * bmp.height / img.height).toInt()
                val srcBottom = ((bandBottom - img.docY).toLong() * bmp.height / img.height).toInt()
                    .coerceAtLeast(srcTop + 1)
                imageSrcRect.set(0, srcTop, bmp.width, srcBottom)
                imageDstRect.set(0, dstTop.toInt(), width, dstBottom.toInt())
                canvas.drawBitmap(bmp, imageSrcRect, imageDstRect, imagePaint)
            } else {
                transitionPaint.color = blend(background, foreground, 0.10f)
                canvas.drawRect(
                    0f,
                    dstTop,
                    width.toFloat(),
                    dstBottom,
                    transitionPaint,
                )
                transitionPaint.color = blend(background, foreground, 0.45f)
                canvas.drawRect(
                    0f,
                    dstTop,
                    width.toFloat(),
                    dstTop + 3f,
                    transitionPaint,
                )
            }
        }
    }

    /**
     * Threshold indicator drawn in the seam between the outgoing and the incoming chapter: a
     * progress line across the text column, a circular progress badge (a *gesture state* indicator,
     * never a spinner: the arc only fills with the pull) and the target chapter's title once the
     * pull is meaningful. [fade] is 0..1 and drives the whole overlay.
     */
    private fun drawGestureIndicator(canvas: Canvas, seamY: Float, fade: Float) {
        if (fade <= 0.02f || seamY.isNaN()) return
        // Only a real pull towards a neighbouring chapter gets the threshold indicator: at a book
        // edge the boundary merely bounces, and a progress ring that can never arm would mislead.
        if (gesture.mode != ChapterGestureMode.PULL) return
        val progress = gesture.progress
        val cx = width / 2f
        val cy = seamY + indicatorGeometry.offset
        // 1) threshold progress line
        val lineHalf = indicatorGeometry.lineHalf
        gesturePaint.color = withAlpha(blend(background, foreground, 0.20f), fade * 0.9f)
        canvas.drawRect(
            hPad.toFloat(),
            cy - lineHalf,
            (width - hPad).toFloat(),
            cy + lineHalf,
            gesturePaint,
        )
        if (progress > 0f) {
            gesturePaint.color = withAlpha(accentColor, fade)
            canvas.drawRect(
                hPad.toFloat(),
                cy - lineHalf,
                hPad + (width - 2 * hPad) * progress,
                cy + lineHalf,
                gesturePaint,
            )
        }
        // 2) badge (opaque disc so seam text never bleeds through the ring)
        val indicatorRadius = indicatorGeometry.radius
        val indicatorStroke = indicatorGeometry.stroke
        gesturePaint.color = withAlpha(background, fade * 0.92f)
        canvas.drawCircle(cx, cy, indicatorRadius + indicatorStroke, gesturePaint)
        gestureRingPaint.strokeWidth = indicatorStroke
        gestureRingPaint.color = withAlpha(blend(background, foreground, 0.25f), fade)
        canvas.drawCircle(cx, cy, indicatorRadius, gestureRingPaint)
        gestureArcRect.set(cx - indicatorRadius, cy - indicatorRadius, cx + indicatorRadius, cy + indicatorRadius)
        gestureRingPaint.color = withAlpha(accentColor, fade)
        canvas.drawArc(gestureArcRect, -90f, 360f * progress, false, gestureRingPaint)
        // Centre dot grows with the pull; armed adds a quiet outer halo (no rotation, no noise).
        gesturePaint.color = withAlpha(accentColor, fade * (0.20f + 0.80f * progress))
        canvas.drawCircle(cx, cy, indicatorRadius * (0.18f + 0.22f * progress), gesturePaint)
        if (gesture.armed) {
            gestureRingPaint.strokeWidth = indicatorStroke * 0.6f
            gestureRingPaint.color = withAlpha(accentColor, fade * 0.35f)
            canvas.drawCircle(
                cx,
                cy,
                indicatorRadius + indicatorStroke * ChapterPullIndicatorGeometry.ARMED_HALO_STROKE_FACTOR,
                gestureRingPaint,
            )
        }
        // 3) target chapter label
        if (progress < gestureConfig.indicatorLabelMinProgress) return
        val prefix = if (gesture.direction >= 0) nextLabelPrefix else prevLabelPrefix
        val title = gestureTargetTitle?.takeIf { it.isNotBlank() }
        val label = if (title != null) "$prefix · $title" else prefix
        if (label.isBlank()) return
        val labelAlpha = smoothStep(
            gestureConfig.indicatorLabelMinProgress,
            gestureConfig.indicatorLabelMinProgress + 0.25f,
            progress,
        ) * fade
        if (labelAlpha <= 0.02f) return
        gestureLabelPaint.textSize = indicatorGeometry.labelSizePx(paint.textSize)
        gestureLabelPaint.color = withAlpha(foreground, labelAlpha)
        val maxWidth = (width - 2 * hPad) * gestureConfig.indicatorLabelMaxWidthFraction
        val shown = TextUtils.ellipsize(label, gestureLabelPaint, maxWidth, TextUtils.TruncateAt.END)
        val textWidth = gestureLabelPaint.measureText(shown, 0, shown.length)
        // Geometry comes from the SAME source the title block reserves space from
        // (ChapterPullIndicatorGeometry), so the pill can never overlap the chapter title again.
        val baseline = cy + indicatorGeometry.labelBaselineFromCenterPx(paint.textSize)
        val padH = 10f * gestureDensity
        val padV = indicatorGeometry.labelPadVPx()
        gestureLabelRect.set(
            cx - textWidth / 2f - padH,
            baseline - gestureLabelPaint.textSize - padV,
            cx + textWidth / 2f + padH,
            baseline + padV,
        )
        gesturePaint.color = withAlpha(background, labelAlpha * 0.92f)
        canvas.drawRoundRect(gestureLabelRect, padV * 2f, padV * 2f, gesturePaint)
        canvas.drawText(shown, 0, shown.length, cx - textWidth / 2f, baseline, gestureLabelPaint)
    }

    private fun blend(bg: Int, fg: Int, ratio: Float): Int {
        val br = Color.red(bg)
        val bgG = Color.green(bg)
        val bb = Color.blue(bg)
        val fr = Color.red(fg)
        val fgG = Color.green(fg)
        val fb = Color.blue(fg)
        val r = (br + (fr - br) * ratio).toInt().coerceIn(0, 255)
        val g = (bgG + (fgG - bgG) * ratio).toInt().coerceIn(0, 255)
        val b = (bb + (fb - bb) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    /** Scales [color]'s existing alpha by [factor] (0..1). */
    private fun withAlpha(color: Int, factor: Float): Int {
        val a = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // --- chapter-pull gesture ----------------------------------------------

    /**
     * Document of the chapter being pulled in: live from [docFor] (which rebuilds it when a
     * typography change invalidated it), else the captured snapshot.
     */
    private fun gestureTarget(): ChapterDoc? = docFor(gestureTargetIndex) ?: gestureTargetSnapshot

    /**
     * Starts a pull in [direction] (+1 = next chapter). Returns false when no pull is possible
     * (no neighbouring chapter and bouncing disabled), in which case the caller keeps the legacy
     * hard-cut boundary behaviour.
     */
    private fun tryStartGesture(direction: Int, initialRaw: Float): Boolean {
        val target = activeIndex + direction
        // docFor (not docs[...]) so a neighbour invalidated by a typography change is laid out with
        // the CURRENT settings before the user starts pulling it in.
        val targetDoc = docFor(target)
        gesture.begin(
            direction = direction,
            viewportHeightPx = viewportHeight().toFloat(),
            hasTarget = targetDoc != null,
            initialRaw = initialRaw,
        )
        if (gesture.mode == ChapterGestureMode.DISABLED) {
            gesture.reset()
            return false
        }
        gestureTargetIndex = target
        gestureTargetSnapshot = targetDoc
        gestureTargetTitle = if (direction > 0) currentSpec?.nextTitle else currentSpec?.prevTitle
        invalidate()
        return true
    }

    /** Finger travel (px) resolved into the current pull direction (positive = pulling further). */
    private fun gesturePullDelta(dy: Float): Float = -dy * gesture.direction

    /** Release velocity (px/s) resolved into the current pull direction. */
    private fun gesturePullVelocity(velocityY: Float): Float = -velocityY * gesture.direction

    private fun beginGestureSpringBack(velocity: Float) {
        gesture.startSpringBack(velocity)
        gestureFrameNanos = 0L
        postOnAnimation(springRunnable)
        invalidate()
    }

    private fun beginGestureTransition(velocity: Float) {
        stopFling()
        gesture.startTransition(velocity)
        gestureFrameNanos = 0L
        postOnAnimation(transitionRunnable)
        invalidate()
    }

    /**
     * Commits the chapter switch at the end of the spatial transition. The incoming document is
     * already laid out and drawn exactly at its landing position, so the frame is unchanged: the
     * switch is invisible, only the reading position moves to the new chapter.
     */
    private fun finishGestureTransition() {
        removeCallbacks(transitionRunnable)
        val target = gestureTargetIndex
        val forward = gesture.direction > 0
        val d = docFor(target)
        if (d == null) {
            // The neighbour document vanished mid-transition (window rebuilt): fall back to the
            // ViewModel-driven load instead of committing a chapter with no layout.
            clearSelection(reason = "chapter_switch")
            gesture.reset()
            // 手势已结束：快照兜底不再有意义。不清空会让一份完整的章节文档
            // （全部 StaticLayout + 可能数 MB 的插图位图）在 docs 被裁剪后仍被本字段持有，
            // 直到下一次手势覆盖 —— 图片多的 EPUB 相当于常驻多一章内存（审计 P-4）。
            gestureTargetSnapshot = null
            invalidate()
            onChapterRequested(target, forward)
            return
        }
        clearSelection(reason = "chapter_switch")
        chapterScrolls[activeIndex] = scrollOffset()
        activeIndex = target
        // 换章：上一章的"屏幕外重排 + 待还原锚点"对新章毫无意义，立即作废（P1-1）。
        discardPendingRelayout()
        chapterScrolls[activeIndex] = if (forward) {
            0
        } else {
            (d.contentHeight - viewportHeight()).coerceAtLeast(d.minScroll)
        }
        edgeConsumedInGesture = true
        gesture.reset()
        // 手势已结束，目标文档已成当前文档（由 docs 窗口正常管理）：释放快照引用。
        gestureTargetSnapshot = null
        // Report the derived index + fraction so the ViewModel updates the current chapter and
        // commits the reading position (progress is never touched while the pull is in flight).
        notifyPosition()
        invalidate()
    }

    private fun cancelGesture() {
        removeCallbacks(springRunnable)
        removeCallbacks(transitionRunnable)
        if (gesture.state != ChapterGestureState.IDLE) {
            gesture.reset()
            // 手势取消（回弹/拖出屏幕）：释放目标文档快照，理由同 finishGestureTransition。
            gestureTargetSnapshot = null
            invalidate()
        }
    }

    private val springRunnable = object : Runnable {
        override fun run() {
            if (gesture.state != ChapterGestureState.RETURNING) return
            val now = System.nanoTime()
            val dt = if (gestureFrameNanos == 0L) 1f / 60f else ((now - gestureFrameNanos) / 1_000_000_000f)
            gestureFrameNanos = now
            if (gesture.stepSpring(dt.coerceIn(1f / 240f, 0.2f))) {
                invalidate()
                postOnAnimation(this)
            } else {
                invalidate()
            }
        }
    }

    private val transitionRunnable = object : Runnable {
        override fun run() {
            if (gesture.state != ChapterGestureState.TRANSITIONING) return
            val now = System.nanoTime()
            val dtMs = if (gestureFrameNanos == 0L) 16f else (now - gestureFrameNanos) / 1_000_000f
            gestureFrameNanos = now
            gesture.stepTransition(dtMs.coerceIn(1f, 250f))
            if (gesture.transitionComplete) {
                finishGestureTransition()
            } else {
                invalidate()
                postOnAnimation(this)
            }
        }
    }

    // --- scrolling ----------------------------------------------------------

    /** Advances by [delta] px (positive = forward). True if movement happened. */
    private fun advanceBy(delta: Int): Boolean {
        if (delta == 0) return false
        val d = activeDoc() ?: return false
        val old = scrollOffset()
        setScrollOffset(old + delta)
        val moved = scrollOffset() != old
        if (moved) {
            notifyPosition()
            invalidate()
        }
        return moved
    }

    private fun notifyPosition() {
        onPositionChange(activeIndex.coerceAtLeast(0), fraction())
    }

    /** Fires a chapter switch when pushing past a boundary (once per gesture). */
    private fun checkBoundary(forward: Boolean) {
        if (edgeConsumedInGesture) return
        val d = activeDoc() ?: return
        val atEnd = scrollOffset() >= d.maxScroll
        val atStart = scrollOffset() <= d.minScroll
        if (forward && atEnd) {
            switchChapter(1)
        } else if (!forward && atStart) {
            switchChapter(-1)
        }
    }

    /** Instantly activates the neighbor chapter's pre-built document (same frame). */
    private fun switchChapter(delta: Int) {
        val from = activeIndex
        val target = from + delta
        clearSelection(reason = "chapter_switch")
        // 翻章是**离散的用户操作**（不是每帧绘制），而且向后翻章要用 `contentHeight` 计算落点
        // （让上一章的章尾贴在视口底部）—— 这个几何必须完整，否则落点会错。
        // 因此这里是**唯一**允许整章同步排版的路径：正常情况下邻章已被预排版泵排完，
        // 走不到合成；只有"排版参数刚改完就立刻翻章"这类极端时序才会真的排一次。
        val d = docFor(target, Long.MAX_VALUE)
        if (d == null) {
            // Neighbor document not pre-built yet (preload lag on a fast fling across heavy
            // chapters, or a stale neighbor spec): ask the ViewModel to load this chapter; the
            // published spec + content generation will land us at the right position. One request
            // per gesture, so a failed request never repeats on every MOVE.
            edgeConsumedInGesture = true
            onChapterRequested(target, delta > 0)
            return
        }
        edgeConsumedInGesture = true
        chapterScrolls[from] = scrollOffset()
        activeIndex = target
        // 换章：作废上一章的屏幕外重排与待还原锚点（P1-1）。
        discardPendingRelayout()
        chapterScrolls[activeIndex] = if (delta > 0) {
            // land with the new chapter's content top at the viewport top
            0
        } else {
            // land with the previous chapter's content bottom at the viewport bottom
            (d.contentHeight - viewportHeight()).coerceAtLeast(d.minScroll)
        }
        // notifyPosition() already reports the derived index to the ViewModel; no extra
        // advance is issued here, otherwise one crossing would skip an extra chapter.
        notifyPosition()
        invalidate()
    }

    // --- touch --------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // **选择手柄优先**（需求 5）：手柄被按住时，整条手势链路都归选择，不滚动、不翻页、
        // 不切章。这是"拖动选择手柄"与"上下滑动阅读"不冲突的根本保证。
        if (draggingHandle != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    dragHandleTo(draggingHandle!!, event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    draggingHandle = null
                    selectionStage = ThreeLevelStage.MANUAL
                    if (selection?.isEmpty == true) {
                        clearSelection(reason = "handle_empty")
                    } else {
                        // 拖动期间工具栏隐藏（避免逐帧追着选区跳动）；抬手后按最终选区重新定位。
                        publishSelectionUi()
                        publishSelectionSnapshotEvent()
                    }
                    kickLayoutPump()
                    return true
                }
                else -> return true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A transition still in flight is committed first: the incoming document is already
                // drawn at its landing position, so the frame does not jump and the new touch
                // starts from a settled chapter instead of a half-way offset.
                if (gesture.state == ChapterGestureState.TRANSITIONING) finishGestureTransition()
                // A new touch restarts the pull measurement from the boundary (a returning spring
                // is cancelled), so sub-threshold pulls never accumulate across touches.
                if (gesture.interruptSpring()) invalidate()
                // Remember whether this DOWN is stopping a coasting fling *before* cancelling it.
                // That touch belongs to the scroll gesture: it may stop the inertia (or start a
                // new drag), but it must never turn into a long-press selection, sentence tap or
                // page-turn on its own. A fresh touch after the fling is a new gesture.
                val stoppedInertia = flingActive
                stopFling()
                lastY = event.y
                downX = event.x
                downY = event.y
                downTimeMs = event.eventTime
                dragging = false
                edgeConsumedInGesture = false
                // 新的触摸 = 新的独立操作：允许下一次边界确认再次触发震动。
                pullHapticFired = false
                longPressFired = false
                longPressConsumed = false
                pendingSentenceSelection = false
                suppressTapForTouch = false
                pendingOutsideDismiss = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                // 手柄优先级最高：按在手柄上立即进入 MANUAL（手动调整）状态，整条手势不滚动、不翻页。
                if (selection != null && !transientBubbleOpen) {
                    val handle = handleAt(event.x, event.y)
                    if (handle != null) {
                        selectionStage = ThreeLevelStage.MANUAL
                        draggingHandle = handle
                        handlePositions(selection!!.normalized())?.let { (startAnchor, endAnchor) ->
                            val anchor = if (handle == NovelSelectionHandle.START) {
                                startAnchor
                            } else {
                                endAnchor
                            }
                            dragGrabOffsetX = event.x - anchor.x
                            dragGrabOffsetY = event.y - anchor.y
                        }
                        cancelSelectionLongPress()
                        velocityTracker?.recycle()
                        velocityTracker = null
                        publishSelectionUi(show = false)
                        onSelectionEvent?.invoke(NovelSelectionEvent.HandleDragging(selectionVersion))
                        return true
                    }
                }
                if (stoppedInertia) {
                    // 停止惯性：本次手势只停止滚动，绝不翻页或选词。
                    suppressTapForTouch = true
                    cancelSelectionLongPress()
                } else if (transientBubbleOpen) {
                    // 气泡打开时的轻点在 ACTION_UP 走 handleTransientBubbleOutsideUp（关气泡或切标记），
                    // 这里不能置 suppressTapForTouch = true，否则 UP 的 !suppressTapForTouch 条件永远不满足。
                    suppressTapForTouch = false
                    cancelSelectionLongPress()
                } else {
                    // 长按是唯一进入选词（WORD）的手势入口；即使已有选区，在新位置长按也重新选词。
                    // 手柄 DOWN 已在上面提前 return，不会与拖手柄冲突；长按抬手不会二次触发轻点。
                    scheduleSelectionLongPress(event.x, event.y)
                }
                // 注意：有选区时点在选区外 DOWN 不立即清选区（手指拖动滚动阅读时保留选区），
                // 所有轻点行为统一在 ACTION_UP 且 `!dragging` 时由 ThreeLevelSelectionLogic 决定。
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = event.y - lastY
                lastY = event.y
                // 长按已经选中了文字：本次触摸剩下的移动都属于选择，不再滚动。
                if (longPressConsumed) return true
                val moveDx = event.x - downX
                val moveDy = event.y - downY
                if (!dragging && moveDx * moveDx + moveDy * moveDy > touchSlop * touchSlop) {
                    dragging = true
                    stopFling()
                    // 开始滚动 → 这明显不是长按选词，取消尚未触发的长按识别。
                    cancelSelectionLongPress()
                    pendingSentenceSelection = false
                    // 拖动超过 touchSlop 进入滚动：撤销 DOWN 时的待取消标记，滚动阅读保留选区。
                    pendingOutsideDismiss = false
                }
                if (!dragging) return true
                if (gesture.state == ChapterGestureState.DRAGGING ||
                    gesture.state == ChapterGestureState.ARMED
                ) {
                    // Cap how much raw pull one MOVE event may add (pulling further only): a fast
                    // swipe delivers a large per-event dy, which could otherwise arm the pull from a
                    // couple of frames of finger travel. A deliberate pull keeps accumulating and
                    // still fills the ring; a quick flick now springs back instead of switching.
                    val pullDelta = gesturePullDelta(dy)
                    val cappedDelta = if (pullDelta > 0f) pullDelta.coerceAtMost(maxPullStepPx()) else pullDelta
                    if (gesture.drag(cappedDelta)) {
                        // 边界确认震动：拉动越过章节边界、达到触发阈值（进度环满、进入 ARMED）
                        // 时，触发一次轻微震动；同一次滑动只震一次，拉回阈值以下后允许再次触发。
                        if (gesture.armed) {
                            if (!pullHapticFired) {
                                pullHapticFired = true
                                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            }
                        } else {
                            pullHapticFired = false
                        }
                        invalidate()
                        return true
                    }
                    // Pull fully unwound (or the gesture is disabled): fall through to normal scroll.
                }
                val d = activeDoc() ?: return true
                val desired = scrollOffset() - dy
                val clamped = desired.coerceIn(d.minScroll.toFloat(), d.maxScroll.toFloat())
                val leftover = desired - clamped
                if (clamped.roundToInt() != scrollOffset()) {
                    setScrollOffset(clamped.roundToInt())
                    notifyPosition()
                    invalidate()
                }
                if (leftover != 0f) {
                    // At the document boundary and still pushing: hand the remaining motion to the
                    // chapter-pull gesture (rubber-band + threshold) instead of hard-cutting.
                    val dir = if (leftover > 0f) 1 else -1
                    // Cap the seeded pull: a fast swipe's leftover can be larger than the arm
                    // threshold in a single MOVE event, which would start the pull already ARMED
                    // and switch chapters on release without the user deliberately pulling the
                    // indicator to the threshold. Only the distance a finger keeps dragging past
                    // the boundary after the pull starts may arm it.
                    val seed = abs(leftover).coerceAtMost(maxPullStepPx())
                    if (!tryStartGesture(dir, seed)) {
                        checkBoundary(forward = dir > 0)
                    } else if (gesture.armed && !pullHapticFired) {
                        // 起始余量足够大时可能直接进入 ARMED：立即给出边界确认震动。
                        pullHapticFired = true
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 手指一抬起/被取消就无条件取消待触发的长按任务：链接跳转等分支存在提前 return true，
                // 若依赖 UP 尾部清理会被跳过，导致 ~400ms 后在新页面残留触发选词。
                cancelSelectionLongPress()
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vY = (velocityTracker?.yVelocity ?: 0f)
                    .coerceIn(-flingMaxVelocity, flingMaxVelocity)
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (gesture.state == ChapterGestureState.DRAGGING ||
                    gesture.state == ChapterGestureState.ARMED
                ) {
                    if (cancelled) {
                        // Cancelled gesture always returns to the boundary; never switches chapters.
                        gesture.cancelPull()
                        if (gesture.state == ChapterGestureState.RETURNING) {
                            gestureFrameNanos = 0L
                            postOnAnimation(springRunnable)
                            invalidate()
                        }
                    } else {
                        val vPull = gesturePullVelocity(vY)
                        val reason = gesture.releaseReason()
                        // Tuning diagnostics: log every meaningful release (a switch or a deep
                        // pull), skip the noise of tiny pulls that trivially spring back.
                        if (reason != "spring" || gesture.progress > 0.25f) {
                            logcat(LogPriority.INFO) {
                                "NovelPagedView: chapter pull release dir=${gesture.direction} " +
                                    "reason=$reason progress=${gesture.progress} raw=${gesture.rawPull} v=$vPull"
                            }
                        }
                        when (gesture.release()) {
                            ChapterGestureRelease.TRANSITION -> beginGestureTransition(vPull)
                            ChapterGestureRelease.SPRING_BACK -> {
                                if (gesture.rawPull < touchSlop * 2f && vPull < -flingMinVelocity) {
                                    // Barely pulled and flicked back into the chapter: hand the
                                    // momentum back to normal scrolling instead of swallowing it.
                                    gesture.reset()
                                    startFling(vY)
                                } else {
                                    beginGestureSpringBack(vPull)
                                }
                            }
                        }
                    }
                } else if (!dragging) {
                    val isLongPress = event.eventTime - downTimeMs > longPressTimeoutMs
                    when {
                        transientBubbleOpen -> {
                            if (!cancelled && !isLongPress && !suppressTapForTouch) {
                                handleTransientBubbleOutsideUp(event.x, event.y)
                            }
                            suppressTapForTouch = true
                        }
                        longPressFired -> {
                            // 长按已触发选词：本次抬手只属于选词结束，绝不触发翻页/选句/取消。
                            longPressFired = false
                        }
                        !cancelled && !isLongPress && !suppressTapForTouch -> {
                            val consumedBySelectionOrMark = handleSelectionTapUp(event.x, event.y)
                            if (!consumedBySelectionOrMark) {
                                val linkHref = linkAt(event.x, event.y)
                                if (linkHref != null) {
                                    onLinkClick(linkHref)
                                    return true
                                }
                                if (tapPageTurn) {
                                    val w = width
                                    when {
                                        event.x < w / 3f -> pageUp()
                                        event.x > 2f * w / 3f -> pageDown()
                                        else -> onToggleControls()
                                    }
                                } else {
                                    onToggleControls()
                                }
                            }
                        }
                    }
                } else if (abs(vY) > flingMinVelocity) {
                    startFling(vY)
                }
                // 手指离开：把排版泵接回来（触摸期间它主动让出了主线程）。
                kickLayoutPump()
                cancelSelectionLongPress()
                longPressConsumed = false
                pendingSentenceSelection = false
                pendingOutsideDismiss = false
                suppressTapForTouch = false
                velocityTracker?.recycle()
                velocityTracker = null
                dragging = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger makes this a multi-touch gesture, not a text selection.
                cancelSelectionLongPress()
                pendingSentenceSelection = false
                pendingOutsideDismiss = false
                suppressTapForTouch = true
                return true
            }
            else -> return true
        }
    }

    // --- 文本选择与复制：几何 / 绘制 / 命中（0.0.2 需求 5）----------------------

    /**
     * The same "is this the paragraph's last line" test the renderer uses before justifying.
     * Mirrored here so selection geometry and drawn glyph positions cannot drift apart.
     */
    private fun isParagraphLastLine(layout: Layout, line: Int): Boolean {
        val end = layout.getLineEnd(line)
        return end >= layout.text.length ||
            layout.getLineStart(line + 1) >= layout.text.length ||
            layout.text.getOrNull((end - 1).coerceAtLeast(0)) == '\n'
    }

    /** Trailing spaces/newlines are not drawn as glyphs on a stretched line. */
    private fun lineLastDrawableIndex(layout: Layout, line: Int): Int {
        val start = layout.getLineStart(line)
        var last = layout.getLineEnd(line)
        while (last > start && (layout.text[last - 1] == '\n' || layout.text[last - 1] == ' ')) last--
        return last
    }

    /**
     * Drawn glyph edges for a justified, actually-stretched line; null for a normal line.
     *
     * `drawBodyLine` places each glyph at `left + sum(width + step)` when a non-final line
     * falls short by at least half an em. `Layout.getPrimaryHorizontal` keeps returning the
     * *natural* positions in that case, which would make the enlarged first-line indent look
     * selectable/blank in one coordinate system and body text in the other. This is the single
     * source used by hit-testing, selection rectangles and handle positions for such lines.
     */
    private fun justifiedGlyphStarts(seg: TextSegment, layout: Layout, line: Int): FloatArray? {
        if (!justifyText) return null
        val paint = seg.paint ?: return null
        if (isParagraphLastLine(layout, line)) return null
        val start = layout.getLineStart(line)
        val last = lineLastDrawableIndex(layout, line)
        if (last <= start) return null
        val naturalWidth = paint.measureText(layout.text, start, last)
        val lineLeft = layout.getLineLeft(line)
        if (!NovelGlyphGeometry.shouldStretch(
                justify = true,
                layoutWidth = layout.width,
                lineLeft = lineLeft,
                naturalWidth = naturalWidth,
                textSize = paint.textSize,
            )
        ) {
            return null
        }
        val extra = layout.width - lineLeft - naturalWidth
        val count = last - start
        val widths = FloatArray(count)
        paint.getTextWidths(layout.text, start, last, widths)
        return NovelGlyphGeometry.starts(
            lineLeft = lineLeft,
            widths = widths,
            step = NovelGlyphGeometry.step(extra, count),
        )
    }

    /**
     * 严格命中测试：屏幕坐标 [x], [y] 是否压在某段正文**实际绘制的字形**上。
     *
     * 与 [linkAt] 共用同一套行距/段左缩进坐标换算，并额外使用 [justifiedGlyphStarts] 还原
     * 两端对齐拉伸后的 glyph 落点。首行缩进/列表前缀（`bodyStart` 之前）、空白字符、
     * 行间空隙、拼音带、段间距和行左右空白都返回 null；只有这里非 null 才允许长按启动
     * 选择，或在已有选区时轻点选整句。
     *
     * [TextHit.boundaryOffset] 是最近的光标边界（拖选择手柄用），[TextHit.charIndex]
     * 是手指实际压住的字符（组词/整句用）。二者不能混用。
     */
    private fun hitTestText(x: Float, y: Float): TextHit? {
        val d = activeDoc() ?: return null
        val vh = viewportHeight()
        val viewTop = scrollOffset()
        for ((index, seg) in d.segments.withIndex()) {
            val natural = seg.natural ?: continue
            val segBottom = seg.docY + seg.height
            if (segBottom <= viewTop || seg.docY >= viewTop + vh) continue
            val screenY = topPad + seg.docY - viewTop
            if (y < screenY || y > screenY + seg.height) continue
            val hit = hitInSegment(
                segmentIndex = index,
                seg = seg,
                layout = natural.layout,
                leftEdge = hPad + seg.indentLeftPx,
                screenY = screenY.toFloat(),
                x = x,
                y = y,
                strict = true,
            )
            if (hit != null) return hit
        }
        return null
    }

    /**
     * 拖手柄专用：手指落在段间距/图片区时取**最近的可见文本段**，而不是跳到章末。
     *
     * 旧实现遇到任何「不在段矩形内」的 y 就按 `y < topPad` 判断首尾，段落间空隙、图片、
     * 行间空白都会落入 last segment —— 右手柄稍微拖出段落就整段飞到最后。
     * 这里按纵向距离取最近段并把 y 夹到它的边界，拖拽语义始终是"离手指最近的可选文字"。
     */
    private fun hitTestTextForDrag(x: Float, y: Float): TextHit? {
        hitTestText(x, y)?.let { return it }
        val d = activeDoc() ?: return null
        val vh = viewportHeight()
        val viewTop = scrollOffset()
        var bestIndex = -1
        var bestSeg: TextSegment? = null
        var bestTop = 0f
        var bestY = y
        var bestDistance = Float.MAX_VALUE
        for ((index, seg) in d.segments.withIndex()) {
            val natural = seg.natural ?: continue
            val segTop = topPad + seg.docY - viewTop.toFloat()
            val segBottom = segTop + seg.height
            if (segBottom <= 0f || segTop >= vh) continue
            val clampedY = y.coerceIn(segTop, segBottom)
            val distance = abs(y - clampedY)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = index
                bestSeg = seg
                bestTop = segTop
                bestY = clampedY
                if (distance == 0f) break
            }
        }
        val seg = bestSeg ?: return null
        val layout = seg.natural?.layout ?: return null
        return hitInSegment(
            segmentIndex = bestIndex,
            seg = seg,
            layout = layout,
            leftEdge = hPad + seg.indentLeftPx,
            screenY = bestTop,
            x = x,
            y = bestY,
            strict = false,
        )
    }

    /**
     * 屏幕点 [x], [y] 落在已知文本段 [seg] 的哪一行/哪个字符。
     *
     * [strict] is used for starting a selection (long-press / tapping a sentence): the point
     * must be inside the line box, inside the character's actual drawn advance, inside the
     * font's glyph band (not the line-spacing or pinyin gap), and on a real body character
     * after [TextSegment.bodyStart]. No clamping of x/y is allowed in this mode. Handle dragging
     * passes `strict = false`: while adjusting an existing selection it is deliberately
     * forgiving and snaps to the nearest body character boundary.
     */
    private fun hitInSegment(
        segmentIndex: Int,
        seg: TextSegment,
        layout: Layout,
        leftEdge: Int,
        screenY: Float,
        x: Float,
        y: Float,
        strict: Boolean,
    ): TextHit? {
        val line = lineAtScaledOffset(
            layout,
            seg.lineSpacingMult,
            seg.pinyinLineExtraPx,
            y - screenY,
        )
        val lineLeft = layout.getLineLeft(line)
        val lineRight = layout.getLineRight(line)
        val localX = x - leftEdge
        val localY = y - screenY
        val lineStart = layout.getLineStart(line)
        var lineEnd = layout.getLineEnd(line)
        while (lineEnd > lineStart && (layout.text[lineEnd - 1] == '\n' || layout.text[lineEnd - 1] == '\r')) {
            lineEnd--
        }
        val stretched = justifiedGlyphStarts(seg, layout, line)
        val rawBoundary: Int
        val charIndex: Int
        if (stretched != null) {
            charIndex = lineStart + NovelGlyphGeometry.charIndexAt(stretched, localX)
            rawBoundary = lineStart + NovelGlyphGeometry.nearestBoundary(stretched, localX)
        } else {
            val clampedX = localX.coerceIn(lineLeft, lineRight)
            rawBoundary = layout.getOffsetForHorizontal(line, clampedX)
                .coerceIn(lineStart, lineEnd)
            val boundaryX = layout.getPrimaryHorizontal(rawBoundary)
            charIndex = NovelSelectionMath.characterIndexAtPosition(
                boundaryOffset = rawBoundary,
                boundaryX = boundaryX,
                touchX = clampedX,
                lineStart = lineStart,
                lineEndExclusive = lineEnd,
            )
        }
        if (strict) {
            // Horizontal whitespace outside the line / after its last glyph. On a justified
            // (stretched) line `Layout.getLineRight()` is only the NATURAL line right; the
            // renderer advances glyphs further right using `stretched`. Using the natural edge
            // here rejected the drawn right-most glyph whenever the extra spacing pushed it
            // past that edge (long-press directly on it failed; dragging from below worked
            // because the forgiving path skips this check).
            val drawnLeft = stretched?.first() ?: lineLeft
            val drawnRight = stretched?.last() ?: lineRight
            if (localX < drawnLeft || localX > drawnRight) return null
            val paint = seg.paint ?: return null
            // Vertical glyph band: line-spacing, pinyin band and paragraph gaps are excluded.
            val baseline = LineGeometry.scaledBaseline(
                layout.getLineTop(line),
                layout.getLineBaseline(line),
                seg.lineSpacingMult,
                seg.pinyinLineExtraPx,
                line,
            )
            if (localY < baseline + paint.ascent() || localY > baseline + paint.descent()) return null
            // Layout-only indentation/list prefix and whitespace/control characters are not
            // selectable. The raw paragraph is left untouched; only the hit is rejected.
            if (!NovelSelectionMath.isSelectableGlyphChar(layout.text, charIndex, seg.bodyStart)) return null
            // Exact horizontal glyph advance. This is the critical check for indentation:
            // getOffsetForHorizontal() would happily return the nearest boundary for a blank
            // point; an indent gap must instead be rejected outright.
            if (stretched != null) {
                val k = charIndex - lineStart
                if (k < 0 || k + 1 >= stretched.size) return null
                if (localX < stretched[k] || localX > stretched[k + 1]) return null
            } else {
                val glyphLeft = layout.getPrimaryHorizontal(charIndex)
                val glyphRight = if (charIndex + 1 < lineEnd) {
                    layout.getPrimaryHorizontal(charIndex + 1)
                } else {
                    // getPrimaryHorizontal(lineEnd) can be the next line's x=0 at a soft wrap.
                    lineRight
                }
                if (localX < minOf(glyphLeft, glyphRight) - 0.01f ||
                    localX > maxOf(glyphLeft, glyphRight) + 0.01f
                ) {
                    return null
                }
            }
        }
        // Selection coordinates may never enter the layout-only body prefix, even while a
        // forgiving handle drag sweeps through the indent. Clamp to the first body boundary.
        val minOffset = maxOf(lineStart, seg.bodyStart.coerceAtMost(lineEnd))
        val bodyBoundary = rawBoundary.coerceIn(minOffset, lineEnd)
        return TextHit(
            segmentIndex = segmentIndex,
            boundaryOffset = bodyBoundary,
            charIndex = charIndex,
            layout = layout,
            segment = seg,
            leftEdge = leftEdge,
            line = line,
        )
    }

    /** [hitTestText] 的返回值：命中位置 + 复用的几何信息（避免调用方再查一遍）。 */
    private class TextHit(
        val segmentIndex: Int,
        /** 拖手柄用的最近字符边界（`getOffsetForHorizontal` 的结果，已夹到当前行可见区间）。 */
        val boundaryOffset: Int,
        /** 长按/组词用的「手指实际压住的字符」下标（由字符中点判断得到）。 */
        val charIndex: Int,
        val layout: Layout,
        val segment: TextSegment,
        val leftEdge: Int,
        val line: Int,
    )

    /**
     * 长按选中的**单个字形**（一个 Unicode 码点，代理对不会被拆成半个字符）。
     *
     * [hit] 来自 strict 命中测试：只可能是 [TextSegment.bodyStart] 之后的实际正文 glyph，
     * 所以布局注入的首行缩进/列表前缀、空白、行距与段距都不可能成为起点。
     * 之后的整句扩展由点击选区内的文字触发（[expandSelectionToSentenceAt]），长按本身
     * 只选中手指按住的那一个字。
     */
    private fun glyphSelectionAt(hit: TextHit): NovelSelection {
        val text = hit.layout.text
        val length = text.length
        if (length == 0) return NovelSelection(hit.segmentIndex, 0, hit.segmentIndex, 0)
        val bodyStart = hit.segment.bodyStart.coerceIn(0, length)
        val start = hit.charIndex.coerceIn(bodyStart, length - 1)
        val codePoint = Character.codePointAt(text, start)
        val end = (start + Character.charCount(codePoint)).coerceAtMost(length)
        return NovelSelection(hit.segmentIndex, start, hit.segmentIndex, end)
    }

    /**
     * 把选择范围转成**屏幕矩形列表**（用于绘制高亮）。
     *
     * 每段内按行拆分：跨行选择必须逐行画矩形，否则一个整段的大矩形会把行间空隙
     * 也涂上色（视觉上像"选中了一整块背景"）。行矩形使用与绘制器相同的 glyph 几何：
     * 普通行取 `Layout` 坐标，两端对齐的拉伸行取 [justifiedGlyphStarts] 的真实逐字落点。
     */
    private fun selectionRects(sel: NovelSelection): List<RectF> {
        val d = activeDoc() ?: return emptyList()
        val n = sel.normalized()
        if (n.isEmpty) return emptyList()
        val viewTop = scrollOffset()
        val vh = viewportHeight()
        val out = ArrayList<RectF>(8)
        for (index in n.startSegment..n.endSegment) {
            val seg = d.segments.getOrNull(index) ?: continue
            val natural = seg.natural ?: continue
            val segBottom = seg.docY + seg.height
            if (segBottom <= viewTop || seg.docY >= viewTop + vh) continue
            val layout = natural.layout
            val range = sel.rangeIn(index) ?: continue
            // Intermediate paragraphs report rangeIn(..) from offset 0. Clamp each segment
            // to its own explicit body boundary so a cross-paragraph selection never paints
            // the layout-created indentation even though the logical range spans the block.
            val from = maxOf(range.first, seg.bodyStart).coerceIn(0, layout.text.length)
            val to = (range.last + 1).coerceIn(0, layout.text.length)
            if (to <= from) continue
            val firstLine = layout.getLineForOffset(from)
            val lastLine = layout.getLineForOffset((to - 1).coerceAtLeast(0))
            val leftEdge = (hPad + seg.indentLeftPx).toFloat()
            for (line in firstLine..lastLine) {
                val lineStart = layout.getLineStart(line)
                val lineEnd = layout.getLineEnd(line)
                val selStart = maxOf(from, lineStart)
                val selEnd = minOf(to, lineEnd)
                if (selEnd <= selStart) continue
                // 行尾换行符不占宽度：把它排除掉，否则高亮会多出一个字宽。
                var visualEnd = selEnd
                while (visualEnd > selStart && layout.text[visualEnd - 1] == '\n') visualEnd--
                if (visualEnd <= selStart) continue
                // 用实际字形墨迹外接框 ± 对称内边距，不用 advance 步进格右边界（否则末字右侧多出一段空白）。
                val (sx1, sx2) = selectionHorizontalBounds(seg, layout, line, selStart, visualEnd)
                if (abs(sx2 - sx1) <= 0.01f) continue
                val band = selectionBand(seg, layout, line, selStart, visualEnd)
                val bandBase = topPad + seg.docY - viewTop
                out.add(
                    RectF(
                        leftEdge + minOf(sx1, sx2),
                        bandBase + band.top,
                        leftEdge + maxOf(sx1, sx2),
                        bandBase + band.bottom,
                    ),
                )
            }
        }
        return out
    }

    /**
     * The vertical band of the really rendered text for the selection slice
     * [selStart, visualEnd) on [line] of [seg].
     *
     * The line box is NOT the glyph band: this reader implements line spacing by scaling the
     * natural box while keeping the baseline offset inside the line. All extra leading
     * therefore lands below the text and must stay unhighlighted. The band is anchored to the
     * scaled baseline and the segment paint's ascent/descent instead, extended for a drawn
     * underline and for real glyph ink that rounds just past those metrics. It is shared by
     * [selectionRects] and [handlePositions] so the highlight and handles cannot drift apart.
     */
    private fun selectionBand(
        seg: TextSegment,
        layout: Layout,
        line: Int,
        selStart: Int,
        visualEnd: Int,
    ): NovelTextBand {
        val segPaint = seg.paint ?: paint
        val baseline = LineGeometry.scaledBaseline(
            layout.getLineTop(line),
            layout.getLineBaseline(line),
            seg.lineSpacingMult,
            seg.pinyinLineExtraPx,
            line,
        )
        val underlineDrawn = seg.underlineStyle != NovelUnderlineStyle.NONE &&
            NovelTextBandGeometry.hasUnderlineInk(layout.text, selStart, visualEnd)
        val band = NovelTextBandGeometry.of(
            baseline = baseline,
            ascent = segPaint.ascent(),
            descent = segPaint.descent(),
            textSize = segPaint.textSize,
            underlineStyle = seg.underlineStyle,
            underlineDrawn = underlineDrawn,
        )
        // Paint's ascent/descent are the font's recommended box; measured glyph ink can round
        // a fraction of a pixel past it. Unioning (never shrinking) keeps every painted glyph
        // inside the highlight while still staying tight to the text. The String overload
        // exists since API 1; the CharSequence one is API 29 and minSdk is 26.
        val ink = Rect()
        val inkText: String = layout.text as? String ?: layout.text.toString()
        segPaint.getTextBounds(inkText, selStart, visualEnd, ink)
        val bandWithInk = NovelTextBandGeometry.includeInk(band, baseline, ink.top.toFloat(), ink.bottom.toFloat())
        if (!underlineDrawn) return bandWithInk
        // Keep the selection band covering the exact underline ink drawn for this line's real gap.
        val placedLowest = underlineLinePlacement(seg, layout, line, seg.underlineStyle).lowestInk
        return bandWithInk.copy(bottom = maxOf(bandWithInk.bottom, baseline + placedLowest))
    }

    /** 选择手柄的锚点（屏幕坐标）：起点手柄在首行左侧，终点手柄在末行右侧。 */
    private fun handlePositions(sel: NovelSelection): Pair<PointF, PointF>? {
        val d = activeDoc() ?: return null
        val n = sel.normalized()
        if (n.isEmpty) return null
        val viewTop = scrollOffset()

        fun anchor(segmentIndex: Int, offset: Int, isStart: Boolean): PointF? {
            val seg = d.segments.getOrNull(segmentIndex) ?: return null
            val natural = seg.natural ?: return null
            val layout = natural.layout
            val off = offset.coerceIn(0, layout.text.length)
            // 起点用"选择开始处"的行，终点用"选择结束前一个字符"的行 ——
            // 否则终点落在下一行行首时，手柄会画到下一行的左边。
            val probe = if (isStart) off else (off - 1).coerceAtLeast(0)
            val line = layout.getLineForOffset(probe)
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line)
            // Keep the handle attached to the highlight: its anchor is the bottom of the same
            // glyph/decoration band selectionRects() computes (not the scaled line box). Use the
            // selection's own slice on this line so ink and underline scope match the rect.
            val lineRange = n.rangeIn(segmentIndex) ?: return null
            val sliceStart = maxOf(lineStart, lineRange.first, seg.bodyStart)
            var sliceEnd = minOf(lineEnd, lineRange.last + 1)
            while (sliceEnd > sliceStart && layout.text[sliceEnd - 1] == '\n') sliceEnd--
            if (sliceEnd <= sliceStart) return null
            val band = selectionBand(seg, layout, line, sliceStart, sliceEnd)
            // 起点锚点取字形带顶部（圆点在选区上方外侧），终点锚点取底部（圆点在选区下方外侧），
            // 两个圆点都不压在文字笔画或已有高亮字身上。
            val y = topPad + seg.docY - viewTop + if (isStart) band.top else band.bottom
            // 手柄水平位置与选框左右墨迹边缘对齐（选框左缘 / 右缘），不再偏在步进格末端。
            val (sx1, sx2) = selectionHorizontalBounds(seg, layout, line, sliceStart, sliceEnd)
            val x = if (isStart) minOf(sx1, sx2) else maxOf(sx1, sx2)
            return PointF((hPad + seg.indentLeftPx) + x, y)
        }

        val start = anchor(n.startSegment, n.startOffset, true) ?: return null
        val end = anchor(n.endSegment, n.endOffset, false) ?: return null
        return start to end
    }

    /** 画出选择高亮与两个手柄。在 [drawDoc] 之后调用，保证压在文字之上。 */
    private fun drawSelection(canvas: Canvas) {
        val sel = selection ?: return
        val rects = selectionRects(sel)
        if (rects.isEmpty()) return
        selectionPaint.color = selectionHighlightColor
        for (r in rects) canvas.drawRect(r, selectionPaint)
        // 叠在彩色高亮背景上时，单靠半透明底纹会分不清选区；加一圈实色描边明确标出选区边界。
        selectionBorderPaint.color = selectionHandleColor
        selectionBorderPaint.strokeWidth = maxOf(2f, resources.displayMetrics.density * 1.1f)
        for (r in rects) canvas.drawRect(r, selectionBorderPaint)
        val (start, end) = handlePositions(sel) ?: return
        selectionPaint.color = selectionHandleColor
        drawHandle(canvas, start, NovelSelectionHandle.START)
        drawHandle(canvas, end, NovelSelectionHandle.END)
    }

    /**
     * 画一个选择手柄：圆形水滴 + 一条指向文字行的短柄。
     *
     * 用自绘而不是系统 `ActionMode` 的浮动菜单，是因为需求明确要求"不要使用与当前主题
     * 不协调的系统默认样式或突兀的悬浮菜单"——系统选择菜单的背景/高亮色由平台主题决定，
     * 无法跟随阅读器的纸色/暗色主题。
     */
    private fun drawHandle(canvas: Canvas, at: PointF, handle: NovelSelectionHandle) {
        val r = handleRadiusPx
        val knob = handleKnobCenter(at, handle)
        // 短柄连接行底锚点与圆形握点；起点握点在行底上方、终点握点在行底下方。
        val top = minOf(at.y, knob.y)
        val bottom = maxOf(at.y, knob.y)
        canvas.drawRect(knob.x - r * 0.28f, top, knob.x + r * 0.28f, bottom, selectionPaint)
        canvas.drawCircle(knob.x, knob.y, r, selectionPaint)
    }

    /**
     * 选区与手柄共用的实际字形墨迹水平范围（局部 x，未加 leftEdge）：
     * 逐字形取实际绘制 x 起点 + getTextBounds 墨迹边界求并集，再加左右对称 1dp 呼吸内边距。
     * 这样左边贴字、右边也同样贴字，不会因为汉字字形右侧侧轴承较大而在选框右端多出一块空隙。
     */
    private fun selectionHorizontalBounds(
        seg: TextSegment,
        layout: Layout,
        line: Int,
        sliceStart: Int,
        sliceEnd: Int,
    ): Pair<Float, Float> {
        val lineStart = layout.getLineStart(line)
        val stretched = justifiedGlyphStarts(seg, layout, line)
        val segPaint = seg.paint ?: paint
        val ink = selectionInkTmpRect
        val inkText: String = layout.text as? String ?: layout.text.toString()
        var inkL = Float.POSITIVE_INFINITY
        var inkR = Float.NEGATIVE_INFINITY
        for (c in sliceStart until sliceEnd) {
            val ch = layout.text.getOrNull(c) ?: continue
            if (ch == '\n' || ch == '\r' || ch.isWhitespace()) continue
            segPaint.getTextBounds(inkText, c, c + 1, ink)
            if (ink.right <= ink.left) continue
            val drawLeft = if (stretched != null) {
                stretched[(c - lineStart).coerceIn(0, stretched.size - 1)]
            } else {
                layout.getPrimaryHorizontal(c)
            }
            inkL = minOf(inkL, drawLeft + ink.left)
            inkR = maxOf(inkR, drawLeft + ink.right)
        }
        if (inkL.isInfinite() || inkR.isInfinite() || inkR <= inkL) {
            val a = layout.getPrimaryHorizontal(sliceStart.coerceIn(0, layout.text.length))
            val b = layout.getPrimaryHorizontal(sliceEnd.coerceIn(0, layout.text.length))
            return Pair(minOf(a, b), maxOf(a, b))
        }
        val pad = resources.displayMetrics.density * 1f
        return Pair(inkL - pad, inkR + pad)
    }

    /**
     * Computes the exact vertical underline placement for [line] using this line's measured glyph
     * bottom and the next line's measured glyph top (plus pinyin band clearance when pinyin is on).
     * Shared by the underline painter, selection band and note-underline hit test so they never
     * disagree and the underline never crowds the next line's characters.
     */
    private fun underlineLinePlacement(
        seg: TextSegment,
        layout: Layout,
        line: Int,
        style: NovelUnderlineStyle,
    ): NovelUnderlineGeometry.RulePlacement {
        if (style == NovelUnderlineStyle.NONE) {
            return NovelUnderlineGeometry.placement(segPaintSize(seg), style, 0f, null)
        }
        val segPaint = seg.paint ?: paint
        val text = layout.text
        val mult = seg.lineSpacingMult
        val extra = seg.pinyinLineExtraPx
        val baselineL = LineGeometry.scaledBaseline(layout.getLineTop(line), layout.getLineBaseline(line), mult, extra, line)
        val bodyStart = seg.bodyStart.coerceIn(0, text.length)
        val textStr: String = text as? String ?: text.toString()
        val from = maxOf(layout.getLineStart(line), bodyStart)
        var to = layout.getLineEnd(line).coerceAtMost(text.length)
        while (to > from && (text[to - 1] == '\n' || text[to - 1] == '\r' || text[to - 1] == ' ')) to--
        val ownInkBottom: Float = if (to > from) {
            underlineMeasureRect.setEmpty()
            segPaint.getTextBounds(textStr, from, to, underlineMeasureRect)
            if (underlineMeasureRect.bottom > 0) underlineMeasureRect.bottom.toFloat() else segPaint.descent()
        } else {
            segPaint.descent()
        }
        var nextTopLimit: Float? = null
        if (line + 1 < layout.lineCount && (layout.getLineEnd(line) - 1).coerceAtLeast(0).let { it < text.length && text[it] != '\n' }) {
            val nextBaseline = LineGeometry.scaledBaseline(
                layout.getLineTop(line + 1),
                layout.getLineBaseline(line + 1),
                mult,
                extra,
                line + 1,
            )
            val nFrom = maxOf(layout.getLineStart(line + 1), bodyStart)
            var nTo = layout.getLineEnd(line + 1).coerceAtMost(text.length)
            while (nTo > nFrom && (text[nTo - 1] == '\n' || text[nTo - 1] == '\r' || text[nTo - 1] == ' ')) nTo--
            if (nTo > nFrom) {
                underlineMeasureRect.setEmpty()
                segPaint.getTextBounds(textStr, nFrom, nTo, underlineMeasureRect)
                if (!underlineMeasureRect.isEmpty) {
                    nextTopLimit = (nextBaseline - baselineL) + underlineMeasureRect.top.toFloat()
                }
            }
            if (seg.pinyin != null) {
                val nextLineTopScaled = LineGeometry.scaledLineTop(layout.getLineTop(line + 1), mult, extra, line + 1)
                val pinyinBottomRel = (nextLineTopScaled - extra + seg.pinyinSizePx * 1.15f) - baselineL
                nextTopLimit = if (nextTopLimit != null) minOf(nextTopLimit!!, pinyinBottomRel) else pinyinBottomRel
            }
        }
        return NovelUnderlineGeometry.placement(segPaint.textSize, style, ownInkBottom, nextTopLimit)
    }

    private fun segPaintSize(seg: TextSegment): Float = (seg.paint ?: paint).textSize

    /** 在正文上直接触发当前选区范围的柔和定位闪烁（供新建书签保存时即时反馈位置，不清选区也不滚屏）。 */
    fun flashCurrentSelectionHighlight(colorArgb: Int = 0) {
        val n = selection?.normalized() ?: return
        if (n.isEmpty) return
        val d = activeDoc() ?: return
        val spans = ArrayList<SegmentRawRange>(n.endSegment - n.startSegment + 1)
        for (index in n.startSegment..n.endSegment) {
            val seg = d.segments.getOrNull(index) ?: continue
            val r = n.rangeIn(index) ?: continue
            val rawStart = (r.first - seg.bodyStart).coerceIn(0, seg.rawText.length)
            val rawEnd = (r.last + 1 - seg.bodyStart).coerceIn(rawStart, seg.rawText.length)
            if (rawEnd > rawStart) {
                spans += SegmentRawRange(
                    segmentIndex = index,
                    rawStart = rawStart,
                    rawEnd = rawEnd,
                    colorArgb = colorArgb,
                )
            }
        }
        if (spans.isNotEmpty()) startFlashSpans(spans)
    }

    /** 把选区 [sel] 转成不含排版前缀的正文块（段与段之间由复制函数以换行连接）。 */
    private fun selectionBlocks(sel: NovelSelection): List<CharSequence> {
        if (sel.isEmpty) return emptyList()
        val d = activeDoc() ?: return emptyList()
        val blocks = ArrayList<CharSequence>(sel.endSegment - sel.startSegment + 1)
        for (index in sel.startSegment..sel.endSegment) {
            val seg = d.segments.getOrNull(index) ?: continue
            val range = sel.rangeIn(index) ?: continue
            val display = seg.text
            val from = range.first.coerceIn(0, display.length)
            val to = (range.last + 1).coerceIn(0, display.length)
            if (to <= from) continue
            // Remove only the explicit layout prefix (first-line indent / list marker).
            // Raw text, including any whitespace that belongs to the book itself, is copied
            // unchanged; no display→raw length guessing and no write-back to the source.
            val trimmed = NovelSelectionMath.selectedBodyText(display, seg.bodyStart, from, to) ?: continue
            blocks += trimmed
        }
        return blocks
    }

    /**
     * 复制当前选择（整段正文，去掉排版前缀），并通过 [onCopySelection] 通知宿主。
     *
     * @return true 表示文本非空且已交给宿主写入剪贴板；调用方据此决定是否收起选区。
     */
    private fun copyCurrentSelection(): Boolean {
        val sel = selection?.normalized() ?: return false
        if (sel.isEmpty) return false
        val blocks = selectionBlocks(sel)
        val text = NovelSelectionMath.copyText(blocks)
        if (text.isEmpty()) return false
        val copy = onCopySelection ?: return false
        copy(text)
        return true
    }

    /**
     * 已有选区时轻点**选区内的文字** → 把选区扩展到该字所在位置的完整句子。
     *
     * 只会在 ACTION_DOWN 已确认指尖落在当前选区矩形内（[tapInsideSelection]）后才会被调用；
     * 点在选区外的文字/空白不会进入这里（那一路在 DOWN 就取消选区并抑制本次手势）。
     *
     *  - 句子与旧选区取并集（[NovelSelection.union]）：手动拖手柄选到句子以外的内容时，
     *    点击只会把所在句补全，绝不缩小选区，也不会自动并入其它句子；
     *  - 句子在 raw 正文坐标中计算，再按 [TextSegment.bodyStart] 映射回显示坐标，因此
     *    首行缩进和列表标记不会进入选区/复制结果；
     *  - 只修改 [selection]，绝不调用 [onCopySelection]；复制只能由工具栏主动触发。
     */
    private fun sentenceSelectionForCurrentRange(): NovelSelection? {
        val current = selection ?: return null
        val d = activeDoc() ?: return null
        return ThreeLevelSelectionLogic.sentenceSelectionForCurrent(
            current = current,
            segmentRawTextAt = { idx -> d.segments.getOrNull(idx)?.rawText },
            bodyStartAt = { idx -> d.segments.getOrNull(idx)?.bodyStart ?: 0 },
            displayLengthAt = { idx -> d.segments.getOrNull(idx)?.text?.length ?: 0 },
        )
    }

    /** 基于 ICU 字典分词（android.icu.text.BreakIterator）在 raw 文本内取包含点击字符的完整词。 */
    private fun wordSelectionAtHit(hit: TextHit): NovelSelection {
        val seg = hit.segment
        val raw = seg.rawText
        if (raw.isEmpty()) return glyphSelectionAt(hit)
        val rawOffset = (hit.charIndex - seg.bodyStart).coerceIn(0, raw.length - 1)
        val boundaries = try {
            // 以被点字符为中心取 ±1024 字符窗口，避免超长段每帧扫整段；窗口端点对齐代理对。
            var wStart = (rawOffset - 1024).coerceAtLeast(0)
            var wEnd = (rawOffset + 1024).coerceAtMost(raw.length)
            if (wStart > 0 && wStart < raw.length &&
                Character.isLowSurrogate(raw[wStart]) && Character.isHighSurrogate(raw[wStart - 1])
            ) wStart--
            if (wEnd > 0 && wEnd < raw.length &&
                Character.isLowSurrogate(raw[wEnd]) && Character.isHighSurrogate(raw[wEnd - 1])
            ) wEnd++
            icuWordBreakIterator.setText(raw.substring(wStart, wEnd))
            val list = ArrayList<Int>()
            var b = icuWordBreakIterator.first()
            while (b != android.icu.text.BreakIterator.DONE) {
                list.add(b + wStart)
                b = icuWordBreakIterator.next()
            }
            list.distinct().sorted().toIntArray()
        } catch (_: Throwable) {
            null
        }
        if (boundaries == null || boundaries.size < 2) return glyphSelectionAt(hit)
        return ThreeLevelSelectionLogic.wordSelectionForHit(
            segmentIndex = hit.segmentIndex,
            displayText = hit.layout.text,
            rawText = raw,
            bodyStart = seg.bodyStart,
            hitDisplayCharIndex = hit.charIndex,
            boundariesInRaw = boundaries,
        ) ?: glyphSelectionAt(hit)
    }

    private fun applyThreeLevelDecision(d: ThreeLevelDecision) {
        when (d.action) {
            ThreeLevelDecision.Action.APPLY_SELECTION -> {
                val s = d.selection?.normalized()
                if (s != null && !s.isEmpty) {
                    selectionStage = d.stage
                    selection = s
                    selectionVersion += 1
                    draggingHandle = null
                    invalidate()
                    publishSelectionUi()
                    publishSelectionSnapshotEvent()
                    onSelectionStarted?.invoke()
                } else {
                    clearSelection(reason = d.reason, notify = false)
                }
            }
            ThreeLevelDecision.Action.CLEAR_SELECTION -> {
                selectionStage = ThreeLevelStage.NONE
                clearSelection(reason = d.reason, notify = false)
            }
            ThreeLevelDecision.Action.KEEP_CURRENT -> {
                selectionStage = d.stage
                publishSelectionUi()
            }
            ThreeLevelDecision.Action.IGNORE_AS_READER_TAP,
            ThreeLevelDecision.Action.OPEN_HIGHLIGHT_MENU,
            -> Unit
        }
    }

    /**
     * 普通轻点抬手处理（只在 `!dragging` 且非取消、非长按时调用）：
     * 返回 true 表示本次点击已被选区内部三级流程/标记气泡消费，绝不翻页或切换控制栏；
     * 返回 false 表示交回外层原有轻点处理（无选区短按链接优先跳转、无选区点正文/空白走翻页或开关控制栏）。
     * 注意：选词只能由长按（[scheduleSelectionLongPress]）进入，短按绝不新建选词。
     */
    private fun handleSelectionTapUp(x: Float, y: Float): Boolean {
        val current = selection?.normalized()?.takeIf { !it.isEmpty }
        // 批注横线优先于链接跳转：链接上叠加了批注/备注下划线时，点横线本身打开备注气泡而不是跳章；
        // 未点中横线的链接正文短按仍走下方 linkAt/onLinkClick 正常跳转。
        noteUnderlineHitAt(x, y)?.let { hitNote ->
            clearSelectionForMarkTap()
            onMarkTapListener?.invoke(ReaderMarkTap.NoteUnderline(hitNote.first, hitNote.second))
            return true
        }
        // 无选区（且未点中批注横线）时短按落在可跳转链接上：立即交回外层 linkAt/onLinkClick 导航，不选词或弹高亮菜单。
        if (current == null && linkAt(x, y) != null) return false
        if (current != null && tapInsideSelection(x, y)) {
            val word = hitTestText(x, y)?.let { wordSelectionAtHit(it) } ?: current
            val d = ThreeLevelSelectionLogic.onTap(
                stage = selectionStage,
                currentSelection = current,
                tapInsideSelection = true,
                tappedWord = word,
                sentenceForSelection = sentenceSelectionForCurrentRange(),
            )
            applyThreeLevelDecision(d)
            return true
        }

        // 点在选区外或无选区：书签图标与字形本体位置不同，不冲突。
        bookmarkIconHitAt(x, y)?.let { (bmId, b) ->
            clearSelectionForMarkTap()
            onMarkTapListener?.invoke(ReaderMarkTap.BookmarkIcon(bmId, b))
            return true
        }

        val hit = hitTestText(x, y)
        val existingHighlight = if (current == null && selectionStage == ThreeLevelStage.NONE && hit != null) {
            highlightHitAt(x, y)
        } else {
            null
        }
        val word = hit?.let { wordSelectionAtHit(it) }
        val d = ThreeLevelSelectionLogic.onTap(
            stage = if (current == null) ThreeLevelStage.NONE else selectionStage,
            currentSelection = current,
            tapInsideSelection = false,
            tappedWord = word,
            sentenceForSelection = null,
            preferExistingHighlightMenu = existingHighlight != null,
        )
        if (d.action == ThreeLevelDecision.Action.IGNORE_AS_READER_TAP) return false
        if (d.action == ThreeLevelDecision.Action.OPEN_HIGHLIGHT_MENU && existingHighlight != null) {
            onMarkTapListener?.invoke(ReaderMarkTap.HighlightBody(existingHighlight.first, existingHighlight.second))
            return true
        }
        applyThreeLevelDecision(d)
        return true
    }

    private fun clearSelectionForMarkTap() {
        if (selection != null) {
            clearSelection(reason = "mark_tap", notify = false)
        } else {
            selectionStage = ThreeLevelStage.NONE
        }
    }

    /** 临时气泡打开时，气泡外轻点：优先切到被点中的其他标记，否则只关闭气泡，绝不翻页或新选词。 */
    private fun handleTransientBubbleOutsideUp(x: Float, y: Float) {
        noteUnderlineHitAt(x, y)?.let { hitNote ->
            onMarkTapListener?.invoke(ReaderMarkTap.NoteUnderline(hitNote.first, hitNote.second))
            return
        }
        bookmarkIconHitAt(x, y)?.let { (bmId, b) ->
            onMarkTapListener?.invoke(ReaderMarkTap.BookmarkIcon(bmId, b))
            return
        }
        highlightHitAt(x, y)?.let { (hlId, b) ->
            onMarkTapListener?.invoke(ReaderMarkTap.HighlightBody(hlId, b))
            return
        }
        onTransientBubbleOutsideTap?.invoke()
    }

    private fun noteUnderlineHitAt(x: Float, y: Float): Pair<String, NovelSelectionBounds>? {
        val d = activeDoc() ?: return null
        val viewTop = scrollOffset()
        val vh = viewportHeight()
        val tolX = 6f * gestureDensity
        val tolY = 9f * gestureDensity
        var best: NoteUnderlineSpan? = null
        var bestRect: NovelSelectionBounds? = null
        var bestDist = Float.MAX_VALUE
        for ((index, seg) in d.segments.withIndex()) {
            val spans = noteUnderlineBuckets[index] ?: continue
            val layout = seg.natural?.layout ?: continue
            val segTopScreen = topPad + seg.docY - viewTop
            if (segTopScreen + seg.height < 0 || segTopScreen > vh) continue
            val leftEdge = (hPad + seg.indentLeftPx).toFloat()
            val segPaint = seg.paint ?: paint
            val displayLimit = layout.text.length
            val bodyStart = seg.bodyStart.coerceIn(0, displayLimit)
            for (span in spans) {
                val fromDisp = (span.rawStart + bodyStart).coerceIn(bodyStart, displayLimit)
                val toDisp = (span.rawEnd + bodyStart).coerceIn(fromDisp, displayLimit)
                if (toDisp <= fromDisp) continue
                val l0 = layout.getLineForOffset(fromDisp.coerceAtMost((displayLimit - 1).coerceAtLeast(0)))
                val l1 = layout.getLineForOffset((toDisp - 1).coerceAtMost((displayLimit - 1).coerceAtLeast(0)))
                for (line in minOf(l0, l1)..maxOf(l0, l1)) {
                    if (!computeMarkX(seg, layout, line, fromDisp, toDisp)) continue
                    val baseline = LineGeometry.scaledBaseline(
                        layout.getLineTop(line),
                        layout.getLineBaseline(line),
                        seg.lineSpacingMult,
                        seg.pinyinLineExtraPx,
                        line,
                    )
                    val lineScreenY = segTopScreen + baseline
                    val hitStyle = if (seg.underlineStyle != NovelUnderlineStyle.NONE) {
                        seg.underlineStyle
                    } else {
                        NovelUnderlineStyle.SINGLE
                    }
                    val underlineY = lineScreenY + underlineLinePlacement(seg, layout, line, hitStyle).center
                    val left = leftEdge + markXBuf[0]
                    val right = leftEdge + markXBuf[1]
                    if (x < left - tolX || x > right + tolX) continue
                    val dist = abs(y - underlineY)
                    if (dist <= tolY && dist < bestDist) {
                        bestDist = dist
                        best = span
                        bestRect = NovelSelectionBounds(
                            left = left,
                            top = underlineY - 10f * gestureDensity,
                            right = right,
                            bottom = underlineY + 10f * gestureDensity,
                        )
                    }
                }
            }
        }
        val found = best ?: return null
        if (found.noteId.isEmpty()) return null
        val rect = bestRect ?: return null
        return Pair(found.noteId, rect)
    }

    private fun bookmarkIconHitAt(x: Float, y: Float): Pair<String, NovelSelectionBounds>? {
        val tol = 7f * gestureDensity
        for ((id, r) in bookmarkIconScreenRects.asReversed()) {
            if (x >= r.left - tol && x <= r.right + tol && y >= r.top - tol && y <= r.bottom + tol) {
                return Pair(id, NovelSelectionBounds(r.left, r.top, r.right, r.bottom))
            }
        }
        return null
    }

    private fun highlightHitAt(x: Float, y: Float): Pair<String, NovelSelectionBounds>? {
        val d = activeDoc() ?: return null
        val viewTop = scrollOffset()
        val vh = viewportHeight()
        var best: Pair<String, NovelSelectionBounds>? = null
        for ((index, seg) in d.segments.withIndex()) {
            val spans = persistentHighlightBuckets[index] ?: continue
            val layout = seg.natural?.layout ?: continue
            val segTopScreen = topPad + seg.docY - viewTop
            if (segTopScreen + seg.height < 0 || segTopScreen > vh) continue
            val leftEdge = (hPad + seg.indentLeftPx).toFloat()
            val segPaint = seg.paint ?: paint
            val displayLimit = layout.text.length
            val bodyStart = seg.bodyStart.coerceIn(0, displayLimit)
            if (bodyStart >= displayLimit) continue
            val bands = segmentMarkBands(seg, layout, layout.lineCount, seg.lineSpacingMult, seg.pinyinLineExtraPx, segPaint)
            for (span in spans) {
                if (span.markId.isEmpty()) continue
                val fromDisp = (span.rawStart + bodyStart).coerceIn(bodyStart, displayLimit)
                val toDisp = (span.rawEnd + bodyStart).coerceIn(fromDisp, displayLimit)
                if (toDisp <= fromDisp) continue
                for (line in 0 until layout.lineCount) {
                    if (!computeMarkX(seg, layout, line, fromDisp, toDisp)) continue
                    val l = leftEdge + markXBuf[0]
                    val r = leftEdge + markXBuf[1]
                    val t = segTopScreen + bands[line * 2]
                    val b = segTopScreen + bands[line * 2 + 1]
                    if (x >= l && x <= r && y >= t && y <= b) {
                        best = Pair(span.markId, NovelSelectionBounds(l, t, r, b))
                    }
                }
            }
        }
        return best
    }

    /** 在正文右侧边距绘制小书签绶带（不压正文文字、不改行高排版），并缓存屏幕矩形供点击命中。 */
    private fun drawBookmarkIconsForSegment(
        canvas: Canvas,
        bookmarks: List<BookmarkMarkerSpan>,
        seg: TextSegment,
        layout: Layout,
        bodyStart: Int,
        displayLimit: Int,
        bandTopsBottoms: FloatArray,
    ) {
        val iconW = 9f * gestureDensity
        val iconH = 19f * gestureDensity
        val notch = 4f * gestureDensity
        val rightMargin = 5f * gestureDensity
        val leftEdgeLocal = (hPad + seg.indentLeftPx).toFloat()
        val transY = topPad + seg.docY - scrollOffset()
        for (span in bookmarks) {
            val dispPos = (span.rawOffset + bodyStart).coerceIn(bodyStart, (displayLimit - 1).coerceAtLeast(bodyStart))
            val line = layout.getLineForOffset(dispPos).coerceIn(0, (layout.lineCount - 1).coerceAtLeast(0))
            if (line * 2 + 1 >= bandTopsBottoms.size) continue
            val yTop = bandTopsBottoms[line * 2] - 2f * gestureDensity
            val yBot = yTop + iconH
            val xRight = width.toFloat() - rightMargin - leftEdgeLocal
            val xLeft = xRight - iconW
            if (xLeft < 0f) continue
            bookmarkIconPath.reset()
            bookmarkIconPath.moveTo(xLeft, yTop)
            bookmarkIconPath.lineTo(xRight, yTop)
            bookmarkIconPath.lineTo(xRight, yBot)
            bookmarkIconPath.lineTo((xLeft + xRight) * 0.5f, yBot - notch)
            bookmarkIconPath.lineTo(xLeft, yBot)
            bookmarkIconPath.close()
            markBookmarkPaint.color = span.colorArgb or 0xFF000000.toInt()
            canvas.drawPath(bookmarkIconPath, markBookmarkPaint)
            bookmarkIconScreenRects.add(
                Pair(
                    span.bookmarkId,
                    android.graphics.RectF(
                        xLeft + leftEdgeLocal,
                        yTop + transY,
                        xRight + leftEdgeLocal,
                        yBot + transY,
                    ),
                ),
            )
        }
    }

    /**
     * 全选当前阅读正文（当前章的全部可选正文段落）。
     *
     * 只覆盖 [ChapterDoc.segments] 中真正可排版的正文文本段（[TextSegment.natural] != null），
     * 因此不会包含页码、按钮、状态栏等阅读器 UI 文本；图片/分隔线等非文本块自动跳过。
     * 选区终点是最后一段的显示文本末尾，复制时仍会去掉各段排版前缀。
     */
    private fun selectAllText() {
        stopAuto()
        stopFling()
        val d = activeDoc() ?: return
        var firstIndex = -1
        var lastIndex = -1
        for ((index, seg) in d.segments.withIndex()) {
            if (seg.natural == null) continue
            if (seg.bodyStart >= seg.text.length) continue
            if (firstIndex < 0) firstIndex = index
            lastIndex = index
        }
        if (firstIndex < 0 || lastIndex < 0) return
        val firstSeg = d.segments[firstIndex]
        val lastSeg = d.segments[lastIndex]
        val lastText = lastSeg.natural?.layout?.text ?: lastSeg.text
        draggingHandle = null
        pendingSentenceSelection = false
        // Start at the explicit body boundary, not offset 0: selecting the layout-created
        // indentation would draw a highlight over blank space and poison later drags.
        selection = NovelSelection(firstIndex, firstSeg.bodyStart, lastIndex, lastText.length)
        selectionStage = ThreeLevelStage.MANUAL
        invalidate()
        publishSelectionUi()
        publishSelectionSnapshotEvent()
        onSelectionStarted?.invoke()
    }

    /**
     * 宿主工具栏「复制」按钮：只复制当前高亮选区，不扩展整句、不改变粘贴文本的范围。
     *
     * 复制成功后必须退出选择态：清掉高亮、手柄和选区数据，宿主据 UI 回调收起工具栏。
     * 之前这里只调 copyCurrentSelection()，选区一直留在 View 中，所以工具栏永远不消失。
     * 用 notify = false 清选择，避免 onCleared 把紧接着显示的「已复制」提示关掉。
     */
    fun copySelectionToClipboard() {
        if (copyCurrentSelection()) {
            clearSelection(reason = "action", notify = false)
        }
    }

    /** 宿主工具栏「全选」按钮：选中当前章全部可复制正文。 */
    fun selectAllTextFromToolbar() {
        selectAllText()
    }

    /**
     * 点击位置是否落在**当前选择范围之内**（与绘制高亮使用同一组 [selectionRects] 矩形）。
     *
     * 这是“点击已选中的文字 → 扩成整句”与“点击选区外 → 取消选区”的唯一分界：
     * 只有返回 true 时 DOWN 才会排定 [pendingSentenceSelection]；返回 false 时立即
     * [clearSelection] 并抑制本次点击的翻页/控制栏切换。它本身不触发复制或选句。
     */
    private fun tapInsideSelection(x: Float, y: Float): Boolean {
        val sel = selection ?: return false
        for (r in selectionRects(sel)) {
            if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) {
                return true
            }
        }
        return false
    }

    /**
     * 清掉当前选择（点选区外轻点、切章、主动动作清除等；纯滚动/行距变化不再调用）。
     *
     * @param reason 写入 [NovelSelectionEvent.Cleared] 的原因（`tap_outside`、`chapter_changed`、
     *   `chapter_switch`、`action`、`scrolled_offscreen` 等）。
     * @param notify false 时仍通知宿主隐藏工具栏（`onUiChanged(null)`）并发送
     *   [NovelSelectionEvent.Cleared]，但不回调旧 [onSelectionCleared]，保留宿主的复制/操作提示。
     */
    private fun clearSelection(reason: String = "user", notify: Boolean = true) {
        selectionStage = ThreeLevelStage.NONE
        if (selection == null) {
            draggingHandle = null
            pendingSentenceSelection = false
            pendingOutsideDismiss = false
            onSelectionUiChanged?.invoke(null)
            invalidate()
            onSelectionEvent?.invoke(NovelSelectionEvent.Cleared(reason))
            return
        }
        selection = null
        selectionVersion += 1
        draggingHandle = null
        longPressConsumed = false
        pendingSentenceSelection = false
        pendingOutsideDismiss = false
        removeCallbacks(selectionScrollSyncRunnable)
        selectionScrollSyncPosted = false
        onSelectionUiChanged?.invoke(null)
        invalidate()
        onSelectionEvent?.invoke(NovelSelectionEvent.Cleared(reason))
        if (notify) onSelectionCleared?.invoke()
    }

    /** 宿主回调：选择被清空（用于收起复制提示）。 */
    private var onSelectionCleared: (() -> Unit)? = null

    /**
     * 供宿主（Compose 层）调用的选择能力安装点。
     *
     * 颜色由宿主按当前主题下发，保证高亮与手柄跟随阅读器纸色/暗色，
     * 而不是平台默认的蓝色（需求：不要与当前主题不协调）。
     */
    fun setSelectionSupport(
        highlightColor: Int,
        handleColor: Int,
        onCopy: (String) -> Unit,
        onCleared: () -> Unit,
        onStarted: () -> Unit = {},
        onUiChanged: (NovelSelectionUi?) -> Unit = {},
        onSelectionEvent: (NovelSelectionEvent) -> Unit = {},
    ) {
        selectionHighlightColor = highlightColor
        selectionHandleColor = handleColor
        onCopySelection = onCopy
        onSelectionCleared = onCleared
        onSelectionStarted = onStarted
        onSelectionUiChanged = onUiChanged
        this.onSelectionEvent = onSelectionEvent
    }

    /** 当前选区的屏幕包围盒（只统计视口内可见高亮；空选区返回 null）。 */
    private fun currentSelectionUi(): NovelSelectionUi? {
        val sel = selection?.normalized() ?: return null
        if (sel.isEmpty) return null
        val rects = selectionRects(sel)
        if (rects.isEmpty()) return null
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (r in rects) {
            if (r.left < left) left = r.left
            if (r.top < top) top = r.top
            if (r.right > right) right = r.right
            if (r.bottom > bottom) bottom = r.bottom
        }
        return NovelSelectionUi(NovelSelectionBounds(left, top, right, bottom))
    }

    /**
     * 通知宿主更新工具栏。`show = false` 仅隐藏工具栏（拖手柄中），不清除选择本身。
     * 选择方案的唯一数据源始终是本 View 的 [selection]。
     */
    private fun publishSelectionUi(show: Boolean = true) {
        onSelectionUiChanged?.invoke(if (show) currentSelectionUi() else null)
    }

    /** 递增 [selectionVersion] 并向 [onSelectionEvent] 发出当前选区的 [NovelSelectionEvent.Updated]。 */
    private fun publishSelectionSnapshotEvent(): NovelSelectionSnapshot? {
        selectionVersion += 1
        val snap = currentSelectionSnapshotInternal(selectionVersion) ?: return null
        onSelectionEvent?.invoke(NovelSelectionEvent.Updated(snap))
        return snap
    }

    /**
     * 选区仍保留但屏幕几何/滚动位置改变（滚动、行距段距、字号重排换入、尺寸变化）时调用。
     *
     * - 仍在视口内可见：重发 `onUiChanged` 与新 `Updated(snapshot)`，工具栏/查词卡跟随新 bounds 移动；
     * - 所有选区矩形完全滚出正文视口：清除选区并发出 `Cleared("scrolled_offscreen")`（推荐策略：
     *   屏内滚动选区与浮层实时跟随，彻底滚出屏幕才关闭浮层，避免浮层悬在空白处）。
     */
    private fun syncSelectionAfterGeometryChange() {
        val sel = selection ?: return
        if (width <= 1 || height <= 1 || !isAttachedToWindow || windowVisibility != View.VISIBLE) return
        val vTop = topPad.toFloat()
        val vBottom = (topPad + viewportHeight()).toFloat()
        val visibleBounds = visibleBoundsOf(selectionRects(sel), vTop, vBottom)
        if (visibleBounds != null) {
            onSelectionUiChanged?.invoke(NovelSelectionUi(visibleBounds))
            publishSelectionSnapshotEvent()
        } else {
            clearSelection(reason = "scrolled_offscreen", notify = false)
        }
    }

    private fun visibleBoundsOf(
        rects: List<RectF>,
        vTop: Float = 0f,
        vBottom: Float = Float.MAX_VALUE,
    ): NovelSelectionBounds? {
        if (rects.isEmpty()) return null
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (r in rects) {
            if (r.bottom <= vTop || r.top >= vBottom || r.right <= 0f || r.left >= width.toFloat()) continue
            val cl = r.left.coerceIn(0f, width.toFloat())
            val cr = r.right.coerceIn(0f, width.toFloat())
            val ct = r.top.coerceIn(vTop, vBottom)
            val cb = r.bottom.coerceIn(vTop, vBottom)
            if (cr <= cl || cb <= ct) continue
            if (cl < left) left = cl
            if (ct < top) top = ct
            if (cr > right) right = cr
            if (cb > bottom) bottom = cb
        }
        if (right <= left || bottom <= top) return null
        return NovelSelectionBounds(left, top, right, bottom)
    }

    // --- 对宿主公开的选区/持久标记/定位 API -----------------------------------

    /** 当前选区的不可变快照（无选区或选区暂不可投影时返回 null；不修改 [selectionVersion]）。 */
    fun currentSelectionSnapshot(): NovelSelectionSnapshot? =
        currentSelectionSnapshotInternal(selectionVersion)

    private fun segmentRawInputAt(d: ChapterDoc, index: Int): SegmentRawInput? {
        val seg = d.segments.getOrNull(index) ?: return null
        val natural = seg.natural
        val displayLen = natural?.layout?.text?.length ?: seg.text.length
        return SegmentRawInput(
            segmentIndex = index,
            rawText = seg.rawText,
            bodyStart = seg.bodyStart,
            displayLength = displayLen,
            selectable = natural != null && seg.rawText.isNotEmpty(),
        )
    }

    private fun currentSelectionSnapshotInternal(version: Long): NovelSelectionSnapshot? {
        val sel = selection?.normalized() ?: return null
        if (sel.isEmpty) return null
        val d = activeDoc() ?: return null
        val bounds = boundsOfAllRects(selectionRects(sel)) ?: return null
        val inputAt: (Int) -> SegmentRawInput? = { idx -> segmentRawInputAt(d, idx) }
        val slices = NovelSelectionRawProjection.projectSlices(sel, inputAt)
        if (slices.isEmpty()) return null
        val firstSlice = slices.first()
        val lastSlice = slices.last()
        val contextProj = NovelSelectionRawProjection.buildContextProjection(slices = slices, inputAt = inputAt)
        val quote = contextProj.selectedRawText.take(2048)
        val chapterKey = chapterAnchorKey?.takeIf { it.isNotEmpty() } ?: activeIndex.toString()
        val chapterTitle = chapterAnchorTitle.ifEmpty { currentSpec?.title.orEmpty() }
        val anchor = TextAnchorV1(
            chapterKey = chapterKey,
            contentRef = chapterAnchorContentRef,
            chapterIndexHint = activeIndex,
            chapterTitleSnapshot = chapterTitle,
            startBlock = firstSlice.segmentIndex,
            startUtf16 = firstSlice.rawStart,
            endBlock = lastSlice.segmentIndex,
            endUtf16 = lastSlice.rawEnd,
            quoteText = quote,
            quoteTail = NovelSelectionRawProjection.quoteTailFor(contextProj.selectedRawText),
            quoteLength = contextProj.selectedRawText.length,
            quoteHash = NovelSelectionRawProjection.sha256Hex(contextProj.selectedRawText),
            contextBefore = contextProj.contextBefore,
            contextAfter = contextProj.contextAfter,
            startElementId = d.segments.getOrNull(firstSlice.segmentIndex)?.anchors?.firstOrNull(),
            endElementId = d.segments.getOrNull(lastSlice.segmentIndex)?.anchors?.firstOrNull(),
            fallbackFraction = fraction(),
            sourceSize = chapterAnchorSourceSize,
            sourceMtime = chapterAnchorSourceMtime,
        )
        return NovelSelectionSnapshot(
            version = version,
            chapterIndex = activeIndex,
            startSegment = sel.startSegment,
            startOffset = sel.startOffset,
            endSegment = sel.endSegment,
            endOffset = sel.endOffset,
            anchor = anchor,
            selectedRawText = contextProj.selectedRawText,
            selectedDisplayText = NovelSelectionMath.copyText(selectionBlocks(sel)),
            contextText = contextProj.contextText,
            selectionStartInContext = contextProj.selectionStartInContext,
            selectionEndInContext = contextProj.selectionEndInContext,
            chapterKey = chapterKey,
            contentRef = chapterAnchorContentRef,
            chapterTitle = chapterTitle,
            fallbackFraction = fraction(),
            sourceSize = chapterAnchorSourceSize,
            sourceMtime = chapterAnchorSourceMtime,
            bounds = bounds,
        )
    }

    private fun boundsOfAllRects(rects: List<RectF>): NovelSelectionBounds? {
        if (rects.isEmpty()) return null
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (r in rects) {
            if (r.left < left) left = r.left
            if (r.top < top) top = r.top
            if (r.right > right) right = r.right
            if (r.bottom > bottom) bottom = r.bottom
        }
        return NovelSelectionBounds(left, top, right, bottom)
    }

    /**
     * 无选区时的点书签快照：取视口顶部第一条可见可选正文行的行首，构造点 anchor
     * （`startUtf16 == endUtf16`），quote 取该点起后最多 120 字，contextBefore/After 前后 64 字，
     * bounds 用该行屏幕矩形。同时满足 `contextText.substring(start, end) == selectedRawText`。
     */
    fun currentReadingPositionSnapshot(): NovelSelectionSnapshot? {
        val d = activeDoc() ?: return null
        val viewTop = scrollOffset()
        val vh = viewportHeight()
        for ((index, seg) in d.segments.withIndex()) {
            val natural = seg.natural ?: continue
            if (seg.rawText.isEmpty()) continue
            if (seg.bodyStart >= natural.layout.text.length) continue
            if (seg.docY + seg.height <= viewTop || seg.docY >= viewTop + vh) continue
            val layout = natural.layout
            val mult = seg.lineSpacingMult
            val extra = seg.pinyinLineExtraPx
            var line = lineAtScaledOffset(layout, mult, extra, (viewTop - seg.docY).toFloat())
            while (line < natural.lineCount - 1 &&
                LineGeometry.scaledLineTop(layout.getLineBottom(line), mult, extra, line) + seg.docY <= viewTop
            ) {
                line++
            }
            val charOffset = maxOf(layout.getLineStart(line), seg.bodyStart)
            if (charOffset >= layout.text.length) continue
            val rawLen = seg.rawText.length
            var rawOffset = (charOffset - seg.bodyStart).coerceIn(0, rawLen)
            rawOffset = NovelSelectionRawProjection.snapStartToCodePoint(seg.rawText, rawOffset)
            val quoteEnd = NovelSelectionRawProjection.snapEndToCodePoint(
                seg.rawText,
                (rawOffset + 120).coerceIn(rawOffset, rawLen),
            ).coerceAtLeast(rawOffset)
            val quoteText = seg.rawText.subSequence(rawOffset, quoteEnd).toString()
            if (quoteText.isEmpty()) continue

            val segPaint = seg.paint ?: paint
            val baseline = LineGeometry.scaledBaseline(
                layout.getLineTop(line),
                layout.getLineBaseline(line),
                mult,
                extra,
                line,
            )
            val screenTop = topPad + seg.docY - viewTop + baseline + segPaint.ascent()
            val screenBottom = topPad + seg.docY - viewTop + baseline + segPaint.descent()
            val lineLeft = hPad + seg.indentLeftPx + layout.getLineLeft(line)
            val lineRight = (hPad + seg.indentLeftPx + layout.getLineRight(line)).coerceAtLeast(lineLeft + 1f)
            val bounds = NovelSelectionBounds(
                left = lineLeft,
                top = screenTop.coerceAtMost(screenBottom - 1f),
                right = lineRight,
                bottom = screenBottom.coerceAtLeast(screenTop + 1f),
            )

            // 点上下文窗口：点前后各取余量包住 quoteText，保证 substring 不变量。
            val ctxStartRaw = NovelSelectionRawProjection.snapStartToCodePoint(
                seg.rawText,
                (rawOffset - 64).coerceAtLeast(0),
            )
            val ctxEndRaw = NovelSelectionRawProjection.snapEndToCodePoint(
                seg.rawText,
                (quoteEnd + 64).coerceAtMost(rawLen),
            ).coerceAtLeast(quoteEnd)
            val ctxPrefix = seg.rawText.subSequence(ctxStartRaw, rawOffset).toString()
            val ctxSuffix = seg.rawText.subSequence(quoteEnd.coerceAtMost(rawLen), ctxEndRaw).toString()
            val contextText = ctxPrefix + quoteText + ctxSuffix
            val contextStart = ctxPrefix.length
            val contextEnd = contextStart + quoteText.length
            val contextBefore = takeContextBefore(index, rawOffset, d)
            val contextAfter = NovelSelectionRawProjection.takeFirstUnitsSafe(
                seg.rawText.subSequence(rawOffset.coerceAtMost(rawLen), rawLen),
                64,
            )

            val chapterKey = chapterAnchorKey?.takeIf { it.isNotEmpty() } ?: activeIndex.toString()
            val chapterTitle = chapterAnchorTitle.ifEmpty { currentSpec?.title.orEmpty() }
            val pointAnchor = TextAnchorV1(
                chapterKey = chapterKey,
                contentRef = chapterAnchorContentRef,
                chapterIndexHint = activeIndex,
                chapterTitleSnapshot = chapterTitle,
                startBlock = index,
                startUtf16 = rawOffset,
                endBlock = index,
                endUtf16 = rawOffset,
                quoteText = quoteText,
                quoteTail = "",
                quoteLength = quoteText.length,
                quoteHash = NovelSelectionRawProjection.sha256Hex(quoteText),
                contextBefore = contextBefore,
                contextAfter = contextAfter,
                startElementId = seg.anchors.firstOrNull(),
                endElementId = seg.anchors.firstOrNull(),
                fallbackFraction = fraction(),
                sourceSize = chapterAnchorSourceSize,
                sourceMtime = chapterAnchorSourceMtime,
            )
            return NovelSelectionSnapshot(
                version = selectionVersion,
                chapterIndex = activeIndex,
                startSegment = index,
                startOffset = charOffset,
                endSegment = index,
                endOffset = charOffset,
                anchor = pointAnchor,
                selectedRawText = quoteText,
                selectedDisplayText = quoteText,
                contextText = contextText,
                selectionStartInContext = contextStart,
                selectionEndInContext = contextEnd,
                chapterKey = chapterKey,
                contentRef = chapterAnchorContentRef,
                chapterTitle = chapterTitle,
                fallbackFraction = fraction(),
                sourceSize = chapterAnchorSourceSize,
                sourceMtime = chapterAnchorSourceMtime,
                bounds = bounds,
            )
        }
        return null
    }

    private fun takeContextBefore(segmentIndex: Int, rawStart: Int, d: ChapterDoc): String {
        val seg = d.segments.getOrNull(segmentIndex) ?: return ""
        val sb = StringBuilder(seg.rawText.subSequence(0, rawStart.coerceIn(0, seg.rawText.length)))
        var i = segmentIndex - 1
        var guard = 0
        while (sb.length < 64 && i >= 0 && guard++ < 1000) {
            val prev = d.segments.getOrNull(i)
            if (prev != null && prev.natural != null && prev.rawText.isNotEmpty()) {
                sb.insert(0, "\n")
                sb.insert(0, prev.rawText)
            }
            i--
        }
        return NovelSelectionRawProjection.takeLastUnitsSafe(sb, 64)
    }

    /**
     * 宿主保存高亮/批注/书签成功后主动清掉临时选区：发 `Cleared("action")` 并 `onUiChanged(null)`
     * 隐藏工具栏，但不调用旧 `onSelectionCleared`（避免把宿主刚弹出的提示清掉）。
     */
    fun clearSelectionFromAction() {
        clearSelection(reason = "action", notify = false)
    }

    private var lastHighlightsList: List<SegmentRawRange> = emptyList()
    private var lastNoteMarkersList: List<SegmentRawRange> = emptyList()

    fun setPersistentHighlights(spans: List<SegmentRawRange>) {
        if (spans == lastHighlightsList) return
        lastHighlightsList = spans
        persistentHighlightBuckets = bucketMarks(spans)
        marksVersion++
        invalidate()
    }

    fun setPersistentNoteMarkers(spans: List<SegmentRawRange>) {
        // 兼容旧签名：统一转成批注下划线数据，绝不走独立细线/圆点分支。
        setNoteUnderlineSpans(
            spans.map { NoteUnderlineSpan(it.markId, it.segmentIndex, it.rawStart, it.rawEnd, it.colorArgb, 0L) },
        )
    }

    fun setNoteUnderlineSpans(spans: List<NoteUnderlineSpan>) {
        if (spans == lastNoteUnderlineSpans) return
        lastNoteUnderlineSpans = spans
        val bySeg = HashMap<Int, MutableList<NoteUnderlineSpan>>()
        val resolverBySeg = HashMap<Int, MutableList<tachiyomi.domain.novel.annotation.NoteUnderlineResolver.NoteSpan>>()
        for (s in spans) {
            if (s.rawEnd <= s.rawStart || s.segmentIndex < 0) continue
            bySeg.getOrPut(s.segmentIndex) { ArrayList() }.add(s)
            resolverBySeg.getOrPut(s.segmentIndex) { ArrayList() }.add(
                tachiyomi.domain.novel.annotation.NoteUnderlineResolver.NoteSpan(
                    startUtf16 = s.rawStart,
                    endUtf16 = s.rawEnd,
                    colorArgb = s.colorArgb,
                    noteId = s.noteId,
                    updatedAt = s.updatedAt,
                ),
            )
        }
        noteUnderlineBuckets = bySeg
        noteUnderlineResolverBuckets = resolverBySeg
        marksVersion++
        invalidate()
    }

    fun setBookmarkMarkers(spans: List<BookmarkMarkerSpan>) {
        if (spans == lastBookmarkMarkers) return
        lastBookmarkMarkers = spans
        val bySeg = HashMap<Int, MutableList<BookmarkMarkerSpan>>()
        for (s in spans) {
            if (s.segmentIndex < 0) continue
            bySeg.getOrPut(s.segmentIndex) { ArrayList() }.add(s)
        }
        bookmarkMarkerBuckets = bySeg
        marksVersion++
        invalidate()
    }

    fun setTransientBubbleState(open: Boolean, onOutsideTap: (() -> Unit)? = null) {
        transientBubbleOpen = open
        onTransientBubbleOutsideTap = onOutsideTap
    }

    private fun bucketMarks(spans: List<SegmentRawRange>): Map<Int, List<SegmentRawRange>> {
        val out = HashMap<Int, MutableList<SegmentRawRange>>()
        for (span in spans) {
            if (span.rawEnd <= span.rawStart || span.segmentIndex < 0) continue
            out.getOrPut(span.segmentIndex) { ArrayList() }.add(span)
        }
        return out
    }

    fun setChapterAnchorContext(
        chapterKey: String,
        contentRef: String?,
        chapterTitle: String,
        sourceSize: Long = 0L,
        sourceMtime: Long = 0L,
    ) {
        // 幂等 setter：只更新锚点上下文字段，不触发布局重排或清选区。
        if (chapterAnchorKey == chapterKey &&
            chapterAnchorContentRef == contentRef &&
            chapterAnchorTitle == chapterTitle &&
            chapterAnchorSourceSize == sourceSize &&
            chapterAnchorSourceMtime == sourceMtime
        ) {
            return
        }
        chapterAnchorKey = chapterKey
        chapterAnchorContentRef = contentRef
        chapterAnchorTitle = chapterTitle
        chapterAnchorSourceSize = sourceSize
        chapterAnchorSourceMtime = sourceMtime
    }

    // --- 精确定位落点与持久标记绘制 -------------------------------------------

    /**
     * 在当前 active 文档（或下次文档装载后）定位到 `segmentIndex` 段内 `rawOffsetInBody + seg.bodyStart`
     * 所在行：目标段已排版后一次性滚到视口上方约 1/4 处（夹 min/max scroll），对 `flashSpans`
     * 画约 900ms 淡色/描边闪烁，最后只调用一次 [notifyPosition]。
     *
     * - 单槽位 pending：目标段尚未排到时保留请求，排完文档换入或后续帧推进后消费，绝不因一次
     *   半成品读取失败就丢请求，也绝不在半成品坐标上提前滚动；
     * - 超 4 秒仍未找到目标段 → 降级到 `d.offsetForFraction(fallbackFraction)` 一次；
     * - `segmentIndex < 0` → 立即（或文档可用后立刻）降级到 `fallbackFraction` 且不闪烁区间。
     */
    fun requestExactLanding(
        segmentIndex: Int,
        rawOffsetInBody: Int,
        flashSpans: List<SegmentRawRange> = emptyList(),
        fallbackFraction: Float = 0f,
    ) {
        val now = SystemClock.uptimeMillis()
        if (segmentIndex < 0) {
            pendingExactLanding = PendingExactLanding(
                segmentIndex = -1,
                rawOffsetInBody = 0,
                flashSpans = emptyList(),
                fallbackFraction = fallbackFraction.coerceIn(0f, 1f),
                deadlineUptimeMs = now + EXACT_LANDING_TIMEOUT_MS,
            )
            if (!tryConsumeExactLanding() && !exactLandingPolling) {
                exactLandingPolling = true
                postOnAnimation(exactLandingRunnable)
            }
            return
        }
        pendingExactLanding = PendingExactLanding(
            segmentIndex = segmentIndex,
            rawOffsetInBody = rawOffsetInBody.coerceAtLeast(0),
            flashSpans = flashSpans.filter { it.rawEnd > it.rawStart },
            fallbackFraction = fallbackFraction.coerceIn(0f, 1f),
            deadlineUptimeMs = now + EXACT_LANDING_TIMEOUT_MS,
        )
        if (!tryConsumeExactLanding() && !exactLandingPolling) {
            exactLandingPolling = true
            postOnAnimation(exactLandingRunnable)
        }
    }

    private fun pollExactLanding() {
        exactLandingPolling = false
        if (pendingExactLanding == null) return
        if (tryConsumeExactLanding()) return
        if (pendingExactLanding != null) {
            exactLandingPolling = true
            postOnAnimation(exactLandingRunnable)
        }
    }

    /** @return true 表示本次 pending 已被消费（成功落点或超时降级）或没有 pending。 */
    private fun tryConsumeExactLanding(): Boolean {
        val req = pendingExactLanding ?: return false
        if (width <= 1 || height <= 1 || windowVisibility != View.VISIBLE) return false
        val d = activeDoc()
        if (d == null || !d.ready) {
            if (SystemClock.uptimeMillis() >= req.deadlineUptimeMs && d != null) {
                pendingExactLanding = null
                setScrollOffset(d.offsetForFraction(req.fallbackFraction))
                notifyPosition()
                invalidate()
                return true
            }
            return false
        }

        if (req.segmentIndex < 0) {
            pendingExactLanding = null
            setScrollOffset(d.offsetForFraction(req.fallbackFraction))
            notifyPosition()
            invalidate()
            return true
        }

        val seg = d.segments.getOrNull(req.segmentIndex)
        // buildStep 先构建 natural 再 segments += seg，因此能取到 seg 就意味着该段 StaticLayout 已建好；
        // natural == null（被吸收进标题的段）则等整章 buildComplete 后按 seg.docY 定位。
        val segReady = seg != null && (seg.natural != null || d.buildComplete)
        if (segReady && seg != null) {
            pendingExactLanding = null
            val layout = seg.natural?.layout
            val targetY = if (layout != null) {
                val displayOffset = (req.rawOffsetInBody + seg.bodyStart)
                    .coerceIn(0, layout.text.length)
                val line = layout.getLineForOffset(
                    displayOffset.coerceIn(0, (layout.text.length - 1).coerceAtLeast(0)),
                )
                val lineTop = LineGeometry.scaledLineTop(
                    layout.getLineTop(line),
                    seg.lineSpacingMult,
                    seg.pinyinLineExtraPx,
                    line,
                )
                (seg.docY + lineTop - viewportHeight() * 0.25f).roundToInt()
                    .coerceIn(d.minScroll, d.maxScroll)
            } else {
                seg.docY.coerceIn(d.minScroll, d.maxScroll)
            }
            setScrollOffset(targetY)
            startFlashSpans(req.flashSpans)
            notifyPosition()
            invalidate()
            return true
        }

        if (SystemClock.uptimeMillis() >= req.deadlineUptimeMs) {
            pendingExactLanding = null
            setScrollOffset(d.offsetForFraction(req.fallbackFraction))
            notifyPosition()
            invalidate()
            return true
        }
        return false
    }

    private fun startFlashSpans(spans: List<SegmentRawRange>) {
        removeCallbacks(flashRunnable)
        activeFlashSpans = spans
        if (spans.isEmpty()) {
            flashAnimating = false
            return
        }
        val now = SystemClock.uptimeMillis()
        flashStartUptimeMs = now
        flashEndUptimeMs = now + FLASH_DURATION_MS
        flashAnimating = true
        postOnAnimation(flashRunnable)
    }

    private fun segmentMarkBands(
        seg: TextSegment,
        layout: Layout,
        lineCount: Int,
        mult: Float,
        extra: Float,
        segPaint: TextPaint,
    ): FloatArray {
        val cached = segmentMarkBandCache[seg]
        if (cached != null &&
            cached.layout === layout &&
            cached.mult == mult &&
            cached.extra == extra &&
            cached.marksVersion == marksVersion &&
            cached.background == background &&
            cached.bands.size == lineCount * 2
        ) {
            return cached.bands
        }
        val arr = FloatArray(lineCount * 2)
        val ascent = segPaint.ascent()
        val descent = segPaint.descent()
        for (line in 0 until lineCount) {
            val baseline = LineGeometry.scaledBaseline(
                layout.getLineTop(line),
                layout.getLineBaseline(line),
                mult,
                extra,
                line,
            )
            arr[line * 2] = baseline + ascent
            arr[line * 2 + 1] = baseline + descent
        }
        if (segmentMarkBandCache.size > 256) segmentMarkBandCache.clear()
        segmentMarkBandCache[seg] = SegmentMarkBandCache(
            layout = layout,
            mult = mult,
            extra = extra,
            marksVersion = marksVersion,
            background = background,
            bands = arr,
        )
        return arr
    }

    /** 计算段局部 x 区间并写入复用的 [markXBuf]（无每行对象分配）；区间无可见宽度时 false。 */
    private fun computeMarkX(
        seg: TextSegment,
        layout: Layout,
        line: Int,
        fromDisp: Int,
        toDisp: Int,
    ): Boolean {
        val ls = layout.getLineStart(line)
        val le = layout.getLineEnd(line)
        val s = maxOf(fromDisp, ls, seg.bodyStart)
        var e = minOf(toDisp, le)
        while (e > s && (layout.text[e - 1] == '\n' || layout.text[e - 1] == '\r')) e--
        if (e <= s) return false
        val stretched = justifiedGlyphStarts(seg, layout, line)
        val x1: Float
        val x2: Float
        if (stretched != null) {
            val maxIdx = stretched.size - 1
            x1 = stretched[(s - ls).coerceIn(0, maxIdx)]
            x2 = stretched[(e - ls).coerceIn(0, maxIdx)]
        } else {
            x1 = layout.getPrimaryHorizontal(s)
            x2 = if (e >= le) layout.getLineRight(line) else layout.getPrimaryHorizontal(e)
        }
        markXBuf[0] = minOf(x1, x2)
        markXBuf[1] = maxOf(x1, x2)
        return markXBuf[1] - markXBuf[0] > 0.5f
    }

    /** 段局部坐标下绘制持久高亮、批注细线/圆点与精确落点闪烁（必须在 drawBodyLine 之前调用）。 */
    private fun drawSegmentMarks(
        canvas: Canvas,
        segmentIndex: Int,
        seg: TextSegment,
        layout: Layout,
        lines: IntRange,
        mult: Float,
        extra: Float,
    ) {
        if (seg.rawText.isEmpty()) return
        val segPaint = seg.paint ?: paint
        val displayLimit = layout.text.length
        val bodyStart = seg.bodyStart.coerceIn(0, displayLimit)
        if (bodyStart >= displayLimit) return
        val bandTopsBottoms = segmentMarkBands(seg, layout, layout.lineCount, mult, extra, segPaint)

        val highlights = persistentHighlightBuckets[segmentIndex]
        if (!highlights.isNullOrEmpty()) {
            for (span in highlights) {
                val fromDisp = (span.rawStart + bodyStart).coerceIn(bodyStart, displayLimit)
                val toDisp = (span.rawEnd + bodyStart).coerceIn(bodyStart, displayLimit)
                if (toDisp <= fromDisp) continue
                val color = span.colorArgb.takeIf { it != 0 } ?: selectionHandleColor
                // 预 blend 成不透明色，Paint.alpha = 255：多色重叠不会叠出脏斑，文字清晰可读。
                val bgLuma = 0.299f * Color.red(background) +
                    0.587f * Color.green(background) +
                    0.114f * Color.blue(background)
                val baseMix = if (bgLuma > 140f) 0.38f else 0.30f
                val ratio = (baseMix * (Color.alpha(color) / 255f)).coerceIn(0f, 1f)
                markHighlightPaint.color = blend(background, color, ratio)
                markHighlightPaint.alpha = 255
                for (line in lines) {
                    if (line < 0 || line >= layout.lineCount) continue
                    if (!computeMarkX(seg, layout, line, fromDisp, toDisp)) continue
                    val top = bandTopsBottoms[line * 2]
                    val bottom = bandTopsBottoms[line * 2 + 1]
                    canvas.drawRect(markXBuf[0], top, markXBuf[1], bottom, markHighlightPaint)
                }
            }
        }

        // 批注不再在这里画任何额外细线或圆点：批注线已由 drawUnifiedLineUnderlines 与全局下划线共用绘制。
        val bookmarks = bookmarkMarkerBuckets[segmentIndex]
        if (!bookmarks.isNullOrEmpty()) {
            drawBookmarkIconsForSegment(
                canvas = canvas,
                bookmarks = bookmarks,
                seg = seg,
                layout = layout,
                bodyStart = bodyStart,
                displayLimit = displayLimit,
                bandTopsBottoms = bandTopsBottoms,
            )
        }

        if (activeFlashSpans.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            val total = (flashEndUptimeMs - flashStartUptimeMs).coerceAtLeast(1L)
            val progress = ((now - flashStartUptimeMs).toFloat() / total).coerceIn(0f, 1f)
            // 2.8 秒柔和双脉冲，前中段亮度保持充足不瞬间暗下去，末段平滑淡出，肉眼容易捕捉。
            val pulse = abs(sin(progress * Math.PI * 2.0)).toFloat()
            val envelope = ((0.3f + 0.7f * pulse) * (1f - progress * progress)).coerceIn(0f, 1f)
            flashStrokePaint.strokeWidth = 1.5f * gestureDensity
            for (span in activeFlashSpans) {
                if (span.segmentIndex != segmentIndex) continue
                val fromDisp = (span.rawStart + bodyStart).coerceIn(bodyStart, displayLimit)
                val toDisp = (span.rawEnd + bodyStart).coerceIn(bodyStart, displayLimit)
                if (toDisp <= fromDisp) continue
                val baseColor = span.colorArgb.takeIf { it != 0 } ?: selectionHandleColor
                flashFillPaint.color = withAlpha(blend(background, baseColor, 0.42f), envelope)
                flashStrokePaint.color = withAlpha(blend(background, baseColor, 0.75f), envelope * 0.85f)
                for (line in lines) {
                    if (line < 0 || line >= layout.lineCount) continue
                    if (!computeMarkX(seg, layout, line, fromDisp, toDisp)) continue
                    val top = bandTopsBottoms[line * 2]
                    val bottom = bandTopsBottoms[line * 2 + 1]
                    canvas.drawRect(markXBuf[0], top, markXBuf[1], bottom, flashFillPaint)
                    canvas.drawRect(markXBuf[0], top, markXBuf[1], bottom, flashStrokePaint)
                }
            }
        }
    }

    /**
     * 长按识别：超过系统长按时长且手指没移动（未超过 touchSlop）→ 进入选择模式。
     *
     * 用一个 postDelayed 的 Runnable 而不是在 MOVE 里比较时间，是为了让"按住不动"
     * 也能触发（MOVE 事件在手指不动时不会到来）。
     */
    private fun scheduleSelectionLongPress(x: Float, y: Float) {
        cancelSelectionLongPress()
        // Selection can only begin on an actual body glyph. Blank indentation, paragraph
        // spacing, line gaps and non-visible states never arm the long-press at all.
        if (!isAttachedToWindow || windowVisibility != View.VISIBLE) return
        if (hitTestText(x, y) == null) return
        val r = Runnable {
            selectionLongPressRunnable = null
            if (dragging || !isAttachedToWindow || windowVisibility != View.VISIBLE) return@Runnable
            val hit = hitTestText(x, y) ?: return@Runnable
            longPressFired = true
            longPressConsumed = true
            stopFling()
            stopAuto()
            // 长按是唯一进入第一级选词（WORD）的手势入口；词边界与纯 JVM onLongPress 契约一致。
            val d = ThreeLevelSelectionLogic.onLongPress(wordSelectionAtHit(hit))
            applyThreeLevelDecision(d)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        selectionLongPressRunnable = r
        postDelayed(r, longPressTimeoutMs.toLong())
    }

    private fun cancelSelectionLongPress() {
        selectionLongPressRunnable?.let { removeCallbacks(it) }
        selectionLongPressRunnable = null
    }

    /** 宿主回调：进入选择模式（用于显示"复制"提示条）。 */
    private var onSelectionStarted: (() -> Unit)? = null

    /** 命中哪个手柄（用于开始拖动手柄）。null = 没命中任何手柄。 */
    private fun handleAt(x: Float, y: Float): NovelSelectionHandle? {
        val sel = selection ?: return null
        val (start, end) = handlePositions(sel) ?: return null
        val startKnob = handleKnobCenter(start, NovelSelectionHandle.START)
        val endKnob = handleKnobCenter(end, NovelSelectionHandle.END)
        val r = handleTouchRadiusPx
        val ds = (x - startKnob.x) * (x - startKnob.x) + (y - startKnob.y) * (y - startKnob.y)
        val de = (x - endKnob.x) * (x - endKnob.x) + (y - endKnob.y) * (y - endKnob.y)
        fun nearest(): NovelSelectionHandle =
            if (ds <= de) NovelSelectionHandle.START else NovelSelectionHandle.END

        // 视觉握点本身（加很小的 1.25x 容差）优先：与用户看到的圆形位置一致。
        val visualRadius = handleRadiusPx * 1.25f
        val nearStartKnob = ds <= visualRadius * visualRadius
        val nearEndKnob = de <= visualRadius * visualRadius
        if (nearStartKnob || nearEndKnob) return nearest()

        // 高亮选区内部的点击属于「再点文字 → 选整句」，不能被放大后的手柄热区吃掉。
        // 单字/短词选区尤其明显：旧的整圈放大热区会覆盖到字的中心。
        if (tapInsideSelection(x, y)) return null

        val inStart = ds <= r * r
        val inEnd = de <= r * r
        return when {
            inStart && inEnd -> nearest()
            inStart -> NovelSelectionHandle.START
            inEnd -> NovelSelectionHandle.END
            else -> null
        }
    }

    /**
     * 拖动手柄到手指位置 [fingerX], [fingerY]。
     *
     * 1. 先减去按下时记录的「手指 → 行底锚点」抓取偏移，得到手柄锚点。左右手柄
     *    使用同一个锚点坐标与同一行内探针（`anchorY - 0.5px`），不会再出现
     *    「右手柄按在圆点上、回查 y 却落到下一行」的不对称；
     * 2. 用最近可见文本段映射（段落间空隙不会跳到章末），取的是**字符边界**
     *    [TextHit.boundaryOffset]（不是长按组词用的字符下标）；
     * 3. 选区始终归一化保存；若拖动越过另一端，[NovelSelectionDragMath] 会把
     *    "仍被手指拖着的端点"一起翻到新的 normalize 方向，避免下一次 MOVE 改错端。
     */
    private fun dragHandleTo(handle: NovelSelectionHandle, fingerX: Float, fingerY: Float) {
        val sel = selection ?: return
        val anchorX = fingerX - dragGrabOffsetX
        val anchorY = fingerY - dragGrabOffsetY
        // 锚点正好位于行底；向上探 0.5px 保证映射回的是该行而不是下一行顶部。
        val hit = hitTestTextForDrag(anchorX, anchorY - 0.5f) ?: return
        val updated = NovelSelectionDragMath.update(
            selection = sel,
            draggingHandle = handle,
            segmentIndex = hit.segmentIndex,
            offset = hit.boundaryOffset,
        )
        selection = updated.selection
        selectionStage = ThreeLevelStage.MANUAL
        draggingHandle = updated.handle
        selectionVersion += 1
        onSelectionEvent?.invoke(NovelSelectionEvent.HandleDragging(selectionVersion))
        invalidate()
    }

    private fun linkAt(x: Float, y: Float): String? {
        val d = activeDoc() ?: return null
        val vh = viewportHeight()
        val viewTop = scrollOffset()
        for (seg in d.segments) {
            val segBottom = seg.docY + seg.height
            if (segBottom <= viewTop || seg.docY >= viewTop + vh) continue
            val screenY = topPad + seg.docY - viewTop
            if (y < screenY || y > screenY + seg.height) continue
            val natural = seg.natural ?: continue
            val layout = natural.layout
            val links = seg.links
            if (links.isEmpty()) continue
            val leftEdge = hPad + seg.indentLeftPx
            // 点击位置映射回当前几何（行距 + 可能存在的拼音带）。
            val line = lineAtScaledOffset(
                layout,
                seg.lineSpacingMult,
                seg.pinyinLineExtraPx,
                y - screenY,
            )
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line)
            val lineLeft = layout.getLineLeft(line)
            val lineRight = layout.getLineRight(line)
            if (x < leftEdge + lineLeft || x > leftEdge + lineRight) continue
            val charOffset = layout.getOffsetForHorizontal(line, (x - leftEdge).coerceIn(lineLeft, lineRight))
            if (charOffset < lineStart || charOffset > lineEnd) continue
            for (link in links) {
                if (charOffset in link.start until link.end) return link.href
            }
        }
        return null
    }

    private fun startFling(velocityY: Float) {
        stopFling()
        val d = activeDoc() ?: return
        // Hand momentum to the platform scroller instead of a hand-rolled friction loop:
        // OverScroller integrates a time-based quintic decay (the same physics ScrollView and
        // RecyclerView use), so the coast is frame-rate independent and its velocity falls off
        // continuously instead of being multiplied down once per frame.
        // Coordinate mapping: the content offset grows when the finger moves up (negative vY).
        val start = scrollOffset()
        scroller.fling(
            0,
            start,
            0,
            (-velocityY).roundToInt(),
            0,
            0,
            d.minScroll,
            d.maxScroll,
        )
        flingActive = true
        postOnAnimation(flingRunnable)
    }

    private fun stopFling() {
        flingActive = false
        removeCallbacks(flingRunnable)
        if (!scroller.isFinished) scroller.abortAnimation()
    }

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (!flingActive) return
            // computeScrollOffset() advances from elapsed time, never from "one step per frame".
            if (!scroller.computeScrollOffset()) {
                stopFling()
                return
            }
            val d = activeDoc() ?: run {
                stopFling()
                return
            }
            val y = scroller.currY.coerceIn(d.minScroll, d.maxScroll)
            if (y == scrollOffset() && scroller.isFinished) {
                stopFling()
                return
            }
            setScrollOffset(y)
            notifyPosition()
            invalidate()
            if (scroller.isFinished) {
                // 惯性结束：排版泵立刻接回来（fling 期间它主动让位给滚动）。
                kickLayoutPump()
                // The platform scroller stops exactly at the range edge it was given: the coast
                // ends at the chapter boundary without a hard cut into the neighbouring chapter.
                stopFling()
                return
            }
            postOnAnimation(this)
        }
    }

    // --- 预排版泵（见 pumpLayout） ------------------------------------------

    /**
     * 空闲时持续推进排版的帧回调。
     *
     * 只在"还有章没排完"时保持循环；一旦全部排完就停止 post，不产生常驻空转
     * （因此不会持续耗电/占 CPU）。
     */
    private val layoutPumpRunnable = object : Runnable {
        override fun run() {
            val more = pumpLayout()
            if (more) {
                postOnAnimation(this)
            } else {
                layoutPumpActive = false
            }
        }
    }

    private var layoutPumpActive = false

    /** 启动预排版泵（幂等）。任何"文档不完整 / 邻章缺失 / 排版参数变化"之后都必须调用。 */
    private fun kickLayoutPump() {
        if (layoutPumpActive) return
        layoutPumpActive = true
        postOnAnimation(layoutPumpRunnable)
    }

    private fun pageUp() {
        val d = activeDoc() ?: return
        val step = viewportHeight()
        val cur = scrollOffset()
        if (cur - step >= d.minScroll) {
            advanceBy(-step)
        } else if (cur > d.minScroll) {
            advanceBy(d.minScroll - cur)
        } else {
            checkBoundary(forward = false)
        }
    }

    private fun pageDown() {
        val d = activeDoc() ?: return
        val step = viewportHeight()
        val cur = scrollOffset()
        if (cur + step <= d.maxScroll) {
            advanceBy(step)
        } else if (cur < d.maxScroll) {
            advanceBy(d.maxScroll - cur)
        } else {
            checkBoundary(forward = true)
        }
    }
}
