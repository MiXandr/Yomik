package tachiyomi.domain.category.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

interface CategoryRepository {

    suspend fun get(id: Long): Category?

    suspend fun getAll(): List<Category>

    fun getAllAsFlow(): Flow<List<Category>>

    /**
     * 只取某一归属（小说 / 漫画）的分类。
     *
     * 分类管理页的「小说 / 漫画」顶部切换必须真正改变取数，而不是只换显示文字，
     * 因此这里在数据层就按 kind 切分，UI 不可能拿到另一侧的分类。
     */
    fun getByKindAsFlow(kind: CategoryKind): Flow<List<Category>>

    suspend fun getByKind(kind: CategoryKind): List<Category>

    suspend fun getCategoriesByMangaId(mangaId: Long): List<Category>

    fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>>

    /** 某分类下的全部漫画 id（隐藏空间隔离的取数口径）。 */
    fun getMangaIdsInCategoryAsFlow(categoryId: Long): Flow<List<Long>>

    suspend fun getMangaIdsInCategory(categoryId: Long): List<Long>

    // --- 小说 ↔ 分类（与漫画侧物理独立：novels_categories 表）--------------

    suspend fun getCategoriesByNovelId(novelId: Long): List<Category>

    fun getCategoriesByNovelIdAsFlow(novelId: Long): Flow<List<Category>>

    /** 替换某本小说的分类关联。 */
    suspend fun setNovelCategories(novelId: Long, categoryIds: List<Long>)

    /** 某分类下的全部小说 id（隐藏空间隔离的取数口径）。 */
    fun getNovelIdsInCategoryAsFlow(categoryId: Long): Flow<List<Long>>

    suspend fun getNovelIdsInCategory(categoryId: Long): List<Long>

    /**
     * 全量「小说 id → 分类 id」关联（小说书架按分类分组/页签用）。
     *
     * 一次性取回所有关联对，避免逐本查询；分组在内存里做。与漫画侧
     * `mangas_categories` 的分组读取方式保持一致。
     */
    fun getAllNovelCategoryPairsAsFlow(): Flow<List<NovelCategoryPair>>

    suspend fun insert(category: Category)

    /**
     * 插入一个**系统分类**（显式主键 id，幂等）。
     *
     * 只用于隐藏空间这类"软件自带、id 固定"的分类。`INSERT OR IGNORE` 语义保证：
     *  - 重复调用不会产生多份；
     *  - 已存在的行不会被覆盖（不破坏任何既有数据）。
     *
     * 用户自建分类仍走 [insert]（数据库自增主键）。
     */
    suspend fun insertSystemCategory(category: Category)

    suspend fun updateName(categoryId: Long, name: String)

    suspend fun updateFlags(categoryId: Long, flags: Long)

    suspend fun updateAllFlags(flags: Long?)

    suspend fun updateAllOrders(orderedIds: List<Long>)

    suspend fun delete(categoryId: Long)
}

/**
 * 一条「小说 ↔ 分类」关联。
 *
 * 只用于书架的批量分组读取（避免为每本小说各跑一次 query）。
 * 小说侧与漫画侧同名概念（`mangas_categories`）保持对称，但两者是**独立的表**，
 * 因此不存在小说 id 命中漫画分类的可能。
 */
data class NovelCategoryPair(
    val novelId: Long,
    val categoryId: Long,
)
