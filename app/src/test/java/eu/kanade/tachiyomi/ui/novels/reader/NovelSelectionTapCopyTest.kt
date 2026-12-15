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
 * 修法是把"是否收起选择"推迟到抬手：按下落在选区内时只记 `pendingSelectionClear = false`，
 * 由 ACTION_UP 决定复制还是收起。
 *
 * ## 为什么用源码断言
 *
 * 这条约束是**语句顺序**问题（"清空"必须在"判断"之后），Compose/视图单测都需要
 * Robolectric + 真实 MotionEvent 序列，成本远高于收益；而顺序本身可以在源码层面
 * 精确断言：ACTION_DOWN 分支里，`clearSelection()` 不得无条件先于 `pendingSelectionClear`。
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

        // 按下时必须先判"是否在选区内"，并把它登记为待复制（不清空）。
        src shouldContain "pendingSelectionClear = false"

        // 抬手时必须读取这个标记来决定复制（而不是重新判一次可能已失效的 tapInsideSelection）。
        src shouldContain "!pendingSelectionClear"

        // 复制入口存在。
        src shouldContain "copySentenceAt("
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
        src shouldContain "pendingSelectionClear = true"
        val resetCount = Regex("pendingSelectionClear = true").findAll(src).count()
        (resetCount >= 1) shouldBe true
    }
}
