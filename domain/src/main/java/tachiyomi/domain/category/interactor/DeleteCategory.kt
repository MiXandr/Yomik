package tachiyomi.domain.category.interactor

import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.service.LibraryPreferences

class DeleteCategory(
    private val categoryRepository: CategoryRepository,
    private val libraryPreferences: LibraryPreferences,
) {

    suspend fun await(categoryId: Long) = withNonCancellableContext {
        try {
            categoryRepository.delete(categoryId)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }

        // 审计 R2-6（P2）：重排序**必须排除系统分类**（0 默认 / -10 漫画隐藏空间 / -20 小说隐藏空间）。
        // 旧实现用 `getAll()`（含系统分类）去 updateAllOrders，于是每删一个分类就把
        // -10/-20 的 sort 从 1073741824/1073741825 重写成 0/1/2：
        //  1. `getCategories` 是 ORDER BY sort，与用户分类的值撞车后页签顺序变得不确定
        //     （破坏了 Category 文档里"隐藏空间始终排在所有用户分类之后"的不变量）；
        //  2. 备份创建按 `order` 记录分类归属（MangaBackupCreator），值撞车会让恢复时
        //     把漫画关联到**错误的分类**。
        // ReorderCategory 本来就是 filterNot(isSystemCategory)，这里对齐它。
        val orderedIds = categoryRepository.getAll()
            .filterNot(Category::isSystemCategory)
            .map { it.id }

        val defaultCategory = libraryPreferences.defaultCategory.get()
        if (defaultCategory == categoryId.toInt()) {
            libraryPreferences.defaultCategory.delete()
        }

        val categoryPreferences = listOf(
            libraryPreferences.updateCategories,
            libraryPreferences.updateCategoriesExclude,
        )
        val categoryIdString = categoryId.toString()
        categoryPreferences.forEach { preference ->
            val ids = preference.get()
            if (categoryIdString !in ids) return@forEach
            preference.set(ids.minus(categoryIdString))
        }

        try {
            categoryRepository.updateAllOrders(orderedIds = orderedIds)
            Result.Success
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.InternalError(e)
        }
    }

    sealed interface Result {
        data object Success : Result
        data class InternalError(val error: Throwable) : Result
    }
}
