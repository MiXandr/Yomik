package tachiyomi.domain.novel.model

import tachiyomi.core.common.preference.TriState

enum class NovelDisplayMode {
    GRID,
    LIST,
}

enum class NovelSort {
    RECENT,
    DATE_ADDED,
    TITLE,
    AUTHOR,
    PROGRESS,
}

/** 小说书库筛选维度（与漫画书库共用同一套三态筛选语义与组件）。 */
enum class NovelLibraryFilter {
    FAVORITES,
    UNREAD,
    READING,
    COMPLETED,
}

/** 四个筛选维度的当前状态：DISABLED 不过滤、ENABLED_IS 只保留命中、ENABLED_NOT 排除命中。 */
data class NovelLibraryFilters(
    val favorites: TriState = TriState.DISABLED,
    val unread: TriState = TriState.DISABLED,
    val reading: TriState = TriState.DISABLED,
    val completed: TriState = TriState.DISABLED,
) {
    val isActive: Boolean
        get() = listOf(favorites, unread, reading, completed).any { it != TriState.DISABLED }

    fun stateOf(filter: NovelLibraryFilter): TriState = when (filter) {
        NovelLibraryFilter.FAVORITES -> favorites
        NovelLibraryFilter.UNREAD -> unread
        NovelLibraryFilter.READING -> reading
        NovelLibraryFilter.COMPLETED -> completed
    }

    companion object {
        val NONE = NovelLibraryFilters()
    }
}
