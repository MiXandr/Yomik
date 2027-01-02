package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.io.File

/** 新建/编辑批注弹窗必须在创建阶段就提供自定义颜色入口，且随文本一起保存所选颜色。 */
class NoteEditorCustomColorSourceTest {

    private fun readRepoFile(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $rel")
    }

    @Test
    fun `note creation dialog offers custom color picker before saving and passes markerColor to onSave`() {
        val src = readRepoFile(
            "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelReaderInteractionOverlays.kt",
        )
        val dialog = src.substringAfter("fun ReaderNoteEditorDialog(")
            .substringBefore("fun ReaderBookmarkEditorDialog(")
        dialog shouldContain ".testTag(\"note_editor_custom_color\")"
        dialog shouldContain "showCustomColorPicker = true"
        dialog shouldContain "ReaderHexColorPickerDialog("
        dialog shouldContain "markerColor = pickedColor"
        dialog shouldContain "onSave(text.trim(), markerColor)"
    }

    @Test
    fun `saveNote persists provided colorArgb to repository model`() {
        val src = readRepoFile(
            "app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/ReaderAnnotationController.kt",
        )
        val saveNote = src.substringAfter("suspend fun saveNote(").substringBefore("\n    }")
        saveNote shouldContain "colorArgb = colorArgb"
    }
}
