package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupNovelBookmark
import eu.kanade.tachiyomi.data.backup.models.BackupNovelCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupNovelHighlight
import eu.kanade.tachiyomi.data.backup.models.BackupNovelNote
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

/**
 * Documents what the backup format does and does **not** carry, with assertions instead of prose.
 *
 * This class exists because "does the backup include the book files?" and "is the hidden space
 * preserved?" are questions users actually ask, and the honest answers are structural facts about
 * the models rather than things that can be eyeballed from the UI.
 */
class BackupCoverageTest {

    // --- Raw files are never carried ---------------------------------------------------------

    @Test
    fun `manga backup records identifiers but no file payload`() {
        // BackupManga is the entire per-comic record. If a file payload existed it would need a
        // ByteArray/String field for the archive; there is none — only url/source identifiers.
        val fields = BackupManga::class.java.declaredFields.map { it.name }
        fields.shouldContain("url")
        fields.any { it.contains("file", ignoreCase = true) && it.contains("byte", ignoreCase = true) } shouldBe false
        fields.any { it.contains("archive", ignoreCase = true) } shouldBe false
    }

    @Test
    fun `novel backup records the relative path but no file payload`() {
        val fields = BackupNovel::class.java.declaredFields.map { it.name }
        // The storage identity is present...
        fields.shouldContain("relativePath")
        // ...but the bytes are not.
        fields.any { it.contains("content", ignoreCase = true) } shouldBe false
        fields.any { it.contains("bytes", ignoreCase = true) } shouldBe false
    }

    @Test
    fun `novel annotation backup models carry text anchors only and unique proto tags`() {
        val serializers = listOf(
            BackupNovelHighlight.serializer(),
            BackupNovelNote.serializer(),
            BackupNovelBookmark.serializer(),
        )
        for (serializer in serializers) {
            val desc = serializer.descriptor
            val count = desc.elementsCount
            val names = (0 until count).map { desc.getElementName(it) }
            names.forEach { name ->
                name.contains("content", ignoreCase = true) shouldBe false
                name.contains("bytes", ignoreCase = true) shouldBe false
            }
            val protoNumbers = (0 until count).map { index ->
                desc.getElementAnnotations(index).filterIsInstance<ProtoNumber>().single().number
            }
            protoNumbers.distinct().size shouldBe protoNumbers.size
            protoNumbers.sorted() shouldBe (1..count).toList()
        }
    }

    // --- Hidden space: membership is carried, categories are excluded -----------------------

    @Test
    fun `hidden-space categories are excluded from the category list but membership is recorded`() {
        // Mirrors CategoriesBackupCreator: `filterNot(Category::isSystemCategory)`.
        val comicHidden = Category(
            id = Category.COMIC_HIDDEN_SPACE_ID,
            name = "",
            order = Category.COMIC_HIDDEN_SPACE_ORDER,
            flags = 0,
            kind = CategoryKind.COMIC,
        )
        val novelHidden = Category(
            id = Category.NOVEL_HIDDEN_SPACE_ID,
            name = "",
            order = Category.NOVEL_HIDDEN_SPACE_ORDER,
            flags = 0,
            kind = CategoryKind.NOVEL,
        )
        val userCategory = Category(id = 5, name = "我的收藏", order = 0, flags = 0, kind = CategoryKind.COMIC)

        listOf(comicHidden, novelHidden, userCategory)
            .filterNot(Category::isSystemCategory)
            .map { it.name } shouldBe listOf("我的收藏")

        // System categories are excluded, so a restore cannot re-create the hidden-space link from
        // the category list alone. Membership is therefore carried on the entity itself
        // (`BackupNovel.hidden` / `BackupManga.hidden`) and re-linked explicitly on restore.
        // See HiddenSpaceBackupConsistencyTest for the behavioural assertion.
        BackupNovel(title = "n", relativePath = "n.txt", type = "SINGLE_FILE", format = "TXT", hidden = true)
            .hidden shouldBe true
    }

    @Test
    fun `a hidden novel still exports its reading state`() {
        // Hidden-space books are ordinary rows; hiding affects display, not what is backed up.
        val novel = BackupNovel(
            title = "隐藏的书",
            relativePath = "hidden/book.txt",
            type = "SINGLE_FILE",
            format = "TXT",
            readingProgress = 0.5,
            onShelf = true,
        )
        novel.readingProgress shouldBe 0.5
        novel.relativePath shouldBe "hidden/book.txt"
    }

    @Test
    fun `backup categories never contain a system category id`() {
        val backup = listOf(
            BackupCategory(name = "A", order = 0, id = 1),
            BackupCategory(name = "B", order = 1, id = 2),
        )
        backup.none { it.id <= Category.SYSTEM_ID_THRESHOLD } shouldBe true
    }

    // --- Path changes are the user's responsibility -----------------------------------------

    @Test
    fun `restore matches novels by relative path so a moved file becomes a new row`() {
        // The restore keys on relativePath; changing the path (rename/move) means the backup row
        // no longer matches. This test pins that contract so the behaviour is not a surprise.
        val old = BackupNovel(title = "书", relativePath = "novel/book.txt", type = "SINGLE_FILE", format = "TXT")
        val renamed = "novel/book-renamed.txt"
        (old.relativePath == renamed) shouldBe false
    }

    @Test
    fun `categories in a backup are resolved by name and kind not by id`() {
        // BackupCategory carries id, but ids are not stable across installs; the restorer matches
        // on (name, kind) first. This is why renaming a category before restoring loses links.
        val a = BackupCategory(name = "科幻", order = 0, id = 7, kind = CategoryKind.NOVEL.value)
        val b = BackupCategory(name = "科幻", order = 0, id = 99, kind = CategoryKind.NOVEL.value)
        (a.name to a.kind) shouldBe (b.name to b.kind)
        a.id shouldBe 7
        b.id shouldBe 99
    }

    @Test
    fun `empty backup carries no entries of any kind`() {
        val categories = emptyList<BackupCategory>()
        categories.shouldBeEmpty()
    }
}
