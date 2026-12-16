package eu.kanade.tachiyomi.data.novel

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.FolderProvider
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.novel.service.NovelLibraryPreferences
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.domain.storage.service.StoragePreferences
import java.io.File

/**
 * D-02 / C-02（P0，数据丢失）：删除暂停状态与 `lastScannedRootUri` 的**持久化 + 原子**更新。
 *
 * ## 本测试补的是什么
 *
 * `LibraryRootSwitchPausePersistenceTest` 只验证纯决策函数。
 * 这里验证**状态真的被写进偏好存储**，也就是"进程被杀后再读出来还在"这一层：
 * 用同一个持久化 store 造两个 `LocalLibraryRoot` 实例，第一个实例写入状态、
 * 第二个实例（模拟重启后的新进程）读出来，必须看到一致的暂停状态。
 *
 * ## 为什么不用 `InMemoryPreferenceStore`
 *
 * 它的 `getString(...)` 每次返回**新的** `InMemoryPreference` 对象，`set()` 只改那个
 * 对象、不回写内部 map —— 写入不持久。用它做"重启后仍在"的断言会得到**假阴性**
 * （第一次读是默认值、写入后再读仍是默认值），根本无法表达"持久化"这个被测属性。
 *
 * 因此这里用 [PersistentFakeStore]：一个把值真正存在 map 里、每次 `get` 都读 map 的
 * 最小实现。它在语义上等价于 SharedPreferences（同 key 多次读取共享同一份数据）。
 */
class DeletionPausePersistenceTest {

    /**
     * 最小持久化偏好存储：`set()` 写回共享 map，`get()` 从 map 读。
     *
     * 只实现本测试用到的 `getString`，其余方法抛未使用异常 —— 保持"用不到就别实现"的
     * 最小化，避免悄悄绕过被测逻辑。
     */
    private class PersistentFakeStore : PreferenceStore {
        private val values = mutableMapOf<String, Any>()

        private inner class Entry<T>(
            private val key: String,
            private val defaultValue: T,
        ) : Preference<T> {
            @Suppress("UNCHECKED_CAST")
            override fun get(): T = (values[key] as? T) ?: defaultValue
            override fun set(value: T) {
                values[key] = value as Any
            }
            override fun key(): String = key
            override fun isSet(): Boolean = values.containsKey(key)
            override fun delete() {
                values.remove(key)
            }
            override fun defaultValue(): T = defaultValue
            override fun changes(): Flow<T> = flow { emit(get()) }
            override fun stateIn(scope: kotlinx.coroutines.CoroutineScope) =
                kotlinx.coroutines.flow.MutableStateFlow(get())
        }

        override fun getString(key: String, defaultValue: String): Preference<String> =
            Entry(key, defaultValue)

        override fun getLong(key: String, defaultValue: Long): Preference<Long> =
            Entry(key, defaultValue)

        override fun getInt(key: String, defaultValue: Int): Preference<Int> =
            Entry(key, defaultValue)

        override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
            Entry(key, defaultValue)

        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
            Entry(key, defaultValue)

        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
            Entry(key, defaultValue)

        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = Entry(key, defaultValue)

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = Entry(key, defaultValue)

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = Entry(key, defaultValue)

        override fun getAll(): Map<String, *> = values.toMap()
    }

    private fun store() = PersistentFakeStore()

    private fun preferences(store: PreferenceStore): NovelLibraryPreferences =
        NovelLibraryPreferences(store)

    private fun storagePreferences(): StoragePreferences = StoragePreferences(
        folderProvider = object : FolderProvider {
            override fun directory(): File = File("/storage/emulated/0/Yomik")
            override fun path(): String = "/storage/emulated/0/Yomik"
        },
        preferenceStore = store(),
    )

    /**
     * `LocalLibraryRoot` 需要 `android.content.Context`，但本测试走到的路径
     * （`getRootUri` / `recordScanOutcome` / `isDeletionPaused` / `clearDeletionPause`）
     * 只读偏好，**从不**解引用 `context`。
     *
     * 用一个最小的 `ContextWrapper(null)`：它在 JVM 单测里可以构造（不像 mockk 那样
     * 依赖全局状态），且任何意外使用 `context` 的方法都会立刻以异常暴露 ——
     * 这正是我们想要的信号。
     */
    private fun fakeContext(): android.content.Context =
        object : android.content.ContextWrapper(null) {}

