package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 三级选词/选句/取消与手柄拖拽（MANUAL）状态机的纯 JVM 全场景测试。 */
class ThreeLevelSelectionLogicTest {

    private fun word(sel: NovelSelection, stage: ThreeLevelStage = ThreeLevelStage.WORD) =
        ThreeLevelSelectionLogic.onTap(
            stage = stage,
            currentSelection = sel,
            tapInsideSelection = true,
            tappedWord = sel,
            sentenceForSelection = null,
        )

    // 1/2/3：点击普通中文词语首/中/尾字，词边界与字无关
    @Test
    fun `word selection on first middle and last char of chinese word is identical`() {
        val text = "今天的天气非常晴朗。"
        val b = intArrayOf(
            0, text.indexOf("今天") + 2, text.indexOf("的") + 1,
            text.indexOf("天气") + 2, text.indexOf("非常") + 2,
            text.indexOf("晴朗") + 2, text.length,
        )
        val w0 = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("今"), b)!!
        val w1 = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("天") + 0, b)!!
        // 第一个「天」在“今天”里，第二个「天」在“天气”里，分别验证词首/词尾
        val todayIdx = text.indexOf("今天")
        val tA = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, todayIdx, b)!!
        val tB = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, todayIdx + 1, b)!!
        assertEquals("今天", text.substring(tA.startOffset, tA.endOffset))
        assertEquals(tA, tB)
        val cFirst = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("非"), b)!!
        val cLast = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("常"), b)!!
        assertEquals("非常", text.substring(cFirst.startOffset, cFirst.endOffset))
        assertEquals(cFirst, cLast)
        assertEquals("今天", text.substring(w0.startOffset, w0.endOffset))
        assertEquals(w0, w1)
    }

    @Test
    fun `fallback single codepoint never splits surrogate pair and never returns empty`() {
        val text = "甲😀乙"
        val b = intArrayOf(0, 1, 3, 4)
        val w = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, 1, b)!!
        assertEquals(1, w.startOffset)
        assertEquals(3, w.endOffset)
    }

    // 长按进入选词（唯一入口）→ 点选区内部扩句 → 再点选区内部取消 → 取消后短按不再自动选词
    @Test
    fun `long press enters word then tap cycle sentence and cancel never reselects by short tap`() {
        val para = "今天的天气非常晴朗。我们决定出去散步。"
        val b = intArrayOf(
            0, para.indexOf("今天") + 2, para.indexOf("的") + 1,
            para.indexOf("天气") + 2, para.indexOf("非常") + 2,
            para.indexOf("晴朗") + 2, para.indexOf("。") + 1,
            para.indexOf("我们") + 2, para.indexOf("决定") + 2,
            para.indexOf("出去") + 2, para.indexOf("散步") + 2, para.length,
        )
        val tapQing = ThreeLevelSelectionLogic.wordSelectionForHit(0, para, para, 0, para.indexOf("晴"), b)!!
        assertEquals("晴朗", para.substring(tapQing.startOffset, tapQing.endOffset))

        // Plain short tap on clean state must NOT select word
        val plainTap = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.NONE, currentSelection = null,
            tapInsideSelection = false, tappedWord = tapQing, sentenceForSelection = null,
        )
        assertEquals(ThreeLevelDecision.Action.IGNORE_AS_READER_TAP, plainTap.action)
        assertEquals(ThreeLevelStage.NONE, plainTap.stage)
        assertNull(plainTap.selection)

        // Long press: NONE -> WORD (only entry into selection)
        val s1 = ThreeLevelSelectionLogic.onLongPress(tapQing)
        assertEquals(ThreeLevelDecision.Action.APPLY_SELECTION, s1.action)
        assertEquals(ThreeLevelStage.WORD, s1.stage)
        assertEquals(tapQing, s1.selection)

        // Tap inside WORD selection -> SENTENCE
        val sentenceSpan = ThreeLevelSelectionLogic.sentenceSelectionForCurrent(
            current = s1.selection!!,
            segmentRawTextAt = { para },
            bodyStartAt = { 0 },
            displayLengthAt = { para.length },
        )
        val s2 = ThreeLevelSelectionLogic.onTap(
            stage = s1.stage, currentSelection = s1.selection,
            tapInsideSelection = true, tappedWord = tapQing, sentenceForSelection = sentenceSpan,
        )
        assertEquals(ThreeLevelStage.SENTENCE, s2.stage)
        assertEquals("今天的天气非常晴朗。", s2.selection!!.let { para.substring(it.startOffset, it.endOffset) })

        // Tap inside SENTENCE selection -> NONE (cancel)
        val s3 = ThreeLevelSelectionLogic.onTap(
            stage = s2.stage, currentSelection = s2.selection,
            tapInsideSelection = true, tappedWord = tapQing, sentenceForSelection = sentenceSpan,
        )
        assertEquals(ThreeLevelStage.NONE, s3.stage)
        assertNull(s3.selection)
        assertEquals(ThreeLevelDecision.Action.CLEAR_SELECTION, s3.action)

        // Short tap after cancel: still NONE (requires another explicit long press)
        val afterCancelTap = ThreeLevelSelectionLogic.onTap(
            stage = s3.stage, currentSelection = s3.selection,
            tapInsideSelection = false, tappedWord = tapQing, sentenceForSelection = null,
        )
        assertEquals(ThreeLevelDecision.Action.IGNORE_AS_READER_TAP, afterCancelTap.action)
        assertEquals(ThreeLevelStage.NONE, afterCancelTap.stage)
    }

    @Test
    fun `tapping outside active selection dismisses without selecting another word`() {
        val w1 = NovelSelection(0, 0, 0, 2)
        val w2 = NovelSelection(0, 10, 0, 12)
        val d = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.WORD, currentSelection = w1,
            tapInsideSelection = false, tappedWord = w2, sentenceForSelection = null,
        )
        assertEquals(ThreeLevelDecision.Action.CLEAR_SELECTION, d.action)
        assertEquals(ThreeLevelStage.NONE, d.stage)
        assertNull(d.selection)
    }

    // 7/8/9：手动拖拽扩大/跨多句/缩小至单字，普通点击不覆盖手动选区
    @Test
    fun `handle drag enters manual and manual selection is never overwritten by taps inside`() {
        val w = NovelSelection(0, 4, 0, 6)
        val startDrag = ThreeLevelSelectionLogic.onHandleDragStart(w)
        assertEquals(ThreeLevelStage.MANUAL, startDrag.stage)

        // 扩大到跨句跨段
        val wide = NovelSelection(0, 0, 2, 30)
        assertEquals(ThreeLevelStage.MANUAL, ThreeLevelSelectionLogic.onHandleDragUpdate(wide).stage)

        // 缩小至单字
        val oneChar = NovelSelection(1, 7, 1, 8)
        val manualState = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.MANUAL, currentSelection = wide,
            tapInsideSelection = false, tappedWord = oneChar, sentenceForSelection = null,
        )
        assertEquals(ThreeLevelStage.NONE, manualState.stage) // 点选区外只关闭手动选区，不短按另选词
        assertEquals(ThreeLevelDecision.Action.CLEAR_SELECTION, manualState.action)

        val preserved = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.MANUAL, currentSelection = oneChar,
            tapInsideSelection = true, tappedWord = NovelSelection(1, 7, 1, 8),
            sentenceForSelection = NovelSelection(1, 0, 1, 20),
        )
        assertEquals(ThreeLevelStage.MANUAL, preserved.stage)
        assertEquals(ThreeLevelDecision.Action.KEEP_CURRENT, preserved.action)
        assertEquals(oneChar, preserved.selection)
    }

    // 10/11/12：无结束标点、引号括号、连续问号感叹号省略号、中英混合标点
    @Test
    fun `sentence expansion handles punctuation quotes brackets ellipsis and mixed english`() {
        val para = "他说：“走吧！”我们马上出发……Really? Yes! 结束"
        // 点「走」附近让句子定位在第一个引号句，或直接测各区间
        fun sentAt(idx: Int): String {
            val r = NovelSelectionMath.sentenceRange(para, idx)
            return para.substring(r.first, r.last + 1)
        }
        assertEquals("他说：“走吧！”", sentAt(para.indexOf("走")))
        assertEquals("我们马上出发……", sentAt(para.indexOf("出")))
        assertEquals("Really?", sentAt(para.indexOf("Really")))

        val noEnd = "这一段没有任何结束标点只有文字和换行\n第二行也没有句号"
        val rNo = NovelSelectionMath.sentenceRange(noEnd, 3)
        assertTrue(rNo.first >= 0)
        assertEquals("这一段没有任何结束标点只有文字和换行", noEnd.substring(rNo.first, rNo.last + 1))

        val multiQ = "你确定吗？！……（真的）！下一句。"
        val rQ = NovelSelectionMath.sentenceRange(multiQ, 2)
        assertEquals("你确定吗？！……", multiQ.substring(rQ.first, rQ.last + 1))
        val rParen = NovelSelectionMath.sentenceRange(multiQ, multiQ.indexOf("真"))
        assertEquals("（真的）！", multiQ.substring(rParen.first, rParen.last + 1))
    }

    // 13/14：英文单词与中英文混排
    @Test
    fun `english word and mixed chinese english boundaries select whole english word`() {
        val text = "Hello world. 世界 test。"
        val b = intArrayOf(0, 5, 6, 11, 12, 13, 15, 16, 20, text.length)
        val hw = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("Hello") + 2, b)!!
        assertEquals("Hello", text.substring(hw.startOffset, hw.endOffset))
        val ww = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("世"), b)!!
        assertEquals("世界", text.substring(ww.startOffset, ww.endOffset))
        val ew = ThreeLevelSelectionLogic.wordSelectionForHit(0, text, text, 0, text.indexOf("test") + 1, b)!!
        assertEquals("test", text.substring(ew.startOffset, ew.endOffset))
        val r = NovelSelectionMath.sentenceRange(text, text.indexOf("test"))
        assertEquals("世界 test。", text.substring(r.first, r.last + 1))
    }

    // 15：跨行（软换行不是句界）与跨段落（手柄手动跨段、句界按文本标点）
    @Test
    fun `soft wrapped lines stay in one sentence while manual drag crosses paragraphs`() {
        // 跨屏幕折行对应的是一个完整 raw 字符串，句界按标点而非 \n/行宽
        val raw = "这是一段很长的话，会被排版折成好几个屏幕行显示出来，但它依然属于同一句话。第二句短。"
        val w = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 15, intArrayOf(0, 15, 20, 30, raw.length))!!
        assertEquals(15, w.startOffset)
        val sent = ThreeLevelSelectionLogic.sentenceSelectionForCurrent(
            current = w,
            segmentRawTextAt = { raw },
            bodyStartAt = { 0 },
            displayLengthAt = { raw.length },
        )!!
        assertEquals("这是一段很长的话，会被排版折成好几个屏幕行显示出来，但它依然属于同一句话。",
            raw.substring(sent.startOffset, sent.endOffset))

        // 跨段手柄选择
        val crossPara = NovelSelection(0, 2, 3, 12)
        val d = ThreeLevelSelectionLogic.onHandleDragUpdate(crossPara)
        assertEquals(ThreeLevelStage.MANUAL, d.stage)
        assertEquals(3, d.selection!!.endSegment)
    }

    // 高亮菜单优先仅在没有活跃选区时生效；有活跃选区时不打断三级流程
    @Test
    fun `highlight menu opens only from clean state and never interrupts active tap cycle`() {
        val hlWord = NovelSelection(0, 2, 0, 4)
        val fromNone = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.NONE, currentSelection = null,
            tapInsideSelection = false, tappedWord = hlWord,
            sentenceForSelection = null, preferExistingHighlightMenu = true,
        )
        assertEquals(ThreeLevelDecision.Action.OPEN_HIGHLIGHT_MENU, fromNone.action)
        assertEquals(ThreeLevelStage.NONE, fromNone.stage)

        val fromWord = ThreeLevelSelectionLogic.onTap(
            stage = ThreeLevelStage.WORD, currentSelection = hlWord,
            tapInsideSelection = true, tappedWord = hlWord,
            sentenceForSelection = NovelSelection(0, 0, 0, 10), preferExistingHighlightMenu = true,
        )
        assertEquals(ThreeLevelStage.SENTENCE, fromWord.stage)
    }

    @Test
    fun `icu-split chinese two-char compound re-merges adjacent orphan single-char han segments`() {
        val raw = "系统准备重启。重启按钮。"
        // 模拟 ICU 词典缺“重启”：系统|准备|重|启|。|重|启|按钮|。 -> 边界 [0,2,4,5,6,7,8,10,11]
        val boundaries = intArrayOf(0, 2, 4, 5, 6, 7, 9, 11, 12)
        // “重” 下标 4，“启” 下标 5，两边长按都必须选中完整词“重启” [4,6)
        val wZhong = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 4, boundaries)!!
        val wQi = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 5, boundaries)!!
        assertEquals("重启", raw.substring(wZhong.startOffset, wZhong.endOffset))
        assertEquals("重启", raw.substring(wQi.startOffset, wQi.endOffset))
        assertEquals(wZhong, wQi)

        // 第二处“重启”（下标 7、8）同样合并为完整词
        val wSecondA = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 7, boundaries)!!
        val wSecondB = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 8, boundaries)!!
        assertEquals("重启", raw.substring(wSecondA.startOffset, wSecondA.endOffset))
        assertEquals(wSecondA, wSecondB)

        // 多字词“准备”绝不会被拆抢邻字（点“准”仍是“准备”）
        val wZhunbei = ThreeLevelSelectionLogic.wordSelectionForHit(0, raw, raw, 0, 2, boundaries)!!
        assertEquals("准备", raw.substring(wZhunbei.startOffset, wZhunbei.endOffset))
    }
}
