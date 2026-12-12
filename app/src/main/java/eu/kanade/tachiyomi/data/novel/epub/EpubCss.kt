package eu.kanade.tachiyomi.data.novel.epub

import org.jsoup.nodes.Element

/**
 * Computed text style for one rendered XHTML block.
 *
 * All sizes are **relative** so the renderer can resolve them against the reader's current global
 * settings (base font size / line height / theme), which keeps user-adjustable reading settings
 * effective even when the book's CSS is applied:
 * - [fontSizeRatio] is a multiplier of the reader's base font size (1.0 = same size);
 * - [lineHeightRatio] is an extra multiplier chained on top of the reader's line height;
 * - [textIndentRatio] / [marginTopRatio] / [marginBottomRatio] / [marginLeftRatio] and the
 *   matching [paddingTopRatio] / [paddingBottomRatio] / [paddingLeftRatio] are multipliers of
 *   the reader's base font size (in "em against a 16px nominal base").
 */
data class EpubTextStyle(
    val fontSizeRatio: Float? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    /** One of the generic families the reader can render: "serif" / "monospace" / "sans-serif"; null = reader default. */
    val fontFamily: String? = null,
    /** Resolved sRGB color (AARRGGBB); applied by the renderer only when readable on the theme background. */
    val colorArgb: Int? = null,
    /** "left" / "center" / "right" / "justify". */
    val textAlign: String? = null,
    val textIndentRatio: Float? = null,
    val lineHeightRatio: Float? = null,
    val marginTopRatio: Float? = null,
    val marginBottomRatio: Float? = null,
    val marginLeftRatio: Float? = null,
    /** Box padding mapped the same way as margins (extra block spacing / left indent). */
    val paddingTopRatio: Float? = null,
    val paddingBottomRatio: Float? = null,
    val paddingLeftRatio: Float? = null,
    val hidden: Boolean = false,
) {
    companion object {
        val NONE = EpubTextStyle()
    }
}

/** One parsed CSS rule: [selector] text, specificity (ids, classes, elements) and declarations. */
data class CssRule(
    val selector: String,
    val specificity: Triple<Int, Int, Int>,
    val declarations: Map<String, String>,
    val order: Int,
)

/**
 * Minimal, dependency-free CSS parser covering the subset the native reader can render:
 *
 * - comments (slash-asterisk blocks) stripped;
 * - selectors: element, `.class`, `#id`, `tag.class`, `tag#id`, `*`, descendant chains
 *   (`div p`), comma groups; unsupported syntax (pseudo-classes, attributes, `>`, `+`, `~`)
 *   drops that selector instead of failing the whole sheet;
 * - declarations split on `;` outside quotes/parens;
 * - `!important` is honoured by bumping the declaration's weight.
 *
 * Unsupported properties are ignored (graceful degradation): they never affect layout.
 */
object EpubCssParser {

    /** Parses [cssText] into rules, keeping source order for same-specificity ties. */
    fun parse(cssText: String): List<CssRule> {
        val clean = cssText.replace(COMMENT_REGEX, " ")
        val rules = mutableListOf<CssRule>()
        var i = 0
        var order = 0
        while (i < clean.length) {
            val open = clean.indexOf('{', i)
            if (open < 0) break
            val close = clean.indexOf('}', open)
            if (close < 0) break
            val selectorText = clean.substring(i, open).trim()
            val body = clean.substring(open + 1, close).trim()
            if (selectorText.isNotEmpty() && body.isNotEmpty()) {
                val declarations = parseDeclarations(body)
                for (sel in selectorText.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                    val spec = specificityOf(sel)
                    if (spec != null) {
                        rules += CssRule(sel, spec, declarations, order)
                        order++
                    }
                }
            }
            i = close + 1
        }
        return rules
    }

    /** Splits a declaration block into property -> value pairs (last `!important` wins). */
    internal fun parseDeclarations(body: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val important = LinkedHashMap<String, String>()
        var i = 0
        while (i < body.length) {
            val semi = findSemicolon(body, i)
            val decl = body.substring(i, semi).trim()
            val colon = decl.indexOf(':')
            if (colon > 0) {
                val prop = decl.substring(0, colon).trim().lowercase()
                var value = decl.substring(colon + 1).trim()
                if (prop.isNotEmpty() && value.isNotEmpty()) {
                    val imp = value.endsWith("!important", ignoreCase = true)
                    if (imp) value = value.substringBeforeLast('!').trim()
                    (if (imp) important else out)[prop] = value
                }
            }
            i = semi + 1
        }
        out.putAll(important)
        return out
    }

