package tachiyomi.domain.category.model

import java.io.Serializable

data class Category(
    val id: Long,
    val name: String,
    val order: Long,
    val flags: Long,
    val kind: CategoryKind = CategoryKind.COMIC,
) : Serializable {

    /** 是否为系统分类（默认分类 0 / 漫画隐藏空间 -10 / 小说隐藏空间 -20）。 */
    val isSystemCategory: Boolean = id <= SYSTEM_ID_THRESHOLD

    /** 是否为「默认分类」（未分类容器，id = 0）。 */
    val isDefaultCategory: Boolean = id == UNCATEGORIZED_ID

    val isComicHiddenSpace: Boolean = id == COMIC_HIDDEN_SPACE_ID

    val isNovelHiddenSpace: Boolean = id == NOVEL_HIDDEN_SPACE_ID

    /** 是否为隐藏空间（系统分类，但语义与默认分类不同）。 */
    val isHiddenSpace: Boolean = isComicHiddenSpace || isNovelHiddenSpace

    /**
     * 用户可编辑性：系统分类不可重命名、不可删除、不可参与排序拖拽。
     * 隐藏空间里的**书**仍然可以正常增删（那是书的操作，不是分类的操作）。
     */
    val isEditable: Boolean get() = !isSystemCategory

    companion object {
        /** 系统分类分界：`_id <= 0` 为系统分类（与 DB 触发器口径一致）。 */
        const val SYSTEM_ID_THRESHOLD = 0L

        const val UNCATEGORIZED_ID = 0L

        /** 漫画隐藏空间（kind = COMIC）。 */
        const val COMIC_HIDDEN_SPACE_ID = -10L

        /** 小说隐藏空间（kind = NOVEL）。 */
        const val NOVEL_HIDDEN_SPACE_ID = -20L

        /** 隐藏空间分类的 sort 基准：排在所有用户分类之后（用户分类从 0 递增）。 */
        const val COMIC_HIDDEN_SPACE_ORDER = 1073741824L

        const val NOVEL_HIDDEN_SPACE_ORDER = 1073741825L
    }
}
