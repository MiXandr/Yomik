package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.ui.novels.reader.NovelAutoPage
import eu.kanade.tachiyomi.ui.novels.reader.NovelAutoScroll
import eu.kanade.tachiyomi.ui.novels.reader.labelRes
import tachiyomi.domain.novel.service.NovelReaderPreferences
import tachiyomi.domain.novel.service.NovelReaderTheme
import tachiyomi.domain.novel.service.NovelTextAlign
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import tachiyomi.domain.novel.service.NovelTypography
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat

/**
 * 小说阅读设置：UI / 布局 / 交互完全沿用漫画阅读设置（SearchableSettings + Preference 组件），
 * 直接绑定 NovelReaderPreferences —— 与小说阅读器读取的是同一份偏好，改动即时生效并持久化。
 */
object SettingsNovelReaderScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_novel_reader

    @Composable
    override fun getPreferences(): List<Preference> {
        val novelReaderPref = remember { Injekt.get<NovelReaderPreferences>() }

        return listOf(
            getDisplayGroup(novelReaderPref),
            getTypographyGroup(novelReaderPref),
            getReadingAidsGroup(novelReaderPref),
            getAutomationGroup(novelReaderPref),
        )
    }

    @Composable
    private fun getDisplayGroup(preferences: NovelReaderPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = preferences.theme,
                    entries = NovelReaderTheme.entries.associateWith { stringResource(it.labelRes()) },
                    title = stringResource(MR.strings.novel_theme),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.tapPageTurn,
                    title = stringResource(MR.strings.novel_tap_page_turn),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.keepScreenOn,
                    title = stringResource(MR.strings.novel_keep_screen_on),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.fullscreen,
                    title = stringResource(MR.strings.novel_fullscreen),
                ),
            ),
        )
    }

    @Composable
    private fun getTypographyGroup(preferences: NovelReaderPreferences): Preference.PreferenceGroup {
        val lineHeight by preferences.lineHeight.collectAsState()
        val paragraphSpacing by preferences.paragraphSpacing.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_novel_typography),
            preferenceItems = listOf(
                Preference.PreferenceItem.SliderPreference(
                    value = preferences.fontSize.collectAsState().value,
                    valueRange = 12..32,
                    title = stringResource(MR.strings.novel_font_size_title),
                    onValueChanged = { preferences.fontSize.set(it) },
                ),
                // 行距 / 段距与阅读器内联设置面板共用同一刻度（NovelTypography）：
                // 大整数标度、基准居中，避免两个入口显示不同步。
                Preference.PreferenceItem.SliderPreference(
                    value = lineHeight,
                    valueRange = NovelTypography.STORED_MIN..NovelTypography.STORED_MAX,
                    title = stringResource(MR.strings.novel_line_height_title),
                    valueString = logicalLabel(lineHeight),
                    onValueChanged = { preferences.lineHeight.set(NovelTypography.clampStored(it)) },
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = paragraphSpacing,
                    // 段距与行距现在上限相同（都是 4.0），这里保留单独常量便于将来独立调整
                    valueRange = NovelTypography.STORED_MIN..NovelTypography.PARA_STORED_MAX,
                    title = stringResource(MR.strings.novel_paragraph_spacing_title),
                    valueString = paraLabel(paragraphSpacing),
                    onValueChanged = {
                        preferences.paragraphSpacing.set(NovelTypography.clampParaStored(it))
                    },
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = preferences.horizontalPadding.collectAsState().value,
                    valueRange = 0..64,
                    title = stringResource(MR.strings.novel_horizontal_padding_title),
                    onValueChanged = { preferences.horizontalPadding.set(it) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = preferences.fontFamily,
                    entries = mapOf(
                        "" to stringResource(MR.strings.novel_font_family_default),
                        "serif" to stringResource(MR.strings.novel_font_family_serif),
                        "monospace" to stringResource(MR.strings.novel_font_family_monospace),
                        "sans-serif" to stringResource(MR.strings.novel_font_family_sans),
                    ),
                    title = stringResource(MR.strings.novel_font_family),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = preferences.textAlign,
                    entries = NovelTextAlign.entries.associateWith { stringResource(it.labelRes()) },
                    title = stringResource(MR.strings.novel_text_align),
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = preferences.firstLineIndent.collectAsState().value,
                    valueRange = 0..4,
                    title = stringResource(MR.strings.novel_first_line_indent_title),
                    onValueChanged = { preferences.firstLineIndent.set(it) },
                ),
            ),
        )
    }

    @Composable
    private fun getAutomationGroup(preferences: NovelReaderPreferences): Preference.PreferenceGroup {
        val autoPage by preferences.autoPage.collectAsState()
        val autoScroll by preferences.autoScroll.collectAsState()
        val autoPageIntervalMs by preferences.autoPageIntervalMs.collectAsState()
        val autoScrollSpeed by preferences.autoScrollSpeed.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_novel_automation),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.autoPage,
                    title = stringResource(MR.strings.novel_auto_page),
                ),
                // 自动翻页间隔：范围从 3–20 秒扩大到 **1–120 秒**，与阅读器内联面板**同一组常量**
                // （`NovelAutoPage`）。两处若各写字面量，就会出现"阅读器能调到 120 秒、
                // 设置页又被夹回 20 秒"的分歧 —— 那是本轮之前就存在的隐患。
                //
                // 界面单位是秒、步进 1 秒；存储单位仍是毫秒（`seconds * 1000`），
                // 与 `NovelPagedView.startAutoPage(intervalMs)` 的入参严格 1:1。
                Preference.PreferenceItem.SliderPreference(
                    value = NovelAutoPage.secondsOf(autoPageIntervalMs),
                    valueRange = NovelAutoPage.MIN_SECONDS..NovelAutoPage.MAX_SECONDS,
                    title = stringResource(MR.strings.novel_auto_page_interval_title),
                    valueString = stringResource(
                        MR.strings.novel_auto_page_interval_seconds,
                        NovelAutoPage.secondsOf(autoPageIntervalMs),
                    ),
                    enabled = autoPage,
                    onValueChanged = { preferences.autoPageIntervalMs.set(NovelAutoPage.millisOf(it)) },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.autoScroll,
                    title = stringResource(MR.strings.novel_auto_scroll),
                ),
                // 自动滚动速度：1.0–10.0 档（步进 0.1，共 91 档），与阅读器内联面板**同一刻度**。
                //
                // 存储值是「档位 × 10」的整数（10..100），实际像素速度由
                // `NovelAutoScroll.pixelsPerFrame()` 换算。这里显示的是档位本身，
                // 而不是像素数 —— 像素数对用户没有意义，且不同屏幕密度下不可比。
                Preference.PreferenceItem.SliderPreference(
                    value = autoScrollSpeed,
                    valueRange = NovelAutoScroll.SLIDER_MIN.toInt()..NovelAutoScroll.SLIDER_MAX.toInt(),
                    title = stringResource(MR.strings.novel_auto_scroll_speed_title),
                    valueString = NovelAutoScroll.levelLabel(autoScrollSpeed),
                    enabled = autoScroll,
                    onValueChanged = { preferences.autoScrollSpeed.set(it) },
                ),
            ),
        )
    }

    @Composable
    private fun getReadingAidsGroup(preferences: NovelReaderPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_novel_reading_aids),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = preferences.underlineStyle,
                    entries = NovelUnderlineStyle.optionsFor(preferences.underlineStyle.get())
                        .associateWith { stringResource(it.labelRes()) },
                    title = stringResource(MR.strings.novel_underline_style),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = preferences.pinyinAnnotation,
                    title = stringResource(MR.strings.novel_pinyin_annotation),
                ),
            ),
        )
    }
}

