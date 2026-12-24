package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.restore.restorers.RestorablePreferences
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * F-02（安全）：**恶意 `.tachibk` 不得再修改敏感偏好**。
 *
 * ## 缺陷回顾
 *
 * 恢复侧没有任何白名单，`PreferenceRestorer` 会写入备份里出现的任意偏好。
 * 关键闸门 `if (prefs[key] is String?)` 对**不存在的键**恒为真（`null is String?` == true），
 * 所以"只写已存在的键"这层从未生效。
 *
 * 攻击路径：用户从浏览器/聊天软件点开一个 `.tachibk` 深链 → 默认恢复选项已勾选"应用设置"
 * → 备份里的 `__APP_STATE_storage_dir` 被写入 → 书库根被改到空目录 → 书架全空
 * → 用户误判数据丢失并清空应用数据 → **真实数据永久丢失**。
 *
 * ## 本测试锁定的契约
 *
 * 1. `__APP_STATE_*`（内部状态，含 storage_dir / 库根）**一律拒绝**；
 * 2. `__PRIVATE_*`（token 等凭据）**一律拒绝**；
 * 3. 明确的安全相关键（锁屏、扩展仓库、隐藏空间、安装状态）**拒绝**；
 * 4. 合法用户偏好（主题、阅读器、书架显示）**仍然可以恢复**（不能修过头）；
 * 5. 未知键**拒绝**（安全默认值：白名单之外一律不写）；
 * 6. 类型闸门正确区分"键不存在"与"类型不符"。
 */
class BackupRestorePreferenceAllowlistTest {

    // ------------------------------------------------ 1. 内部状态键（最危险）

    @Test
    fun `app state storage dir is never restorable`() {
        // 缺陷报告点名的键：改它 = 书架立刻全空。
        RestorablePreferences.isRestorable("__APP_STATE_storage_dir") shouldBe false
        RestorablePreferences.isForbidden("__APP_STATE_storage_dir") shouldBe true
    }

    @Test
    fun `app state library roots are never restorable`() {
        RestorablePreferences.isRestorable("__APP_STATE_novel_library_root") shouldBe false
        RestorablePreferences.isRestorable("__APP_STATE_novel_library_last_scanned_root") shouldBe false
        RestorablePreferences.isRestorable("__APP_STATE_novel_library_legacy_root") shouldBe false
    }

    @Test
    fun `any app state key at all is refused`() {
        // 前缀规则，不是逐键枚举：将来新增的内部状态键默认也被挡住。
        for (key in listOf(
            "__APP_STATE_last_used_category",
            "__APP_STATE_installation_id",
            "__APP_STATE_something_added_later",
            "__APP_STATE_",
        )) {
            RestorablePreferences.isForbidden(key) shouldBe true
            RestorablePreferences.isRestorable(key) shouldBe false
        }
    }

    // ------------------------------------------------ 2. 私有凭据

    @Test
    fun `private credential keys are never restorable`() {
        RestorablePreferences.isRestorable("__PRIVATE_track_token_1") shouldBe false
        RestorablePreferences.isRestorable("__PRIVATE_anything") shouldBe false
        RestorablePreferences.isForbidden("__PRIVATE_track_token_1") shouldBe true
    }

    // ------------------------------------------------ 3. 安全边界

    @Test
    fun `security related keys are refused even when the prefix looks harmless`() {
        // extension_repos 不在 pref_ 前缀下，但改它等于允许安装任意扩展（代码执行）。
        RestorablePreferences.isRestorable("extension_repos") shouldBe false
        RestorablePreferences.isForbidden("extension_repos") shouldBe true

        RestorablePreferences.isRestorable("use_biometric_lock") shouldBe false
        RestorablePreferences.isRestorable("hide_notification_content") shouldBe false
        RestorablePreferences.isRestorable("trusted_extensions") shouldBe false
        RestorablePreferences.isRestorable("incognito_mode") shouldBe false
    }

    @Test
    fun `installation and version markers are refused`() {
        RestorablePreferences.isRestorable("last_version_code") shouldBe false
        RestorablePreferences.isRestorable("installation_id") shouldBe false
    }

    @Test
    fun `forbidden comparison is case insensitive`() {
        // 备份可能来自命名风格不同的旧版本；大小写不同不能绕过。
        RestorablePreferences.isForbidden("STORAGE_DIR") shouldBe true
        RestorablePreferences.isForbidden("Storage_Dir") shouldBe true
        RestorablePreferences.isRestorable("STORAGE_DIR") shouldBe false
    }

    // ------------------------------------------------ 4. 合法偏好仍可恢复

