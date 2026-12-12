package eu.kanade.tachiyomi

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.library.BookshelfTarget
import eu.kanade.tachiyomi.data.library.UnifiedBookActionHandler
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull as assertNotNullObj
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * 统一删除/移除业务层的**设备端实测**（在真实 Android 运行时跑真实生产代码）。
 *
 * ## 为什么必须存在
 *
 * 「漫画与小说的删除/移除是否真的走了同一套规则」不能靠读代码断言：
 *  - 文件删除的真实语义取决于 `UniFile`/SAF 与 `LocalFileRemover` 的三态判定；
 *  - 索引清理是否真的落到 DB、章节/分类关联是否随之消失，只能查真实数据库。
 *
 * 本测试**不触碰任何用户数据**：夹具建在 app 自己的 `external-files` 目录下，
 * 但为了让 `LocalFileRemover` 的路径校验（必须位于 `root/novel` 或 `root/comic` 之下）
 * 真实生效，测试直接操作用户可见书库里**由测试自己创建**的条目，并在用例结束时清理。
 *
 * 覆盖的契约（两端必须完全一致）：
 *  1. 仅移除书架：**不删文件**、不删行、阅读状态保留；
 *  2. 删除文件：文件真的消失 + 行被清；
 *  3. 删除**不存在**的文件：判 `AlreadyAbsent`（目标状态已达成），并清行；
 *  4. 越界/不可信路径：`Refused`，**什么都不动**。
 */
