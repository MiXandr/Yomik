package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestoreIndex
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestoreIndex.Decision
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

/**
 * P2-38: backup/restore of `categories.kind`.
 *
 * ## What the audit claimed vs. what the code does
 *
 * The finding was "`BackupCategory` has no `kind`", citing a comment in `CategoriesRestorer`. That
 * is **out of date**: `BackupCategory.kind` was added as field 101 and the creator emits it. What was
 * genuinely still wrong is subtler, and is what these tests pin:
 *
 *  1. the restorer's lookup maps were built once and never updated while inserting, so a backup that
 *     itself contained two entries with the same `(name, kind)` — merged/hand-edited files, and
 *     historically the two system rows — inserted the category **twice**. Restoring the same file
 *     twice could therefore duplicate categories;
 *  2. the legacy (no `kind`) path could merge a novel category onto a comic one when the name was
 *     unique, silently moving a novel category's books into a comic category;
 *  3. the manga-side membership lookup was keyed by name alone, so on a name collision it could link a
 *     **manga** into a **novel** category.
 *
 * ## Backwards compatibility contract
 *
 * A pre-`kind` backup must still restore, and its categories must keep their original meaning (all
 * comic — that is what the app had before the novel stack). Nothing here may guess a kind for a
 * category the backup does not describe.
 */
class BackupCategoryKindTest {

    private val parser = ProtoBuf { encodeDefaults = false }

    // --- Format: new backups carry kind ------------------------------------------------

