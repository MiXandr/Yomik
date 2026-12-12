package eu.kanade.tachiyomi.ui.dashboard

import eu.kanade.tachiyomi.data.stats.ComicReadingStatsScope
import tachiyomi.domain.history.model.HistoryWithRelations

/**
 * 「继续阅读（漫画）」的来源过滤规则。
 *
 * 根因：`HistoryRepository.getHistory("")` 返回的是**全部**阅读历史（每本漫画最近一次章节），
 * 其中包含电脑漫画（YACReader 远程）的历史行，所以电脑漫画会出现在仪表盘的「继续阅读·漫画」。
 * 这里在 UI 取数路径上按**来源标识**剔除，而不是隐藏某个 UI 元素：
 * 判定依据是 `historyView` 自带的 `mangas.source`（映射进 `HistoryWithRelations.coverData.sourceId`），
 * 属于数据来源层的口径修正。
 *
 * 顺序很重要：**先过滤、后截断**。若先 `take(limit)` 再过滤，被剔除的电脑漫画会先占掉名额，
 * 导致本地漫画条目数量凭空变少。
 */
object ContinueComicsSourceFilter {

    /**
     * 过滤掉被排除来源（电脑漫画）的历史行，并按 [limit] 截断。
     *
     * @param history 已按 `readAt` 倒序的历史行（`getHistory("")` 的输出）。
     * @param limit 最多保留多少条；`Int.MAX_VALUE` 表示不截断。
     */
    fun localOnly(
        history: List<HistoryWithRelations>,
        limit: Int,
    ): List<HistoryWithRelations> {
        return history
            .filterNot { ComicReadingStatsScope.isExcluded(it.coverData.sourceId) }
            .let { if (limit >= 0) it.take(limit) else it }
    }
}
