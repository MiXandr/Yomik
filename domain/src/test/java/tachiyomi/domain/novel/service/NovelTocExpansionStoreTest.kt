package tachiyomi.domain.novel.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 目录展开状态持久化的单元测试。
 *
 * 覆盖用户明确列出的持久化要求：
 *  - 首次进入默认**全部收缩**（不是全展开——旧实现恰恰相反，是"每次重进状态都不对"的根因）；
 *  - 展开/收缩都能保存并恢复；
 *  - 多个分支分别记录；
 *  - 不同小说之间**不串扰**；
 *  - 已删除的节点不残留无效状态。
 */
internal class NovelTocExpansionStoreTest {

    /** 内存版 PreferenceStore：只实现测试用到的字符串集合偏好，其余直接报错。 */
    private class FakePreferenceStore : PreferenceStore {
        val values = mutableMapOf<String, Set<String>>()

        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            object : Preference<Set<String>> {
                override fun key(): String = key
                override fun get(): Set<String> = values[key] ?: defaultValue
                override fun set(value: Set<String>) {
                    values[key] = value.toSet()
                }
                override fun isSet(): Boolean = values.containsKey(key)
                override fun delete() {
                    values.remove(key)
                }
                override fun defaultValue(): Set<String> = defaultValue
                override fun changes(): kotlinx.coroutines.flow.Flow<Set<String>> =
                    kotlinx.coroutines.flow.flowOf(get())
                override fun stateIn(scope: kotlinx.coroutines.CoroutineScope) =
                    kotlinx.coroutines.flow.MutableStateFlow(get())
            }

        override fun getString(key: String, defaultValue: String): Preference<String> = unsupported()
        override fun getLong(key: String, defaultValue: Long): Preference<Long> = unsupported()
        override fun getInt(key: String, defaultValue: Int): Preference<Int> = unsupported()
        override fun getFloat(key: String, defaultValue: Float): Preference<Float> = unsupported()
        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = unsupported()
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = unsupported()

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = unsupported()

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = unsupported()

        override fun getAll(): Map<String, *> = values

        private fun <T> unsupported(): Preference<T> = throw UnsupportedOperationException()
    }

    private fun store() = NovelTocExpansionStore(FakePreferenceStore())

    @Test
    fun `first visit is fully collapsed`() {
        val s = store()
        // 即使树里有很多可展开节点，首次进入也必须一个都不展开。
        assertEquals(emptySet<String>(), s.expandedPaths(novelId = 7, expandable = setOf("0", "1", "0.1")))
    }

    @Test
    fun `expanded branch is restored`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0"))
        assertEquals(setOf("0"), s.expandedPaths(novelId = 7))
    }

    @Test
    fun `collapsing a branch is also persisted`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0", "1"))
        assertEquals(setOf("0", "1"), s.expandedPaths(novelId = 7))
        // 用户收起 "0"：保存后的集合里不应再含有它（"关闭状态"同样被记录）。
        s.setExpandedPaths(novelId = 7, paths = setOf("1"))
        assertEquals(setOf("1"), s.expandedPaths(novelId = 7))
    }

    @Test
    fun `multiple branches are recorded independently`() {
        val s = store()
        val paths = setOf("0", "0.1.2", "3", "dbonly_5")
        s.setExpandedPaths(novelId = 7, paths = paths)
        assertEquals(paths, s.expandedPaths(novelId = 7))
    }

    @Test
    fun `different novels never cross contaminate`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0"))
        s.setExpandedPaths(novelId = 8, paths = setOf("1", "2"))
        assertEquals(setOf("0"), s.expandedPaths(novelId = 7))
        assertEquals(setOf("1", "2"), s.expandedPaths(novelId = 8))
        // 写 7 不能影响 8
        s.setExpandedPaths(novelId = 7, paths = setOf("0", "9"))
        assertEquals(setOf("1", "2"), s.expandedPaths(novelId = 8))
    }

    @Test
    fun `novel id prefix collision is not possible`() {
        val s = store()
        // "1" 与 "12" 是不同小说；若键只做前缀匹配就会串扰。
        s.setExpandedPaths(novelId = 1, paths = setOf("0"))
        s.setExpandedPaths(novelId = 12, paths = setOf("5"))
        assertEquals(setOf("0"), s.expandedPaths(novelId = 1))
        assertEquals(setOf("5"), s.expandedPaths(novelId = 12))
    }

    @Test
    fun `stale paths are dropped when the tree no longer has them`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0", "1", "2"))
        // 目录重扫后只剩 "2"：读取时按当前可展开集合过滤，失效项不会残留。
        assertEquals(setOf("2"), s.expandedPaths(novelId = 7, expandable = setOf("2")))
    }

    @Test
    fun `saving with expandable set prunes invalid entries persistently`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0", "gone"), expandable = setOf("0"))
        assertEquals(setOf("0"), s.expandedPaths(novelId = 7))
    }

    @Test
    fun `deleting a novel clears only its own state`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0"))
        s.setExpandedPaths(novelId = 8, paths = setOf("1"))
        s.clear(novelId = 7)
        assertEquals(emptySet<String>(), s.expandedPaths(novelId = 7))
        assertEquals(setOf("1"), s.expandedPaths(novelId = 8))
    }

    @Test
    fun `empty save is a legal state meaning fully collapsed`() {
        val s = store()
        s.setExpandedPaths(novelId = 7, paths = setOf("0"))
        s.setExpandedPaths(novelId = 7, paths = emptySet())
        assertEquals(emptySet<String>(), s.expandedPaths(novelId = 7))
    }

    @Test
    fun `state survives a new store instance over the same preference store`() {
        // 模拟"退出应用再进入"：新实例读同一个持久化后端。
        val prefs = FakePreferenceStore()
        NovelTocExpansionStore(prefs).setExpandedPaths(novelId = 7, paths = setOf("0.1"))
        val reopened = NovelTocExpansionStore(prefs)
        assertEquals(setOf("0.1"), reopened.expandedPaths(novelId = 7))
        assertTrue(reopened.expandedPaths(novelId = 7).isNotEmpty())
    }
}
