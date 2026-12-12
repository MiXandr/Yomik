package tachiyomi.data.category

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.category.repository.NovelCategoryPair

class CategoryRepositoryImpl(
    private val database: Database,
) : CategoryRepository {

    override suspend fun get(id: Long): Category? {
        return database.categoriesQueries
            .getCategory(id, ::mapCategory)
            .awaitAsOneOrNull()
    }

    override suspend fun getAll(): List<Category> {
        return database.categoriesQueries
            .getCategories(::mapCategory)
            .awaitAsList()
    }

    override fun getAllAsFlow(): Flow<List<Category>> {
        return database.categoriesQueries
            .getCategories(::mapCategory)
            .subscribeToList()
    }

    override fun getByKindAsFlow(kind: CategoryKind): Flow<List<Category>> {
        return database.categoriesQueries
            .getCategoriesByKind(kind.value, ::mapCategory)
            .subscribeToList()
    }

    override suspend fun getByKind(kind: CategoryKind): List<Category> {
        return database.categoriesQueries
            .getCategoriesByKind(kind.value, ::mapCategory)
            .awaitAsList()
    }

    override suspend fun getCategoriesByMangaId(mangaId: Long): List<Category> {
        return database.categoriesQueries
            .getCategoriesByMangaId(mangaId, ::mapCategory)
            .awaitAsList()
    }

    override fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>> {
        return database.categoriesQueries
            .getCategoriesByMangaId(mangaId, ::mapCategory)
            .subscribeToList()
    }

    override fun getMangaIdsInCategoryAsFlow(categoryId: Long): Flow<List<Long>> {
        return database.mangas_categoriesQueries
            .getMangaIdsInCategory(categoryId)
            .subscribeToList()
    }

    override suspend fun getMangaIdsInCategory(categoryId: Long): List<Long> {
        return database.mangas_categoriesQueries
            .getMangaIdsInCategory(categoryId)
            .awaitAsList()
    }

    // --- 小说 ↔ 分类 -------------------------------------------------------

    override suspend fun getCategoriesByNovelId(novelId: Long): List<Category> {
        val ids = database.novels_categoriesQueries
            .getCategoryIdsByNovelId(novelId)
            .awaitAsList()
        if (ids.isEmpty()) return emptyList()
        return getAll().filter { it.id in ids }
    }

    override fun getCategoriesByNovelIdAsFlow(novelId: Long): Flow<List<Category>> {
        // 复用分类全量流 + 关联流的组合，避免为每种组合再写一条 SQL；
        // 关联表变化会触发 novels_categories 的通知，从而刷新该 Flow。
        return database.novels_categoriesQueries
            .getCategoryIdsByNovelId(novelId)
            .subscribeToList()
            .let { idsFlow ->
                kotlinx.coroutines.flow.combine(idsFlow, getAllAsFlow()) { ids, all ->
                    if (ids.isEmpty()) emptyList() else all.filter { it.id in ids }
                }
            }
    }

    override suspend fun setNovelCategories(novelId: Long, categoryIds: List<Long>) {
        database.transaction {
            database.novels_categoriesQueries.deleteByNovelId(novelId)
            categoryIds.distinct().forEach { categoryId ->
                database.novels_categoriesQueries.insert(novelId, categoryId)
            }
            // P0-1: the `hidden` column is the materialised view of this membership. Keep it exact
            // inside the same transaction so the two can never disagree.
            database.novelsQueries.setHidden(
                hidden = Category.NOVEL_HIDDEN_SPACE_ID in categoryIds,
                id = novelId,
            )
        }
    }

    override fun getNovelIdsInCategoryAsFlow(categoryId: Long): Flow<List<Long>> {
        return database.novels_categoriesQueries
            .getNovelsInCategory(categoryId)
            .subscribeToList()
    }

    override suspend fun getNovelIdsInCategory(categoryId: Long): List<Long> {
        return database.novels_categoriesQueries
            .getNovelsInCategory(categoryId)
            .awaitAsList()
    }

    override fun getAllNovelCategoryPairsAsFlow(): Flow<List<NovelCategoryPair>> {
        return database.novels_categoriesQueries
            .getAllNovelCategoryPairs(::mapNovelCategoryPair)
            .subscribeToList()
    }

    private fun mapNovelCategoryPair(novelId: Long, categoryId: Long): NovelCategoryPair {
        return NovelCategoryPair(novelId = novelId, categoryId = categoryId)
    }

    override suspend fun insert(category: Category) {
        database.categoriesQueries.insert(
            name = category.name,
            order = category.order,
            flags = category.flags,
            kind = category.kind.value,
        )
    }

    override suspend fun insertSystemCategory(category: Category) {
        database.categoriesQueries.insertSystemCategory(
            id = category.id,
            name = category.name,
            order = category.order,
            flags = category.flags,
            kind = category.kind.value,
        )
    }

    override suspend fun updateName(categoryId: Long, name: String) {
        database.categoriesQueries.updateName(name = name, categoryId = categoryId)
    }

    override suspend fun updateFlags(categoryId: Long, flags: Long) {
        database.categoriesQueries.updateFlags(flags = flags, categoryId = categoryId)
    }

    override suspend fun updateAllFlags(flags: Long?) {
        database.categoriesQueries.updateAllFlags(flags = flags)
    }

    override suspend fun updateAllOrders(orderedIds: List<Long>) {
        database.transaction {
            orderedIds.forEachIndexed { index, categoryId ->
                database.categoriesQueries.updateOrder(order = index.toLong(), categoryId = categoryId)
            }
        }
    }

    override suspend fun delete(categoryId: Long) {
        database.transaction {
            // 小说关联行随分类消失（漫画侧由 mangas_categories 的外键级联负责）。
            database.novels_categoriesQueries.deleteByCategoryId(categoryId)
            database.categoriesQueries.delete(categoryId = categoryId)
        }
    }

    private fun mapCategory(
        id: Long,
        name: String,
        order: Long,
        flags: Long,
        kind: Long,
    ): Category {
        return Category(
            id = id,
            name = name,
            order = order,
            flags = flags,
            kind = CategoryKind.fromValue(kind),
        )
    }
}
