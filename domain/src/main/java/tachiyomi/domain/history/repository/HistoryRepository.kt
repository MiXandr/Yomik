package tachiyomi.domain.history.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations

interface HistoryRepository {

    fun getHistory(query: String): Flow<List<HistoryWithRelations>>

    suspend fun getLastHistory(): HistoryWithRelations?

    /**
     * 最后一条历史，但排除 [excludedMangaIds] 里的漫画。
     *
     * 用于「历史页签 → 继续阅读上一话」这类**不经过列表过滤**的取数路径。
     * 隐藏空间的隔离必须下推到查询层：任何新入口只要走这个重载就自动继承排除口径，
     * 不依赖各 UI 各自记得过滤。
     */
    suspend fun getLastHistoryExcluding(excludedMangaIds: List<Long>): HistoryWithRelations?

    suspend fun getTotalReadDuration(): Long

    /** 累计阅读时长，排除 [excludedMangaIds]（隐藏空间与电脑漫画来源）。 */
    suspend fun getTotalReadDurationExcluding(excludedMangaIds: List<Long>): Long

    suspend fun getHistoryByMangaId(mangaId: Long): List<History>

    suspend fun resetHistory(historyId: Long)

    suspend fun resetHistoryByMangaId(mangaId: Long)

    suspend fun deleteAllHistory(): Boolean

    suspend fun upsertHistory(historyUpdate: HistoryUpdate)
}
