package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/** 一级工具栏顺序与 Compose 源码结构（五项 + 末尾 `⋮` 菜单、色板合并定位）回归测试。 */
class NovelSelectionToolbarActionsTest {

    @Test
    fun `primary selection action order is copy lookup highlight note bookmark`() {
        PrimarySelectionActions shouldBe listOf("copy", "lookup", "highlight", "note", "bookmark")
        SelectionHighlightPresetColors.size shouldBe 5
        SelectionHighlightPresetColors.forEach { argb ->
            ((argb ushr 24) and 0xFF) shouldBe 255
        }
    }

    @Test
    fun `toolbar composable declares five primary actions before compact overflow menu`() {
        val rel = "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelSelectionToolbar.kt"
        var dir: File? = File(".").absoluteFile
        var src: String? = null
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) {
                src = candidate.readText()
                break
            }
            dir = dir.parentFile
        }
        val text = requireNotNull(src) { "找不到 $rel" }
        val rowStart = text.indexOf("novel_selection_copy")
        val lookupIdx = text.indexOf("novel_selection_lookup")
        val highlightIdx = text.indexOf("novel_selection_highlight")
        val noteIdx = text.indexOf("novel_selection_note")
        val bookmarkIdx = text.indexOf("novel_selection_bookmark")
        (rowStart in 0 until lookupIdx) shouldBe true
        (lookupIdx in 0 until highlightIdx) shouldBe true
        (highlightIdx in 0 until noteIdx) shouldBe true
        (noteIdx in 0 until bookmarkIdx) shouldBe true

        text shouldContain "DropdownMenu("
        text shouldContain "novel_selection_select_all"
        text shouldContain "novel_selection_cancel_selection"
        text shouldContain "horizontalScroll(rememberScrollState())"
        text shouldContain "highlightPanelExpanded"
        text shouldContain "onHighlightColor"
        text shouldContain "onRemoveHighlight"
        text shouldContain "onCustomColorClick"
    }
}
