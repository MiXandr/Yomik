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
            startSegment,
            startOffset,
            endSegment,
            endOffset,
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

    /**
     * Smallest selection that covers both [this] and [other] (both are normalized first).
     *
     * Used when a tap expands a selection to its sentence: a manually dragged selection that
     * already reaches further than the tapped sentence must never shrink, and the expansion must
     * not drag in any sentence the user did not already cover.
     */
    fun union(other: NovelSelection): NovelSelection {
        val a = normalized()
        val b = other.normalized()
        val first = if (NovelSelectionMath.compare(
                a.startSegment,
                a.startOffset,
                b.startSegment,
                b.startOffset,
            ) <= 0
        ) {
            a
        } else {
            b
        }
        val last = if (NovelSelectionMath.compare(
                a.endSegment,
                a.endOffset,
                b.endSegment,
                b.endOffset,
            ) >= 0
        ) {
            a
        } else {
            b
        }
        return NovelSelection(first.startSegment, first.startOffset, last.endSegment, last.endOffset)
    }
}

/** 被拖动的那一端。与 [NovelSelection] 的字典序方向无关（归一化后仍保持指向手指下的手柄）。 */
enum class NovelSelectionHandle {
    START,
    END,
    ;

    fun opposite(): NovelSelectionHandle = if (this == START) END else START
}

/** 一次手柄拖动后的归一化选区 + 仍需跟手的端点。 */
data class NovelSelectionDragResult(
    val selection: NovelSelection,
    val handle: NovelSelectionHandle,
)

/**
 * 手柄拖动状态机（纯函数，可单测）。
 *
 * [NovelSelection] 始终以 start ≤ end 储存；但用户把起点拖过终点后，手指下的其实已经
 * 是归一化后的 END 手柄。若这里不把 [NovelSelectionHandle] 一起翻转，下一次 MOVE 会继续
 * 改已经跑到另一端的旧端点，表现为「手柄拖过另一端后选区黏住/跳动」。
 */
object NovelSelectionDragMath {
    fun update(
        selection: NovelSelection,
        draggingHandle: NovelSelectionHandle,
        segmentIndex: Int,
        offset: Int,
    ): NovelSelectionDragResult {
        val current = selection.normalized()
        val raw = when (draggingHandle) {
            NovelSelectionHandle.START -> current.copy(
                startSegment = segmentIndex,
                startOffset = offset,
            )
            NovelSelectionHandle.END -> current.copy(
                endSegment = segmentIndex,
                endOffset = offset,
            )
        }
        val crossed = NovelSelectionMath.compare(
            raw.startSegment,
            raw.startOffset,
            raw.endSegment,
            raw.endOffset,
        ) > 0
        return NovelSelectionDragResult(
            selection = raw.normalized(),
            handle = if (crossed) draggingHandle.opposite() else draggingHandle,
        )
    }
}

/**
 * 文本选择相关的**纯函数**：词边界工具、整句范围、坐标归一化、复制文本。
 *
 * 全部不依赖 Android 的 `Layout` / `Paint`，因此可以用 JVM 单测把中文分词、标点、
 * 中英混排这三种最容易出错的场景钉死（见 `NovelTextSelectionTest`）。
 *
 * ## 为什么分词要由外部传边界进来
 *
 * 中文没有空格，正确切词必须用 ICU 的字典分词（Android 上是
 * `android.icu.text.BreakIterator`）。那个类在 JVM 单测里不可用，所以词边界
 * 纯函数把「边界数组」作为参数接收（单测传手工边界）。0.0.5-2 起阅读器的长按
 * 选择的是手指压住的那一个字形，词边界函数保留为纯工具与回归测试对象。
 */
object NovelSelectionMath {

    /**
     * 句末标点：中英文都覆盖。
     *
     * **必须包含 ASCII 的 `.`**：中英混排段落（"Hello world. 你好世界！"）里英文句子
     * 用半角句点结尾，漏掉它会让整句一直吞到下一个中文标点 —— 单测
     * `sentence with english punctuation and mixed text` 就是抓这个的。
     *
     * **不包含** `;` / `；` / `，` / `、` / `：`：它们是句内标点，不能截断句子。
     * `…` 是常见的中文句末省略号，与六种句末标点一并识别为结束边界。
     */
    private const val SENTENCE_ENDINGS = "。！？!?.…"

