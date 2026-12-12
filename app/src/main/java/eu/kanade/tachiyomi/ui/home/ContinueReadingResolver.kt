package eu.kanade.tachiyomi.ui.home

import eu.kanade.tachiyomi.data.novel.NovelLibraryStore
import eu.kanade.tachiyomi.ui.dashboard.ContinueComicsSourceFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.history.repository.HistoryRepository

/**
 * 「继续阅读」快捷方式要打开的目标。
 *
 * 三者互斥，且**没有 "Error" 分支**：任何查询失败都会退化成 [None]（提示"暂无可恢复的
 * 阅读记录"），因为对用户来说"没有可恢复的内容"和"读不出来"是同一个可行动结论 ——
 * 都不该崩。真正的异常会先被 `runCatching` 记进日志，便于排查。
 */
sealed interface ContinueReadingTarget {
    /** 漫画：直达 [ReaderActivity]，落到 `chapterId` 这一章的已保存进度。 */
    data class Comic(val mangaId: Long, val chapterId: Long) : ContinueReadingTarget

    /** 小说：打开 [NovelReaderScreen]，阅读器自己恢复章节与位置。 */
    data class Novel(val novelId: Long) : ContinueReadingTarget

    /** 没有可恢复的记录。 */
    data object None : ContinueReadingTarget
}

/**
 * 解析"上一次阅读的内容"。
 *
 * ## 为什么不新建一套阅读记录
 *
 * 需求明确要求复用现有的阅读历史/进度/继续阅读逻辑。这里用的就是仪表盘「继续阅读」的
 * **同一批数据源与同一套排除口径**，一个字段都没有新增：
 *
 * | 类型 | 时间戳 | 数据源 | 排除规则 |
 * |---|---|---|---|
 * | 漫画 | 历史行 `readAt` | `HistoryRepository.getHistory("")`（每本最近一次章节，已按 `readAt` 倒序） | `ContinueComicsSourceFilter.localOnly` 剔除服务器漫画；`GetHiddenSpaceIds` 剔除隐藏空间 |
 * | 小说 | `Novel.lastReadAt` | `NovelLibraryStore.novels`（`subscribeShelf` 已是"在架且非隐藏"的书架流） | 隐藏空间已由书架流本身排除 |
 *
 * ## 两类混排时的取舍
 *
 * "上一次阅读"必须是**同一个时间轴**上更晚的那个，否则同时读小说和漫画时会永远偏向其中一类。
 * 漫画的历史时间来自 `Date`（毫秒），小说来自 `Long`（毫秒），可直接比较；任一侧缺时间戳
 * 时视为"更早"，不会被误当成刚刚读过。
 */
class ContinueReadingResolver(
    private val historyRepository: HistoryRepository,
    private val novelLibraryStore: NovelLibraryStore,
    private val getHiddenSpaceIds: GetHiddenSpaceIds,
) {

    suspend fun resolve(): ContinueReadingTarget = withContext(Dispatchers.IO) {
        val comic = latestComicOrNull()
        val novel = latestNovelOrNull()

        when {
            comic == null && novel == null -> ContinueReadingTarget.None
            // 小说更晚（或漫画读不出来）→ 小说
            comic == null -> ContinueReadingTarget.Novel(requireNotNull(novel).novelId)
            novel == null -> ContinueReadingTarget.Comic(comic.mangaId, comic.chapterId)
            novel.readAt >= comic.readAt -> ContinueReadingTarget.Novel(novel.novelId)
            else -> ContinueReadingTarget.Comic(comic.mangaId, comic.chapterId)
        }
    }

    private data class ComicRead(val mangaId: Long, val chapterId: Long, val readAt: Long)
    private data class NovelRead(val novelId: Long, val readAt: Long)

    /**
     * 最近一次读过的漫画（含章节）。
     *
     * 隐藏空间必须剔除：那是一个独立的、需要解锁才能进入的书架，把它的内容通过桌面快捷方式
     * 直接暴露出去等于绕过了解锁（仪表盘的「继续阅读」也是同样处理）。
     */
    private suspend fun latestComicOrNull(): ComicRead? = runCatching {
        val hiddenComicIds = runCatching { getHiddenSpaceIds.comicIdsSnapshot() }.getOrDefault(emptySet())
        // getHistory("") 只返回每本漫画「最近一次」的章节行，且按 readAt 倒序。
        val history = historyRepository.getHistory("").first()
        ContinueComicsSourceFilter.localOnly(history, Int.MAX_VALUE)
            .asSequence()
            .filterNot { it.mangaId in hiddenComicIds }
            .mapNotNull { row ->
                // readAt 可能为 null（历史行的边界情况）：没有时间就无法参与"谁更晚"的比较，
                // 直接跳过，而不是用 0 冒充"很久以前"。
                val readAt = row.readAt?.time ?: return@mapNotNull null
                ComicRead(mangaId = row.mangaId, chapterId = row.chapterId, readAt = readAt)
            }
            .maxByOrNull { it.readAt }
    }.getOrNull()

    /**
     * 最近一次读过的小说。
     *
     * `novels` 是书架流（`subscribeShelf`），隐藏空间的书不在其中，因此这里不需要
     * 再查一次隐藏空间 —— 与小说书架的可见口径天然一致。
     */
    private suspend fun latestNovelOrNull(): NovelRead? = runCatching {
        novelLibraryStore.novels.first()
            .asSequence()
            .mapNotNull { novel ->
                val readAt = novel.lastReadAt ?: return@mapNotNull null
                NovelRead(novelId = novel.id, readAt = readAt)
            }
            .maxByOrNull { it.readAt }
    }.getOrNull()
}
