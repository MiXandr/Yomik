package tachiyomi.domain.history.interactor

import tachiyomi.domain.history.repository.HistoryRepository

class GetTotalReadDuration(
    private val repository: HistoryRepository,
) {

    suspend fun await(): Long {
        return repository.getTotalReadDuration()
    }

    /**
     * 累计阅读时长，排除 [excludedMangaIds]（隐藏空间 + 电脑漫画来源）。
     *
     * 普通统计页必须用这个重载：`await()` 直接对 history 全表求和，
     * 会把隐藏空间里的阅读时长算进"普通阅读统计"。
     */
    suspend fun awaitExcluding(excludedMangaIds: List<Long>): Long {
        return repository.getTotalReadDurationExcluding(excludedMangaIds)
    }
}
