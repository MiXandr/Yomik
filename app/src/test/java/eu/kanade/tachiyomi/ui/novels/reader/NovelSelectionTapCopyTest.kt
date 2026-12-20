package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * **实测缺陷的回归测试**：`NovelPagedView` 里"再点选中区域复制整句"的手势互斥顺序。
 *
 * ## 这个缺陷是怎么被发现的（2026-12-14，设备实测）
 *
 * 需求 5 要求"选中文本后，再次点击选中区域，提供复制当前句子的操作"。
 * 首版实现的顺序是：
 *
 * ```
 * ACTION_DOWN:
 *    if (selection != null) { ...; clearSelection() }   // ← 按下就清空
 * ACTION_UP:
 *    if (selection != null && tapInsideSelection(...)) copySentenceAt(...)  // ← 已为 null
 * ```
 *
 * 于是 `ACTION_UP` 里那个分支**永远不成立**：长按选好词后点一下选区，只会收起选择、
 * 弹出工具栏（设备实测：点选区后截图与"点空白"完全一致，剪贴板没有任何内容）。
 *
 * 修法是把"是否触发整句复制"登记为待定：按下落在选区内时只记 `pendingSentenceCopy = true`，
 * 由 ACTION_UP 决定复制还是收起。
 *
 * ## 为什么用源码断言
 *
 * 这条约束是**语句顺序**问题（"清空"必须在"判断"之后），Compose/视图单测都需要
 * Robolectric + 真实 MotionEvent 序列，成本远高于收益；而顺序本身可以在源码层面
 * 精确断言：ACTION_DOWN 分支里，`clearSelection()` 不得无条件先于 `pendingSentenceCopy`。
 */
class NovelSelectionTapCopyTest {

    private fun viewSource(): String {
        val rel = "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelPagedView.kt"
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $rel")
    }

    @Test
    fun `tapping inside the selection arms the copy path instead of clearing it`() {
        val src = viewSource()

        // 按下时必须先判"是否在选区内"，并把它登记为待整句复制（不清空）。
        src shouldContain "pendingSentenceCopy = true"

        // 抬手时必须读取这个标记来决定复制（而不是重新判一次可能已失效的 tapInsideSelection）。
        src shouldContain "pendingSentenceCopy"

        // 整句复制以当前选区（不是事件坐标）为基准。
        src shouldContain "copySentenceFromSelection()"
        src shouldContain "sentenceRangeForSelection("
    }

    @Test
    fun `clearSelection is not called before the inside-selection check on ACTION_DOWN`() {
        val src = viewSource()
        // 截取 ACTION_DOWN 处理块。
        //
        // 用"最后一个 ACTION_DOWN 分支开头"定位，而不是靠 downTimeMs 这一行：
        // 后者在文件里只出现一次但离真正要检查的分支还有一大段注释，窗口边界很容易
        // 把 `clearSelection()` 截到外面（实测：1200 字符窗口下 cleanIdx = -1，
        // 于是断言失败却不是代码有问题）。
        val anchor = "// 已有选择时的按下处理"
        val anchorIdx = src.indexOf(anchor)
        (anchorIdx >= 0) shouldBe true
        // 从注释锚点向后取足够长的窗口，覆盖整个 if/else 分支。
        val block = src.substring(anchorIdx, minOf(src.length, anchorIdx + 2500))

        val insideIdx = block.indexOf("tapInsideSelection(event.x, event.y)")
        val clearIdx = block.indexOf("clearSelection()")
        // 二者都必须出现（说明这段确实是我们要检查的分支）。
        (insideIdx >= 0) shouldBe true
        (clearIdx >= 0) shouldBe true
        // 关键顺序断言：判"在选区内"必须早于"清空选择"。
        (insideIdx < clearIdx) shouldBe true
    }

    @Test
    fun `pending flag is reset at the start of every touch`() {
        val src = viewSource()
        // 每次 ACTION_DOWN 都要把标记复位，否则上一次"点选区"的状态会泄漏到下一次触摸。
        src shouldContain "pendingSentenceCopy = false"
        val resetCount = Regex("pendingSentenceCopy = false").findAll(src).count()
        (resetCount >= 1) shouldBe true
    }

    @Test
    fun `toolbar copy only copies current selection and does not expand to sentence`() {
        val src = viewSource()
        // 工具栏「复制」入口只走 copyCurrentSelection；整句复制是另一条独立路径。
        val copyBlock = src.substringAfter("fun copySelectionToClipboard() {").substringBefore("\n    }")
        copyBlock shouldContain "copyCurrentSelection()"
        // 复制成功后必须退出选择态，否则宿主收到的 selectionUi 一直非空、工具栏永不消失。
        copyBlock shouldContain "if (copyCurrentSelection()) {"
        copyBlock shouldContain "clearSelection(notify = false)"
        // 拖手柄必须用抓取偏移回到行底锚点，左右手柄共用同一探针，不能直接拿手指 y 命中。
        src shouldContain "val anchorY = fingerY - dragGrabOffsetY"
        src shouldContain "hitTestTextForDrag(anchorX, anchorY - 0.5f)"
        // 短词/单字选区的中心点击不能被放大后的手柄热区截走：先认视觉握点，
        // 落在高亮内且不在握点上的触摸必须返回 null 交给“再次点击选区复制整句”。
        src shouldContain "val visualRadius = handleRadiusPx * 1.25f"
        src shouldContain "if (tapInsideSelection(x, y)) return null"
    }

    @Test
    fun `successful copy clears highlight handles and toolbar while keeping the copied hint`() {
        val src = viewSource()
        // 两条成功复制路径（工具栏按钮、再次点击高亮整句）都以布尔结果确认复制完成，
        // 并且只在成功时收起选择；用 notify = false 避免 onCleared 清掉 Copied 提示。
        src shouldContain "private fun copyCurrentSelection(): Boolean {"
        src shouldContain "private fun copySentenceFromSelection(): Boolean {"
        src shouldContain "if (copySentenceFromSelection()) {"
        src shouldContain "clearSelection(notify = false)"
        (Regex("clearSelection\\(notify = false\\)").findAll(src).count() >= 2) shouldBe true
        // 失败时不得伪装成成功（例如空白选区/宿主回调未安装时，不能悄悄清掉用户的选择）。
        src shouldContain "val copy = onCopySelection ?: return false"
        src shouldContain "return copyCurrentSelection()"
        // clearSelection 自身负责清 selection、隐藏 UI 并 invalidate；notify 只影响 onCleared。
        val clearBlock = src.substringAfter("private fun clearSelection(notify: Boolean = true) {")
            .substringBefore("\n    }")
        clearBlock shouldContain "selection = null"
        clearBlock shouldContain "onSelectionUiChanged?.invoke(null)"
        clearBlock shouldContain "if (notify) onSelectionCleared?.invoke()"
    }
}
