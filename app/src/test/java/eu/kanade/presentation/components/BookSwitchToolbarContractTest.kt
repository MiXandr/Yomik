package eu.kanade.presentation.components

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-level regression contract for the same-name comic/novel switch entry.
 *
 * The project has no Compose UI-test harness, so the invariants behind "tap the same spot to
 * switch back" are pinned here:
 *  - both detail pages use the exact same fixed-size icon action;
 *  - that action is the last action in each toolbar and is not inside the chapter header;
 *  - every manga layout (phone list, phone grid, tablet) wires the switch to its toolbar.
 */
class BookSwitchToolbarContractTest {

    private fun source(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $rel")
    }

    @Test
    fun `chapter overview header no longer carries the switch entry`() {
        val header = source(
            "app/src/main/java/eu/kanade/presentation/chapters/ChapterOverviewHeader.kt",
        )
        header shouldNotContain "ChapterSwitchTarget"
        header shouldNotContain "switchTarget"
        header shouldNotContain "onSwitchTarget"
        header shouldNotContain "chapter_switch_to"
        header shouldContain "fun ChapterOverviewHeader("
        header shouldContain "onFlipSort"
    }

    @Test
    fun `shared switch action is a fixed 48dp icon button for both targets`() {
        val button = source(
            "app/src/main/java/eu/kanade/presentation/components/BookSwitchButton.kt",
        )
        button shouldContain "enum class BookSwitchTarget"
        button shouldContain "COMIC,"
        button shouldContain "NOVEL,"
        button shouldContain "modifier = modifier.size(48.dp)"
        button shouldContain "Icons.Filled.CollectionsBookmark"
        button shouldContain "Icons.AutoMirrored.Filled.MenuBook"
        button shouldContain "MR.strings.chapter_switch_to_comic"
        button shouldContain "MR.strings.chapter_switch_to_novel"
        // Icon-only: a text label would make the slot width depend on language/font scale.
        button shouldNotContain "Text("
    }

    @Test
    fun `novel toolbar places the switch as the last action after the file menu`() {
        val novel = source(
            "app/src/main/java/eu/kanade/tachiyomi/ui/novels/NovelDetailScreen.kt",
        )
        val toolbar = novel.substringAfter("private fun NovelDetailToolbar(")
            .substringBefore("private fun NovelDetailContent(")
        val fileMenuIndex = toolbar.indexOf("BookFileMenuButton(")
        val switchIndex = toolbar.indexOf("BookSwitchButton(")
        assertTrue(fileMenuIndex >= 0, "novel toolbar must keep the shared file menu button")
        assertTrue(switchIndex > fileMenuIndex, "switch must be the last toolbar action")
        toolbar shouldContain "switchTarget?.let { target ->"
        toolbar shouldContain "BookSwitchButton(target = target, onClick = action)"

        novel shouldContain "switchTarget = switchToMangaId?.let { BookSwitchTarget.COMIC },"
        novel shouldContain "onSwitchTarget = switchToMangaId?.let { id -> { switchToManga(id) } },"

        val content = novel.substringAfter("private fun NovelDetailContent(")
            .substringBefore("val tocRows")
        content shouldNotContain "switchToMangaId"
        content shouldNotContain "onSwitchToManga"
        content shouldNotContain "onSwitchTarget"
    }

    @Test
    fun `manga toolbar places the switch after app bar actions and hides it in action mode`() {
        val toolbar = source(
            "app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt",
        )
        val actionsBlock = toolbar.substringAfter("actions = {")
            .substringBefore("isActionMode = isActionMode")
        val appBarActionsIndex = actionsBlock.indexOf("AppBarActions(")
        val switchIndex = actionsBlock.indexOf("BookSwitchButton(")
        assertTrue(appBarActionsIndex >= 0, "manga toolbar must keep its existing actions")
        assertTrue(
            switchIndex > appBarActionsIndex,
            "switch must be emitted after AppBarActions so it is the right-most action",
        )
        actionsBlock shouldContain "switchTarget?.let { target ->"
        actionsBlock shouldContain "onSwitchTarget?.let { action ->"
        actionsBlock shouldContain "if (!isActionMode) {"
        actionsBlock shouldContain "BookSwitchButton(target = target, onClick = action)"
    }

    @Test
    fun `every manga layout wires the switch into its toolbar and not chapter headers`() {
        val screen = source(
            "app/src/main/java/eu/kanade/presentation/manga/MangaScreen.kt",
        )
        val headerCalls = Regex("ChapterOverviewHeader\\(").findAll(screen).toList()
        assertEquals(3, headerCalls.size, "phone grid, phone list and tablet headers")
        for (call in headerCalls) {
            val headerArgs = screen.substring(call.range.last + 1)
                .substringBefore("onFlipSort")
            headerArgs shouldNotContain "switchTarget"
            headerArgs shouldNotContain "onSwitchTarget"
            headerArgs shouldNotContain "switchToNovelId"
        }

        // Both the phone layout and the tablet topBar pass the switch to the shared
        // MangaDetailTopBar, which forwards it to MangaToolbar (via MangaToolbar's own
        // actions block).
        assertEquals(
            2,
            Regex("switchTarget = switchTarget,").findAll(screen).count(),
            "phone detail + tablet detail shared topBar",
        )
        assertEquals(
            2,
            Regex("onSwitchTarget = onSwitchTarget,").findAll(screen).count(),
            "phone detail + tablet detail shared topBar",
        )

        val detailTopBar = screen.substringAfter("private fun MangaDetailTopBar(")
            .substringBefore("private fun MangaScreenSmallImpl(")
        detailTopBar shouldContain "switchTarget: BookSwitchTarget?,"
        detailTopBar shouldContain "onSwitchTarget: (() -> Unit)?,"
        detailTopBar shouldContain "switchTarget?.let { target ->"
        detailTopBar shouldContain "onSwitchTarget?.let { action ->"
        detailTopBar shouldContain "BookSwitchButton(target = target, onClick = action)"

        val largeImpl = screen.substringAfter("fun MangaScreenLargeImpl(")
        val largeTopBar = largeImpl.substringAfter("topBar = {")
            .substringBefore("bottomBar = {")
        largeTopBar shouldContain "switchTarget = switchTarget,"
        largeTopBar shouldContain "onSwitchTarget = onSwitchTarget,"
    }
}
