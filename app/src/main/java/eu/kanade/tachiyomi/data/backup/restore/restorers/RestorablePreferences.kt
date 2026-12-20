package eu.kanade.tachiyomi.data.backup.restore.restorers

import tachiyomi.core.common.preference.Preference

/**
 * 备份**恢复**侧的偏好白名单（F-02，安全）。
 *
 * ## 缺陷回顾
 *
 * `PreferenceBackupCreator` 在**创建**备份时会过滤掉 `__APP_STATE_*` 这类内部状态键，
 * 但 `PreferenceRestorer` 在**恢复**时没有任何过滤：它逐个 key 写入备份里出现的任何偏好。
 *
 * 于是任意一个 `.tachibk`（可以通过深链从浏览器/聊天软件直接打开）都能：
 *
 *  - 改写 `__APP_STATE_storage_dir` / `__APP_STATE_novel_library_root` —— 书库根目录被劫持，
 *    书架瞬间"全空"（数据其实还在磁盘上），用户很可能误判为数据丢失而清空应用数据；
 *  - 改写 `__PRIVATE_*`（私人服务器凭据等敏感值）；
 *  - 改写隐藏空间/锁屏/安装来源等安全相关配置；
 *  - 注入任意"当前存在"的偏好，覆盖用户的正常设置。
 *
 * 更糟的是原来的类型闸门 `if (prefs[key] is String?)` 对**不存在的键**恒为真
 * （`prefs[key]` 返回 null，`null is String?` == true），所以"只写已存在的键"这层
 * 本就不构成防线。
 *
 * ## 现在的策略：显式白名单 + 强制黑名单（两道，都必须通过）
 *
 * 1. **黑名单**（[isForbidden]）：内部状态键前缀、私有键前缀、以及一组明确敏感的具体键。
 *    这一道与白名单独立存在，因为白名单是"允许什么"，黑名单是"无论如何都禁止什么"，
 *    即便将来白名单被误扩大，敏感键仍然写不进去。
 * 2. **白名单**（[isRestorable]）：只有**工具明确知道是用户偏好**的键才允许恢复。
 *    恢复一个未知键没有任何正当用途（用户在其他设备上都没有这个键），
 *    而风险是"任意键写入"，收益远小于风险。
 *
 * ## 与旧备份的兼容
 *
 * 旧备份里会包含大量合法用户偏好（主题、阅读设置、书架显示……），它们都在
 * [ALLOWED_KEYS]（或 [ALLOWED_PREFIXES]）里，因此继续正常恢复。
 * 旧备份里**可能**也包含内部状态键（旧版创建器没有过滤干净），这些会被拒绝 ——
 * 这是**有意**的行为变化：拒绝内部状态不是兼容性破坏，而是修复本身。
 */
object RestorablePreferences {

    // ---------------------------------------------------------------- 黑名单

    /** 内部状态键前缀：绝不参与恢复。 */
    private const val APP_STATE_PREFIX = "__APP_STATE_"

    /** 私有键前缀（token / 凭据等）：绝不参与恢复。 */
    private const val PRIVATE_PREFIX = "__PRIVATE_"

    /**
     * 明确禁止恢复的具体键。
     *
     * 这些键要么决定数据存放位置（改了等于"数据消失"），要么决定安全边界
     * （锁屏、隐藏空间、扩展信任），要么是安装/版本状态。
     */
    private val FORBIDDEN_KEYS: Set<String> = setOf(
        // 存储位置与书库根目录（最危险：改这里 = 书架全空）
        "storage_dir",
        "novel_library_root",
        "novel_library_legacy_root",
        "novel_library_last_scanned_root",
        "novel_library_deletion_paused_root",
        "downloads_directory",
        // 安全边界
        "use_biometric_lock",
        "lock_app_after",
        "hide_notification_content",
        "incognito_mode",
        // Retired third-party source / extension / tracking settings: old backups must not
        // recreate dead state. They stay blocked even though the allowing prefix still exists.
        "extension_repos",
        "trusted_extensions",
        "show_nsfw_source",
        "browse_hide_in_library_items",
        "hidden_catalogues",
        "pinned_catalogues",
        "incognito_extensions",
        "doh_provider",
        "default_user_agent",
        "auto_update_metadata",
        "pref_update_library_manga_titles",
        // 安装/版本/迁移状态
        "last_version_code",
        "installation_id",
        "pref_novel_typography_version",
        // 崩溃上报标识（隐私）
        "crashlytics",
        "analytics",
    )

    /** Prefixes of preference families that belonged to removed features. */
    private val RETIRED_PREFIXES: List<String> = listOf(
        "pref_filter_library_tracked_",
        "migration_",
    )

