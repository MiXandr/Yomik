package tachiyomi.domain.novel.interactor

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.repository.NovelRepository

class GetNovels(
    private val novelRepository: NovelRepository,
) {

    /** 全部小说（含被「移除书架」的）——仅供扫描器/索引维护使用。 */
    fun subscribe(): Flow<List<Novel>> {
        return novelRepository.getNovelsAsFlow()
    }

    /**
     * **只在书架上的**小说。
     *
     * 小说书架、继续阅读、仪表盘统计都必须用它（而不是 [subscribe]），
     * 否则「移除书架」的书会继续出现在书架与阅读统计里。
     */
    fun subscribeShelf(): Flow<List<Novel>> {
        return novelRepository.getShelfNovelsAsFlow()
    }

    /**
     * **隐藏空间书架上的**小说（`on_shelf = 1 AND hidden = 1`）。
     *
     * 与 [subscribeShelf] 互补：后者带 `hidden = 0`，所以隐藏空间书架不能复用它
     * （复用会让隐藏空间恒为空 —— 与漫画侧同一根因）。
     */
    fun subscribeHiddenShelf(): Flow<List<Novel>> {
        return novelRepository.getHiddenShelfNovelsAsFlow()
    }

    suspend fun await(): List<Novel> {
        return novelRepository.getAllNovels()
    }
}