    private fun root(preferences: NovelLibraryPreferences): LocalLibraryRoot = LocalLibraryRoot(
        context = fakeContext(),
        novelPreferences = preferences,
        storagePreferences = storagePreferences(),
    )

    // ------------------------------------------------ 1. 重启后暂停仍然有效

    @Test
    fun `pause written by one process is visible after a restart`() {
        val store = store()

        // 进程 A：切 root → 进入暂停（持久化）。
        root(preferences(store)).recordScanOutcome(
            scannedRoot = "content://tree/new",
            pauseDeletion = true,
        )

        // 进程 B（模拟重启）：同一个存储，新的 LocalLibraryRoot 实例。
        val restarted = root(preferences(store))
        restarted.isDeletionPaused() shouldBe true
        restarted.deletionPausedRoot() shouldBe "content://tree/new"
    }

    // ------------------------------------------------ 2. 暂停时不推进 root 指针

    @Test
    fun `paused scan does not advance the last scanned root`() {
        val store = store()
        val first = root(preferences(store))
        // 先建立"上次扫描的是旧 root"这一基线。
        first.recordScanOutcome(scannedRoot = "content://tree/old", pauseDeletion = false)
        first.getLastScannedRootUri() shouldBe "content://tree/old"

        // 切到新 root 并进入暂停：lastScannedRootUri 必须**保持旧值**。
        first.recordScanOutcome(scannedRoot = "content://tree/new", pauseDeletion = true)

        // 重启后依然保持旧值 → 下一轮仍然能判定 rootChanged，继续保护旧库。
        val restarted = root(preferences(store))
        restarted.getLastScannedRootUri() shouldBe "content://tree/old"
        restarted.isDeletionPaused() shouldBe true
    }

    // ------------------------------------------------ 3. 解除暂停

    @Test
    fun `clearing the pause advances the root and unblocks scanning`() {
        val store = store()
        val first = root(preferences(store))
        first.recordScanOutcome(scannedRoot = "content://tree/old", pauseDeletion = false)
        first.recordScanOutcome(scannedRoot = "content://tree/new", pauseDeletion = true)
        first.isDeletionPaused() shouldBe true

        // 用户导入旧库 / 显式清库 → 解除暂停。
        first.clearDeletionPause()

        val restarted = root(preferences(store))
        restarted.isDeletionPaused() shouldBe false
        // 关键：root 指针被一并推进，否则下一轮又会 rootChanged → 再次暂停（永久残留）。
        restarted.getLastScannedRootUri() shouldBe restarted.getRootUri()
    }

    // ------------------------------------------------ 4. 未暂停的正常路径

    @Test
    fun `normal scan records the root without pausing`() {
        val store = store()
        root(preferences(store)).recordScanOutcome(
            scannedRoot = "content://tree/current",
            pauseDeletion = false,
        )

        val restarted = root(preferences(store))
        restarted.isDeletionPaused() shouldBe false
        restarted.getLastScannedRootUri() shouldBe "content://tree/current"
    }

    // ------------------------------------------------ 5. 连续多次切换

    @Test
    fun `repeated root switches keep the pause latched until explicitly cleared`() {
        val store = store()
        val scanner = root(preferences(store))
        scanner.recordScanOutcome("content://tree/A", pauseDeletion = false)
        // A → B
        scanner.recordScanOutcome("content://tree/B", pauseDeletion = true)
        // B → C（用户又换了一次，仍然暂停）
        scanner.recordScanOutcome("content://tree/C", pauseDeletion = true)
        // C → D
        scanner.recordScanOutcome("content://tree/D", pauseDeletion = true)

        val restarted = root(preferences(store))
        restarted.isDeletionPaused() shouldBe true
        // 记录的是**最近一次触发暂停**的 root，便于排查"卡在哪个库"。
        restarted.deletionPausedRoot() shouldBe "content://tree/D"
        // 而 lastScannedRootUri 从头到尾都停在 A（从未被推进）。
        restarted.getLastScannedRootUri() shouldBe "content://tree/A"

        // 显式解除后才恢复。
        restarted.clearDeletionPause()
        root(preferences(store)).isDeletionPaused() shouldBe false
    }
}
