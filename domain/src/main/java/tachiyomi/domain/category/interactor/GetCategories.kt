package tachiyomi.domain.category.interactor

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.category.repository.CategoryRepository

class GetCategories(
    private val categoryRepository: CategoryRepository,
) {

    fun subscribe(): Flow<List<Category>> {
        return categoryRepository.getAllAsFlow()
    }

    /**
     * 只订阅某一归属（小说 / 漫画）的分类。
     *
     * 分类管理页的顶部「小说 / 漫画」切换用它取数，保证切换真正换数据源
     * （而不仅是换显示文字），且创建时默认归属当前页的 kind。
     */
    fun subscribe(kind: CategoryKind): Flow<List<Category>> {
        return categoryRepository.getByKindAsFlow(kind)
    }

    suspend fun await(kind: CategoryKind): List<Category> {
        return categoryRepository.getByKind(kind)
    }

    fun subscribe(mangaId: Long): Flow<List<Category>> {
        return categoryRepository.getCategoriesByMangaIdAsFlow(mangaId)
    }

    suspend fun await(): List<Category> {
        return categoryRepository.getAll()
    }

    suspend fun await(mangaId: Long): List<Category> {
        return categoryRepository.getCategoriesByMangaId(mangaId)
    }
}
