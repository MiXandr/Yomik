package tachiyomi.domain.novel.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 小说详情页章节列表的排序方向（正序 / 倒序），按**书**持久化。
 *
 * 漫画的排序方向保存在 `mangas.chapterFlags`（每本独立、跨重启保留）；小说此前没有对应的
 * 持久化位置，统一的章节管理要求两边都支持正序/倒序切换且切走再回来不丢状态，因此新增这个
 * 独立的偏好存储（单值 key `pref_novel_chapter_sort_descending`，内容为倒序的 novelId 集合）。
 *
 * 不新增数据库列、不改 schema。默认（无记录）= 正序 —— 与扫描器写入的 `sortIndex` /
 * 阅读器章节顺序一致。
 */
class NovelChapterSortStore(
    preferenceStore: PreferenceStore,
) {

    private val descendingIds: Preference<Set<String>> = preferenceStore.getStringSet(
        "pref_novel_chapter_sort_descending",
        emptySet(),
    )

    /** 该书是否倒序显示；未设置过时为 false（正序）。 */
    fun isDescending(novelId: Long): Boolean = novelId.toString() in descendingIds.get()

    fun setDescending(novelId: Long, descending: Boolean) {
        val id = novelId.toString()
        val current = descendingIds.get()
        if (descending) {
            if (id !in current) descendingIds.set(current + id)
        } else {
            if (id in current) descendingIds.set(current - id)
        }
    }

    /** 在排序方向之间翻转并返回新值（倒序 = true）。 */
    fun flip(novelId: Long): Boolean {
        val next = !isDescending(novelId)
        setDescending(novelId, next)
        return next
    }

    /** 书籍记录被删除时清理，避免 SQLite rowid 复用后新书继承旧书的排序。 */
    fun clear(novelId: Long) {
        val id = novelId.toString()
        val current = descendingIds.get()
        if (id in current) descendingIds.set(current - id)
    }
}
