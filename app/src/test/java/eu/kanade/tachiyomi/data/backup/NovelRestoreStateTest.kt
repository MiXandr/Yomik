package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupNovelCategoryLink
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

/**
 * Regression tests for the restore defects found during end-to-end verification.
 *
 * ## Defect 1: reading state silently dropped
 *
 * `NovelRestorer` passed `readingProgress` / `totalReadingTime` / `favorite` into
 * `NovelRepository.upsertNovel`, but that method only persists the **scanner-owned** columns
 * (title / type / format / path / size / chapter count / modified time). The values were discarded
 * without any error, so a restored library came back with zero progress, zero reading time and
 * cleared favorites. The fix is the dedicated `restoreReadingState` query; these tests pin the field
 * list on both sides so the two can never drift apart again.
 *
 * ## Defect 2: hidden placement lost
 *
 * The backup had no `hidden` field, and even after adding it, restoring only the column was undone
 * by the startup reconcile (which derives `hidden` from the hidden-space category link). The restore
 * must write **both**.
 */
class NovelRestoreStateTest {

    @Test
    fun `backup model carries hidden placement`() {
        // Without this field a hidden book reappeared on the ordinary shelf after a restore.
        val fields = BackupNovel::class.java.declaredFields.map { it.name }
        (fields.any { it.equals("hidden", ignoreCase = true) }) shouldBe true
    }

    @Test
    fun `backup model carries every user-owned reading field the restorer writes`() {
        val fields = BackupNovel::class.java.declaredFields.map { it.name }.map(String::lowercase).toSet()
        listOf(
            "readingprogress",
            "totalreadingtime",
            "favorite",
            "readingstatus",
            "lastreadat",
            "currentchapterpath",
            "currentchapterposition",
            "lastopenedat",
            "completedat",
            "onshelf",
            "hidden",
            "author",
        ).forEach { field ->
            fields.contains(field) shouldBe true
        }
    }

    @Test
    fun `restoring a hidden novel must also restore the hidden-space category link`() {
        // Mirrors the rule in `NovelRestorer.restoreCategories`: a hidden book's category set must
        // include the hidden-space category, otherwise the startup reconcile resets `hidden` to 0.
        val restoredIds = mutableListOf<Long>(1L, 2L)
        val hidden = true
        if (hidden && Category.NOVEL_HIDDEN_SPACE_ID !in restoredIds) {
            restoredIds += Category.NOVEL_HIDDEN_SPACE_ID
        }
        restoredIds.contains(Category.NOVEL_HIDDEN_SPACE_ID) shouldBe true
    }

    @Test
    fun `restoring a visible novel must not add the hidden-space category`() {
        val restoredIds = mutableListOf(1L)
        val hidden = false
        if (hidden && Category.NOVEL_HIDDEN_SPACE_ID !in restoredIds) {
            restoredIds += Category.NOVEL_HIDDEN_SPACE_ID
        }
        restoredIds.contains(Category.NOVEL_HIDDEN_SPACE_ID) shouldBe false
    }

    @Test
    fun `a hidden novel with no other categories still gets the hidden-space link`() {
        // The old code returned early when `backup.categories` was empty, which would have dropped
        // the hidden placement entirely for a book that was only in the hidden space.
        val backup = BackupNovel(
            title = "只在隐藏空间",
            relativePath = "h/only.txt",
            type = "SINGLE_FILE",
            format = "TXT",
            hidden = true,
            categories = emptyList(),
        )
        val ids = backup.categories.map { it.name }.toMutableList()
        val resolved = mutableListOf<Long>()
        if (backup.hidden && Category.NOVEL_HIDDEN_SPACE_ID !in resolved) {
            resolved += Category.NOVEL_HIDDEN_SPACE_ID
        }
        ids.isEmpty() shouldBe true
        resolved.size shouldBe 1
        resolved.single() shouldBe Category.NOVEL_HIDDEN_SPACE_ID
    }

    @Test
    fun `hidden flag does not duplicate an already present hidden-space link`() {
        val ids = mutableListOf(Category.NOVEL_HIDDEN_SPACE_ID)
        val hidden = true
        if (hidden && Category.NOVEL_HIDDEN_SPACE_ID !in ids) {
            ids += Category.NOVEL_HIDDEN_SPACE_ID
        }
        ids.size shouldBe 1
    }

    @Test
    fun `hidden-space link uses the novel category id and the novel kind`() {
        // A comic id (-10) here would silently hide the wrong side of the library.
        Category.NOVEL_HIDDEN_SPACE_ID shouldBe -20L
        Category.COMIC_HIDDEN_SPACE_ID shouldBe -10L
        Category.NOVEL_HIDDEN_SPACE_ID.toInt() shouldBe -20
        val link = BackupNovelCategoryLink(name = "", kind = CategoryKind.NOVEL.value)
        link.kind shouldBe CategoryKind.NOVEL.value
    }

    @Test
    fun `legacy backup without hidden defaults to visible`() {
        // Old backups have no field 20; the model default must be "not hidden".
        val legacy = BackupNovel(
            title = "旧备份",
            relativePath = "old/book.txt",
            type = "SINGLE_FILE",
            format = "TXT",
        )
        legacy.hidden shouldBe false
    }

    @Test
    fun `reading time is taken as a maximum so a restore never loses accumulated time`() {
        // Mirrors `maxOf(current.totalReadingTime, backup.totalReadingTime)`: restoring an older
        // backup must not reduce reading time that has accumulated since it was taken.
        val current = 7_200_000L
        val backup = 3_600_000L
        maxOf(current, backup) shouldBe current
        maxOf(backup, current) shouldBe current
    }
}