    /** Specificity of a single selector; null when the selector uses unsupported syntax. */
    internal fun specificityOf(selector: String): Triple<Int, Int, Int>? {
        if (selector.any { it in UNSUPPORTED_SELECTOR_CHARS }) return null
        var ids = 0
        var classes = 0
        var elements = 0
        for (part in selector.split(WHITESPACE_REGEX)) {
            if (part.isEmpty() || part == "*") continue
            var i = 0
            while (i < part.length) {
                when (part[i]) {
                    '#' -> {
                        ids++
                        i++
                        // 跳过 id 名称（属于 # 记号，不是标签）
                        while (i < part.length && part[i] != '.' && part[i] != '#') i++
                    }
                    '.' -> {
                        classes++
                        i++
                        // 跳过类名（属于 . 记号，不是标签）
                        while (i < part.length && part[i] != '.' && part[i] != '#') i++
                    }
                    else -> {
                        // 开头的标识符 = 标签名（如 `div.box` 的 div）
                        while (i < part.length && part[i] != '.' && part[i] != '#') i++
                        elements++
                    }
                }
            }
        }
        return Triple(ids, classes, elements)
    }

    /** True when [element] matches [selector] (simple parts + descendant chain). */
    internal fun matches(selector: String, element: Element): Boolean {
        val parts = selector.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        if (!simpleMatches(parts.last(), element)) return false
        if (parts.size == 1) return true
        var current: Element? = element.parent()
        var idx = parts.size - 2
        while (idx >= 0 && current != null) {
            if (simpleMatches(parts[idx], current)) idx--
            current = current.parent()
        }
        return idx < 0
    }

    private fun simpleMatches(part: String, element: Element): Boolean {
        if (part == "*") return true
        var tag: String? = null
        var i = 0
        while (i < part.length) {
            when (part[i]) {
                '#' -> {
                    val start = ++i
                    while (i < part.length && part[i] != '.' && part[i] != '#') i++
                    val id = part.substring(start, i)
                    if (id.isNotEmpty() && element.id() != id) return false
                }
                '.' -> {
                    val start = ++i
                    while (i < part.length && part[i] != '.' && part[i] != '#') i++
                    val cls = part.substring(start, i)
                    if (cls.isNotEmpty() && !element.hasClass(cls)) return false
                }
                else -> {
                    val start = i
                    while (i < part.length && part[i] != '.' && part[i] != '#') i++
                    tag = part.substring(start, i)
                }
            }
        }
        return tag == null || tag.isEmpty() || element.tagName().equals(tag, ignoreCase = true)
    }

    /**
     * Computes the effective style of [element] by cascading, in order:
     * (1) inherited properties from [inherited]; (2) author rules by specificity + source order;
     * (3) the inline `style` attribute; (4) UA defaults for headings. Unsupported properties are
     * silently ignored.
     */
    fun computeStyle(
        element: Element?,
        rules: List<CssRule>,
        inherited: EpubTextStyle,
        headingLevel: Int,
    ): EpubTextStyle {
        val matched = mutableListOf<CssRule>()
        if (element != null) {
            for (rule in rules) {
                if (matches(rule.selector, element)) matched += rule
            }
            matched.sortWith(
                compareBy<CssRule> { it.specificity.first }
                    .thenBy { it.specificity.second }
                    .thenBy { it.specificity.third }
                    .thenBy { it.order },
            )
        }
        val decls = LinkedHashMap<String, String>()
        for (rule in matched) decls.putAll(rule.declarations)
        if (element != null) {
            val inline = element.attr("style").takeIf { it.isNotBlank() }
            if (inline != null) decls.putAll(parseDeclarations(inline))
        }
        return apply(decls, inherited, headingLevel)
    }

