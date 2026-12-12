package eu.kanade.tachiyomi.data.library

import tachiyomi.domain.novel.model.Novel

/**
 * 隐藏空间在**展示层**的统一过滤规则。
 *
 * 需求特别强调：**不能简单地关闭隐藏空间书籍的阅读记录功能**，而是隔离普通展示与统计，
 * 同时保留隐藏空间内部正常的阅读能力（进度照常保存、下次进入能续读）。
 *
 * 因此这里只做「从普通列表里剔除」这一件事：
 *  - 不碰数据库里的阅读进度、last_read_at、reading_progress；
 *  - 不阻止隐藏空间内的书写入会话/进度（写入侧不排除，见 ReadingTimeTracker 的说明）；
 *  - 只影响**普通书架 / 普通仪表盘**展示哪些条目、统计算哪些条目。
 *
 * 与 `ContinueComicsSourceFilter` 同理：**先过滤、后截断**，否则被剔除的条目会先占掉
 * 展示名额，导致普通条目数量凭空变少。
 */
object HiddenSpaceFilter {

    /**
     * 从普通小说列表里剔除隐藏空间中的书。
     *
     * @param novels 待过滤列表（通常已按某种顺序排好）。
     * @param hiddenNovelIds 小说隐藏空间的 id 集合（来自 `GetHiddenSpaceIds.novelIds()`）。
     */
    fun <T> hiddenNovelsOnly(
        novels: List<T>,
        hiddenNovelIds: Set<Long>,
        novelId: (T) -> Long,
    ): List<T> {
        if (hiddenNovelIds.isEmpty()) return novels
        return novels.filterNot { novelId(it) in hiddenNovelIds }
    }

    /** 便捷重载：直接对 [Novel] 列表过滤。 */
    fun excludingHidden(novels: List<Novel>, hiddenNovelIds: Set<Long>): List<Novel> {
        if (hiddenNovelIds.isEmpty()) return novels
        return novels.filterNot { it.id in hiddenNovelIds }
    }

    /**
     * 判断某本小说是否属于隐藏空间。
     *
     * 注意：**不要**用它来决定"是否记录阅读进度"——隐藏空间内部的进度必须照常保存。
     * 它只用于"是否出现在普通列表/普通统计"。
     */
    fun isHiddenNovel(novelId: Long, hiddenNovelIds: Set<Long>): Boolean = novelId in hiddenNovelIds

    fun isHiddenComic(mangaId: Long, hiddenComicIds: Set<Long>): Boolean = mangaId in hiddenComicIds
}
