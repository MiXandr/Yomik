package eu.kanade.tachiyomi.ui.novels.reader

/**
 * 小说阅读器三级选择状态机（纯 JVM、无 Android 依赖、无定时器、无连续点击计数器）。
 *
 * 状态集合严格区分四种：
 * - [ThreeLevelStage.NONE]：无选择
 * - [ThreeLevelStage.WORD]：自动选词
 * - [ThreeLevelStage.SENTENCE]：自动选句
 * - [ThreeLevelStage.MANUAL]：手动调整（手柄拖拽后进入，普通触摸不覆盖用户拖拽范围）
 *
 * 状态转换只依据「当前状态 + 本次点击是否在当前选区内 + 落点是否为正文可点 glyph」决定：
 * - **进入选词只由长按（[onLongPress]）触发**：无选区时普通短按正文绝不自动选词；
 *   无选区短按链接由视图层在状态机之前直接跳转链接，不进入选词。
 * - 一旦通过长按进入 [ThreeLevelStage.WORD]，后续轻点规则：
 *   - [ThreeLevelStage.WORD] 且点在选区内：扩成完整句子 -> [ThreeLevelStage.SENTENCE]
 *   - [ThreeLevelStage.SENTENCE] 且点在选区内：取消选择 -> [ThreeLevelStage.NONE]（清高亮、手柄、工具栏，不翻页）
 *   - [ThreeLevelStage.MANUAL] 且点在选区内（非手柄）：保持用户手动选区不变 -> [ThreeLevelStage.MANUAL]
 *   - 有选区时点在选区外（其他文字或空白）：清除选区关闭选择（抑制本次翻页/控制栏切换，也不另起新词）
 */
enum class ThreeLevelStage {
    NONE,
    WORD,
    SENTENCE,
    MANUAL,
}

/** 一次点击决策：View 层只执行 action，不自己猜状态。 */
data class ThreeLevelDecision(
    val stage: ThreeLevelStage,
    val selection: NovelSelection?,
    val action: Action,
    val reason: String,
) {
    enum class Action {
        APPLY_SELECTION,
        CLEAR_SELECTION,
        KEEP_CURRENT,
        IGNORE_AS_READER_TAP,
        OPEN_HIGHLIGHT_MENU,
    }
}

object ThreeLevelSelectionLogic {

    fun onTap(
        stage: ThreeLevelStage,
        currentSelection: NovelSelection?,
        tapInsideSelection: Boolean,
        tappedWord: NovelSelection?,
        sentenceForSelection: NovelSelection?,
        preferExistingHighlightMenu: Boolean = false,
    ): ThreeLevelDecision {
        val normalizedCurrent = currentSelection?.normalized()?.takeIf { !it.isEmpty }

        // 1. 没有点在可选正文字形上（段间空白 / 页边距 / 非 glyph 区域）
        if (tappedWord == null) {
            return if (normalizedCurrent != null || stage != ThreeLevelStage.NONE) {
                ThreeLevelDecision(
                    stage = ThreeLevelStage.NONE,
                    selection = null,
                    action = ThreeLevelDecision.Action.CLEAR_SELECTION,
                    reason = "tap_blank_outside_selection",
                )
            } else {
                ThreeLevelDecision(
                    stage = ThreeLevelStage.NONE,
                    selection = null,
                    action = ThreeLevelDecision.Action.IGNORE_AS_READER_TAP,
                    reason = "blank_reader_tap",
                )
            }
        }

        // 2. 点在选区内的当前选区响应（优先级高于普通高亮命中：避免打断三级点击流程）
        if (tapInsideSelection && normalizedCurrent != null) {
            return when (stage) {
                ThreeLevelStage.WORD -> ThreeLevelDecision(
                    stage = ThreeLevelStage.SENTENCE,
                    selection = sentenceForSelection ?: normalizedCurrent,
                    action = ThreeLevelDecision.Action.APPLY_SELECTION,
                    reason = "word_tap_expand_sentence",
                )
                ThreeLevelStage.SENTENCE -> ThreeLevelDecision(
                    stage = ThreeLevelStage.NONE,
                    selection = null,
                    action = ThreeLevelDecision.Action.CLEAR_SELECTION,
                    reason = "sentence_tap_cancel",
                )
                ThreeLevelStage.MANUAL -> ThreeLevelDecision(
                    stage = ThreeLevelStage.MANUAL,
                    selection = normalizedCurrent,
                    action = ThreeLevelDecision.Action.KEEP_CURRENT,
                    reason = "manual_tap_keep_selection",
                )
                ThreeLevelStage.NONE -> ThreeLevelDecision(
                    stage = ThreeLevelStage.WORD,
                    selection = tappedWord,
                    action = ThreeLevelDecision.Action.APPLY_SELECTION,
                    reason = "tap_inside_stale_word",
                )
            }
        }

        // 3. 有活跃选区时点选区外：只收起当前选区并抑制本次翻页/控制栏切换，绝不因短按另起新词。
        if (normalizedCurrent != null) {
            return ThreeLevelDecision(
                stage = ThreeLevelStage.NONE,
                selection = null,
                action = ThreeLevelDecision.Action.CLEAR_SELECTION,
                reason = "tap_outside_dismisses_selection_no_tap_select",
            )
        }

        // 4. 无选区时点已存在的高亮正文：打开高亮操作菜单（不选中文字；长按仍进入选词）
        if (preferExistingHighlightMenu && stage == ThreeLevelStage.NONE) {
            return ThreeLevelDecision(
                stage = ThreeLevelStage.NONE,
                selection = null,
                action = ThreeLevelDecision.Action.OPEN_HIGHLIGHT_MENU,
                reason = "tap_existing_highlight",
            )
        }

        // 5. 无选区普通短按正文：不进入选词，交回阅读器原有轻点处理（链接跳转/翻页/控制栏）。
        //    开始选词必须走显式长按 [onLongPress]。
        return ThreeLevelDecision(
            stage = ThreeLevelStage.NONE,
            selection = null,
            action = ThreeLevelDecision.Action.IGNORE_AS_READER_TAP,
            reason = "tap_select_disabled_use_long_press",
        )
    }