    @Test
    fun `ordinary user preferences are still restorable`() {
        val legit = listOf(
            "pref_display_profile_key",
            "pref_library_columns_portrait_key",
            "pref_novel_font_size",
            "pref_novel_typography_version_ok", // 前缀合法；精确的版本键在下面单独禁止
            "reader_theme",
            "pref_enable_transitions_key",
            "pref_display_mode_library",
            "library_show_updates_count",
            "backup_interval",
            "webtoon_side_padding",
        )
        for (key in legit) {
            RestorablePreferences.isRestorable(key) shouldBe true
        }
    }

    @Test
    fun `retired online source tracking and extension preferences are refused`() {
        val retired = listOf(
            "anilist_score_type",
            "mangabaka_score_type",
            "show_nsfw_source",
            "browse_hide_in_library_items",
            "hidden_catalogues",
            "pinned_catalogues",
            "incognito_extensions",
            "doh_provider",
            "default_user_agent",
            "pref_filter_library_tracked_1_v2",
            "pref_filter_library_tracked_42_v2",
            "migration_deep_search",
        )
        for (key in retired) {
            RestorablePreferences.isRestorable(key) shouldBe false
        }
    }

    @Test
    fun `listed exact user preferences are restorable`() {
        val legit = listOf(
            "fullscreen",
            "crop_borders",
            "skip_read",
            "reader_navigation_mode_pager",
            "app_date_format",
            "relative_time_v2",
        )
        for (key in legit) {
            RestorablePreferences.isRestorable(key) shouldBe true
        }
    }

    @Test
    fun `the typography version marker is refused but the user font size is allowed`() {
        // 区分"迁移版本标记"（内部状态，改了会让排版迁移重跑）与"用户字号"（合法偏好）。
        RestorablePreferences.isRestorable("pref_novel_typography_version") shouldBe false
        RestorablePreferences.isRestorable("pref_novel_font_size") shouldBe true
    }

    // ------------------------------------------------ 5. 未知键

    @Test
    fun `unknown keys are refused by default`() {
        // 白名单之外一律不写：恢复一个本机/备份里都没人用的键没有任何正当用途。
        RestorablePreferences.isRestorable("totally_unknown_key_name") shouldBe false
        RestorablePreferences.isRestorable("another.arbitrary.key") shouldBe false
        RestorablePreferences.isRestorable("") shouldBe false
        RestorablePreferences.isRestorable("   ") shouldBe false
    }

    // ------------------------------------------------ 6. 类型闸门

    @Test
    fun `type gate allows restoring into a key that does not exist yet`() {
        // 新设备上首次恢复设置：键还不存在 → 必须允许（旧实现恒真，但那是"碰巧"，
        // 现在改成显式规则，语义清晰且不会因重构而丢失）。
        RestorablePreferences.isTypeCompatible(currentValue = null, value = 18) shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = null, value = "dark") shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = null, value = true) shouldBe true
    }

    @Test
    fun `type gate refuses mismatched types`() {
        // 用 String 覆盖本地 Int 会让读取端 ClassCastException（AndroidPreference 会删键）。
        RestorablePreferences.isTypeCompatible(currentValue = 18, value = "dark") shouldBe false
        RestorablePreferences.isTypeCompatible(currentValue = "dark", value = 18) shouldBe false
        RestorablePreferences.isTypeCompatible(currentValue = true, value = 1) shouldBe false
        RestorablePreferences.isTypeCompatible(currentValue = 1.5f, value = 1) shouldBe false
    }

    @Test
    fun `type gate accepts matching types`() {
        RestorablePreferences.isTypeCompatible(currentValue = 18, value = 20) shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = "dark", value = "light") shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = true, value = false) shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = 1.5f, value = 2.5f) shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = 10L, value = 20L) shouldBe true
        RestorablePreferences.isTypeCompatible(currentValue = setOf("a"), value = setOf("b")) shouldBe true
    }

    @Test
    fun `type gate refuses a null incoming value`() {
        // 备份里声明了值却解析成 null：不写（否则会写入默认值，等同清空用户设置）。
        RestorablePreferences.isTypeCompatible(currentValue = 18, value = null) shouldBe false
    }

    // ------------------------------------------------ 7. 报告点名的攻击场景（端到端语义）

    @Test
    fun `a malicious backup cannot hijack the library root`() {
        // 构造一个"恶意备份"里最危险的几个键，逐个走**执行路径上**的真实判定函数。
        val malicious = listOf(
            "__APP_STATE_storage_dir",
            "__APP_STATE_novel_library_root",
            "__APP_STATE_downloads_directory",
        )
        for (key in malicious) {
            RestorablePreferences.isRestorable(key) shouldBe false
        }
    }

    @Test
    fun `a legitimate backup still restores its user settings`() {
        // 反向保护：不能"为了安全"把合法恢复也挡掉。
        val legitimate = listOf(
            "pref_novel_font_size",
            "pref_library_columns_portrait_key",
            "reader_theme",
            "backup_interval",
        )
        for (key in legitimate) {
            RestorablePreferences.isRestorable(key) shouldBe true
        }
    }
}
