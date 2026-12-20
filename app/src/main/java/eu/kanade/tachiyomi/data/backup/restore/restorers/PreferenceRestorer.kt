package eu.kanade.tachiyomi.data.backup.restore.restorers

import android.content.Context
import android.util.Log
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.library.RetiredLibraryJobs
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.plusAssign
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private const val TAG = "PreferenceRestorer"

class PreferenceRestorer(
    private val context: Context,
    private val getCategories: GetCategories = Injekt.get(),
    private val preferenceStore: PreferenceStore = Injekt.get(),
) {
    suspend fun restoreApp(
        preferences: List<BackupPreference>,
        backupCategories: List<BackupCategory>?,
    ) {
        restorePreferences(
            preferences,
            preferenceStore,
            backupCategories,
        )

        RetiredLibraryJobs.cancel(context)
        // 自动备份已下线（「数据与储存」页的备份分组已按用户要求删除），因此还原偏好后
        // **不再**重新注册备份周期任务。这里显式取消一次：备份文件里可能仍带着
        // `backup_interval > 0`，若只删掉 setupTask 调用，任务会停留在上一次注册的状态。
        BackupCreateJob.cancelAutoBackup(context)
    }

    suspend fun restoreSource(preferences: List<BackupSourcePreferences>) {
        // Third-party source preference stores were removed together with the online sources.
        // Old backups can still contain `backupSourcePreferences`; ignore it instead of
        // recreating dead source state. The progress unit is retained by the caller.
        @Suppress("UNUSED_PARAMETER")
        val retired = preferences
    }

    private suspend fun restorePreferences(
        toRestore: List<BackupPreference>,
        preferenceStore: PreferenceStore,
        backupCategories: List<BackupCategory>? = null,
    ) {
        val allCategories = if (backupCategories != null) getCategories.await() else emptyList()
        val categoriesByName = allCategories.associateBy { it.name }
        val backupCategoriesById = backupCategories?.associateBy { it.id.toString() }.orEmpty()
        val prefs = preferenceStore.getAll()
        toRestore.forEach { (key, value) ->
            // F-02（安全）：**恢复侧**偏好白名单。
            //
            // 创建备份时 `PreferenceBackupCreator` 会过滤 `__APP_STATE_*`，但恢复侧此前
            // 没有任何对称的过滤 —— 任意 `.tachibk`（可通过深链从浏览器打开）都能写入
            // 备份里出现的**任何**偏好，包括：
            //   - `__APP_STATE_storage_dir` / `novel_library_root` → 书库根被劫持，
            //     书架立刻"全空"（数据其实还在磁盘上），用户极易误判为数据丢失而清数据；
            //   - `__PRIVATE_*` → 私人服务器凭据等敏感值被覆盖；
            //   - 扩展仓库列表 / 锁屏 / 隐藏空间等安全边界。
            //
            // 现在两道闸门都必须通过：黑名单（内部状态/私有/明确敏感）与显式白名单
            // （只恢复"确定是用户偏好"的键）。这一层在**执行路径**上，不只靠 UI 隐藏选项。
            if (!RestorablePreferences.isRestorable(key)) {
                Log.w(
                    TAG,
                    "Refusing to restore preference <$key>: not in the restore allowlist",
                )
                return@forEach
            }
            try {
                when (value) {
                    is IntPreferenceValue -> {
                        // 类型闸门：原来用 `prefs[key] is Int?`，对**不存在的键**恒为真
                        // （null is Int? == true），等于没有校验。现在显式区分
                        // "不存在（允许，新设备恢复设置）"与"类型不符（拒绝）"。
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            val newValue = if (key == LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY) {
                                backupCategoriesById[value.value.toString()]
                                    ?.let { categoriesByName[it.name]?.id?.toInt() }
                            } else {
                                value.value
                            }

                            newValue?.let { preferenceStore.getInt(key).set(it) }
                        }
                    }
                    is LongPreferenceValue -> {
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            preferenceStore.getLong(key).set(value.value)
                        }
                    }
                    is FloatPreferenceValue -> {
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            preferenceStore.getFloat(key).set(value.value)
                        }
                    }
                    is StringPreferenceValue -> {
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            preferenceStore.getString(key).set(value.value)
                        }
                    }
                    is BooleanPreferenceValue -> {
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            preferenceStore.getBoolean(key).set(value.value)
                        }
                    }
                    is StringSetPreferenceValue -> {
                        if (RestorablePreferences.isTypeCompatible(prefs[key], value.value)) {
                            val restored = restoreCategoriesPreference(
                                key,
                                value.value,
                                preferenceStore,
                                backupCategoriesById,
                                categoriesByName,
                            )
                            if (!restored) preferenceStore.getStringSet(key).set(value.value)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to restore preference <$key>", e)
            }
        }
    }

    private fun restoreCategoriesPreference(
        key: String,
        value: Set<String>,
        preferenceStore: PreferenceStore,
        backupCategoriesById: Map<String, BackupCategory>,
        categoriesByName: Map<String, Category>,
    ): Boolean {
        val categoryPreferences = LibraryPreferences.categoryPreferenceKeys
        if (key !in categoryPreferences) return false

        val ids = value.mapNotNull {
            backupCategoriesById[it]?.name?.let { name ->
                categoriesByName[name]?.id?.toString()
            }
        }

        if (ids.isNotEmpty()) {
            preferenceStore.getStringSet(key) += ids
        }
        return true
    }
}
