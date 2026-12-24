package tachiyomi.domain.library.model

/**
 * 书库的阅读状态筛选。漫画和小说共用这一组状态，书库一次只能选中一个（null = 不筛选）。
 *
 * - [UNREAD]：尚未开始阅读。
 * - [READING]：已经开始阅读，但还没有读完。
 * - [COMPLETED]：已经读完。
 */
enum class LibraryReadingFilter {
    UNREAD,
    READING,
    COMPLETED,
}

/**
 * 漫画的阅读状态由已读章节数推导，不依赖连载/完结的 publication status。
 *
 * 没有任何章节的条目还没有可读内容，归入 [LibraryReadingFilter.UNREAD]；
 * 只有确实读过（readCount > 0）且已读章节数覆盖全部章节时才算完成。
 */
val LibraryManga.readingFilterState: LibraryReadingFilter
    get() = when {
        readCount <= 0 -> LibraryReadingFilter.UNREAD
        readCount >= totalChapters -> LibraryReadingFilter.COMPLETED
        else -> LibraryReadingFilter.READING
    }

/** null 表示不筛选；单选语义由调用方保证，不能在同一侧同时匹配两种状态。 */
fun LibraryReadingFilter?.accepts(state: LibraryReadingFilter): Boolean = this == null || this == state

/** 持久化值："" 表示不过滤，其余为 enum name；未知旧值安全回退为不过滤。 */
fun LibraryReadingFilter?.serializeForPreference(): String = this?.name.orEmpty()

fun String.toLibraryReadingFilter(): LibraryReadingFilter? =
    LibraryReadingFilter.entries.firstOrNull { it.name == this }