@Composable
private fun NovelReaderTheme.labelRes() = when (this) {
    NovelReaderTheme.SYSTEM -> MR.strings.novel_theme_system
    NovelReaderTheme.WHITE -> MR.strings.novel_theme_white
    NovelReaderTheme.DARK -> MR.strings.novel_theme_dark
    NovelReaderTheme.SEPIA -> MR.strings.novel_theme_sepia
    NovelReaderTheme.AMOLED -> MR.strings.novel_theme_amoled
    NovelReaderTheme.TEXTURE -> MR.strings.novel_theme_texture
}

@Composable
private fun NovelTextAlign.labelRes() = when (this) {
    NovelTextAlign.LEFT -> MR.strings.novel_text_align_left
    NovelTextAlign.JUSTIFY -> MR.strings.novel_text_align_justify
    NovelTextAlign.CENTER -> MR.strings.novel_text_align_center
}

/**
 * 逻辑刻度标签：存储值（×10 整数）→ 用户看到的 `-1.2` / `0.0` / `1.0`。
 *
 * 显示与存储只差一个固定的 ×10，没有别的换算；两端与基准都由 [NovelTypography] 定义，
 * 二次校准改常量即可，不需要动这里。
 */
private fun logicalLabel(stored: Int): String =
    String.format(java.util.Locale.US, "%.1f", NovelTypography.logicalOf(stored))

/** 段距标签用段距自己的范围（1.0..4.0），否则 3.5 会被行距的 10..30 夹成 3.0。 */
private fun paraLabel(stored: Int): String =
    String.format(java.util.Locale.US, "%.1f", NovelTypography.logicalOfParagraph(stored))