    /** 长按是进入第一级选词的唯一手势入口（即使点在链接文字或已有高亮上也可显式长按选词）。 */
    fun onLongPress(tappedWord: NovelSelection?): ThreeLevelDecision {
        val word = tappedWord?.normalized()?.takeIf { !it.isEmpty }
        return if (word == null) {
            ThreeLevelDecision(
                stage = ThreeLevelStage.NONE,
                selection = null,
                action = ThreeLevelDecision.Action.CLEAR_SELECTION,
                reason = "long_press_no_selectable_word",
            )
        } else {
            ThreeLevelDecision(
                stage = ThreeLevelStage.WORD,
                selection = word,
                action = ThreeLevelDecision.Action.APPLY_SELECTION,
                reason = "long_press_select_word",
            )
        }
    }

    fun onHandleDragStart(currentSelection: NovelSelection?): ThreeLevelDecision =
        ThreeLevelDecision(
            stage = ThreeLevelStage.MANUAL,
            selection = currentSelection?.normalized(),
            action = ThreeLevelDecision.Action.KEEP_CURRENT,
            reason = "handle_drag_start_manual",
        )

    fun onHandleDragUpdate(currentSelection: NovelSelection?): ThreeLevelDecision =
        ThreeLevelDecision(
            stage = ThreeLevelStage.MANUAL,
            selection = currentSelection?.normalized(),
            action = ThreeLevelDecision.Action.KEEP_CURRENT,
            reason = "handle_drag_update_manual",
        )

