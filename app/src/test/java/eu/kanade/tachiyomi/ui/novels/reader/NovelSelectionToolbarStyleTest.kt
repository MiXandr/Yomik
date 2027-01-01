package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/** 锁定工具栏回退到 0.0.6-2 基线字号与内边距（labelLarge 原始字号、15dp 水平内边距、40dp 主行高），同时保留五键与色板。 */
class NovelSelectionToolbarStyleTest {

    private fun readSource(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val f = File(dir, rel)
            if (f.exists()) return f.readText()
            dir = dir.parentFile
        }
        error("missing source $rel")
    }

    @Test
    fun `selection toolbar restores baseline labelLarge font size and 15dp padding`() {
        val src = readSource("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelSelectionToolbar.kt")
        src shouldContain "MaterialTheme.typography.labelLarge.copy("
        src shouldNotContain "fontSize = 13.sp"
        src shouldContain "horizontalPadding: androidx.compose.ui.unit.Dp = 15.dp"
        src shouldContain ".height(40.dp)"
        src shouldContain ".fillMaxHeight()"
        PrimarySelectionActions shouldBe listOf("copy", "lookup", "highlight", "note", "bookmark")
    }

    @Test
    fun `novel detail chapter list extends to bottom without outer 88dp viewport cut`() {
        val src = readSource("app/src/main/java/eu/kanade/tachiyomi/ui/novels/NovelDetailScreen.kt")
        val listIdx = src.indexOf("val chapterListState = rememberLazyListState()")
        val itemIdx = src.indexOf("item {", listIdx)
        val listBlock = src.substring(listIdx, itemIdx)
        listBlock shouldContain "LazyColumn("
        listBlock shouldContain "modifier = Modifier.fillMaxSize()"
        listBlock shouldContain "contentPadding = PaddingValues("
        listBlock shouldContain "WindowInsets.navigationBars.getBottom(density)"
        listBlock shouldNotContain "padding(bottom = 88.dp)"
    }
}
