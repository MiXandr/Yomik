package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupNovelCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupNovelChapter
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.CategoryKind

/**
 * P0-3a / P0-3e: backup-format coverage for the novel stack.
 *
 * The audit's headline finding was that `data/backup` had **no novel support at all**, so a device
 * change lost the novel shelf and every reading position. These tests pin the two properties that
 * make the new format safe:
 *
 *  - a backup **with** novels round-trips every field the reader cares about (progress, chapter
 *    state, categories, reading time);
 *  - an **old backup without novels** still decodes, with empty novel lists — the models must not
 *    require the new fields.
 */
class BackupNovelFormatTest {

    private val parser = ProtoBuf { encodeDefaults = false }

    private fun sampleNovel() = BackupNovel(
        title = "测试之书",
        relativePath = "author/book.txt",
        type = "SINGLE_FILE",
        format = "TXT",
        author = "某人",
        coverPath = "cover/book.jpg",
        dateAdded = 1_700_000_000_000L,
        favorite = true,
        readingStatus = "READING",
        currentChapterPath = "ch2.txt",
        currentChapterPosition = 0.42,
        readingProgress = 0.65,
        lastReadAt = 1_700_000_100_000L,
        lastOpenedAt = 1_700_000_100_000L,
        completedAt = null,
        totalReadingTime = 3_600_000L,
        onShelf = true,
        categories = listOf(BackupNovelCategoryLink("小说分类A", CategoryKind.NOVEL.value)),
        chapters = listOf(
            BackupNovelChapter("ch1.txt", "第一章", read = true, position = 1.0),
            BackupNovelChapter("ch2.txt", "第二章", read = false, position = 0.42),
        ),
    )

    // --- Round trip -----------------------------------------------------------------------

    @Test
    fun `novel fields survive a protobuf round trip`() {
        val original = Backup(
            backupManga = emptyList(),
            backupNovels = listOf(sampleNovel()),
            backupReadingSessions = listOf(
                BackupReadingSession(
                    module = "novel",
                    entryId = 7,
                    chapterId = 12,
                    startedAt = 1_700_000_000_000L,
                    endedAt = 1_700_000_060_000L,
                    durationMs = 60_000,
                    day = 19_700,
                    chaptersCompleted = 1,
                ),
            ),
        )

        val bytes = parser.encodeToByteArray(Backup.serializer(), original)
        val decoded = parser.decodeFromByteArray(Backup.serializer(), bytes)

        decoded.backupNovels.size shouldBe 1
        val novel = decoded.backupNovels.single()
        novel.title shouldBe "测试之书"
        novel.relativePath shouldBe "author/book.txt"
        novel.type shouldBe "SINGLE_FILE"
        novel.format shouldBe "TXT"
        novel.author shouldBe "某人"
        novel.favorite shouldBe true
        novel.readingStatus shouldBe "READING"
        novel.currentChapterPath shouldBe "ch2.txt"
        novel.currentChapterPosition shouldBe 0.42
        novel.readingProgress shouldBe 0.65
        novel.lastReadAt shouldBe 1_700_000_100_000L
        novel.totalReadingTime shouldBe 3_600_000L
        novel.onShelf shouldBe true
        novel.categories.single().name shouldBe "小说分类A"
        novel.categories.single().kind shouldBe CategoryKind.NOVEL.value
        novel.chapters.map { it.relativePath } shouldContainExactly listOf("ch1.txt", "ch2.txt")
        novel.chapters.first().read shouldBe true
        novel.chapters.last().position shouldBe 0.42

        val session = decoded.backupReadingSessions.single()
        session.module shouldBe "novel"
        session.entryId shouldBe 7
        session.durationMs shouldBe 60_000
        session.chaptersCompleted shouldBe 1
    }

