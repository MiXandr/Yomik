package eu.kanade.tachiyomi.core.security

import kotlinx.coroutines.flow.emptyFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.TreeMap
import android.content.SharedPreferences

/**
 * P2-29：隐私偏好默认值与升级兼容。
 *
 * ## 为什么不用 `InMemoryPreferenceStore`
 *
 * `InMemoryPreferenceStore.getBoolean()` 每次都会新建一个 data 为 null 的
 * `InMemoryPreference`，所以**写进去的值在下一次 `getBoolean()` 时就丢了**。
 * 用它来断言"显式值不会因为改默认值而被覆盖"会直接得到假阴性
 * （我第一版就是这么写的，3 个用例全部误报失败）。
 * 生产代码走的是 `AndroidPreferenceStore` → `AndroidPreference.BooleanPrimitive`，
 * 因此这里直接构造**真实的** `BooleanPrimitive`（生产读/写/删除逻辑），
 * 只把底层 `SharedPreferences` 换成一个忠实实现其契约的测试替身。
 *
 * ## 被锁住的语义
 *
 * `AndroidPreference.BooleanPrimitive.read()` 委托
 * `SharedPreferences.getBoolean(key, defaultValue)` —— Android 的契约是
 * **键存在就返回已存值，否则返回 defaultValue**。
 * 所以把默认值 true→false 只影响"从未写过该键"的情形，
 * 任何显式写入（无论 true 还是 false）都不会被覆盖。
 */
class PrivacyPreferencesDefaultTest {

    @Test
    fun `crashlytics defaults to opt-in false`() {
        val prefs = PrivacyPreferences(store())
        assertFalse(prefs.crashlytics.get())
        assertFalse(prefs.crashlytics.defaultValue())
    }

    @Test
    fun `analytics defaults to opt-in false`() {
        val prefs = PrivacyPreferences(store())
        assertFalse(prefs.analytics.get())
        assertFalse(prefs.analytics.defaultValue())
    }

    @Test
    fun `nothing is set on a fresh install`() {
        val prefs = PrivacyPreferences(store())
        assertFalse(prefs.crashlytics.isSet())
        assertFalse(prefs.analytics.isSet())
    }

    @Test
    fun `an explicitly disabled value stays disabled`() {
        val storage = FakeSharedPreferences()
        PrivacyPreferences(store(storage)).crashlytics.set(false)
        PrivacyPreferences(store(storage)).analytics.set(false)

        // 重新构造 Preference 对象（等价于进程重启后重新读盘）
        val reopened = PrivacyPreferences(store(storage))
        assertFalse(reopened.crashlytics.get())
        assertFalse(reopened.analytics.get())
        assertTrue(reopened.crashlytics.isSet())
        assertTrue(reopened.analytics.isSet())
    }

    @Test
    fun `an explicitly enabled value survives the default change`() {
        // 关键回归：旧用户（或新用户主动打开）写过的 true 不能因为改默认值被抹掉。
        val storage = FakeSharedPreferences()
        PrivacyPreferences(store(storage)).crashlytics.set(true)
        PrivacyPreferences(store(storage)).analytics.set(true)

        val reopened = PrivacyPreferences(store(storage))
        assertTrue(reopened.crashlytics.get())
        assertTrue(reopened.analytics.get())
    }

    @Test
    fun `a value persisted under the old opt-out default is still read back unchanged`() {
        // 模拟"旧版本已经把 true 写进 SharedPreferences"：升级后必须原样读出 true。
        val storage = FakeSharedPreferences()
        storage.seed("crashlytics", true)
        storage.seed("analytics", true)

        val prefs = PrivacyPreferences(store(storage))
        assertTrue(prefs.crashlytics.get())
        assertTrue(prefs.analytics.get())
    }