    /**
     * 句末标点**之后**仍属于本句的收尾符号（引号 / 括号 / 省略号）。
     *
     * 不带上它们，"他说：'走吧。'" 会复制成 "他说：'走吧。"，引号被切掉，
     * 复制出来的句子在排版上是残缺的。
     *
     * 开引号/开括号不需要单独处理：句子起点本来就取在**上一个句末标点之后**，
     * 因此 `他说：「走吧。」` 里的 `「` 天然落在句内。
     */
    private const val TRAILING_MARKS = "”’」』）)》〉】〕｝\"')]}»"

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
     * 把 `Layout.getOffsetForHorizontal` 返回的**光标边界**换算成手指实际压住的**字符下标**。
     *
     * `getOffsetForHorizontal` 返回离触摸 x 最近的字符边界，长按一个字形的**正中间**时
     * 会稳定地返回它右侧的边界。以前直接把这个边界当「被点字符」去组词，于是长按「我」
     * 可能命中「决」并选中「决定」；这不是分词错，而是触摸点 → 字符坐标少一步换算。
     *
     * 边界 `b` 的横坐标是 [boundaryX]：`touchX >= boundaryX` 属于 `b` 这个字符，
     * 否则属于 `b - 1`。行尾/行首做夹取，调用方传入的 `lineEndExclusive` 已去掉换行符。
     */
    fun characterIndexAtPosition(
        boundaryOffset: Int,
        boundaryX: Float,
        touchX: Float,
        lineStart: Int,
        lineEndExclusive: Int,
    ): Int {
        if (lineEndExclusive <= lineStart) return lineStart
        val b = boundaryOffset.coerceIn(lineStart, lineEndExclusive)
        if (b >= lineEndExclusive) return lineEndExclusive - 1
        return if (touchX >= boundaryX) {
            b.coerceAtMost(lineEndExclusive - 1)
        } else {
            (b - 1).coerceAtLeast(lineStart)
        }
    }

