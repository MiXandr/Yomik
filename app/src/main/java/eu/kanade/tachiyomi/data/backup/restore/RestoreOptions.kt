package eu.kanade.tachiyomi.data.backup.restore

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

/**
 * 恢复备份时"要恢复哪些内容"的选择。
 *
 * ## F-02：默认不再勾选"应用设置"
 *
 * 旧实现五项全部默认 `true`，包括 [appSettings]（恢复应用偏好）。配合原先恢复侧
 * 无白名单的行为，用户从任意应用/网页点开一个 `.tachibk` 就会在**默认选项**下
 * 写入备份里的全部偏好 —— 包括书库根目录。
 *
 * 现在：
 *  - 恢复侧已有强制白名单（`RestorablePreferences`，见 `PreferenceRestorer`），
 *    敏感键即使被勾选也写不进去；
 *  - 同时把 [appSettings] 的默认值改为 `false`：恢复别人的配置本身就是"破坏性覆盖"，
 *    应当由用户明确勾选，而不是默认发生。
 *
 * 其余选项（书库条目/分类/扩展仓库/书源设置）保持默认勾选：它们恢复的是**内容**，
 * 是用户恢复备份的主要目的，且不涉及应用内部状态与安全边界。
 */
data class RestoreOptions(
    val libraryEntries: Boolean = true,
    val categories: Boolean = true,
    /** F-02：默认**不**覆盖应用设置（需用户显式勾选）。 */
    val appSettings: Boolean = false,
    val extensionStores: Boolean = true,
    val sourceSettings: Boolean = true,
) {

    fun asBooleanArray() = booleanArrayOf(
        libraryEntries,
        categories,
        appSettings,
        extensionStores,
        sourceSettings,
    )

    fun canRestore() = libraryEntries || categories || appSettings || extensionStores || sourceSettings

    companion object {
        val options = listOf(
            Entry(
                label = MR.strings.label_library,
                getter = RestoreOptions::libraryEntries,
                setter = { options, enabled -> options.copy(libraryEntries = enabled) },
            ),
            Entry(
                label = MR.strings.categories,
                getter = RestoreOptions::categories,
                setter = { options, enabled -> options.copy(categories = enabled) },
            ),
            Entry(
                label = MR.strings.app_settings,
                getter = RestoreOptions::appSettings,
                setter = { options, enabled -> options.copy(appSettings = enabled) },
            ),
            Entry(
                label = MR.strings.extensionStores,
                getter = RestoreOptions::extensionStores,
                setter = { options, enabled -> options.copy(extensionStores = enabled) },
            ),
            Entry(
                label = MR.strings.source_settings,
                getter = RestoreOptions::sourceSettings,
                setter = { options, enabled -> options.copy(sourceSettings = enabled) },
            ),
        )

        fun fromBooleanArray(array: BooleanArray) = RestoreOptions(
            libraryEntries = array[0],
            categories = array[1],
            appSettings = array[2],
            extensionStores = array[3],
            sourceSettings = array[4],
        )
    }

    data class Entry(
        val label: StringResource,
        val getter: (RestoreOptions) -> Boolean,
        val setter: (RestoreOptions, Boolean) -> RestoreOptions,
    )
}
