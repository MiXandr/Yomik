package tachiyomi.domain.category.model

/**
 * 分类归属：分类属于「小说」还是「漫画」。
 *
 * 小说与漫画此前共用 `categories` 表，但小说侧完全没有分类能力（分类只是漫画的
 * `mangas_categories` 关联）。改造后两条链路彻底分开：
 *
 *  - 存储：`categories.kind` 落库；
 *  - 关联：漫画走 `mangas_categories`，小说走 `novels_categories`（两张物理独立的表）；
 *  - 因此「小说分类混入漫画资源」在数据结构上不可能发生，无需靠 UI 层小心翼翼地过滤。
 *
 * 升级前的既有分类一律视为 [COMIC]（那时小说没有分类能力），所以老数据零丢失。
 */
enum class CategoryKind(val value: Long) {
    COMIC(0),
    NOVEL(1),
    ;

    companion object {
        fun fromValue(value: Long): CategoryKind = entries.firstOrNull { it.value == value } ?: COMIC
    }
}
