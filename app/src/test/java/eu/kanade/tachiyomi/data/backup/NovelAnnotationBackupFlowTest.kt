package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.NovelBackupCreator
import eu.kanade.tachiyomi.data.backup.create.shouldBackupNovelLibrary
import eu.kanade.tachiyomi.data.backup.create.shouldBackupReadingSessions
import eu.kanade.tachiyomi.data.backup.models.BackupNovel
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.toBackup
import eu.kanade.tachiyomi.data.backup.restore.restorers.NovelRestorer
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.data.Database
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.novel.annotation.NovelAnnotationRepository
import tachiyomi.domain.novel.annotation.NovelBookmarkMark
import tachiyomi.domain.novel.annotation.NovelHighlight
import tachiyomi.domain.novel.annotation.NovelNoteMark
import tachiyomi.domain.novel.annotation.TextAnchorV1
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository

class NovelAnnotationBackupFlowTest {

    private fun anchor(chapterKey: String = "ch#0") = TextAnchorV1(
        chapterKey = chapterKey,
        startBlock = 1,
        startUtf16 = 2,
        endBlock = 1,
        endUtf16 = 8,
        quoteText = "引文",
    )

    private val sampleHighlight = NovelHighlight(
        id = "uuid-h1",
        novelId = 10L,
        anchor = anchor(),
        colorArgb = 0x44FF00FF,
        createdAt = 100L,
        updatedAt = 200L,
    )

    private val sampleNote = NovelNoteMark(
        id = "uuid-n1",
        novelId = 10L,
        anchor = anchor("ch#2"),
        noteText = "一条笔记",
        colorArgb = null,
        createdAt = 101L,
        updatedAt = 201L,
    )

    private val sampleBookmark = NovelBookmarkMark(
        id = "uuid-b1",
        novelId = 10L,
        anchor = anchor("ch#3"),
        title = "书签",
        remark = "备注",
        createdAt = 102L,
        updatedAt = 202L,
    )

    /** In-memory non-destructive merge fake (dedup by UUID, never deletes local rows). */
    private class FakeAnnotationRepository(
        initialHighlights: List<NovelHighlight> = emptyList(),
        initialNotes: List<NovelNoteMark> = emptyList(),
        initialBookmarks: List<NovelBookmarkMark> = emptyList(),
    ) : NovelAnnotationRepository {
        val highlights = initialHighlights.toMutableList()
        val notes = initialNotes.toMutableList()
        val bookmarks = initialBookmarks.toMutableList()
        var failOnObserve = false
        var failOnRestore = false

        override fun observeHighlights(novelId: Long): Flow<List<NovelHighlight>> {
            if (failOnObserve) throw IllegalStateException("highlight read failed")
            return flowOf(highlights.filter { it.novelId == novelId })
        }

        override fun observeNotes(novelId: Long): Flow<List<NovelNoteMark>> {
            if (failOnObserve) throw IllegalStateException("note read failed")
            return flowOf(notes.filter { it.novelId == novelId })
        }

        override fun observeBookmarks(novelId: Long): Flow<List<NovelBookmarkMark>> {
            if (failOnObserve) throw IllegalStateException("bookmark read failed")
            return flowOf(bookmarks.filter { it.novelId == novelId })
        }

        override suspend fun restoreHighlights(items: List<NovelHighlight>): Int {
            if (failOnRestore) throw IllegalStateException("highlight restore failed")
            var added = 0
            items.forEach { item -> if (highlights.none { it.id == item.id }) { highlights += item; added++ } }
            return added
        }

        override suspend fun restoreNotes(items: List<NovelNoteMark>): Int {
            if (failOnRestore) throw IllegalStateException("note restore failed")
            var added = 0
            items.forEach { item -> if (notes.none { it.id == item.id }) { notes += item; added++ } }
            return added
        }

        override suspend fun restoreBookmarks(items: List<NovelBookmarkMark>): Int {
            if (failOnRestore) throw IllegalStateException("bookmark restore failed")
            var added = 0
            items.forEach { item -> if (bookmarks.none { it.id == item.id }) { bookmarks += item; added++ } }
            return added
        }

        override suspend fun saveHighlight(
            item: NovelHighlight,
            chapterBlocks: List<tachiyomi.domain.novel.annotation.AnchorBlock>,
        ): NovelHighlight = item
        override suspend fun updateHighlightColor(id: String, colorArgb: Int): Boolean = false
        override suspend fun deleteHighlights(ids: Collection<String>) = Unit
        override suspend fun deleteHighlightsIntersecting(novelId: Long, anchor: TextAnchorV1) = Unit
        override suspend fun upsertNote(item: NovelNoteMark) = Unit
        override suspend fun getNoteById(id: String): NovelNoteMark? = notes.find { it.id == id }
        override suspend fun deleteNote(id: String) = Unit
        override suspend fun upsertBookmark(item: NovelBookmarkMark): NovelBookmarkMark = item
        override suspend fun getBookmarkById(id: String): NovelBookmarkMark? = bookmarks.find { it.id == id }
        override suspend fun deleteBookmark(id: String) = Unit
    }

