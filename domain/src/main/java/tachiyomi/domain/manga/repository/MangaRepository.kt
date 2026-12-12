package tachiyomi.domain.manga.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount

interface MangaRepository {

    suspend fun getMangaById(id: Long): Manga

    suspend fun getMangaByIdAsFlow(id: Long): Flow<Manga>

    suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga?

    fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?>

    suspend fun getFavorites(): List<Manga>

    suspend fun getReadMangaNotInLibrary(): List<Manga>

    suspend fun getLibraryManga(): List<LibraryManga>

    fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>>

    /**
     * 隐藏空间里的漫画（`favorite = 1 AND hidden = 1`）。
     *
     * 普通书架走 [getLibraryMangaAsFlow]，它基于 `libraryView`，而那个视图**刻意**
     * 带 `hidden = 0`（隐藏空间隔离的默认安全口径）。因此隐藏空间自己的书架必须走
     * 这条**专用**取数，否则它永远读不到任何书（用户把书放进去后再也看不见、也移不回来）。
     */
    fun getHiddenLibraryMangaAsFlow(): Flow<List<LibraryManga>>

    fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>>

    /** 指定源的全部记录（含非收藏）——供本地漫画扫描器巡检深层/单行本条目。 */
    fun getAllMangaBySource(sourceId: Long): Flow<List<Manga>>

    suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount>

    suspend fun getUpcomingManga(
        statuses: Set<Long>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>>

    suspend fun resetViewerFlags(): Boolean

    suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>)

    suspend fun update(update: MangaUpdate): Boolean

    suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean

    suspend fun insertNetworkManga(manga: List<Manga>): List<Manga>

    /** 删除指定源中 url 不在给定列表的非收藏记录（保留收藏；供本地漫画目录同步清理）。 */
    suspend fun deleteLocalMangaNotInUrls(sourceId: Long, urls: List<String>)

    /** 按给定 url 列表删除指定一级记录（与 deleteLocalMangaNotInUrls 语义互补；供大书库分批清理）。 */
    suspend fun deleteLocalMangaByUrls(sourceId: Long, urls: List<String>)

    /**
     * 有多少条记录引用了这个「源 + 路径」（删除文件的引用保护）。
     *
     * 本地漫画的 `url` 就是相对 `comic/` 的路径，因此同一物理条目被多条记录引用时，
     * 删文件会让**其它记录**指向不存在的东西。删除前必须查这个数：
     * `> 1` 即表示"还有别人在用"，必须拒绝删除而不是连带毁掉别人的阅读进度。
     *
     * 只统计同一 [sourceId]：同一路径在不同源下是不同内容，不能算作引用。
     */
    suspend fun relativePathReferenceCount(sourceId: Long, url: String): Long
}