    /**
     * 从 ICU 分词边界里取出**包含第 [offset] 个字符**的那个词。
     *
     * ## 坐标语义
     *
     * [offset] 是**字符下标**（"用户点中的是哪一个字"）。它不是 `Layout.getOffsetForHorizontal`
     * 的原始光标边界返回值；先用 [characterIndexAtPosition] 把「手指压住的字形」换算成
     * 字符下标，再传到这里。词 = 覆盖该字符的边界区间 `[b_i, b_{i+1})`。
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
     * 按字符下标取完整词范围的实际字符范围（**闭开区间**，`last + 1` 为独占结束下标）。
     *
     * 纯工具函数：0.0.5-2 起阅读器长按选中单个字形（见 `NovelPagedView.glyphSelectionAt`），
     * 不再调用本函数；这里保留原有词边界回归测试所验证的行为，供未来复用。
     *
     * @return 词有意义时返回完整词边界；纯标点/空白或无可用边界时回退到单字符。
     */
    fun wordSelectionRange(
        text: CharSequence,
        offset: Int,
        boundaries: IntArray,
        bodyStart: Int = 0,
    ): IntRange {
        val length = text.length
        if (length <= 0) return 0 until 0
        val safeBody = bodyStart.coerceIn(0, length)
        if (safeBody >= length) return length until length
        val target = offset.coerceIn(safeBody, length - 1)
        val candidate = wordRangeFromBoundaries(length, target, boundaries)
        // The display text contains the layout prefix before bodyStart. ICU sees that prefix
        // as whitespace and normally puts the boundary at bodyStart, but clamp explicitly so
        // a word can never extend into the first-line indent/list marker.
        val boundedStart = maxOf(candidate.first, safeBody)
        val bounded = if (boundedStart <= candidate.last) {
            boundedStart..candidate.last
        } else {
            IntRange.EMPTY
        }
        if (isMeaningfulWord(text, bounded)) return bounded
        val c = target
        return c until (c + 1)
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
     * Whether [text] at [index] is an actual, visible body glyph that may start a selection.
     *
     * Layout-only prefixes (first-line indent / list marker) live before [bodyStart] and are
     * never selectable. Whitespace and format/control code units are not glyphs either: the
     * indentation and paragraph gaps must not turn a long-press or sentence tap into selection.
     * The raw text itself is deliberately not inspected or modified here.
     */
    fun isSelectableGlyphChar(text: CharSequence, index: Int, bodyStart: Int): Boolean {
        if (index < bodyStart || index !in text.indices) return false
        val ch = text[index]
        if (ch.isWhitespace() || Character.isSpaceChar(ch) || Character.isISOControl(ch)) return false
        val type = Character.getType(ch)
        return type != Character.FORMAT.toInt()
    }

    /**
     * [offset] 所在的**整句**范围（闭开区间，`last + 1` 为独占结束下标）。
     *
     * 等价于把 `[offset, offset + 1)` 作为选区调用 [sentenceRangeForSelection]。
     */
    fun sentenceRange(text: CharSequence, offset: Int): IntRange {
        val length = text.length
        if (length == 0) return 0 until 0
        val at = offset.coerceIn(0, length - 1)
        return sentenceRangeForSelection(text, at, at + 1)
    }

    /**
     * Builds the selection for the complete sentence under the tapped body glyph.
     *
     * [display] is the laid-out text and [raw] its original paragraph text. [bodyStart] is the
     * explicit boundary between the layout-only prefix and the raw paragraph (it is **not**
     * inferred from whitespace). The returned offsets are in display coordinates and never
     * include the prefix. The old selection is intentionally not consulted: tapping another
     * sentence while text is already selected must move the selection to the tapped sentence.
     *
     * @return null when [displayOffset] is not on a real raw character or the sentence is empty.
     */
    fun sentenceSelectionAt(
        segmentIndex: Int,
        display: CharSequence,
        raw: CharSequence,
        bodyStart: Int,
        displayOffset: Int,
    ): NovelSelection? {
        if (raw.isEmpty() || bodyStart !in 0..display.length) return null
        if (bodyStart + raw.length > display.length) return null
        val rawOffset = displayOffset - bodyStart
        if (rawOffset !in raw.indices) return null
        if (!isSelectableGlyphChar(display, displayOffset, bodyStart)) return null
        val sentence = sentenceRange(raw, rawOffset)
        if (sentence.isEmpty()) return null
        // sentenceRange returns an inclusive IntRange. Convert its exclusive end, then shift
        // back into display coordinates so drawing and handle dragging use the same coordinates.
        val start = (bodyStart + sentence.first).coerceIn(bodyStart, display.length)
        val end = (bodyStart + sentence.last + 1).coerceIn(start, display.length)
        if (end <= start) return null
        return NovelSelection(segmentIndex, start, segmentIndex, end)
    }

    /**
     * 覆盖当前选区 `[selectionStart, selectionEndExclusive)` 的完整句子范围。
     *
     * 实现方式是把文本按真正的句末边界切成句子 span，再取与选区相交的第一句到最后一
     * 句。与旧的「从某个偏移向前/向后找标点」相比，这一实现天然处理：
     *  - 连续句末标点（`？！`、`……`、`...`）作为一个整体，不会被拆到下一句；
     *  - 句末引号/括号（`。”」`）归前一句；
     *  - 相邻句子无空格时仍能精确区分；
     *  - 分号/逗号/顿号/冒号不是边界；
     *  - 小数点（`3.14`）不当作句号（ASCII `.` 两侧都是数字时忽略）；
     *  - 选区跨越多句时覆盖首句句首到末句句尾，不并入前后相邻句。
     *
     * 没有任何句子与选区相交（例如只选中句子之间的空白）时回退到当前选区，绝不
     * 擅自扩展到相邻句子。全文没有句末标点时整段（去掉首尾空白）视为一句。
     */
    fun sentenceRangeForSelection(
        text: CharSequence,
        selectionStart: Int,
        selectionEndExclusive: Int,
    ): IntRange {
        val length = text.length
        if (length == 0) return 0 until 0
        val start = selectionStart.coerceIn(0, length)
        var end = selectionEndExclusive.coerceIn(0, length)
        if (end <= start) {
            if (start >= length) return 0 until 0
            end = start + 1
        }
        val spans = sentenceSpans(text)
        var first: IntRange? = null
        var last: IntRange? = null
        for (span in spans) {
            if (span.last >= start && span.first < end) {
                if (first == null) first = span
                last = span
            }
        }
        if (first != null && last != null) {
            // IntRange 的 last 是包含的；转成与旧 API 一致的 `until` 形式。
            return first.first until (last.last + 1)
        }
        // 选区只落在句子之间的空白/换行上：原样回退，不吞相邻句子。
        var fallbackStart = start
        var fallbackEnd = end
        while (fallbackStart < fallbackEnd && text[fallbackStart].isWhitespace()) fallbackStart++
        while (fallbackEnd > fallbackStart && text[fallbackEnd - 1].isWhitespace()) fallbackEnd--
        return if (fallbackEnd > fallbackStart) {
            fallbackStart until fallbackEnd
        } else {
            start until end
        }
    }

    /** 判断 [index] 处的字符是否结束一句话；小数点不结束句子。 */
    private fun isSentenceTerminatorAt(text: CharSequence, index: Int): Boolean {
        val ch = text[index]
        if (ch !in SENTENCE_ENDINGS) return false
        if (ch == '.') {
            val prev = text.getOrNull(index - 1)
            val next = text.getOrNull(index + 1)
            if (prev != null && next != null && prev.isDigit() && next.isDigit()) return false
        }
        return true
    }

    /**
     * 按句子边界把文本切开（每个 span 的 first/last 均含）。换行是段落/硬换行边界，
     * 不写入返回的 span，因此复制时不会带出换行。
     */
    private fun sentenceSpans(text: CharSequence): List<IntRange> {
        val length = text.length
        val out = ArrayList<IntRange>()
        fun append(rawStart: Int, rawEnd: Int) {
            var s = rawStart.coerceIn(0, length)
            var e = rawEnd.coerceIn(s, length)
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (e > s) out.add(s until e)
        }

        var sentenceStart = 0
        var i = 0
        while (i < length) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r') {
                append(sentenceStart, i)
                i++
                while (i < length && (text[i] == '\n' || text[i] == '\r')) i++
                sentenceStart = i
                continue
            }
            if (isSentenceTerminatorAt(text, i)) {
                // 连续句末标点（？！、……、...）全部属于同一句。收尾引号/右括号之后还可能
                // 再跟一个句末标点（“走吧。”！），所以标点与收尾符号在同一个循环里交替吞并，
                // 而不是先吞完标点再只吞一次收尾符号。
                var j = i + 1
                while (j < length) {
                    when {
                        isSentenceTerminatorAt(text, j) -> j++
                        text[j] in TRAILING_MARKS -> j++
                        else -> break
                    }
                }
                append(sentenceStart, j)
                i = j
                sentenceStart = j
                continue
            }
            i++
        }
        append(sentenceStart, length)
        return out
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

