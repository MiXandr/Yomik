package tachiyomi.domain.novel.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/**
 * P1-3「用户选择的编码必须持久化，重新打开书籍后仍然有效」的存储层单测。
 *
 * 被测对象是生产代码里真正决定"覆盖生效/不生效"的 [NovelEncodingOverrideStore]。
 * 关键性质（都可 JVM 直接验证）：
 * 1. 覆盖按书隔离 —— 给 A 书指定 Big5 不会影响 B 书（否则会串书乱码）；
 * 2. 未指定 = `null`（回退自动检测），**绝不存在"默认写死某种编码"**；
 * 3. 清除覆盖 = 删除条目（而不是写入自动检测结果），保证自动检测能重新生效；
 * 4. 删除书籍时清理条目，Key 不会无限增长。
 */
class NovelEncodingOverrideStoreTest {

    private fun store(): NovelEncodingOverrideStore = NovelEncodingOverrideStore(InMemoryPreferenceStore())

    @Test
    fun `no override by default`() {
        val store = store()
        store.overrideOf(1L) shouldBe null
        // 未指定就是未指定 —— 不能靠"默认返回 GB18030"伪造一个覆盖。
        store.overrideOf(999L) shouldBe null
    }

    @Test
    fun `an override is remembered for its book only`() {
        val store = store()
        store.setOverride(1L, "Big5")

        store.overrideOf(1L) shouldBe "Big5"
        // 其它书完全不受影响（防串书）。
        store.overrideOf(2L) shouldBe null
    }

    @Test
    fun `changing the override replaces the previous value`() {
        val store = store()
        store.setOverride(7L, "Big5")
        store.setOverride(7L, "GB18030")

        store.overrideOf(7L) shouldBe "GB18030"
    }

    @Test
    fun `clearing the override removes the entry so auto detection takes over again`() {
        val store = store()
        store.setOverride(7L, "Big5")
        store.setOverride(7L, null)

        store.overrideOf(7L) shouldBe null
        // 空白同样视为"清除"，不能写进一个空白条目（那会让菜单显示"已指定"却什么都没做）。
        store.setOverride(7L, "Big5")
        store.setOverride(7L, "   ")
        store.overrideOf(7L) shouldBe null
    }

    @Test
    fun `clearing one book keeps the other books overrides`() {
        val store = store()
        store.setOverride(1L, "Big5")
        store.setOverride(2L, "GB18030")

        store.setOverride(1L, null)

        store.overrideOf(1L) shouldBe null
        store.overrideOf(2L) shouldBe "GB18030"
    }

    @Test
    fun `clear removes every entry of that book`() {
        val store = store()
        store.setOverride(5L, "Big5")
        store.clear(5L)

        store.overrideOf(5L) shouldBe null
    }

    @Test
    fun `normalize trims and treats blank as unset`() {
        NovelEncodingOverrideStore.normalize("  Big5  ") shouldBe "Big5"
        NovelEncodingOverrideStore.normalize("") shouldBe null
        NovelEncodingOverrideStore.normalize("   ") shouldBe null
        NovelEncodingOverrideStore.normalize(null) shouldBe null
    }

    @Test
    fun `override survives re-reading the same store key`() {
        // 模拟"重新打开书籍"：同一个 store 实例再次读取（等价于重新进入阅读器）。
        val store = NovelEncodingOverrideStore(InMemoryPreferenceStore())
        store.setOverride(42L, "Big5")
        store.overrideOf(42L) shouldBe "Big5"
    }

    @Test
    fun `override survives a brand new store over the same backing storage`() {
        // 真正的"重新打开 App 仍然有效"依赖**持久化**的 PreferenceStore（Android 上是
        // SharedPreferences）。`InMemoryPreferenceStore` 在构造时对初始值做快照、且每次
        // `getStringSet` 都返回新的内存对象，因此**不能**用来验证跨实例持久化（这是测试替身
        // 的限制，不是产品行为）。这里用一个"和 Android 实现语义一致"的最小持久化替身来锁定
        // 契约：写入后，新建的 store 实例必须读得到。
        val backing = PersistentFakePreferenceStore()
        val first = NovelEncodingOverrideStore(backing)
        first.setOverride(42L, "Big5")

        val reopened = NovelEncodingOverrideStore(backing)
        reopened.overrideOf(42L) shouldBe "Big5"
        // 清除同样必须跨实例生效。
        reopened.setOverride(42L, null)
        NovelEncodingOverrideStore(backing).overrideOf(42L) shouldBe null
    }

    /**
     * 行为与 `AndroidPreferenceStore` 一致的持久化替身：所有读取都落到同一份 mutalbe map 上，
     * 因此"新建 store 实例"等价于"重新打开 App"。
     */
    private class PersistentFakePreferenceStore : PreferenceStore {
        private val values = mutableMapOf<String, Any?>()

        override fun getString(key: String, defaultValue: String): Preference<String> =
            backing(key, defaultValue)

        override fun getLong(key: String, defaultValue: Long): Preference<Long> =
            backing(key, defaultValue)

        override fun getInt(key: String, defaultValue: Int): Preference<Int> =
            backing(key, defaultValue)

        override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
            backing(key, defaultValue)

        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
            backing(key, defaultValue)

        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            backing(key, defaultValue)

        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = backing(key, defaultValue)

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = backing(key, defaultValue)

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = backing(key, defaultValue)

        override fun getAll(): Map<String, *> = values.toMap()

        private fun <T> backing(key: String, defaultValue: T): Preference<T> =
            object : Preference<T> {
                override fun key(): String = key

                @Suppress("UNCHECKED_CAST")
                override fun get(): T = (values[key] as? T) ?: defaultValue

                override fun isSet(): Boolean = values.containsKey(key)

                override fun delete() {
                    values.remove(key)
                }

                override fun defaultValue(): T = defaultValue

                override fun changes(): Flow<T> = flow { emit(get()) }

                override fun stateIn(scope: CoroutineScope): StateFlow<T> =
                    changes().stateIn(scope, SharingStarted.Eagerly, get())

                override fun set(value: T) {
                    values[key] = value
                }
            }
    }

    @Test
    fun `book ids do not collide as prefixes`() {
        // "1|Big5" 不能被当成 "12" 书的条目（这是字符串前缀拼接最常见的错）。
        val store = store()
        store.setOverride(1L, "Big5")

        store.overrideOf(12L) shouldBe null
        store.overrideOf(1L) shouldBe "Big5"
    }
}
