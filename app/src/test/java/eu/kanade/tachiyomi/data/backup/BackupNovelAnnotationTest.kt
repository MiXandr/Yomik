package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupNovelBookmark
import eu.kanade.tachiyomi.data.backup.models.BackupNovelCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupNovelChapter
import eu.kanade.tachiyomi.data.backup.models.BackupNovelHighlight
import eu.kanade.tachiyomi.data.backup.models.BackupNovelNote
import eu.kanade.tachiyomi.data.backup.models.toBackup
import eu.kanade.tachiyomi.data.backup.models.toDomain
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okio.Buffer
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.annotation.DEFAULT_BOOKMARK_COLOR_ARGB
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.TextAnchorV1

@Serializable
private data class LegacyBackupNovelV20(
    @ProtoNumber(1) val title: String,
    @ProtoNumber(2) val relativePath: String,
    @ProtoNumber(3) val type: String,
    @ProtoNumber(4) val format: String,
    @ProtoNumber(5) val author: String? = null,
    @ProtoNumber(6) val coverPath: String? = null,
    @ProtoNumber(7) val dateAdded: Long = 0,
    @ProtoNumber(8) val favorite: Boolean = false,
    @ProtoNumber(9) val readingStatus: String = "UNREAD",
    @ProtoNumber(10) val currentChapterPath: String? = null,
    @ProtoNumber(11) val currentChapterPosition: Double = 0.0,
    @ProtoNumber(12) val readingProgress: Double = 0.0,
    @ProtoNumber(13) val lastReadAt: Long? = null,
    @ProtoNumber(14) val lastOpenedAt: Long? = null,
    @ProtoNumber(15) val completedAt: Long? = null,
    @ProtoNumber(16) val totalReadingTime: Long = 0,
    @ProtoNumber(17) val onShelf: Boolean = true,
    @ProtoNumber(18) val categories: List<BackupNovelCategoryLink> = emptyList(),
    @ProtoNumber(19) val chapters: List<BackupNovelChapter> = emptyList(),
    @ProtoNumber(20) val hidden: Boolean = false,
)

class BackupNovelAnnotationTest {

    private val parser = ProtoBuf { encodeDefaults = false }

    private fun sampleAnchor() = TextAnchorV1(
        version = 1,
        chapterKey = "ch#1",
        contentRef = "file.epub#chapter-2.xhtml",
        chapterIndexHint = 3,
        chapterTitleSnapshot = "第二章 起风了",
        startBlock = 12,
        startUtf16 = 45,
        endBlock = 12,
        endUtf16 = 88,
        quoteText = "被划线的原文片段",
        quoteTail = "片段之后的几个字",
        quoteLength = 18,
        quoteHash = "a1b2c3d4",
        contextBefore = "前文上下文……",
        contextAfter = "……后文上下文",
        startElementId = "seg-12",
        endElementId = "seg-12",
        fallbackFraction = 0.125f,
        sourceSize = 4_096_000L,
        sourceMtime = 1_700_000_123_456L,
    )

