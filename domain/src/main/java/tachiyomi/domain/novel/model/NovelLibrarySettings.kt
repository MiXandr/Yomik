package tachiyomi.domain.novel.model

import tachiyomi.domain.library.model.LibraryReadingFilter

enum class NovelSort {
    RECENT,
    DATE_ADDED,
    TITLE,
    AUTHOR,
    PROGRESS,
}

/**
 * 小说阅读状态到书库单选筛选的映射。小说库里 [Novel.readingStatus] 是唯一事实来源：
 * 打开阅读器会推进为 READING，读完推进为 COMPLETED，显式重置才回到 UNREAD。
 */
val Novel.readingFilterState: LibraryReadingFilter
    get() = readingStatus.toLibraryReadingFilter()

fun ReadingStatus.toLibraryReadingFilter(): LibraryReadingFilter =
    when (this) {
        ReadingStatus.UNREAD -> LibraryReadingFilter.UNREAD
        ReadingStatus.READING -> LibraryReadingFilter.READING
        ReadingStatus.COMPLETED -> LibraryReadingFilter.COMPLETED
    }
