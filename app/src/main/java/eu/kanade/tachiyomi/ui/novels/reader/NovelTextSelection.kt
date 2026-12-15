package eu.kanade.tachiyomi.ui.novels.reader

/**
 * 小说阅读器的一段文本选择范围（0.0.2 需求 5）。
 *
 * ## 为什么用「段索引 + 字符偏移」而不是像素
 *
 * 与阅读锚点（[NovelPagedView] 里的 `ReadingAnchor`）同一个理由：选择必须能在
 * **字号 / 行距 / 边距 / 横竖屏**变化后继续指向同一批文字。像素矩形在重排后立刻失效，
 * 而 (段, 字符) 坐标是文字的固有坐标，重排后重新算矩形即可。
 *
 * ## 为什么偏移量是「显示文本」坐标
 *
 * 段落的 `TextSegment.text` 是**显示文本**（列表符号 + 首行缩进前缀 + 正文），
 * 而 `StaticLayout`、`getOffsetForHorizontal`、`getPrimaryHorizontal` 全部工作在这份
 * 显示文本上。因此选择范围也用显示坐标，命中测试与绘制不需要任何换算；
 * 只有**复制**时才把前缀减掉（见 [NovelSelectionMath.copyText]），保证复制到的是正文。
 *
 * [start] 恒在 [end] 之前（按「段索引 → 段内偏移」的字典序），由 [normalized] 保证。
 */
data class NovelSelection(
    val startSegment: Int,
    val startOffset: Int,
    val endSegment: Int,
    val endOffset: Int,
) {
    /** 空选择（同一段内起止重合）视为"没有选中任何文字"。 */
    val isEmpty: Boolean
        get() = startSegment == endSegment && startOffset >= endOffset

    /**
     * 保证 [start] ≤ [end]。
     *
     * 拖拽选择手柄时起点可能被拖到终点之后（用户很自然会这样），若不归一化，
     * 后续所有"按行取矩形"的循环都会拿到空区间，表现为"手柄拖过去但没有高亮"。
     */
    fun normalized(): NovelSelection = if (NovelSelectionMath.compare(
            startSegment, startOffset, endSegment, endOffset,
        ) <= 0
    ) {
        this
    } else {
        NovelSelection(endSegment, endOffset, startSegment, startOffset)
    }

    /** [segmentIndex] 段落在本次选择里的字符区间（闭开区间）；不在范围内时为 null。 */
    fun rangeIn(segmentIndex: Int): IntRange? {
        val s = normalized()
        if (segmentIndex < s.startSegment || segmentIndex > s.endSegment) return null
        val from = if (segmentIndex == s.startSegment) s.startOffset else 0
        val to = if (segmentIndex == s.endSegment) s.endOffset else Int.MAX_VALUE
        return from until to
    }
}

/**
 * 文本选择相关的**纯函数**：分词边界、整句范围、坐标归一化、复制文本。
 *
 * 全部不依赖 Android 的 `Layout` / `Paint`，因此可以用 JVM 单测把中文分词、标点、
 * 中英混排这三种最容易出错的场景钉死（见 `NovelTextSelectionTest`）。
 *
 * ## 为什么分词要由外部传边界进来
 *
 * 中文没有空格，正确切词必须用 ICU 的字典分词（Android 上是
 * `android.icu.text.BreakIterator`，见 `NovelPagedView.wordBoundaries`）。
 * 那个类在 JVM 单测里不可用，所以这里把「边界数组」作为参数接收：
 * 生产代码传 ICU 的结果，单测传手工边界 —— 两边跑的是**同一段**选择逻辑。
 */
object NovelSelectionMath {

    /**
     * 句末标点：中英文都覆盖。换行也视为句子边界（段落结尾）。
     *
     * **必须包含 ASCII 的 `.`**：中英混排段落（"Hello world. 你好世界！"）里英文句子
     * 用半角句点结尾，漏掉它会让整句一直吞到下一个中文标点 —— 单测
     * `sentence with english punctuation and mixed text` 就是抓这个的。
     */
    private const val SENTENCE_ENDINGS = "。！？!?；;.…\n"