    /**
     * 恢复时允许的键前缀。
     *
     * 只放**确定是用户偏好**的命名空间。新增偏好若不在白名单里会被拒绝恢复 ——
     * 这是安全默认值：宁可让新偏好不被旧备份覆盖，也不要放开"任意键写入"。
     */
    private val ALLOWED_PREFIXES: List<String> = listOf(
        "pref_", // 绝大多数界面/阅读器偏好
        "reader_", // 阅读器键（历史命名）
        "library_", // 书架显示
        "display_", // 显示开关
        "novel_", // 小说阅读器
        "backup_", // 备份计划
        "auto_", // 自动行为
        "webtoon_", // 阅读模式
        "lock_app_", // 应用锁时长（锁本身在上面的黑名单里）
    )

    /**
     * 允许恢复的具体键（不受前缀约束的零散用户偏好）。
     */
    private val ALLOWED_KEYS: Set<String> = setOf(
        "theme",
        "app_theme",
        "app_date_format",
        "relative_time_v2",
        "fullscreen",
        "cutout_short",
        "keep_screen_on",
        "crop_borders",
        "crop_borders_webtoon",
        "navigate_pan",
        "landscape_zoom",
        "skip_read",
        "skip_filtered",
        "skip_dupe",
        "categorized_display",
        "create_folder_per_manga",
        "custom_brightness_value",
        "color_filter_value",
        "color_filter_mode",
        "reader_navigation_mode_pager",
        "reader_navigation_mode_webtoon",
        "verbose_logging",
    )

    /**
     * 该键是否**无论如何**都禁止恢复（第一道闸门）。
     *
     * 独立于白名单：即使将来白名单被误扩大，这里命中的键也写不进去。
     */
    fun isForbidden(key: String): Boolean {
        if (key.isBlank()) return true
        if (key.startsWith(APP_STATE_PREFIX)) return true
        if (key.startsWith(PRIVATE_PREFIX)) return true
        if (RETIRED_PREFIXES.any { key.startsWith(it, ignoreCase = true) }) return true
        // 大小写不敏感地比对具体键：备份可能来自大小写不同的旧版本。
        val normalized = key.lowercase()
        return FORBIDDEN_KEYS.any { it.lowercase() == normalized }
    }

    /**
     * 该键是否允许恢复（第二道闸门：显式白名单）。
     *
     * 只有白名单里的键才返回 true；未知键一律拒绝。
     */
    fun isAllowlisted(key: String): Boolean {
        if (key.isBlank()) return false
        if (key in ALLOWED_KEYS) return true
        return ALLOWED_PREFIXES.any { prefix -> key.startsWith(prefix, ignoreCase = true) }
    }

    /**
     * 综合判定：恢复该键是否安全。
     *
     * 两道闸门都必须通过 —— 黑名单优先于白名单（`isForbidden` 先判）。
     */
    fun isRestorable(key: String): Boolean = !isForbidden(key) && isAllowlisted(key)

    /**
     * 恢复侧的类型闸门（替代原来恒真的 `prefs[key] is T?`）。
     *
     * @param currentValue 当前进程里该键的值（不存在时为 null）。
     * @param value 备份里声明的值。
     * @return true = 类型与当前值兼容、可以写入。
     *
     * 规则：
     *  - 当前值不存在 → **允许**（这是"在新设备上恢复设置"的正常路径；
     *    安全性已由 [isRestorable] 保证，不再靠"键是否存在"来判断）；
     *  - 当前值存在 → 类型必须一致（Int→Int、String→String…），
     *    绝不用备份里的 String 覆盖本地的 Int（那会让读取端 ClassCastException 后删键）。
     */
    fun isTypeCompatible(currentValue: Any?, value: Any?): Boolean {
        if (currentValue == null) return true
        if (value == null) return false
        return when (value) {
            is Int -> currentValue is Int
            is Long -> currentValue is Long
            is Float -> currentValue is Float
            is String -> currentValue is String
            is Boolean -> currentValue is Boolean
            is Set<*> -> currentValue is Set<*>
            else -> false
        }
    }

    /**
     * 恢复侧必须跳过的键（供日志与测试引用，避免魔法字符串散落在实现里）。
     */
    val appStatePrefix: String get() = APP_STATE_PREFIX

    val privatePrefix: String get() = PRIVATE_PREFIX

    /** 敏感键的只读视图（测试用）。 */
    val forbiddenKeys: Set<String> get() = FORBIDDEN_KEYS

    /** 允许前缀的只读视图（测试用）。 */
    val allowedPrefixes: List<String> get() = ALLOWED_PREFIXES
}