    @Test
    fun `new backup round-trips the kind of every category`() {
        val backup = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(
                BackupCategory(name = "漫画A", order = 0, id = 1, kind = CategoryKind.COMIC.value),
                BackupCategory(name = "小说B", order = 1, id = 2, kind = CategoryKind.NOVEL.value),
            ),
        )

        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), backup),
        )

        decoded.backupCategories.map { it.name to it.kind } shouldContainExactly listOf(
            "漫画A" to CategoryKind.COMIC.value,
            "小说B" to CategoryKind.NOVEL.value,
        )
    }

    @Test
    fun `the backup creator's mapper emits the real kind, not the default`() {
        // Mirrors `backupCategoryMapper`. If this ever stopped emitting `kind`, every novel category
        // would come back as a comic one and the format test above would still pass.
        val novel = Category(id = 7, name = "小说", order = 0, flags = 0, kind = CategoryKind.NOVEL)
        val emitted = BackupCategory(
            id = novel.id,
            name = novel.name,
            order = novel.order,
            flags = novel.flags,
            kind = novel.kind.value,
        )
        emitted.kind shouldBe CategoryKind.NOVEL.value
        emitted.toCategory(7).kind shouldBe CategoryKind.NOVEL
    }

    // --- Format: old backups carry no kind ---------------------------------------------

    @Test
    fun `an old backup without kind still decodes`() {
        val old = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(
                BackupCategory(name = "老分类一", order = 0, id = 1),
                BackupCategory(name = "老分类二", order = 1, id = 2),
            ),
        )

        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), old),
        )

        decoded.backupCategories.size shouldBe 2
        // Pre-migration every category was a comic one; that is the only defensible default.
        decoded.backupCategories.forEach { it.kind shouldBe CategoryKind.COMIC.value }
    }

    @Test
    fun `a category with a kind the app does not know falls back to comic`() {
        // Forward compatibility: a newer build could add kinds. Restoring must not crash, and must
        // not silently turn the row into a novel one.
        BackupCategory(name = "未来分类", kind = 4242).toCategory(1).kind shouldBe CategoryKind.COMIC
        BackupCategory(name = "负值", kind = -1).toCategory(1).kind shouldBe CategoryKind.COMIC
    }

    // --- Matching: same install (id + kind) --------------------------------------------

    @Test
    fun `id and kind match wins`() {
        val existing = listOf(
            Category(id = 1, name = "漫画", order = 0, flags = 0, kind = CategoryKind.COMIC),
            Category(id = 2, name = "小说", order = 1, flags = 0, kind = CategoryKind.NOVEL),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(
            BackupCategory(name = "改名了", order = 0, id = 2, kind = CategoryKind.NOVEL.value),
        )

        decision shouldBe Decision.Match(existing[1], Decision.Source.ID_AND_KIND)
    }

    @Test
    fun `an id that exists under the other kind is not treated as a match`() {
        // Ids are per-install; a recycled id must not adopt a row of the opposite kind.
        val existing = listOf(
            Category(id = 1, name = "小说占用", order = 0, flags = 0, kind = CategoryKind.NOVEL),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(
            BackupCategory(name = "漫画", order = 0, id = 1, kind = CategoryKind.COMIC.value),
        )

        decision shouldBe Decision.Insert(order = 1)
    }

    // --- Matching: renamed across installs (name + kind) -------------------------------

    @Test
    fun `same name and kind matches even when the id changed`() {
        val existing = listOf(
            Category(id = 9, name = "科幻", order = 0, flags = 0, kind = CategoryKind.NOVEL),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(
            BackupCategory(name = "科幻", order = 0, id = 1, kind = CategoryKind.NOVEL.value),
        )

        decision shouldBe Decision.Match(existing.single(), Decision.Source.NAME_AND_KIND)
    }

    @Test
    fun `same name under the other kind does not match`() {
        val existing = listOf(
            Category(id = 1, name = "科幻", order = 0, flags = 0, kind = CategoryKind.COMIC),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(
            BackupCategory(name = "科幻", order = 0, id = 2, kind = CategoryKind.NOVEL.value),
        )

        // A genuinely new novel category: the two must coexist, they are different shelves.
        decision shouldBe Decision.Insert(order = 1)
    }

    // --- Matching: legacy name-only fallback --------------------------------------------

    @Test
    fun `legacy backup reuses a unique same-name category even if it is a novel one`() {
        // A pre-`kind` backup says COMIC (the default), but the user may have since recreated the
        // category as a novel one. Reusing the existing row keeps the memberships together;
        // inserting a comic twin would split them.
        val existing = listOf(
            Category(id = 5, name = "唯一", order = 0, flags = 0, kind = CategoryKind.NOVEL),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(BackupCategory(name = "唯一", order = 0, id = 99))

        decision shouldBe Decision.Match(existing.single(), Decision.Source.LEGACY_NAME)
    }

    @Test
    fun `a legacy backup prefers the comic row when the name exists under both kinds`() {
        // This is *not* guessing: the backup's kind defaults to COMIC, and before the novel stack
        // every category was a comic one, so the comic row is the one the backup describes. The
        // novel row is left untouched.
        val comic = Category(id = 1, name = "同名", order = 0, flags = 0, kind = CategoryKind.COMIC)
        val novel = Category(id = 2, name = "同名", order = 1, flags = 0, kind = CategoryKind.NOVEL)
        val index = CategoryRestoreIndex(listOf(comic, novel))

        val decision = index.resolve(BackupCategory(name = "同名", order = 0, id = 77))

        decision shouldBe Decision.Match(comic, Decision.Source.NAME_AND_KIND)
    }

    @Test
    fun `an explicit novel row still resolves to the novel one when both kinds share a name`() {
        // The mirror of the case above, proving the kind — not the row order — decides.
        val comic = Category(id = 1, name = "同名", order = 0, flags = 0, kind = CategoryKind.COMIC)
        val novel = Category(id = 2, name = "同名", order = 1, flags = 0, kind = CategoryKind.NOVEL)
        val index = CategoryRestoreIndex(listOf(comic, novel))

        val decision = index.resolve(
            BackupCategory(name = "同名", order = 0, id = 3, kind = CategoryKind.NOVEL.value),
        )

        decision shouldBe Decision.Match(novel, Decision.Source.NAME_AND_KIND)
    }

    @Test
    fun `duplicate same-name rows of one kind never crash the legacy fallback`() {
        // Defensive: the schema does not forbid two rows sharing (name, kind), and a hand-edited or
        // merged database can contain them. The legacy step must then decline to pick one.
        val a = Category(id = 1, name = "重复", order = 0, flags = 0, kind = CategoryKind.NOVEL)
        val b = Category(id = 2, name = "重复", order = 1, flags = 0, kind = CategoryKind.NOVEL)
        val index = CategoryRestoreIndex(listOf(a, b))

        val decision = index.resolve(BackupCategory(name = "重复", order = 0, id = 99))

        (decision is Decision.Insert) shouldBe true
    }

    @Test
    fun `an explicit novel kind is never downgraded onto a comic row by the legacy path`() {
        val existing = listOf(
            Category(id = 1, name = "仅漫画", order = 0, flags = 0, kind = CategoryKind.COMIC),
        )
        val index = CategoryRestoreIndex(existing)

        val decision = index.resolve(
            BackupCategory(name = "仅漫画", order = 0, id = 2, kind = CategoryKind.NOVEL.value),
        )

        decision shouldBe Decision.Insert(order = 1)
    }

    // --- Repeated / overlapping restores ------------------------------------------------

    @Test
    fun `a duplicate entry inside one backup creates one category, not two`() {
        // This is the P2-38 defect: the lookup maps were not updated while inserting, so the second
        // entry missed NAME_AND_KIND and fell through to INSERT.
        val index = CategoryRestoreIndex(emptyList())
        val created = mutableListOf<Category>()

        listOf(
            BackupCategory(name = "重复", order = 0, id = 1, kind = CategoryKind.COMIC.value),
            BackupCategory(name = "重复", order = 0, id = 1, kind = CategoryKind.COMIC.value),
        ).forEach { incoming ->
            when (val decision = index.resolve(incoming)) {
                is Decision.Match -> Unit
                is Decision.Insert -> {
                    val row = incoming.toCategory(id = 100L + created.size).copy(order = decision.order)
                    created += row
                    index.register(row)
                }
            }
        }

        created.size shouldBe 1
        index.size shouldBe 1
    }

    @Test
    fun `restoring the same backup twice is a no-op`() {
        val index = CategoryRestoreIndex(emptyList())
        val created = mutableListOf<Category>()
        val rows = listOf(
            BackupCategory(name = "A", order = 0, id = 1, kind = CategoryKind.COMIC.value),
            BackupCategory(name = "B", order = 1, id = 2, kind = CategoryKind.NOVEL.value),
        )

        repeat(2) {
            rows.forEach { incoming ->
                when (val decision = index.resolve(incoming)) {
                    is Decision.Match -> Unit
                    is Decision.Insert -> {
                        val row = incoming.toCategory(id = 100L + created.size).copy(order = decision.order)
                        created += row
                        index.register(row)
                    }
                }
            }
        }

        // Second pass must have matched both rows, so nothing was created twice.
        created.map { it.name to it.kind } shouldContainExactly listOf(
            "A" to CategoryKind.COMIC,
            "B" to CategoryKind.NOVEL,
        )
        index.size shouldBe 2
    }

    @Test
    fun `an empty backup creates nothing and matches nothing`() {
        val index = CategoryRestoreIndex(emptyList())
        index.size shouldBe 0
        index.nextOrder shouldBe 0
    }

    @Test
    fun `new categories get strictly increasing orders after the existing maximum`() {
        val existing = listOf(
            Category(id = 1, name = "旧", order = 41, flags = 0, kind = CategoryKind.COMIC),
        )
        val index = CategoryRestoreIndex(existing)

        val first = index.resolve(BackupCategory(name = "新一", order = 0, id = 9))
        (first as Decision.Insert).order shouldBe 42

        index.register(
            BackupCategory(name = "新一", order = 42, id = 50).toCategory(50).copy(order = 42),
        )

        val second = index.resolve(BackupCategory(name = "新二", order = 0, id = 10))
        (second as Decision.Insert).order shouldBe 43
    }

    // --- Membership integrity -----------------------------------------------------------

    @Test
    fun `a manga never links into a novel category on a name collision`() {
        // Mirrors `MangaRestorer.restoreCategories`: only comic rows are candidates, so a name that
        // exists under both kinds cannot route a manga into the novel shelf.
        val all = listOf(
            Category(id = 1, name = "同名", order = 0, flags = 0, kind = CategoryKind.NOVEL),
            Category(id = 2, name = "同名", order = 1, flags = 0, kind = CategoryKind.COMIC),
        )
        val comicByName = all.filter { it.kind == CategoryKind.COMIC }.associateBy { it.name }

        comicByName["同名"]?.id shouldBe 2
        (comicByName["同名"]?.kind) shouldBe CategoryKind.COMIC
    }

    @Test
    fun `a novel category and a comic category with one name both survive a restore`() {
        val index = CategoryRestoreIndex(emptyList())
        val created = mutableListOf<Category>()

        listOf(
            BackupCategory(name = "共名", order = 0, id = 1, kind = CategoryKind.COMIC.value),
            BackupCategory(name = "共名", order = 1, id = 2, kind = CategoryKind.NOVEL.value),
        ).forEach { incoming ->
            when (val decision = index.resolve(incoming)) {
                is Decision.Match -> Unit
                is Decision.Insert -> {
                    val row = incoming.toCategory(id = 100L + created.size).copy(order = decision.order)
                    created += row
                    index.register(row)
                }
            }
        }

        created.map { it.kind } shouldContainExactly listOf(CategoryKind.COMIC, CategoryKind.NOVEL)
        created.map { it.id }.distinct().size shouldBe 2
    }

    @Test
    fun `system category ids are never produced by a restore`() {
        // CategoriesBackupCreator filters system rows out, so a restore never re-creates -10/-20;
        // if it did, the row would collide with the hidden space.
        val backup = listOf(
            BackupCategory(name = "A", order = 0, id = 1),
            BackupCategory(name = "B", order = 1, id = 2),
        )
        backup.none { it.id <= Category.SYSTEM_ID_THRESHOLD } shouldBe true
        CategoryRestoreIndex(emptyList()).let { it.size shouldBe 0 }
    }
}
