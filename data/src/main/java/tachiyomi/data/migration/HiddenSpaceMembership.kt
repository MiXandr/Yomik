package tachiyomi.data.migration

import app.cash.sqldelight.db.SqlDriver

/**
 * P0-1（第二级）：把「隐藏空间分类关联」与实体行的 `hidden` 字段保持双向一致。
 *
 * ## 为什么需要同步层
 *
 * 迁移 19 把隐藏归属物化到 `mangas.hidden` / `novels.hidden`，让普通查询默认安全。但写入侧仍是
 * 分类关联（用户把书拖进/拖出隐藏空间，走的还是 `mangas_categories` / `novels_categories`）。
 * 如果两边只在一处更新，就会漂移：字段说"不隐藏"、关联说"隐藏"，视图过滤以字段为准 → 泄露。
 *
 * 本对象是**唯一**的同步口径：任何改变隐藏归属的写入路径都调用它，之后字段与关联必然一致。
 * 它只做 UPDATE，不删关联、不动其他列。
 */
object HiddenSpaceMembership {

    /** Category id of the comic hidden space (mirrors `Category.COMIC_HIDDEN_SPACE_ID`). */
    const val COMIC_HIDDEN_SPACE_ID: Long = -10L

    /** Category id of the novel hidden space (mirrors `Category.NOVEL_HIDDEN_SPACE_ID`). */
    const val NOVEL_HIDDEN_SPACE_ID: Long = -20L

    /**
     * Recomputes `hidden` for every row from its hidden-space membership.
     *
     * Cheap enough to run after a bulk edit (two UPDATEs with an index-backed subquery), and it is
     * the repair path if the two ever drift.
     *
     * @return pair of (comics marked hidden, novels marked hidden).
     */
    suspend fun reconcile(driver: SqlDriver): Pair<Int, Int> {
        val comics = driver.execute(
            null,
            """
            UPDATE mangas SET hidden = CASE
                WHEN _id IN (SELECT manga_id FROM mangas_categories WHERE category_id = $COMIC_HIDDEN_SPACE_ID)
                THEN 1 ELSE 0 END
            """.trimIndent(),
            0,
        ).await()
        val novels = driver.execute(
            null,
            """
            UPDATE novels SET hidden = CASE
                WHEN _id IN (SELECT novel_id FROM novels_categories WHERE category_id = $NOVEL_HIDDEN_SPACE_ID)
                THEN 1 ELSE 0 END
            """.trimIndent(),
            0,
        ).await()
        return comics.toInt() to novels.toInt()
    }

    /**
     * Marks one comic's hidden flag to match its membership in [COMIC_HIDDEN_SPACE_ID].
     *
     * Called right after the category link is inserted/removed (see `setMangaCategories` paths), so
     * the flag is never stale between a user action and the next reconcile.
     */
    suspend fun syncComic(driver: SqlDriver, mangaId: Long) {
        driver.execute(
            null,
            """
            UPDATE mangas SET hidden = CASE
                WHEN EXISTS (SELECT 1 FROM mangas_categories WHERE manga_id = $mangaId AND category_id = $COMIC_HIDDEN_SPACE_ID)
                THEN 1 ELSE 0 END
            WHERE _id = $mangaId
            """.trimIndent(),
            0,
        ).await()
    }

    /** Novel counterpart of [syncComic]. */
    suspend fun syncNovel(driver: SqlDriver, novelId: Long) {
        driver.execute(
            null,
            """
            UPDATE novels SET hidden = CASE
                WHEN EXISTS (SELECT 1 FROM novels_categories WHERE novel_id = $novelId AND category_id = $NOVEL_HIDDEN_SPACE_ID)
                THEN 1 ELSE 0 END
            WHERE _id = $novelId
            """.trimIndent(),
            0,
        ).await()
    }
}