    private fun sampleNovelWithAnnotations() = BackupNovel(
        title = "标注之书",
        relativePath = "author/annotated.txt",
        type = "SINGLE_FILE",
        format = "TXT",
        readingProgress = 0.33,
        hidden = false,
        highlights = listOf(
            BackupNovelHighlight(
                id = "11111111-1111-1111-1111-111111111111",
                chapterKey = "ch#1",
                chapterRef = "file.epub#chapter-2.xhtml",
                chapterIndexHint = 3,
                chapterTitleSnapshot = "第二章 起风了",
                startBlock = 12,
                startUtf16 = 45,
                endBlock = 12,
                endUtf16 = 88,
                quoteText = "被划线的原文片段",
                quoteTail = "片段之后的几个字",
                quoteLength = 18,
                quoteHash = "a1b2c3d4",
                contextBefore = "前文上下文……",
                contextAfter = "……后文上下文",
                startElementId = "seg-12",
                endElementId = "seg-12",
                fallbackFraction = 0.125f,
                sourceSize = 4_096_000L,
                sourceMtime = 1_700_000_123_456L,
                anchorVersion = 1,
                colorArgb = 0x66FFCC00,
                createdAt = 1_700_000_200_000L,
                updatedAt = 1_700_000_300_000L,
            ),
        ),
        notes = listOf(
            BackupNovelNote(
                id = "22222222-2222-2222-2222-222222222222",
                chapterKey = "ch#1",
                startBlock = 5,
                startUtf16 = 2,
                endBlock = 5,
                endUtf16 = 9,
                quoteText = "批注处原文",
                noteText = "这里写的是批注正文，不是书文件字节",
                colorArgb = null,
                createdAt = 11L,
                updatedAt = 12L,
            ),
        ),
        bookmarks = listOf(
            BackupNovelBookmark(
                id = "33333333-3333-3333-3333-333333333333",
                chapterKey = "ch#2",
                startBlock = 0,
                startUtf16 = 0,
                endBlock = 0,
                endUtf16 = 0,
                title = "书签标题",
                remark = "书签备注",
                createdAt = 21L,
                updatedAt = 22L,
                colorArgb = 0xFFAB12CD.toInt(),
            ),
        ),
    )

    @Test
    fun `BackupNovel with annotations round-trips losslessly through ProtoBuf`() {
        val original = sampleNovelWithAnnotations()
        val bytes = parser.encodeToByteArray(BackupNovel.serializer(), original)
        val decoded = parser.decodeFromByteArray(BackupNovel.serializer(), bytes)
        decoded shouldBe original
    }

    @Test
    fun `annotations nested inside Backup stream metadata survive BackupWriter and BackupReader`() {
        val original = sampleNovelWithAnnotations()
        val sink = Buffer()
        val writer = BackupWriter(sink, parser)
        writer.writeMetadata(Backup(backupManga = emptyList(), backupNovels = listOf(original)))

        val reader = BackupReader(sink, parser)
        while (reader.nextEntry()) reader.skipEntry()
        val decoded = reader.readMetadata().backupNovels.single()
        decoded shouldBe original
    }

    @Test
    fun `missing annotation tags decode to empty lists and new messages decode from all defaults`() {
        val sparse = BackupNovel(
            title = "无标注",
            relativePath = "plain.txt",
            type = "SINGLE_FILE",
            format = "TXT",
        )
        val decoded = parser.decodeFromByteArray(
            BackupNovel.serializer(),
            parser.encodeToByteArray(BackupNovel.serializer(), sparse),
        )
        decoded.highlights.shouldBeEmpty()
        decoded.notes.shouldBeEmpty()
        decoded.bookmarks.shouldBeEmpty()

        BackupNovelHighlight().toDomain(42L) shouldBe NovelHighlight(
            id = "",
            novelId = 42L,
            anchor = TextAnchorV1(
                version = 1,
                chapterKey = "",
                chapterIndexHint = -1,
                startBlock = 0,
                startUtf16 = 0,
                endBlock = 0,
                endUtf16 = 0,
            ),
            colorArgb = 0,
            createdAt = 0L,
            updatedAt = 0L,
        )
        BackupNovelNote().toDomain(43L).novelId shouldBe 43L
        BackupNovelBookmark().toDomain(44L).title shouldBe ""
        BackupNovelBookmark().colorArgb shouldBe 0
        BackupNovelBookmark().toDomain(44L).colorArgb shouldBe DEFAULT_BOOKMARK_COLOR_ARGB
    }

