package tachiyomi.domain.category.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository

/**
 * 隐藏空间成员身份的**唯一取数口径**。
 *
 * 需求明确要求：不能在每个仪表盘 UI 组件里各写一套排除逻辑（必然遗漏），而应
 * 「从数据查询层或统一的数据筛选层实现隔离」。本 interactor 就是那个统一层：
 * 所有需要排除隐藏空间的消费点（小说书架、继续阅读、历史、统计、仪表盘汇总）
 * 都只能通过它拿 id 集合，不允许各处自己拼 SQL 或自己判断分类 id。
 *
 * 小说与漫画的隐藏空间在**存储层物理隔离**（分别走 `novels_categories` 与
 * `mangas_categories`，分类 id 也不同：-20 / -10），因此这里分别暴露两条流，
 * 不存在「小说 id 和漫画 id 混在一个集合里」的可能。
 */
class GetHiddenSpaceIds(
    private val categoryRepository: CategoryRepository,
) {

    /** 小说隐藏空间里的全部小说 id（随关联表变化实时更新）。 */
    fun novelIds(): Flow<Set<Long>> {
        return categoryRepository
            .getNovelIdsInCategoryAsFlow(Category.NOVEL_HIDDEN_SPACE_ID)
            .map { it.toSet() }
    }

    /** 漫画隐藏空间里的全部漫画 id（随关联表变化实时更新）。 */
    fun comicIds(): Flow<Set<Long>> {
        // 漫画侧复用 categoryRepository 的关联查询（mangas_categories）。
        return categoryRepository
            .getMangaIdsInCategoryAsFlow(Category.COMIC_HIDDEN_SPACE_ID)
            .map { it.toSet() }
    }

    /** 一次性取快照（供 suspend 取数路径使用）。 */
    suspend fun novelIdsSnapshot(): Set<Long> {
        return categoryRepository.getNovelIdsInCategory(Category.NOVEL_HIDDEN_SPACE_ID).toSet()
    }

    suspend fun comicIdsSnapshot(): Set<Long> {
        return categoryRepository.getMangaIdsInCategory(Category.COMIC_HIDDEN_SPACE_ID).toSet()
    }

    /**
     * 组合两个隐藏空间的 id 集合。用于需要「任一隐藏空间都要排除」的场合。
     * 调用方必须清楚小说 id 与漫画 id 是两个命名空间，绝不会互相命中。
     */
    fun both(): Flow<HiddenSpaceIds> {
        return combine(novelIds(), comicIds()) { novels, comics ->
            HiddenSpaceIds(novelIds = novels, comicIds = comics)
        }
    }
}

/** 隐藏空间成员快照。小说 id 与漫画 id 分属两个命名空间，不可混用。 */
data class HiddenSpaceIds(
    val novelIds: Set<Long> = emptySet(),
    val comicIds: Set<Long> = emptySet(),
) {
    fun containsNovel(novelId: Long): Boolean = novelId in novelIds

    fun containsComic(mangaId: Long): Boolean = mangaId in comicIds
}