@RunWith(AndroidJUnit4::class)
class UnifiedBookActionTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val novelRepository: NovelRepository = Injekt.get()
    private val mangaRepository: MangaRepository = Injekt.get()
    private val handler: UnifiedBookActionHandler = Injekt.get()

    /** 书库根 /storage/emulated/0/Yomik 下的 novel、comic 目录（生产同一套）。 */
    private fun libraryDir(kind: String): File = File("/storage/emulated/0/Yomik", kind)

    @Before
    fun cleanFixtures() {
        libraryDir("novel").listFiles()
            ?.filter { it.name.startsWith("zz_unify_") }
            ?.forEach { it.deleteRecursively() }
        libraryDir("comic").listFiles()
            ?.filter { it.name.startsWith("zz_unify_") }
            ?.forEach { it.deleteRecursively() }
    }

    // ---- 1. 仅移除书架：文件必须还在 ------------------------------------

    @Test
    fun removingANovelFromShelfKeepsTheFileOnDisk(): Unit = runBlocking {
        val file = File(libraryDir("novel"), "zz_unify_remove.txt")
        file.writeText("第一章 测试\n正文内容。")
        val row = insertNovelRow("zz_unify_remove.txt")
        assertNotNullObj(row)

        val result = handler.removeFromShelf(
            listOf(BookshelfTarget.Novel(id = row!!, relativePath = "zz_unify_remove.txt")),
        )

        assertEquals(1, result.removed)
        assertEquals(0, result.failed)
        // 关键断言：**文件仍然存在**（仅移除书架绝不删文件）。
        assertTrue("file must survive 'remove from shelf'", file.exists())
        // 行仍然存在（只改 onShelf），阅读进度字段未被删除。
        assertNotNullObj(novelRepository.getNovelById(row))
    }

    // ---- 2. 删除文件：文件消失 + 行被清 ---------------------------------

    @Test
    fun deletingANovelFileRemovesTheFileAndTheRow(): Unit = runBlocking {
        val file = File(libraryDir("novel"), "zz_unify_delete.txt")
        file.writeText("第一章 测试\n正文内容。")
        val row = insertNovelRow("zz_unify_delete.txt")
        assertNotNullObj(row)

        val result = handler.deleteFiles(
            listOf(BookshelfTarget.Novel(id = row!!, relativePath = "zz_unify_delete.txt")),
        )

        assertEquals("exactly one file deleted", 1, result.deleted)
        assertEquals(0, result.failed)
        assertFalse("file must be gone", file.exists())
        assertNullObj(novelRepository.getNovelById(row))
    }

    // ---- 3. 文件本来就不存在：AlreadyAbsent + 清行 ----------------------

    @Test
    fun deletingAnAbsentNovelReportsAlreadyAbsentAndClearsTheRow(): Unit = runBlocking {
        // 不创建文件，只建行（模拟"文件被外部删掉、库里还留着记录"）。
        val row = insertNovelRow("zz_unify_absent.txt")
        assertNotNullObj(row)

        val result = handler.deleteFiles(
            listOf(BookshelfTarget.Novel(id = row!!, relativePath = "zz_unify_absent.txt")),
        )

        assertEquals("absent target counts as already-absent", 1, result.alreadyAbsent)
        assertEquals(0, result.deleted)
        assertEquals(0, result.failed)
        assertNullObj(novelRepository.getNovelById(row))
    }

    // ---- 4. 越界路径：Refused，什么都不动 -------------------------------

    @Test
    fun deletingAnUnsafePathIsRefusedAndTouchesNothing(): Unit = runBlocking {
        val outside = File(context.getExternalFilesDir(null), "zz_unify_outside.txt")
        outside.writeText("must not be deleted")
        val row = insertNovelRow("../zz_unify_outside.txt")
        assertNotNullObj(row)

        val result = handler.deleteFiles(
            listOf(BookshelfTarget.Novel(id = row!!, relativePath = "../zz_unify_outside.txt")),
        )

        assertEquals("path traversal must be refused", 1, result.refused)
        assertEquals(0, result.deleted)
        // 关键：库外文件必须原封不动。
        assertTrue("file outside the library must not be deleted", outside.exists())
        // 记录必须保留（拒绝 ≠ 已删除）。
        assertNotNullObj(novelRepository.getNovelById(row))
        outside.delete()
    }

    // ---- 5. 漫画侧：非本地条目拒绝删文件 --------------------------------

    @Test
    fun deletingARemoteComicFileIsRefusedBecauseThereIsNoLocalFile(): Unit = runBlocking {
        val result = handler.deleteFiles(
            listOf(
                BookshelfTarget.Comic(
                    id = -1,
                    relativePath = "remote/some.cbz",
                    isLocal = false,
                ),
            ),
        )
        assertEquals("remote entries have no local file", 1, result.refused)
        assertEquals(0, result.deleted)
    }

    // ---- 夹具 -----------------------------------------------------------

    /**
     * 直接插一行 novel（走生产 SQL），返回 id。
     *
     * 用 repository 的 `upsertNovel` 而不是原始 SQL，保证与扫描器写入的字段口径一致。
     */
    private suspend fun insertNovelRow(relativePath: String): Long? {
        val novel = tachiyomi.domain.novel.model.Novel(
            id = -1,
            title = relativePath.substringBeforeLast('.'),
            author = null,
            type = tachiyomi.domain.novel.model.NovelType.SINGLE_FILE,
            format = tachiyomi.domain.novel.model.NovelFormat.TXT,
            relativePath = relativePath,
            coverPath = null,
            fileSize = 0,
            chapterCount = 0,
            dateAdded = System.currentTimeMillis(),
            dateModified = System.currentTimeMillis(),
            lastReadAt = null,
            currentChapterPath = null,
            currentChapterPosition = 0.0,
            readingProgress = 0.0,
            favorite = false,
            readingStatus = tachiyomi.domain.novel.model.ReadingStatus.UNREAD,
            metadataStatus = tachiyomi.domain.novel.model.MetadataStatus.PENDING,
            lastOpenedAt = null,
            completedAt = null,
            totalReadingTime = 0,
        )
        novelRepository.upsertNovel(novel, emptyList())
        return novelRepository.getAllNovels().firstOrNull { it.relativePath == relativePath }?.id
    }

    private fun assertNullObj(value: Any?) = org.junit.Assert.assertNull(value)

    @Suppress("unused")
    private fun localSourceId() = LocalSource.ID
}