    @Test
    fun `category kind survives so novel categories stay novel`() {
        val backup = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(
                BackupCategory(name = "漫画分类", order = 0, id = 1, kind = CategoryKind.COMIC.value),
                BackupCategory(name = "小说分类", order = 1, id = 2, kind = CategoryKind.NOVEL.value),
            ),
        )
        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), backup),
        )
        decoded.backupCategories.map { it.name to it.kind } shouldContainExactly listOf(
            "漫画分类" to CategoryKind.COMIC.value,
            "小说分类" to CategoryKind.NOVEL.value,
        )
    }

    // --- Backwards compatibility -----------------------------------------------------------

    @Test
    fun `old backup without novel fields decodes to empty lists`() {
        // Exactly what a pre-P0-3a backup contains: manga + categories only.
        val old = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(BackupCategory(name = "A", order = 0, id = 1)),
        )
        val bytes = parser.encodeToByteArray(Backup.serializer(), old)
        val decoded = parser.decodeFromByteArray(Backup.serializer(), bytes)

        decoded.backupNovels.shouldBeEmpty()
        decoded.backupReadingSessions.shouldBeEmpty()
        decoded.backupCategories.size shouldBe 1
    }

    @Test
    fun `backup without categories or novels still decodes`() {
        val minimal = Backup(backupManga = emptyList())
        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), minimal),
        )
        decoded.backupNovels.shouldBeEmpty()
        decoded.backupCategories.shouldBeEmpty()
    }

    @Test
    fun `default kind for a legacy category is comic`() {
        // Old backups have no kind field; the model default must be COMIC (their real semantics).
        val legacy = BackupCategory(name = "老分类", order = 0, id = 5)
        legacy.kind shouldBe CategoryKind.COMIC.value
        legacy.toCategory(9).kind shouldBe CategoryKind.COMIC
    }

    @Test
    fun `unknown kinds fall back to comic instead of crashing`() {
        BackupCategory(name = "x", kind = 999).toCategory(1).kind shouldBe CategoryKind.COMIC
    }

    // --- Missing / partial data -----------------------------------------------------------

    @Test
    fun `novel without chapters or categories decodes`() {
        val sparse = BackupNovel(title = "只有正文", relativePath = "a.txt", type = "SINGLE_FILE", format = "TXT")
        val backup = Backup(backupManga = emptyList(), backupNovels = listOf(sparse))
        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), backup),
        )
        decoded.backupNovels.single().chapters.shouldBeEmpty()
        decoded.backupNovels.single().categories.shouldBeEmpty()
        decoded.backupNovels.single().onShelf shouldBe true
    }

    @Test
    fun `reading session without a chapter id decodes`() {
        val session = BackupReadingSession(
            module = "comic",
            entryId = 3,
            chapterId = null,
            startedAt = 1,
            endedAt = 2,
            durationMs = 1000,
            day = 19_700,
        )
        val backup = Backup(backupManga = emptyList(), backupReadingSessions = listOf(session))
        val decoded = parser.decodeFromByteArray(
            Backup.serializer(),
            parser.encodeToByteArray(Backup.serializer(), backup),
        )
        decoded.backupReadingSessions.single().chapterId shouldBe null
    }

    // --- Streaming writer compatibility ----------------------------------------------------

    @Test
    fun `streamed backup with manga entries still carries novel metadata`() {
        // Mirrors BackupWriter: entries first as field 1, then the metadata blob (Novels are
        // metadata, not entries), so reader implementations see both halves.
        val sink = Buffer()
        val writer = BackupWriter(sink, parser)
        writer.writeEntry(BackupManga(url = "u", title = "m", source = 1L))
        writer.writeMetadata(
            Backup(
                backupManga = emptyList(),
                backupNovels = listOf(sampleNovel()),
            ),
        )

        val reader = BackupReader(sink, parser)
        var entries = 0
        while (reader.nextEntry()) {
            reader.readEntry()
            entries++
        }
        entries shouldBe 1
        val metadata = reader.readMetadata()
        metadata.backupNovels.size shouldBe 1
        metadata.backupNovels.single().title shouldBe "测试之书"
    }
}