    private fun sampleNovelDomain(id: Long = 10L) = Novel(
        id = id,
        title = "示例书",
        author = "作者",
        type = NovelType.SINGLE_FILE,
        format = NovelFormat.TXT,
        relativePath = "books/sample.txt",
        coverPath = null,
        fileSize = 0,
        chapterCount = 2,
        dateAdded = 1L,
        dateModified = 0L,
        lastReadAt = null,
        currentChapterPath = null,
        currentChapterPosition = 0.0,
        readingProgress = 0.0,
        favorite = false,
        readingStatus = ReadingStatus.UNREAD,
        metadataStatus = MetadataStatus.PENDING,
        lastOpenedAt = null,
        completedAt = null,
        totalReadingTime = 0L,
        onShelf = true,
        hidden = false,
    )

    private fun chapter(novelId: Long, path: String, sortIndex: Long) = NovelChapter(
        id = sortIndex + 100L,
        novelId = novelId,
        title = path,
        volume = null,
        volumeIndex = null,
        relativePath = path,
        sortIndex = sortIndex,
        sizeBytes = 0,
        lastModified = 0L,
        read = false,
        position = 0.0,
    )

    private fun mockDatabaseTransactionRunner(): Database {
        val database = mockk<Database>(relaxed = true)
        coEvery { database.transactionWithResult<Any?>(any(), any()) } coAnswers {
            val block = secondArg<suspend app.cash.sqldelight.SuspendingTransactionWithReturn<Any?>.() -> Any?>()
            block.invoke(mockk<app.cash.sqldelight.SuspendingTransactionWithReturn<Any?>>(relaxed = true))
        }
        coEvery { database.transaction(any(), any()) } coAnswers {
            val block = secondArg<suspend app.cash.sqldelight.SuspendingTransactionWithoutReturn.() -> Unit>()
            block.invoke(mockk<app.cash.sqldelight.SuspendingTransactionWithoutReturn>(relaxed = true))
        }
        return database
    }

    @Test
    fun `export options gate novel library and reading sessions`() {
        val allOff = BackupOptions(libraryEntries = false, history = true, chapters = true)
        shouldBackupNovelLibrary(allOff) shouldBe false
        shouldBackupReadingSessions(allOff) shouldBe false

        val libOnlyNoHistory = BackupOptions(libraryEntries = true, history = false)
        shouldBackupNovelLibrary(libOnlyNoHistory) shouldBe true
        shouldBackupReadingSessions(libOnlyNoHistory) shouldBe false

        val libWithHistory = BackupOptions(libraryEntries = true, history = true)
        shouldBackupNovelLibrary(libWithHistory) shouldBe true
        shouldBackupReadingSessions(libWithHistory) shouldBe true
    }

    @Test
    fun `NovelBackupCreator with libraryEntries=false exports nothing and reads no annotations`() = runTest {
        val database = mockDatabaseTransactionRunner()
        val novelRepository = mockk<NovelRepository>(relaxed = true)
        val categoryRepository = mockk<CategoryRepository>(relaxed = true)
        val annotationRepository = FakeAnnotationRepository(
            initialHighlights = listOf(sampleHighlight),
            initialNotes = listOf(sampleNote),
            initialBookmarks = listOf(sampleBookmark),
        )
        val creator = NovelBackupCreator(
            database = database,
            novelRepository = novelRepository,
            categoryRepository = categoryRepository,
            getCategories = GetCategories(categoryRepository),
            annotationRepository = annotationRepository,
        )

        val result = creator(BackupOptions(libraryEntries = false, history = true, chapters = true))

        result shouldBe emptyList()
        coVerify(exactly = 0) { novelRepository.getAllNovels() }
    }

    @Test
    fun `NovelBackupCreator exports nested annotations and honors chapters option`() = runTest {
        val database = mockDatabaseTransactionRunner()
        val categoryRepository = mockk<CategoryRepository>(relaxed = true)
        coEvery { categoryRepository.getAll() } returns listOf(
            Category(id = 5, name = "小说分类", order = 0, flags = 0, kind = CategoryKind.NOVEL),
        )
        val novelRepository = mockk<NovelRepository>(relaxed = true)
        coEvery { novelRepository.getAllNovels() } returns listOf(sampleNovelDomain(id = 10L))
        coEvery { novelRepository.getAllChapters() } returns listOf(
            chapter(10L, "ch-b.txt", sortIndex = 1L),
            chapter(10L, "ch-a.txt", sortIndex = 0L),
        )
        val annotationRepository = FakeAnnotationRepository(
            initialHighlights = listOf(sampleHighlight),
            initialNotes = listOf(sampleNote),
            initialBookmarks = listOf(sampleBookmark),
        )
        val creator = NovelBackupCreator(
            database = database,
            novelRepository = novelRepository,
            categoryRepository = categoryRepository,
            getCategories = GetCategories(categoryRepository),
            annotationRepository = annotationRepository,
        )

        val withChapters = creator(BackupOptions(libraryEntries = true, chapters = true)).single()
        withChapters.highlights shouldContainExactly listOf(sampleHighlight.toBackup())
        withChapters.notes shouldContainExactly listOf(sampleNote.toBackup())
        withChapters.bookmarks shouldContainExactly listOf(sampleBookmark.toBackup())
        withChapters.chapters.map { it.relativePath } shouldContainExactly listOf("ch-a.txt", "ch-b.txt")

        val withoutChapters = creator(BackupOptions(libraryEntries = true, chapters = false)).single()
        withoutChapters.chapters shouldBe emptyList()
        withoutChapters.highlights shouldContainExactly listOf(sampleHighlight.toBackup())
    }