    @Test
    fun `legacy bookmark without tag 26 maps zero color to default and custom color round-trips`() {
        val legacyBookmark = BackupNovelBookmark(id = "legacy-bm", updatedAt = 10L)
        legacyBookmark.toDomain(44L).colorArgb shouldBe DEFAULT_BOOKMARK_COLOR_ARGB
        BackupNovelBookmark(id = "legacy-bm", colorArgb = 0).toDomain(44L).colorArgb shouldBe
            DEFAULT_BOOKMARK_COLOR_ARGB

        val customColor = 0xFF009688.toInt()
        val domain = NovelBookmarkMark(
            id = "bm-color",
            novelId = 5L,
            anchor = sampleAnchor(),
            createdAt = 1L,
            updatedAt = 2L,
            colorArgb = customColor,
        )
        domain.toBackup().colorArgb shouldBe customColor
        val bytes = parser.encodeToByteArray(BackupNovelBookmark.serializer(), domain.toBackup())
        val decoded = parser.decodeFromByteArray(BackupNovelBookmark.serializer(), bytes)
        decoded.colorArgb shouldBe customColor
        decoded.toDomain(9L).colorArgb shouldBe customColor
    }

    @Test
    fun `legacy 20-field binary decodes with new model as empty annotation lists`() {
        val legacy = LegacyBackupNovelV20(
            title = "旧版二十字段",
            relativePath = "legacy/book.txt",
            type = "SINGLE_FILE",
            format = "EPUB",
            author = "旧作者",
            favorite = true,
            readingStatus = "READING",
            readingProgress = 0.75,
            onShelf = true,
            categories = listOf(BackupNovelCategoryLink("小说", 1L)),
            chapters = listOf(BackupNovelChapter("ch1", "第一章", read = true, position = 1.0)),
            hidden = true,
        )
        val legacyBytes = parser.encodeToByteArray(LegacyBackupNovelV20.serializer(), legacy)
        val decoded = parser.decodeFromByteArray(BackupNovel.serializer(), legacyBytes)

        decoded.title shouldBe legacy.title
        decoded.relativePath shouldBe legacy.relativePath
        decoded.hidden shouldBe true
        decoded.readingProgress shouldBe 0.75
        decoded.chapters shouldBe legacy.chapters
        decoded.categories shouldBe legacy.categories
        decoded.highlights.shouldBeEmpty()
        decoded.notes.shouldBeEmpty()
        decoded.bookmarks.shouldBeEmpty()
    }

    @Test
    fun `older build model ignores new annotation tags 21 to 23`() {
        val modern = sampleNovelWithAnnotations()
        val modernBytes = parser.encodeToByteArray(BackupNovel.serializer(), modern)
        val legacyParser = ProtoBuf
        val decodedAsLegacy = legacyParser.decodeFromByteArray(
            LegacyBackupNovelV20.serializer(),
            modernBytes,
        )
        decodedAsLegacy.title shouldBe modern.title
        decodedAsLegacy.relativePath shouldBe modern.relativePath
    }

    @Test
    fun `domain to backup to domain mapping preserves every field and remaps novelId`() {
        val anchor = sampleAnchor()
        val highlight = NovelHighlight("h-1", novelId = 7L, anchor, 0x11223344, 100L, 200L)
        val note = NovelNoteMark(
            "n-1", 7L, anchor, "笔记内容",
            colorArgb = 0xFF00FF00.toInt(), createdAt = 300L, updatedAt = 400L,
        )
        val bookmark = NovelBookmarkMark(
            "b-1", 7L, anchor, "标题", "备注", 500L, 600L,
            colorArgb = 0xFF0088CC.toInt(),
        )

        val mappedNovelId = 999L
        val restoredHighlight = highlight.toBackup().toDomain(mappedNovelId)
        val restoredNote = note.toBackup().toDomain(mappedNovelId)
        val restoredBookmark = bookmark.toBackup().toDomain(mappedNovelId)

        restoredHighlight shouldBe highlight.copy(novelId = mappedNovelId)
        restoredNote shouldBe note.copy(novelId = mappedNovelId)
        restoredBookmark shouldBe bookmark.copy(novelId = mappedNovelId)
    }

    @Test
    fun `mapping pins anchor version to 1 on restore`() {
        val weirdVersion = BackupNovelHighlight(anchorVersion = 99, chapterKey = "c")
        weirdVersion.toDomain(1L).anchor.version shouldBe 1
    }
}
