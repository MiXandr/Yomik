package tachiyomi.domain.category.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.domain.category.repository.CategoryRepository

/**
 * 一次拿到「小说 id → 分类 id 集合」的完整映射（小说书架分组/页签用）。
 *
 * 为什么需要它：小说书架要与漫画书架行为一致（分类页签、按分类过滤），但小说此前没有
 * 任何分类归属的读取路径 —— `novels_categories` 只被隐藏空间隔离用到，且只按
 * 单个 category id 反查。若在 UI 里逐本调 `getCategoriesByNovelId`，就是 N+1 查询。
 *
 * 因此这里把整张关联表一次性读成 map，分组在内存完成（与漫画侧把
 * `mangas_categories` 收进 `LibraryManga.categories` 的做法同构）。
 */
class GetNovelCategoryPairs(
    private val categoryRepository: CategoryRepository,
) {

    /** 小说 id → 所属分类 id 集合。没有关联的小说不出现在 map 里。 */
    fun subscribe(): Flow<Map<Long, Set<Long>>> {
        return categoryRepository.getAllNovelCategoryPairsAsFlow()
            .map { pairs ->
                if (pairs.isEmpty()) {
                    emptyMap()
                } else {
                    buildMap<Long, MutableSet<Long>>(pairs.size) {
                        pairs.forEach { pair ->
                            getOrPut(pair.novelId) { mutableSetOf() }.add(pair.categoryId)
                        }
                    }
                }
            }
    }
}