    @Test
    fun `the two switches are independent`() {
        val storage = FakeSharedPreferences()
        PrivacyPreferences(store(storage)).crashlytics.set(true)

        val reopened = PrivacyPreferences(store(storage))
        assertTrue(reopened.crashlytics.get())
        assertFalse(reopened.analytics.get())
    }

    @Test
    fun `keys are unchanged so existing persisted values are still found`() {
        // 改默认值不能顺手改键名，否则所有旧用户的显式选择都会失联。
        val prefs = PrivacyPreferences(store())
        assertEquals("crashlytics", prefs.crashlytics.key())
        assertEquals("analytics", prefs.analytics.key())
    }

    @Test
    fun `deleting an explicit value falls back to the opt-in default`() {
        val storage = FakeSharedPreferences()
        val prefs = PrivacyPreferences(store(storage))
        prefs.analytics.set(true)
        prefs.analytics.delete()

        assertFalse(PrivacyPreferences(store(storage)).analytics.get())
        assertFalse(PrivacyPreferences(store(storage)).analytics.isSet())
    }

    @Test
    fun `both preferences are write-then-read stable`() {
        val storage = FakeSharedPreferences()
        val prefs = PrivacyPreferences(store(storage))
        prefs.crashlytics.set(true)
        prefs.crashlytics.set(false)
        prefs.crashlytics.set(true)
        assertTrue(PrivacyPreferences(store(storage)).crashlytics.get())
    }

    // ---------------------------------------------------------------------
    // 测试替身：只实现偏好层真正用到的 SharedPreferences 契约
    // ---------------------------------------------------------------------

    private fun store(storage: SharedPreferences = FakeSharedPreferences()): PreferenceStore = FakeStore(storage)

    private class FakeStore(private val storage: SharedPreferences) : PreferenceStore {
        override fun getString(key: String, defaultValue: String): Preference<String> =
            AndroidPreference.StringPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun getLong(key: String, defaultValue: Long): Preference<Long> =
            AndroidPreference.LongPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun getInt(key: String, defaultValue: Int): Preference<Int> =
            AndroidPreference.IntPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
            AndroidPreference.FloatPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
            AndroidPreference.BooleanPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            AndroidPreference.StringSetPrimitive(storage, emptyFlow(), key, defaultValue)

        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = error("not used")

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = error("not used")

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = error("not used")

        override fun getAll(): Map<String, *> = storage.all.orEmpty()
    }

    /**
     * 忠实实现 `SharedPreferences` 的存储契约：
     * `getXxx(key, default)` 在键不存在时返回 default，存在时返回已存值。
     * 这正是"改默认值不覆盖显式值"的依据所在。
     */
    private class FakeSharedPreferences : SharedPreferences {
        private val values = TreeMap<String, Any?>()

        fun seed(key: String, value: Any?) {
            values[key] = value
        }

        override fun getAll(): Map<String, *> = HashMap(values)

        override fun getString(key: String, defValue: String?): String? =
            if (values.containsKey(key)) values[key] as? String else defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            if (values.containsKey(key)) values[key] as? Set<String> else defValues

        override fun getInt(key: String, defValue: Int): Int =
            if (values.containsKey(key)) values[key] as? Int ?: defValue else defValue

        override fun getLong(key: String, defValue: Long): Long =
            if (values.containsKey(key)) values[key] as? Long ?: defValue else defValue

        override fun getFloat(key: String, defValue: Float): Float =
            if (values.containsKey(key)) values[key] as? Float ?: defValue else defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            if (values.containsKey(key)) values[key] as? Boolean ?: defValue else defValue

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(values)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private class FakeEditor(private val values: MutableMap<String, Any?>) : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { pending[key] = values }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply {
            removals += key
            pending -= key
        }

        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

        override fun commit(): Boolean {
            flush()
            return true
        }

        override fun apply() {
            flush()
        }

        private fun flush() {
            if (clearAll) values.clear()
            values.keys -= removals
            values.putAll(pending)
            pending.clear()
            removals.clear()
            clearAll = false
        }
    }
}
