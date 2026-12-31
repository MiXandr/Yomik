package tachiyomi.domain.novel.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 0.0.5-3 小说章节列表排序方向按书持久化（与漫画保存在 manga.chapterFlags 的语义对齐）。
 */
class NovelChapterSortStoreTest {

    /**
     * InMemoryPreferenceStore 每次 getStringSet 都返回新的内存 Preference（不共享写入），
     * 无法模拟进程重启后重新读取同一份持久化数据。这里按 key 缓存同一个 Preference 实例，
     * 等价于真实 AndroidPreferenceStore 的 SharedPreferences 持久化语义。
     */
    private class PersistentTestStore : PreferenceStore by InMemoryPreferenceStore() {
        private val sets = mutableMapOf<String, Preference<Set<String>>>()
        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            sets.getOrPut(key) { InMemoryPreferenceStore().getStringSet(key, defaultValue) }
    }

    @Test
    fun `default is ascending and flipping toggles per book`() {
        val store = NovelChapterSortStore(InMemoryPreferenceStore())
        store.isDescending(1L) shouldBe false
        store.isDescending(2L) shouldBe false

        store.flip(1L) shouldBe true
        store.isDescending(1L) shouldBe true
        // 书与书之间互相隔离。
        store.isDescending(2L) shouldBe false

        store.flip(1L) shouldBe false
        store.isDescending(1L) shouldBe false
    }

    @Test
    fun `sort order survives reopening the store`() {
        val backing = PersistentTestStore()
        NovelChapterSortStore(backing).flip(42L) shouldBe true
        // 模拟进程重启：同一份持久化存储重新构造。
        NovelChapterSortStore(backing).isDescending(42L) shouldBe true
        NovelChapterSortStore(backing).isDescending(7L) shouldBe false
    }

    @Test
    fun `clear removes only the deleted book and is idempotent`() {
        val backing = PersistentTestStore()
        NovelChapterSortStore(backing).apply {
            flip(1L)
            flip(2L)
            clear(1L)
        }
        val reopened = NovelChapterSortStore(backing)
        reopened.isDescending(1L) shouldBe false
        reopened.isDescending(2L) shouldBe true
        reopened.clear(999L) // 不存在也不抛异常
    }

    @Test
    fun `setDescending is idempotent`() {
        val store = NovelChapterSortStore(InMemoryPreferenceStore())
        store.setDescending(5L, true)
        store.setDescending(5L, true)
        store.isDescending(5L) shouldBe true
        store.setDescending(5L, false)
        store.setDescending(5L, false)
        store.isDescending(5L) shouldBe false
    }
}