    private fun apply(decls: Map<String, String>, inherited: EpubTextStyle, headingLevel: Int): EpubTextStyle {
        if (decls["display"].equals("none", ignoreCase = true) ||
            decls["visibility"].equals("hidden", ignoreCase = true)
        ) {
            return EpubTextStyle(hidden = true)
        }

        // Font size: absolute ratio against the reader base (px/pt against a 16px nominal base,
        // em/% chained from the inherited ratio). Heading UA defaults apply when CSS is silent.
        val fontSize = decls["font-size"]?.let { parseFontSize(it, inherited.fontSizeRatio) }
            ?: if (headingLevel in 1..HEADING_DEFAULT_RATIOS.size && inherited.fontSizeRatio == null) {
                HEADING_DEFAULT_RATIOS[headingLevel - 1]
            } else {
                inherited.fontSizeRatio
            }

        // Font weight/style/family: inherited unless the element declares its own.
        val bold = decls["font-weight"]?.let { parseBold(it) }
            ?: if (headingLevel in 1..3 && inherited.bold == null) true else inherited.bold
        val italic =
            decls["font-style"]?.let {
                it.equals("italic", ignoreCase = true) || it.equals("oblique", ignoreCase = true)
            }
                ?: inherited.italic
        val family = decls["font-family"]?.let { parseFontFamily(it) } ?: inherited.fontFamily

        val color = decls["color"]?.let { parseColor(it) } ?: inherited.colorArgb
        val align = decls["text-align"]?.lowercase()?.takeIf { it in SUPPORTED_ALIGNS } ?: inherited.textAlign

        val textIndent = decls["text-indent"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
        val lineHeight = decls["line-height"]?.let { parseLineHeight(it) }
            ?: inherited.lineHeightRatio
        // CSS 简写 margin/padding（1-4 值）先展开，长写属性（margin-top 等）优先覆盖简写。
        val marginSh = decls["margin"]?.let { expandBoxShorthand(it, inherited.fontSizeRatio) }
        val paddingSh = decls["padding"]?.let { expandBoxShorthand(it, inherited.fontSizeRatio) }
        val marginTop = decls["margin-top"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: marginSh?.getOrNull(0)
        val marginBottom = decls["margin-bottom"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: marginSh?.getOrNull(2)
        val marginLeft = decls["margin-left"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: marginSh?.getOrNull(3)
        // Box padding 按同样的相对单位解析；渲染层把 padding-top/bottom 当作块外额外间距、
        // padding-left 当作额外缩进（引擎没有 CSS 盒模型，但能表达“额外空白/缩进”的排版意图）。
        val paddingTop = decls["padding-top"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: paddingSh?.getOrNull(0)
        val paddingBottom = decls["padding-bottom"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: paddingSh?.getOrNull(2)
        val paddingLeft = decls["padding-left"]?.let { parseEmRatio(it, inherited.fontSizeRatio) }
            ?: paddingSh?.getOrNull(3)

        return EpubTextStyle(
            fontSizeRatio = fontSize,
            bold = bold,
            italic = italic,
            fontFamily = family,
            colorArgb = color,
            textAlign = align,
            textIndentRatio = textIndent,
            lineHeightRatio = lineHeight,
            marginTopRatio = marginTop,
            marginBottomRatio = marginBottom,
            marginLeftRatio = marginLeft,
            paddingTopRatio = paddingTop,
            paddingBottomRatio = paddingBottom,
            paddingLeftRatio = paddingLeft,
        )
    }

    private fun parseFontSize(value: String, inherited: Float?): Float? {
        val s = value.trim().lowercase()
        return when {
            s.endsWith("em") -> {
                val e = s.removeSuffix("em").trim().toFloatOrNull() ?: return null
                (inherited ?: 1f) * e
            }
            s.endsWith("%") -> {
                val p = s.removeSuffix("%").trim().toFloatOrNull() ?: return null
                (inherited ?: 1f) * p / 100f
            }
            s.endsWith("px") -> {
                val px = s.removeSuffix("px").trim().toFloatOrNull() ?: return null
                px / 16f
            }
            s.endsWith("pt") -> {
                val pt = s.removeSuffix("pt").trim().toFloatOrNull() ?: return null
                pt * 4f / 3f / 16f
            }
            else -> when (s) {
                "xx-small" -> 0.6f
                "x-small" -> 0.75f
                "small" -> 0.875f
                "medium" -> 1f
                "large" -> 1.25f
                "x-large" -> 1.5f
                "xx-large" -> 2f
                "smaller" -> (inherited ?: 1f) * 0.833f
                "larger" -> (inherited ?: 1f) * 1.2f
                else -> null
            }
        }
    }

    private fun parseBold(value: String): Boolean? {
        val s = value.trim().lowercase()
        return when {
            s == "bold" || s == "bolder" -> true
            s == "normal" || s == "lighter" -> false
            else -> {
                val n = s.toIntOrNull() ?: return null
                n >= 600
            }
        }
    }

    /** Returns a renderable generic family ("serif"/"monospace"/"sans-serif") or null. */
    private fun parseFontFamily(value: String): String? {
        for (raw in value.split(',')) {
            val name = raw.trim().trim('"').trim('\'').lowercase()
            if (name.isEmpty()) continue
            when {
                name == "serif" || name.endsWith(
                    " serif",
                ) || name.contains("times") || name.contains("georgia") -> return "serif"
                name == "monospace" || name.contains(
                    "courier",
                ) || name.contains("consolas") || name.contains("mono") -> return "monospace"
                name == "sans-serif" || name.contains("helvetica") || name.contains("arial") ||
                    name.contains(
                        "verdana",
                    ) || name.contains("tahoma") || name.contains("roboto") -> return "sans-serif"
                else -> Unit // book-specific family unavailable: try the next candidate
            }
        }
        return null
    }

    /** Parses a color (#rgb/#rrggbb/#rrggbbaa, rgb()/rgba(), common names) to AARRGGBB. */
    private fun parseColor(value: String): Int? {
        val s = value.trim().lowercase()
        if (s.startsWith("#")) {
            val hex = s.removePrefix("#")
            return when (hex.length) {
                3 -> {
                    val r = hex[0].digitToIntOrNull(16) ?: return null
                    val g = hex[1].digitToIntOrNull(16) ?: return null
                    val b = hex[2].digitToIntOrNull(16) ?: return null
                    0xFF000000.toInt() or (r * 17 shl 16) or (g * 17 shl 8) or (b * 17)
                }
                6 -> {
                    val v = hex.toLongOrNull(16) ?: return null
                    0xFF000000.toInt() or v.toInt()
                }
                8 -> {
                    val v = hex.toLongOrNull(16) ?: return null
                    v.toInt()
                }
                else -> null
            }
        }
        if (s.startsWith("rgb")) {
            val inner = s.substringAfter('(').substringBefore(')')
            val parts = inner.split(',', limit = 4).map { it.trim() }
            if (parts.size < 3) return null
            fun component(raw: String): Int? {
                if (raw.endsWith("%")) {
                    val p = raw.removeSuffix("%").toFloatOrNull() ?: return null
                    return (p * 255f / 100f).toInt().coerceIn(0, 255)
                }
                return raw.toIntOrNull()?.coerceIn(0, 255)
            }
            val r = component(parts[0]) ?: return null
            val g = component(parts[1]) ?: return null
            val b = component(parts[2]) ?: return null
            val a = parts.getOrNull(3)?.let { alpha ->
                if (alpha.endsWith("%")) {
                    (alpha.removeSuffix("%").toFloatOrNull()?.let { (it * 255f / 100f).toInt() })
                        ?: 255
                } else {
                    (alpha.toFloatOrNull()?.let { (it * 255f).toInt() }) ?: 255
                }
            } ?: 255
            return (a.coerceIn(0, 255) shl 24) or (r shl 16) or (g shl 8) or b
        }
        return NAMED_COLORS[s]
    }

    /** em/px/% margins & indents -> multiplier of the base font size. */
    private fun parseEmRatio(value: String, ownFontRatio: Float?): Float? {
        val s = value.trim().lowercase()
        return when {
            s.endsWith("em") -> {
                val e = s.removeSuffix("em").trim().toFloatOrNull() ?: return null
                e * (ownFontRatio ?: 1f)
            }
            s.endsWith("%") -> {
                val p = s.removeSuffix("%").trim().toFloatOrNull() ?: return null
                p / 100f * (ownFontRatio ?: 1f)
            }
            s.endsWith("px") -> {
                val px = s.removeSuffix("px").trim().toFloatOrNull() ?: return null
                px / 16f
            }
            else -> {
                // 无单位的 0 是合法长度（如 margin: 0 / margin: 3em 0）
                if (s.toFloatOrNull() == 0f) 0f else null
            }
        }
    }

    /**
     * 展开 CSS box 简写（margin/padding）：1 值=四边、2 值=上下/左右、3 值=上/左右/下、
     * 4 值=上/右/下/左。返回 [top, right, bottom, left] 的相对比例，或 null（值不合法）。
     */
    internal fun expandBoxShorthand(value: String, ownFontRatio: Float?): List<Float>? {
        val parts = value.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty() || parts.size > 4) return null
        val ratios = parts.map { parseEmRatio(it, ownFontRatio) ?: return null }
        return when (parts.size) {
            1 -> listOf(ratios[0], ratios[0], ratios[0], ratios[0])
            2 -> listOf(ratios[0], ratios[1], ratios[0], ratios[1])
            3 -> listOf(ratios[0], ratios[1], ratios[2], ratios[1])
            else -> ratios
        }
    }

    /** `normal` -> null (reader default); unitless number -> multiplier chained on the inherited one. */
    private fun parseLineHeight(value: String): Float? {
        val s = value.trim().lowercase()
        if (s == "normal") return null
        return s.toFloatOrNull()
    }

    private fun findSemicolon(s: String, from: Int): Int {
        var quote: Char? = null
        var paren = 0
        for (i in from until s.length) {
            val c = s[i]
            if (quote != null) {
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '(' -> paren++
                ')' -> paren = maxOf(0, paren - 1)
                ';' -> if (paren == 0) return i
                else -> Unit
            }
        }
        return s.length
    }

    /** UA default heading scales when the book's CSS does not size them (h1..h6). */
    val HEADING_DEFAULT_RATIOS = floatArrayOf(1.5f, 1.35f, 1.25f, 1.15f, 1.08f, 1.0f)

    private val COMMENT_REGEX = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val UNSUPPORTED_SELECTOR_CHARS = setOf('[', ']', ':', '>', '+', '~')
    private val SUPPORTED_ALIGNS = setOf("left", "center", "right", "justify")

    private val NAMED_COLORS = mapOf(
        "black" to 0xFF000000.toInt(),
        "silver" to 0xFFC0C0C0.toInt(),
        "gray" to 0xFF808080.toInt(),
        "grey" to 0xFF808080.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
        "maroon" to 0xFF800000.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "purple" to 0xFF800080.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(),
        "green" to 0xFF008000.toInt(),
        "lime" to 0xFF00FF00.toInt(),
        "olive" to 0xFF808000.toInt(),
        "yellow" to 0xFFFFFF00.toInt(),
        "navy" to 0xFF000080.toInt(),
        "blue" to 0xFF0000FF.toInt(),
        "teal" to 0xFF008080.toInt(),
        "aqua" to 0xFF00FFFF.toInt(),
        "cyan" to 0xFF00FFFF.toInt(),
        "orange" to 0xFFFFA500.toInt(),
        "brown" to 0xFFA52A2A.toInt(),
        "pink" to 0xFFFFC0CB.toInt(),
        "darkgray" to 0xFFA9A9A9.toInt(),
        "darkgrey" to 0xFFA9A9A9.toInt(),
        "lightgray" to 0xFFD3D3D3.toInt(),
        "lightgrey" to 0xFFD3D3D3.toInt(),
        "darkred" to 0xFF8B0000.toInt(),
        "darkgreen" to 0xFF006400.toInt(),
        "darkblue" to 0xFF00008B.toInt(),
        "darkorange" to 0xFFFF8C00.toInt(),
        "gold" to 0xFFFFD700.toInt(),
        "violet" to 0xFFEE82EE.toInt(),
        "indigo" to 0xFF4B0082.toInt(),
        "crimson" to 0xFFDC143C.toInt(),
        "tomato" to 0xFFFF6347.toInt(),
        "salmon" to 0xFFFA8072.toInt(),
    )
}
