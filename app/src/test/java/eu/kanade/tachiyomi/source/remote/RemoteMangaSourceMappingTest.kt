package eu.kanade.tachiyomi.source.remote

import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * RemoteIndexDb comic 行 → Mihon SChapter 的映射测试（folder → manga 镜像中的章节）。
 *
 * 核心要求：url 用稳定身份（`comic:{remoteId}`）、章节名优先 title 回退 fileName、
 * 顺序保持 folder 内容顺序（sourceOrder 由 SyncChaptersWithSource 按返回顺序重新分配，
 * 因此"返回顺序"即章节顺序）。
 */
class RemoteMangaSourceMappingTest {

    private fun comicRow(remoteId: Int, fileName: String, title: String = ""): RemoteIndexDb.ComicRow {
        return RemoteIndexDb.ComicRow(
            remoteId = remoteId,
            fileName = fileName,
            title = title,
            hash = "h$remoteId",
            numPages = 2,
            currentPage = 1,
            read = false,
        )
    }

    @Test
    fun `comic row maps to stable chapter url`() {
        val chapter = comicRow(42, "0.zip").toSChapter()
        chapter.url shouldBe "comic:42"
    }

    @Test
    fun `chapter name prefers title and falls back to file name`() {
        comicRow(1, "0.zip", title = "第 0 话").toSChapter().name shouldBe "第 0 话"
        comicRow(2, "1.cbz", title = "").toSChapter().name shouldBe "1.cbz"
    }

    @Test
    fun `mapping keeps folder content order`() {
        val rows = listOf(
            comicRow(10, "A.zip", "A"),
            comicRow(20, "B.zip", "B"),
            comicRow(30, "C.zip", "C"),
        )
        val chapters = rows.map { it.toSChapter() }
        chapters.map { it.url } shouldBe listOf("comic:10", "comic:20", "comic:30")
        // 顺序即 index（SyncChaptersWithSource 按此顺序分配 sourceOrder）。
        chapters.mapIndexed { i, c -> c.url to i } shouldBe
            listOf("comic:10" to 0, "comic:20" to 1, "comic:30" to 2)
    }

    @Test
    fun `empty folder maps to empty chapter list`() {
        emptyList<RemoteIndexDb.ComicRow>().map { it.toSChapter() } shouldBe emptyList()
    }
}