    /**
     * 句末标点**之后**仍属于本句的收尾符号（引号 / 括号 / 省略号）。
     *
     * 不带上它们，"他说：'走吧。'" 会复制成 "他说：'走吧。"，引号被切掉，
     * 复制出来的句子在排版上是残缺的。
     *
     * 开引号/开括号不需要单独处理：句子起点本来就取在**上一个句末标点之后**，
     * 因此 `他说：「走吧。」` 里的 `「` 天然落在句内。
     */
    private const val TRAILING_MARKS = "”’」』）)》〉】〕｝\"'…"

    /** 字典序比较 (段, 偏移)。 */
    fun compare(aSegment: Int, aOffset: Int, bSegment: Int, bOffset: Int): Int = when {
        aSegment != bSegment -> aSegment.compareTo(bSegment)
        else -> aOffset.compareTo(bOffset)
    }

    /**
     * 把任意字符区间夹到 `[0, length]` 并保证起止有序。
     *
     * @return 闭开区间 `start until end`；非法输入返回空区间 `0 until 0`。
     */
    fun clampRange(start: Int, end: Int, length: Int): IntRange {
        if (length <= 0) return 0 until 0
        val a = start.coerceIn(0, length)
        val b = end.coerceIn(0, length)
        return minOf(a, b) until maxOf(a, b)
    }

