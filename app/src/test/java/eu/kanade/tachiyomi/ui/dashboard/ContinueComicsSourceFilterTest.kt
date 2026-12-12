package eu.kanade.tachiyomi.ui.dashboard

import tachiyomi.source.local.LocalSource
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.MangaCover
import java.util.Date

/**
 * 「继续阅读·漫画」来源过滤测试。
 *
 * 根因：`HistoryRepository.getHistory("")` 不过滤来源，电脑漫画（YACReader 远程）也会出现在
 * 仪表盘的「继续阅读」里。过滤器必须按 `mangas.source`（经 historyView 映射到
 * `coverData.sourceId`）判定，并**先过滤再截断**。
 */
class ContinueComicsSourceFilterTest {

    private fun history(
        mangaId: Long,
        sourceId: Long,
        readAt: Long = 1_793_584_800_000L,
    ) = HistoryWithRelations(
        id = mangaId,
        chapterId = mangaId * 10,
        mangaId = mangaId,
        title = "manga-$mangaId",
        chapterNumber = 1.0,
        readAt = Date(readAt),
        readDuration = 60_000L,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = sourceId,
            isMangaFavorite = false,
            url = "cover-$mangaId",
            lastModified = 0L,
        ),
    )

    @Test
    fun `pc remote comics are removed from continue reading`() {
        val input = listOf(
            history(mangaId = 1L, sourceId = RemoteMangaSource.ID),
            history(mangaId = 2L, sourceId = LocalSource.ID),
        )

        val result = ContinueComicsSourceFilter.localOnly(input, limit = 6)

        result.map { it.mangaId } shouldBe listOf(2L)
    }

    @Test
    fun `local comics are preserved in their original order`() {
        val input = listOf(
            history(10L, LocalSource.ID, readAt = 300L),
            history(11L, RemoteMangaSource.ID, readAt = 250L),
            history(12L, LocalSource.ID, readAt = 200L),
        )

        val result = ContinueComicsSourceFilter.localOnly(input, limit = 6)

        result.map { it.mangaId } shouldBe listOf(10L, 12L)
    }

    /**
     * 顺序回归：必须在 `take(limit)` **之前**过滤。
     *
     * 若先截断再过滤，前 2 条都是电脑漫画时，本地漫画会被整批挤掉、列表变空。
     */
    @Test
    fun `filtering happens before truncation`() {
        val input = listOf(
            history(1L, RemoteMangaSource.ID, readAt = 900L),
            history(2L, RemoteMangaSource.ID, readAt = 800L),
            history(3L, LocalSource.ID, readAt = 700L),
            history(4L, LocalSource.ID, readAt = 600L),
        )

        val result = ContinueComicsSourceFilter.localOnly(input, limit = 2)

        result.map { it.mangaId } shouldBe listOf(3L, 4L)
    }

    @Test
    fun `only pc remote source is excluded, online sources are untouched`() {
        val onlineSourceId = 249_928_342_712L
        val input = listOf(
            history(1L, onlineSourceId),
            history(2L, RemoteMangaSource.ID),
            history(3L, LocalSource.ID),
        )

        val result = ContinueComicsSourceFilter.localOnly(input, limit = 6)

        result.map { it.mangaId } shouldBe listOf(1L, 3L)
    }

    @Test
    fun `empty history stays empty`() {
        ContinueComicsSourceFilter.localOnly(emptyList(), limit = 6) shouldBe emptyList()
    }

    @Test
    fun `all remote history yields an empty list instead of a crash`() {
        val input = List(3) { history(mangaId = it + 1L, sourceId = RemoteMangaSource.ID) }

        ContinueComicsSourceFilter.localOnly(input, limit = 6) shouldBe emptyList()
    }
}
