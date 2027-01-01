package tachiyomi.domain.novel.content

/**
 * 把 TXT 正文的物理行重组成「自然段落」。
 *
 * 背景：TXT 小说有两种常见排版——
 *  - 空行分段：一行就是一段，段间有空行；
 *  - 硬换行：一段文字按固定列宽折成多行，没有空行。
 *
 * 如果无脑「一个换行 = 一段」，第二种排版会被拆成大量视觉段落：每行都会各自缩进、
 * 各自追加段间距，段落间距与首行缩进就变成错误信号（§段落间距要求明确指出
 * “不要错误地将普通换行全部识别为新段落”）。本类只做这一件事，因此可以在 JVM 单测里
 * 直接验证判定规则。
 *
 * 判定为「续行」（并入上一段）必须同时满足：
 *  1. 行首没有缩进（有缩进通常表示作者显式另起一段）；
 *  2. 上一行没有以句末标点结束（忽略右引号/右括号等收尾符号）；
 *  3. 上一行足够宽，接近本章最宽行（硬换行产生的行总是接近满宽）；
 *  4. 本章存在明显的折行宽行（[MIN_WRAP_COLUMNS]），否则视为短行排版，不做合并。
 *
 * 任一条件不满足就另起一段，因此正常的空行分段/每行一段文件不受影响。
 */
object TxtParagraphs {

    /** 认为“满宽折行”存在的最小行宽（列数；CJK 记 2 列，约 12 个汉字）。 */
    private const val MIN_WRAP_COLUMNS = 24

    /** 续行判定：上一行宽度至少达到本章最宽行的这个比例。 */
    private const val WRAP_WIDTH_RATIO = 0.85f

    /** 视为“句末”的标点（不含右引号/右括号，它们在外层再跳过）。 */
    private const val SENTENCE_END = "。！？…；：!?.;:"

    /** 收尾符号：判断句末时先跳过它们。 */
    private const val CLOSERS = "”’）)》】」』〉》\"'"

    /**
     * 把 [text] 按自然段落切开，返回去掉首尾空白的段落文本列表。
     *
     * 空行始终是硬分段；行首缩进（全角空格/半角空格/制表符）始终是硬分段信号。
     */
    fun split(text: String): List<String> {
        // F09: do not materialize `text.split('\n')` (a full list of every physical line). Both
        // passes walk the String by index and only hold one line substring at a time. This keeps
        // the existing line/width rules byte-for-byte identical and removes one whole-text copy.
        var maxWidth = 0
        var start = 0
        while (start <= text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline
            val raw = text.substring(start, end)
            val body = raw.trim()
            if (body.isNotEmpty()) {
                val w = displayWidth(body)
                if (w > maxWidth) maxWidth = w
            }
            if (end == text.length) break
            start = end + 1
        }
        // 没有明显满宽行 → 短行排版（诗歌/每行一段），不做续行合并。
        val wrapThreshold = if (maxWidth < MIN_WRAP_COLUMNS) Int.MAX_VALUE else (maxWidth * WRAP_WIDTH_RATIO).toInt()

        val out = ArrayList<String>()
        val sb = StringBuilder()
        var prevWidth = 0
        var prevEndsSentence = true

        fun flush() {
            if (sb.isNotEmpty()) {
                out += sb.toString()
                sb.setLength(0)
            }
        }

        start = 0
        while (start <= text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline
            val raw = text.substring(start, end)
            if (raw.isBlank()) {
                flush()
                prevEndsSentence = true
                prevWidth = 0
            } else {
                val indented = hasLeadingIndent(raw)
                val body = raw.trim()
                if (body.isNotEmpty()) {
                    val mergeIntoPrevious = sb.isNotEmpty() &&
                        !indented &&
                        !prevEndsSentence &&
                        prevWidth >= wrapThreshold

                    if (mergeIntoPrevious) {
                        sb.append(body)
                    } else {
                        flush()
                        sb.append(body)
                    }
                    prevWidth = displayWidth(body)
                    prevEndsSentence = endsSentence(body)
                }
            }
            if (end == text.length) break
            start = end + 1
        }
        flush()
        return out
    }

    /** 行首是否有排版用的缩进（至少一个全角空格或两个半角空格/制表符）。 */
    fun hasLeadingIndent(raw: String): Boolean {
        if (raw.isEmpty()) return false
        if (raw[0] == '\u3000') return true
        var spaces = 0
        for (c in raw) {
            when (c) {
                ' ', '\t' -> spaces++
                else -> return spaces >= 2
            }
        }
        return spaces >= 2
    }

    /** 段落是否以句末标点结束（跳过成对的右引号/右括号）。 */
    fun endsSentence(body: String): Boolean {
        var i = body.length - 1
        while (i >= 0 && CLOSERS.indexOf(body[i]) >= 0) i--
        if (i < 0) return false
        return SENTENCE_END.indexOf(body[i]) >= 0
    }

    /**
     * 近似显示宽度（列）：CJK / 全角标点记 2 列，其余记 1 列。
     * 只用于比较“这行是不是接近满宽”，不参与实际排版。
     */
    fun displayWidth(s: String): Int {
        var w = 0
        for (c in s) {
            w += if (isWide(c)) 2 else 1
        }
        return w
    }

    private fun isWide(c: Char): Boolean {
        val cp = c.code
        return cp in 0x1100..0x115F || // Hangul Jamo
            cp in 0x2E80..0x303E || // CJK radicals, Kangxi, CJK symbols & punctuation
            cp in 0x3041..0x33FF || // Hiragana, Katakana, CJK compatibility
            cp in 0x3400..0x4DBF || // CJK Ext A
            cp in 0x4E00..0x9FFF || // CJK Unified
            cp in 0xA000..0xA4CF || // Yi
            cp in 0xAC00..0xD7A3 || // Hangul syllables
            cp in 0xF900..0xFAFF || // CJK compatibility ideographs
            cp in 0xFE30..0xFE6F || // CJK compatibility forms
            cp in 0xFF00..0xFF60 || // Fullwidth forms
            cp in 0xFFE0..0xFFE6
    }
}
