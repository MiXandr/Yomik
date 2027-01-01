package eu.kanade.tachiyomi

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-level regression contracts for the 0.0.6-1 UI consolidation. Runtime appearance is
 * checked separately on the Android emulator; these tests pin the shared-component structure
 * so the novel and comic detail pages cannot silently fork their headers or action buttons.
 */
class ProductUiConsistencyContractTest {

    private fun source(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("Cannot find $rel")
    }

    @Test
    fun `novel and comic details use the same shared header toolbar and reading button`() {
        val novel = source(
            "app/src/main/java/eu/kanade/tachiyomi/ui/novels/NovelDetailScreen.kt",
        )
        val manga = source(
            "app/src/main/java/eu/kanade/presentation/manga/MangaScreen.kt",
        )
        listOf(novel, manga).forEach { screen ->
            screen shouldContain "BookDetailHeader("
            screen shouldContain "BookDetailTopBar("
            screen shouldContain "BookDetailReadingButton("
            screen shouldNotContain "MangaInfoBox("
            screen shouldNotContain "MangaCoverBackdrop("
            screen shouldNotContain "SmallExtendedFloatingActionButton("
        }
        val shared = source(
            "app/src/main/java/eu/kanade/presentation/components/BookDetailComponents.kt",
        )
        shared shouldContain "aspectRatio(2f / 3f)"
        shared shouldContain "LinearProgressIndicator("
        shared shouldContain "drawStopIndicator = {}"
        shared shouldContain "MR.strings.novel_reading_progress"
        shared shouldContain "MR.strings.novel_continue_reading"
        shared shouldContain "MR.strings.novel_start_reading"
    }

    @Test
    fun `comic detail progress comes from persisted chapter state`() {
        val manga = source(
            "app/src/main/java/eu/kanade/presentation/manga/MangaScreen.kt",
        )
        manga shouldContain "comicReadingProgress("
        manga shouldContain "lastPageRead = item.chapter.lastPageRead"
        manga shouldContain "pageCount = state.localChapterPageCounts[item.chapter.id]"
        manga shouldContain "headerModel.progress > 0.0"
        manga shouldNotContain "progress = 0f"
        manga shouldNotContain "progress = 1f"
    }

    @Test
    fun `filter action and theme aware shelf pill share one implementation`() {
        val libraryToolbar = source(
            "app/src/main/java/eu/kanade/presentation/library/components/LibraryToolbar.kt",
        )
        val mangaToolbar = source(
            "app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt",
        )
        libraryToolbar shouldContain "filterAppBarAction(hasActiveFilters = hasFilters"
        mangaToolbar shouldContain "filterAppBarAction(hasActiveFilters = hasFilters"
        libraryToolbar shouldNotContain "isSystemInDarkTheme()"
        libraryToolbar shouldContain "color = MaterialTheme.colorScheme.surfaceVariant"
    }

    @Test
    fun `version follows the configured build number rule`() {
        val gradle = source("app/build.gradle.kts")
        gradle shouldContain "val appVersionName = \"0.0.6-2\""
        gradle shouldContain "val appVersionCode = 602"
    }
}
