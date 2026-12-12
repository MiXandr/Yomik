package tachiyomi.domain.release.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 应用更新相关偏好。
 *
 * 目前只有一个：**被用户跳过的版本号**。
 *
 * ## 为什么用 app-state 前缀
 *
 * 这是纯粹的本地交互状态（"我这次不想升到 0.1.0"），不是需要跨设备迁移的配置，
 * 也不应该出现在备份里。`Preference.appStateKey(...)` 的键在
 * `PreferenceBackupCreator` 里被显式排除，语义正好对应。
 *
 * 存的是**版本号字符串本身**（例如 `v0.1.0`）而不是布尔：
 * 这样"跳过 0.1.0"不会连带压掉将来出现的 0.2.0。
 */
class AppUpdatePreferences(
    private val preferenceStore: PreferenceStore,
) {

    val skippedVersion: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("app_update_skipped_version"),
        "",
    )

    /** 被跳过的版本号；没有跳过任何版本时为 `null`。 */
    fun getSkippedVersion(): String? = skippedVersion.get().ifBlank { null }

    fun skipVersion(version: String) {
        if (version.isBlank()) return
        skippedVersion.set(version)
    }

    fun clearSkippedVersion() {
        skippedVersion.delete()
    }
}