    /**
     * 从 ICU 分词边界里取出**包含 [offset]** 的那个词。
     *
     * @param boundaries 升序的词边界（首元素 0，末元素 `text.length`）。
     *   空数组时退化为"单字"。
     * @return 闭开区间；越界时返回空区间。
     *
     * 语义细节：
     *  - 光标落在词的**右边界**上（`offset == wordEnd`）时仍属于这个词 ——
     *    用户点在一个字的右半部分时 `getOffsetForHorizontal` 常常返回下一个偏移，
     *    若不做这个回退，点"汉字"的右半边会选中后面的空白；
     *  - 空白/标点构成的"词"没有意义，调用方应回退到单字（见 [isMeaningfulWord]）。
     */
    /**
     * 从 ICU 分词边界里取出**包含第 [offset] 个字符**的那个词。
     *
     * ## 坐标语义
     *
     * [offset] 是**字符下标**（"用户点中的是哪一个字"），与 `Layout.getOffsetForHorizontal`
     * 的返回值同一口径。词 = 覆盖该字符的边界区间 `[b_i, b_{i+1})`。
     *
     * 例：`我爱北京天安门`，边界 `[0,1,2,4,7]`
     *  - offset 2（'北'）→ `2 until 4`（北京）
     *  - offset 3（'京'）→ `2 until 4`（北京）
     *  - offset 4（'天'）→ `4 until 7`（天安门）
     *
     * 旧实现多了一个"光标在边界上就退回前一个词"的分支，但它与"按字符归属"互相矛盾
     * （offset 2 既可能是'北'也可能是'爱'的下一个位置），且条件恒为假、根本没生效。
     * 统一成"按字符归属"后，规则唯一、可解释、可测。
     *
     * `offset == textLength`（点在段尾之后）时夹到最后一个字符，仍返回最后一个词。
     *
     * @param boundaries 升序的词边界（首元素 0，末元素 `text.length`）。
     *   少于 2 个元素时退化为"单字"（需求：无法识别为词语就选单字）。
     */
    fun wordRangeFromBoundaries(textLength: Int, offset: Int, boundaries: IntArray): IntRange {
        if (textLength <= 0) return 0 until 0
        if (boundaries.size < 2) {
            val c = offset.coerceIn(0, textLength - 1)
            return c until (c + 1)
        }
        // 字符下标：段尾之后夹到最后一个字符。
        val target = offset.coerceIn(0, textLength - 1)
        // 找到包含 target 的边界区间：最后一个 <= target 的边界即词首。
        var lo = 0
        var hi = boundaries.size - 1
        var startIndex = 0
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (boundaries[mid] <= target) {
                startIndex = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        // target 恰好是最后一个字符且正好落在末边界上时，startIndex 会指向末元素，
        // 此时它没有后继边界 —— 退回前一个区间（最后一个真实的词）。
        if (startIndex >= boundaries.lastIndex) startIndex = boundaries.lastIndex - 1
        val wordStart = boundaries[startIndex]
        val wordEnd = boundaries[startIndex + 1]
        return clampRange(wordStart, wordEnd, textLength)
    }

    /**
     * 这个词是否"有意义"（不是纯空白、不是纯标点）。
     *
     * 中文标点会被 ICU 切成独立的"词"。用户长按一个"。"时，选中整个句号毫无价值 ——
     * 需求要求"对于无法识别为词语的情况，优先选中单个字"，所以这种情况回退到单字。
     */
    fun isMeaningfulWord(text: CharSequence, range: IntRange): Boolean {
        if (range.isEmpty()) return false
        for (i in range) {
            val ch = text.getOrNull(i) ?: continue
            if (!ch.isWhitespace() && !isPunctuation(ch)) return true
        }
        return false
    }

    /** 中英文标点（含全角）。用于判断"这个词是不是纯标点"。 */
    fun isPunctuation(ch: Char): Boolean {
        if (ch.isWhitespace()) return false
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt() ||
            // 中文标点（。、，！？；：等）在 Java 里是 OTHER_PUNCTUATION；
            // 但 "…" 是 OTHER_PUNCTUATION，而 "·" 是 OTHER_SYMBOL —— 一并按标点处理。
            ch == '…' || ch == '·' || ch == '—' || ch == '～'
    }

    /**
     * [offset] 所在的**整句**范围（闭开区间）。
     *
     * 规则（需求 5「再次点击选中区域，提供复制当前句子的操作」）：
     *  - 句子 = 上一个句末标点之后 … 下一个句末标点（含标点本身）；
     *  - 句末标点后面紧跟的收尾引号/括号并入本句；
     *  - 句子起点前的开引号/开括号并入本句；
     *  - 两端都是空白时向内收，避免复制出前后空行；
     *  - 全文没有句末标点时，整段就是一句。
     */
    fun sentenceRange(text: CharSequence, offset: Int): IntRange {
        val length = text.length
        if (length == 0) return 0 until 0
        val at = offset.coerceIn(0, length - 1)

        // 向前找句子起点：跳过当前位置之前的句末标点（如果光标正好在标点上，这句应包含它）。
        var start = 0
        var i = at
        while (i > 0) {
            val prev = text[i - 1]
            if (prev in SENTENCE_ENDINGS) {
                start = i
                break
            }
            i--
        }
        // 向内收掉句首空白。
        while (start < length && text[start].isWhitespace()) start++

        // 向后找句子终点：包含第一个句末标点及其后的收尾符号。
        var end = length
        var j = at
        while (j < length) {
            if (text[j] in SENTENCE_ENDINGS) {
                end = j + 1
                // 收尾引号/括号并入本句（最多连吞若干个，例如 "。”」"）。
                while (end < length && text[end] in TRAILING_MARKS) end++
                break
            }
            j++
        }
        if (end < start) end = length
        return clampRange(start, end, length)
    }

    /**
     * 生成"复制到剪贴板"的文本。
     *
     * @param blocks 选中的每一段的**正文文本**（已去掉列表符号/首行缩进等排版前缀）。
     *
     * 段与段之间用换行连接：用户选中的是跨段的连续正文，粘出去必须保持段落结构，
     * 否则一整段文字会糊成一行。
     */
    fun copyText(blocks: List<CharSequence>): String = blocks
        .map { it.toString().trimEnd() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")
}
