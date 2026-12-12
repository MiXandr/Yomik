package eu.kanade.tachiyomi.data.stats

import eu.kanade.tachiyomi.source.remote.RemoteMangaSource

/**
 * 阅读统计的**来源口径**：哪些漫画来源的数据不得进入仪表盘统计。
 *
 * 依据（用户需求原话）：「仪表盘不要显示电脑端漫画阅读记录 / 统计 / 数据混入手机端」。
 * 电脑漫画（YACReader 远程）的稳定标识是 [RemoteMangaSource.ID]，它写在 `mangas.source` 列上，
 * 因此这里只按**来源 id** 判定，绝不按 title / url 之类猜测。
 *
 * 这份口径只排除电脑漫画这一个来源：
 *  - 本地漫画（`LocalSource.ID = 0`）正常统计；
 *  - 其余在线扩展源（HttpSource）**保持原有口径不变**——本任务只要求隔离电脑端数据，
 *    顺带收窄其它来源属于超范围行为，未做。
 *
 * 生产代码里两个消费点必须共用同一份口径，避免两处判定漂移：
 *  1. `ReadingTimeTracker`（写入侧：电脑漫画不产生统计会话行）；
 *  2. `DashboardViewModel` / [ContinueComicsSourceFilter]（读取侧：电脑漫画不进「继续阅读」）。
 */
object ComicReadingStatsScope {

    /** 不进入阅读统计的漫画来源 id 集合。 */
    val EXCLUDED_SOURCE_IDS: Set<Long> = setOf(RemoteMangaSource.ID)

    /** 该来源是否被排除在阅读统计之外。`null`（来源未知）按「不排除」处理，避免误伤。 */
    fun isExcluded(sourceId: Long?): Boolean = sourceId != null && sourceId in EXCLUDED_SOURCE_IDS
}
