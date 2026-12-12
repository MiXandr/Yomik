package tachiyomi.domain.category.interactor

import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository

/**
 * 替换某本小说的分类关联（与漫画端 `SetMangaCategories` 对称）。
 *
 * 小说侧走 `novels_categories`，漫画侧走 `mangas_categories`，两张表物理独立，
 * 因此不存在把小说放进漫画分类（或反向）的可能。
 */
class SetNovelCategories(
    private val categoryRepository: CategoryRepository,
) {

    suspend fun await(novelId: Long, categoryIds: List<Long>) = withNonCancellableContext {
        try {
            categoryRepository.setNovelCategories(novelId, categoryIds)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
}
