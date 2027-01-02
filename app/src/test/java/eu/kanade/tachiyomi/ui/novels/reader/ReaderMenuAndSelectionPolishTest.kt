package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

class ReaderMenuAndSelectionPolishTest {

    private fun readRepo(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val f = File(dir, rel)
            if (f.exists()) return f.readText()
            dir = dir.parentFile
        }
        error("missing $rel")
    }

    @Test
    fun `top bar bookmark menu has exactly highlight note bookmark entries and no position bookmark`() {
        val src = readRepo("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderScreen.kt")
        val menu = src.substringAfter("modifier = Modifier.testTag(\"reader_bookmark_menu_button\")")
            .substringBefore("Icons.AutoMirrored.Outlined.FormatListBulleted")
        menu shouldContain "novel_selection_highlight"
        menu shouldContain "novel_selection_note"
        menu shouldContain "novel_selection_bookmark"
        menu shouldContain "openAnnotationNotebook(\"highlights\")"
        menu shouldContain "openAnnotationNotebook(\"notes\")"
        menu shouldContain "openAnnotationNotebook(\"bookmarks\")"
        menu shouldNotContain "novel_current_position_bookmark"
        menu shouldNotContain "bookmark_add_current"
        menu shouldNotContain "openNewBookmark("
    }

    @Test
    fun `bookmark save triggers visible long flash and flash lasts 2_8 seconds`() {
        val view = readRepo("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelPagedView.kt")
        view shouldContain "FLASH_DURATION_MS = 2800L"
        view shouldContain "fun flashCurrentSelectionHighlight(colorArgb: Int = 0)"
        val screen = readRepo("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderScreen.kt")
        screen shouldContain "flashCurrentSelectionHighlight(colorArgb)"
        // Selection box and handles share ink-based horizontal bounds helper
        val rects = view.substringAfter("private fun selectionRects(").substringBefore("private fun selectionBand(")
        rects shouldContain "selectionHorizontalBounds(seg, layout, line, selStart, visualEnd)"
    }
}