    @Test
    fun `NovelBackupCreator propagates annotation read failures instead of swallowing them`() = runTest {
        val database = mockDatabaseTransactionRunner()
        val categoryRepository = mockk<CategoryRepository>(relaxed = true)
        coEvery { categoryRepository.getAll() } returns emptyList()
        val novelRepository = mockk<NovelRepository>(relaxed = true)
        coEvery { novelRepository.getAllNovels() } returns listOf(sampleNovelDomain(id = 10L))
        coEvery { novelRepository.getAllChapters() } returns emptyList()
        val annotationRepository = FakeAnnotationRepository().apply { failOnObserve = true }
        val creator = NovelBackupCreator(
            database = database,
            novelRepository = novelRepository,
            categoryRepository = categoryRepository,
            getCategories = GetCategories(categoryRepository),
            annotationRepository = annotationRepository,
        )

        assertThrows<IllegalStateException> {
            runBlocking {
                creator(BackupOptions(libraryEntries = true, chapters = false))
            }
        }
    }

    private fun restorerWith(annotationRepository: NovelAnnotationRepository): NovelRestorer {
        val database = mockDatabaseTransactionRunner()
        val novelRepository = mockk<NovelRepository>(relaxed = true)
        coEvery { novelRepository.getAllNovels() } returns emptyList()
        coEvery { novelRepository.restoreNovelWithChapterStates(any(), any()) } returns 99L
        val categoryRepository = mockk<CategoryRepository>(relaxed = true)
        return NovelRestorer(
            database = database,
            novelRepository = novelRepository,
            categoryRepository = categoryRepository,
            annotationRepository = annotationRepository,
        )
    }

    @Test
    fun `NovelRestorer merges annotations by mapped novelId idempotently and keeps local marks`() = runTest {
        val localOnly = sampleHighlight.copy(
            id = "local-only-uuid",
            novelId = 99L,
            anchor = sampleHighlight.anchor.copy(quoteHash = "local"),
        )
        val fakeRepo = FakeAnnotationRepository(initialHighlights = listOf(localOnly))
        val restorer = restorerWith(annotationRepository = fakeRepo)

        val backupNovel = BackupNovel(
            title = "示例书",
            relativePath = "books/sample.txt",
            type = "SINGLE_FILE",
            format = "TXT",
            highlights = listOf(sampleHighlight.toBackup()),
            notes = listOf(sampleNote.toBackup()),
            bookmarks = listOf(sampleBookmark.toBackup()),
        )

        restorer(listOf(backupNovel), emptyMap())
        restorer(listOf(backupNovel), emptyMap())

        // Local annotation not present in backup is never deleted.
        fakeRepo.highlights.map { it.id }.sorted() shouldContainExactly listOf("local-only-uuid", "uuid-h1")
        // Every restored annotation uses the mapped novelId (99L), never the original 10L.
        fakeRepo.highlights.filter { it.id != "local-only-uuid" }.forEach { it.novelId shouldBe 99L }
        fakeRepo.notes.single().novelId shouldBe 99L
        fakeRepo.bookmarks.single().novelId shouldBe 99L
        fakeRepo.notes.size shouldBe 1
        fakeRepo.bookmarks.size shouldBe 1
    }

    @Test
    fun `NovelRestorer propagates annotation restore failure`() = runTest {
        val fakeRepo = FakeAnnotationRepository().apply { failOnRestore = true }
        val restorer = restorerWith(annotationRepository = fakeRepo)
        val backupNovel = BackupNovel(
            title = "示例书",
            relativePath = "books/sample.txt",
            type = "SINGLE_FILE",
            format = "TXT",
            highlights = listOf(sampleHighlight.toBackup()),
        )

        assertThrows<IllegalStateException> {
            runBlocking { restorer(listOf(backupNovel), emptyMap()) }
        }
    }

    @Test
    fun `restoreReadingSessions counts entries missing from explicit id map as skipped`() = runTest {
        val restorer = restorerWith(annotationRepository = FakeAnnotationRepository())
        val sessions = listOf(
            BackupReadingSession(module = "novel", entryId = 5L, startedAt = 1, endedAt = 2, durationMs = 1, day = 1),
            BackupReadingSession(module = "novel", entryId = 6L, startedAt = 3, endedAt = 4, durationMs = 1, day = 1),
        )

        val result = restorer.restoreReadingSessions(
            sessions = sessions,
            idMap = mapOf("novel" to mapOf(5L to 55L)),
        )

        result.inserted shouldBe 1
        result.skipped shouldBe 1
    }
}
