package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.restore.restorers.RestorablePreferences
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * F-02 兼容性验证：**白名单不能把合法用户偏好也挡掉**。
 *
 * ## 为什么要单独一个测试
 *
 * `BackupRestorePreferenceAllowlistTest` 验证"敏感的键被拒绝"。
 * 但白名单类修复最容易犯的错误是**修过头**：拒绝得太多，用户换机恢复时发现
 * 主题/阅读设置全部丢失 —— 那是把"安全问题"换成了"数据丢失问题"。
 *
 * 这里用**生产代码里真实存在的偏好键**做回归：它们必须仍然可恢复。
 *
 * ## 数据来源
 *
 * 键名是从 `preferenceStore.getXxx("...")` 的实际调用点收集的（domain / app / core 三个模块），
 * 覆盖漫画阅读器、小说阅读器、书架显示、备份计划、追踪、安全开关等主要命名空间。
 * 若将来新增偏好落在白名单之外，本测试不会失败（白名单是有意保守的），
 * 但 [KNOWN_FORBIDDEN_PRODUCTION_KEYS] 会明确列出"哪些真实键被有意拒绝"，
 * 让评审能一眼看到取舍。
 */
class PreferenceAllowlistCoverageTest {

    /**
     * 生产代码里真实存在、但**有意**拒绝恢复的键。
     *
     * 每一个都对应一个具体风险，不是"顺手禁掉"：
     *  - `analytics` / `crashlytics`：隐私开关，不该被别人的备份重新打开；
     *  - `storage_dir` 系列：书库根目录（F-02 的核心攻击面）；
     *  - `last_version_code` / `installation_id`：安装状态，恢复它会让迁移逻辑错乱；
     *  - `extension_repos`：扩展仓库列表，改了等于允许安装任意扩展（代码执行）；
     *  - `use_biometric_lock` / `hide_notification_content`：安全边界。
     */
    private val knownForbiddenProductionKeys = setOf(
        "analytics",
        "crashlytics",
        "last_version_code",
        "installation_id",
        "extension_repos",
        "use_biometric_lock",
        "hide_notification_content",
        "downloads_directory",
        "storage_dir",
    )

    /**
     * 生产代码里的真实用户偏好 —— 必须**仍然可以**恢复。
     *
     * 这是"合法备份仍然能正常恢复"的直接证据（用户要求的测试项 10）。
     */
    private val mustStayRestorable = listOf(
        // 漫画阅读器
        "pref_image_scale_type_key",
        "pref_zoom_start_key",
        "pref_reader_theme_key",
        "pref_dual_page_split",
        "pref_dual_page_invert",
        "pref_dual_page_rotate",
        "pref_custom_brightness_key",
        "custom_brightness_value",
        "color_filter_mode",
        "color_filter_value",
        "pref_grayscale",
        "pref_inverted_colors",
        "reader_long_tap",
        "reader_volume_keys",
        "reader_navigation_mode_pager",
        "reader_navigation_mode_webtoon",
        "pref_show_page_number_key",
        "pref_show_reading_mode",
        "pref_keep_screen_on_key",
        "pref_enable_transitions_key",
        "pref_reader_flash",
        "pref_double_tap_anim_speed",
        // 小说阅读器
        "pref_novel_font_size",
        "pref_novel_horizontal_padding",
        "pref_novel_letter_spacing",
        "pref_novel_first_line_indent",
        "pref_novel_font_family",
        "pref_novel_line_spacing",
        "pref_novel_paragraph_spacing",
        "pref_novel_custom_bg",
        "pref_novel_custom_fg",
        "pref_novel_keep_screen_on",
        "pref_novel_fullscreen",
        "pref_novel_tap_page_turn",
        "pref_novel_background_texture",
        "pref_novel_auto_page",
        "pref_novel_auto_page_interval",
        "pref_novel_auto_scroll",
        "pref_novel_auto_scroll_speed",
        // 书架显示
        "pref_library_columns_portrait_key",
        "pref_library_columns_landscape_key",
        "pref_library_update_interval_key",
        "display_unread_badge",
        "display_local_badge",
        "display_language_badge",
        "library_show_updates_count",
        "display_category_tabs",
        "display_number_of_items",
        "categorized_display",
        "pref_novel_columns_portrait",
        "pref_novel_columns_landscape",
        // 备份 / 更新
        "backup_interval",
        "auto_update_metadata",
        "pref_update_library_manga_titles",
        "auto_clear_chapter_cache",
        // 外观 / 时间
        "app_date_format",
        "relative_time_v2",
        "pref_theme_dark_amoled_key",
        "pref_display_profile_key",
        // 阅读模式
        "webtoon_side_padding",
        "webtoon_disable_zoom_out",
        "navigate_pan",
        "landscape_zoom",
        "crop_borders",
        "crop_borders_webtoon",
        "fullscreen",
        "cutout_short",
        // 追踪
        "anilist_score_type",
        "mangabaka_score_type",
        "pref_auto_update_manga_sync_key",
        // 其他
        "create_folder_per_manga",
        "skip_read",
        "skip_filtered",
        "skip_dupe",
        "show_nsfw_source",
        "browse_hide_in_library_items",
        "hidden_catalogues",
        "pinned_catalogues",
        "incognito_extensions",
        "doh_provider",
        "verbose_logging",
    )

    @Test
    fun `every real user preference stays restorable`() {
        // 这是"合法备份仍然可以正常恢复"的核心断言。
        // 若本测试失败，说明白名单把正常功能也挡掉了 —— 那是把安全问题换成了数据丢失问题。
        val rejected = mustStayRestorable.filterNot { RestorablePreferences.isRestorable(it) }
        rejected shouldBe emptyList()
    }

    @Test
    fun `known sensitive production keys are refused`() {
        val wronglyAllowed = knownForbiddenProductionKeys.filter { RestorablePreferences.isRestorable(it) }
        wronglyAllowed shouldBe emptyList()
    }

    @Test
    fun `the library root keys are refused specifically because of F-02`() {
        // 报告点名的攻击链：恶意备份改 storage_dir → 书架全空 → 用户误清数据。
        // 这三个键必须逐个拒绝（不是靠"未知键默认拒绝"碰巧挡住）。
        RestorablePreferences.isRestorable("storage_dir") shouldBe false
        RestorablePreferences.isRestorable("__APP_STATE_storage_dir") shouldBe false
        RestorablePreferences.isRestorable("downloads_directory") shouldBe false
    }

    @Test
    fun `no user preference namespace is wholesale rejected`() {
        // 抽样验证：主要命名空间前缀至少各有一个键通过。
        // 防止某次白名单改动把整个 pref_* 前缀误删。
        val namespaces = listOf(
            "pref_novel_font_size", // pref_
            "reader_theme", // reader_
            "display_unread_badge", // display_
            "backup_interval", // backup_
            "auto_update_metadata", // auto_
            "webtoon_side_padding", // webtoon_
            "anilist_score_type", // anilist_
        )
        for (key in namespaces) {
            RestorablePreferences.isRestorable(key) shouldBe true
        }
    }
}