    /**
     * 由外部提供的词边界（Android 上是 ICU BreakIterator 的 boundary）计算包含被点字符的词，
     * 转换为显示坐标 [NovelSelection]（不含首行缩进等排版前缀，绝不跨段）。
     *
     * 无法识别或落在空白/纯标点时回退到被点单个字符（保证非空、不拆代理对、不选整段）。
     */
    fun wordSelectionForHit(
        segmentIndex: Int,
        displayText: CharSequence,
        rawText: CharSequence,
        bodyStart: Int,
        hitDisplayCharIndex: Int,
        boundariesInRaw: IntArray,
    ): NovelSelection? {
        if (rawText.isEmpty() || displayText.isEmpty()) return null
        if (bodyStart < 0 || bodyStart + rawText.length > displayText.length) return null
        val rawOffset = (hitDisplayCharIndex - bodyStart).coerceIn(0, rawText.length - 1)
        val rawRange = NovelSelectionMath.wordSelectionRange(
            text = rawText,
            offset = rawOffset,
            boundaries = boundariesInRaw,
            bodyStart = 0,
        )
        var rStart = rawRange.first
        var rEnd = rawRange.last + 1 // wordSelectionRange 返回闭区间 IntRange，转成闭开坐标
        // ICU 中文词典未收录的部分二字词会被切成相邻两个孤立单字汉字段（如“重启”切成“重|启”）：
        // 当命中单字汉字段且相邻同样存在孤立单字汉字段时，合并为一个 2 字词；绝不拆抢多字词典词。
        if (rEnd - rStart == 1 && rStart in rawText.indices && isHanChar(rawText[rStart])) {
            val l = rStart - 1
            val r = rEnd
            val rightSingle = r in rawText.indices && isHanChar(rawText[r]) &&
                isSingleCharHanSegment(rawText.length, r, boundariesInRaw)
            val leftSingle = l in rawText.indices && isHanChar(rawText[l]) &&
                isSingleCharHanSegment(rawText.length, l, boundariesInRaw)
            when {
                rightSingle -> rEnd = r + 1
                leftSingle -> rStart = l
            }
        }
        // 代码点边界对齐，绝不切开代理对
        if (rStart > 0 && rStart < rawText.length &&
            Character.isLowSurrogate(rawText[rStart]) && Character.isHighSurrogate(rawText[rStart - 1])
        ) {
            rStart--
        }
        if (rEnd > 0 && rEnd < rawText.length &&
            Character.isLowSurrogate(rawText[rEnd]) && Character.isHighSurrogate(rawText[rEnd - 1])
        ) {
            rEnd++
        }
        // 若 fallback 单字符落在非可选字符上，直接收敛到点击处单码点
        if (rEnd <= rStart) {
            val safeRaw = rawOffset.coerceIn(0, rawText.length - 1)
            rStart = safeRaw
            rEnd = (safeRaw + Character.charCount(Character.codePointAt(rawText, safeRaw))).coerceAtMost(rawText.length)
        }
        val dispStart = (bodyStart + rStart).coerceIn(bodyStart, displayText.length)
        val dispEnd = (bodyStart + rEnd).coerceIn(dispStart, displayText.length)
        if (dispEnd <= dispStart) return null
        return NovelSelection(segmentIndex, dispStart, segmentIndex, dispEnd)
    }

    private fun isHanChar(ch: Char): Boolean =
        Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN

    /** 判断该位置所在的 ICU 段是否恰好就是这一个单字（半开区间 [offset, offset+1)）。 */
    private fun isSingleCharHanSegment(textLength: Int, offset: Int, boundaries: IntArray): Boolean {
        val seg = NovelSelectionMath.wordRangeFromBoundaries(textLength, offset, boundaries)
        return seg.first == offset && seg.last == offset
    }

    /**
     * 覆盖当前选区 `[current]` 的完整句子范围（单段内按 raw 文本句子边界计算；跨多段时逐段取相交句子并集）。
     *
     * 完全按文本结束标点与包裹引号/括号边界切句，**不依赖当前屏幕换行**（跨行句子完整合并）。
     */
    fun sentenceSelectionForCurrent(
        current: NovelSelection,
        segmentRawTextAt: (Int) -> CharSequence?,
        bodyStartAt: (Int) -> Int,
        displayLengthAt: (Int) -> Int,
    ): NovelSelection? {
        val sel = current.normalized()
        if (sel.isEmpty) return null
        var startSeg = -1
        var startOff = -1
        var endSeg = -1
        var endOff = -1
        for (segIdx in sel.startSegment..sel.endSegment) {
            val raw = segmentRawTextAt(segIdx) ?: continue
            val bodyStart = bodyStartAt(segIdx).coerceIn(0, raw.length)
            val dispLen = displayLengthAt(segIdx).coerceAtLeast(bodyStart)
            val rStart = (sel.rangeIn(segIdx)?.first ?: 0) - bodyStart
            val rEnd = (sel.rangeIn(segIdx)?.last ?: 0) - bodyStart
            val clampedStart = rStart.coerceIn(0, raw.length)
            val clampedEnd = rEnd.coerceIn(clampedStart, raw.length)
            val sRange = NovelSelectionMath.sentenceRangeForSelection(raw, clampedStart, clampedEnd)
            val fromDisp = (bodyStart + sRange.first).coerceIn(bodyStart, dispLen)
            val toDisp = (bodyStart + sRange.last + 1).coerceIn(fromDisp, dispLen)
            if (toDisp <= fromDisp) continue
            if (startSeg < 0) {
                startSeg = segIdx
                startOff = fromDisp
            }
            endSeg = segIdx
            endOff = toDisp
        }
        return if (startSeg >= 0 && endSeg >= startSeg) {
            NovelSelection(startSeg, startOff, endSeg, endOff)
        } else {
            null
        }
    }
}