    /**
     * 选区 [startInclusive, endExclusive) 对正文可复制文本的切片。
     *
     * 只跳过布局前缀 [bodyStart]（首行缩进与列表标记），不会把原文自身的字符、空格或换行
     * 写回/改写。若选区完全落在布局前缀里则返回 null（应当根本没有这样的合法选区）。
     */
    fun selectedBodyText(
        display: CharSequence,
        bodyStart: Int,
        startInclusive: Int,
        endExclusive: Int,
    ): CharSequence? {
        if (bodyStart !in 0..display.length) return null
        val from = maxOf(startInclusive, bodyStart).coerceIn(0, display.length)
        val to = endExclusive.coerceIn(from, display.length)
        if (to <= from) return null
        return display.subSequence(from, to)
    }
}

/**
 * Pure horizontal geometry for the justified lines drawn by `NovelPagedView`.
 *
 * Justification advances each glyph by `width + step`, while `Layout.getPrimaryHorizontal`
 * still reports natural positions. Hit-testing and selection handles must use the same
 * positions as the renderer, otherwise the first-line indent looks blank but hits a body
 * character (and vice versa). These helpers are Android-free so the mapping is unit-tested.
 */
object NovelGlyphGeometry {
    /** Matches the drawing decision: a line is stretched only when it falls short by >= 0.5em. */
    fun shouldStretch(
        justify: Boolean,
        layoutWidth: Int,
        lineLeft: Float,
        naturalWidth: Float,
        textSize: Float,
    ): Boolean = justify && layoutWidth - lineLeft - naturalWidth >= textSize * 0.5f

    /** Extra gap inserted between adjacent glyphs on a stretched line. */
    fun step(extra: Float, glyphCount: Int): Float = extra / (glyphCount - 1).coerceAtLeast(1)

    /**
     * `starts[0..glyphCount]` are the drawn left/right edges of [widths]. The last entry is
     * the right edge of the last glyph; no inter-glyph gap is appended after it.
     */
    fun starts(lineLeft: Float, widths: FloatArray, step: Float): FloatArray {
        val out = FloatArray(widths.size + 1)
        out[0] = lineLeft
        for (i in widths.indices) {
            out[i + 1] = out[i] + widths[i] + if (i < widths.lastIndex) step else 0f
        }
        return out
    }

    /** Glyph index under [x]; a boundary belongs to the glyph on its right. */
    fun charIndexAt(starts: FloatArray, x: Float): Int {
        val count = starts.size - 1
        if (count <= 0) return 0
        if (x <= starts[0]) return 0
        if (x >= starts[count]) return count - 1
        var low = 0
        var high = count - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (x < starts[mid + 1]) high = mid - 1 else low = mid + 1
        }
        return low.coerceIn(0, count - 1)
    }

    /** Nearest drawn character boundary to [x], for mapping a selection handle. */
    fun nearestBoundary(starts: FloatArray, x: Float): Int {
        val count = starts.size - 1
        if (count <= 0) return 0
        if (x <= starts[0]) return 0
        if (x >= starts[count]) return count
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (x < starts[mid]) high = mid else low = mid + 1
        }
        val right = low.coerceIn(1, count)
        val left = right - 1
        return if (x - starts[left] <= starts[right] - x) left else right
    }
}
