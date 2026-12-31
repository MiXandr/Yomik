package tachiyomi.domain.novel.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum

enum class NovelReaderTheme {
    SYSTEM,
    WHITE,
    DARK,
    SEPIA,
    AMOLED,

    /**
     * 用户自绘的深色编织纹理背景（`drawable-nodpi/novel_theme_texture.jpg`）。
     *
     * 它是**独立的可选主题**，追加在枚举末尾：既有取值（含已持久化的 `pref_novel_theme`
     * 字符串）与默认值 [SYSTEM] 完全不变，无需任何数据迁移。正文用浅色以保证对比度；
     * 背景图的绘制方式见 `NovelThemeBackdrop`（等比铺满 + 居中裁切，不平铺不变形）。
     */
    TEXTURE,
}

/** 段落对齐方式：左对齐 / 两端对齐 / 居中。 */
enum class NovelTextAlign {
    LEFT,
    JUSTIFY,
    CENTER,
}

/**
 * Optional decoration drawn under body glyphs; it never edits or annotates the source text.
 *
 * The names are the stable persistence keys (`pref_novel_underline_style` stores the enum name),
 * so existing saved values keep their meaning:
 *  - [SINGLE] 单实线 (one continuous solid rule)
 *  - [DOUBLE] 双实线 (two continuous solid rules)
 *  - [DASHED] 单虚线 (the original dashed look, now labelled "Single Dashed")
 *  - [DOUBLE_DASHED] 双虚线 (two parallel dashed rules)
 *  - [WAVY] legacy wavy style, kept readable for already-saved preferences
 */
enum class NovelUnderlineStyle {
    NONE,
    SINGLE,
    DOUBLE,
    DASHED,
    DOUBLE_DASHED,
    WAVY,
    ;

    /** Whether this is one of the solid styles drawn as one continuous rule per text line. */
    val isSolid: Boolean
        get() = this == SINGLE || this == DOUBLE

    /** Whether this is one of the dashed styles. */
    val isDashed: Boolean
        get() = this == DASHED || this == DOUBLE_DASHED

    companion object {
        /**
         * Styles offered by the underline pickers: None plus the four underline styles
         * (single solid / double solid / single dashed / double dashed). [WAVY] is legacy and only
         * appended by the UI while it is still the active saved preference, so old data stays
         * visible and can be switched away without silently rewriting it.
         */
        val selectable: List<NovelUnderlineStyle> = listOf(NONE, SINGLE, DOUBLE, DASHED, DOUBLE_DASHED)

        /** Picker options for [current]: the four styles, plus legacy WAVY only while it is active. */
        fun optionsFor(current: NovelUnderlineStyle): List<NovelUnderlineStyle> =
            if (current == WAVY) selectable + WAVY else selectable
    }
}

/**
 * Explicit, mutually exclusive display script for novel text.
 *
 * ORIGINAL is the default and never changes the text. SIMPLIFIED always converts to simplified
 * and TRADITIONAL always converts to traditional, regardless of the source script. This is a
 * display-only choice: the chapter cache and the book file keep their original text.
 */
enum class NovelConversionMode {
    ORIGINAL,
    SIMPLIFIED,
    TRADITIONAL,
}

class NovelReaderPreferences(
    private val preferenceStore: PreferenceStore,
) {

    val fontSize: Preference<Int> = preferenceStore.getInt("pref_novel_font_size", 18)

    /**
     * 行距（**逻辑刻度** -3.0 ~ +3.0，基准 1.0，步进 0.1）。
     *
     * 存储的是 **逻辑值 × 10** 的整数（-30..30，基准 10），所以"显示值 == 存储值 / 10"，
     * 没有任何隐藏换算：用户在面板上看到的 -1.2 / 0.0 / 1.0 就是这里存的东西。
     *
     * 逻辑值 → 实际行高倍数由 [NovelTypography.lineSpacingMultiplierOf] 统一换算，
     * 并且在 `NovelPagedView` 里还会按**运行时字体度量**再夹一次物理安全下限，
     * 因此任何逻辑值都不会把行距压到相邻行互相覆盖。
     *
     * 键名沿用 `pref_novel_line_height`：历史类型是 float（v1/v2）与整数（v3），
     * 由 [migrateTypographyIfNeeded] 一次性迁移到当前逻辑刻度。
     */
    val lineHeight: Preference<Int> = preferenceStore.getInt(
        "pref_novel_line_height",
        NovelTypography.STORED_DEFAULT,
    )

    /**
     * 段落间距（**逻辑刻度** -3.0 ~ +3.0，基准 1.0，步进 0.1；同样存 ×10 的整数）。
     *
     * 只作用于段落与段落之间，与行距完全正交：[NovelTypography.paragraphGapPx] **只接收字号**。
     */
    val paragraphSpacing: Preference<Int> = preferenceStore.getInt(
        "pref_novel_paragraph_spacing_lines",
        NovelTypography.STORED_DEFAULT,
    )

    /**
     * 正文左右内边距（dp，每侧）。
     *
     * 20dp 在 1080px 宽屏上仅占 4.8%/侧，正文过贴屏幕边缘；24dp（约 5.8%/侧）
     * 形成更稳定的阅读版心，同时保持单行约 19～20 个汉字，仍适合长篇连续阅读。
     */
    val horizontalPadding: Preference<Int> = preferenceStore.getInt("pref_novel_horizontal_padding", 24)

    val theme: Preference<NovelReaderTheme> = preferenceStore.getEnum("pref_novel_theme", NovelReaderTheme.SYSTEM)

    val keepScreenOn: Preference<Boolean> = preferenceStore.getBoolean("pref_novel_keep_screen_on", true)

    val fullscreen: Preference<Boolean> = preferenceStore.getBoolean("pref_novel_fullscreen", true)

    /**
     * 段落对齐方式。
     *
     * Defaults to JUSTIFY: the page column already has symmetric padding on both sides, but
     * LEFT leaves a ragged right edge whose shortfall varies from line to line (and looks like
     * a larger right margin, especially with a two-character first-line indent). Full lines are
     * stretched to the same right edge; paragraph-final lines stay naturally short. An explicit
     * saved LEFT/CENTER choice is still respected.
     */
    val textAlign: Preference<NovelTextAlign> = preferenceStore.getEnum("pref_novel_text_align", NovelTextAlign.JUSTIFY)

    /**
     * 段落首行缩进的全角空格数（0 = 不缩进）。
     *
     * 默认 2 个全角空格 = 中文出版与主流阅读器（QQ 阅读/微信读书）的标准首行缩进。
     * 原默认 0 时，中文正文既无缩进、段间距又只有 0.37 行，段落几乎无法分辨；
     * 现在段间距补到约 0.6 行后，缩进让段落起点一眼可辨，两者共同消除“文字墙”。
     * 用户已保存的自定义值（含显式选择 0 不缩进）不受影响。
     */
    val firstLineIndent: Preference<Int> = preferenceStore.getInt("pref_novel_first_line_indent", 2)

    /**
     * 字间距（单位 0.01em，存整数；默认 6 = 0.06em）。
     *
     * 实测对比 QQ 阅读官方截图（同为 1373x3051 真机截图）：QQ 的字形相对留白
     * （字间空白 / 字墨宽）约 0.248，而本项目原值为 0 时只有 0.190 —— 汉字笔画
     * 几乎贴在一起，整行看起来像一条连续的墨带。按本项目字墨宽 52px 折算，
     * 对齐 QQ 的相对留白需要再增加约 3px；在 47.25px 字号下即约 0.06em。
     *
     * 选 0.06em 而非盲目照抄 QQ：中文正文的字间距经验区间是 0～0.1em，
     * 通常无需大调（字距过大会降低信息传递速度）；0.06em 既打开字间呼吸，
     * 又保持单行约 19 个汉字，不牺牲单屏信息量。
     */
    val letterSpacing: Preference<Int> = preferenceStore.getInt("pref_novel_letter_spacing", 6)

    /** 字体：空串 = 系统默认；可填 sans-serif / serif / monospace / sans-serif-condensed 等系统字体名。 */
    val fontFamily: Preference<String> = preferenceStore.getString("pref_novel_font_family", "")

    /** 自定义背景色（ARGB hex，如 FFF5F0E8），空串 = 未启用（用主题色）。 */
    val customBackground: Preference<String> = preferenceStore.getString("pref_novel_custom_bg", "")

    /** 自定义文字颜色（ARGB hex），空串 = 未启用（用主题色）。 */
    val customForeground: Preference<String> = preferenceStore.getString("pref_novel_custom_fg", "")

    /**
     * 点击两侧翻页：开启后点击正文左侧/右侧区域可翻到上一页/下一页（默认开启，保持原有行为）；
     * 关闭后点击两侧不再翻页，点击屏幕仅用于开关控制栏。与章节跳转无关，仅作用于页面级点击翻页。
     */
    val tapPageTurn: Preference<Boolean> = preferenceStore.getBoolean("pref_novel_tap_page_turn", true)

    /**
     * 「滑动自动隐藏工具栏」（0.0.2 需求 7 的补充开关）。
     *
     * - **默认开启**：与需求一致 —— 呼出工具栏后继续上下滑动达到设定距离（48dp）即自动收起，
     *   恢复沉浸式阅读；
     * - **关闭后**：只取消"滑动触发"这一条，**保留原有的延时自动隐藏**（无操作约 3 秒收起）。
     *   用户在需要长时间盯着工具栏操作时（例如反复比对两个排版参数）可以把这一条关掉，
     *   但仍希望误触呼出后不会一直挂着。
     *
     * 键名 `pref_novel_toolbar_swipe_auto_hide` 是本轮新增的独立键，不影响任何既有偏好，
     * 因此没有迁移逻辑，也不改变任何历史默认值。
     */
    val toolbarSwipeAutoHide: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_novel_toolbar_swipe_auto_hide",
        true,
    )

    /** Decoration-only underline under body text. Defaults to off; source files stay untouched. */
    val underlineStyle: Preference<NovelUnderlineStyle> = preferenceStore.getEnum(
        "pref_novel_underline_style",
        NovelUnderlineStyle.NONE,
    )

    /**
     * Display-only script choice: 原文 / 简体 / 繁体 (mutually exclusive, default 原文).
     *
     * New key so an old boolean value cannot be misread as an enum and so upgrading users get
     * the requested ORIGINAL default. The retired `pref_novel_chinese_conversion` boolean is
     * left untouched in storage (no user data is rewritten).
     */
    val conversionMode: Preference<NovelConversionMode> = preferenceStore.getEnum(
        "pref_novel_conversion_mode",
        NovelConversionMode.ORIGINAL,
    )

    /** Display-only pinyin above Han characters. Defaults to off. */
    val pinyinAnnotation: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_novel_pinyin_annotation",
        false,
    )

    /** 自动翻页（定时翻到下一页；到章尾自动下一章）。 */
    val autoPage: Preference<Boolean> = preferenceStore.getBoolean("pref_novel_auto_page", false)

    /**
     * 自动翻页间隔（毫秒）。
     *
     * 默认 8 秒：介于"跟读"（约 5–15 秒）的常见区间。可调范围见设置页（1–120 秒）。
     */
    val autoPageIntervalMs: Preference<Int> = preferenceStore.getInt("pref_novel_auto_page_interval", 8000)

    /** 自动滚动（平滑连续滚动，替代逐页翻页）。 */
    val autoScroll: Preference<Boolean> = preferenceStore.getBoolean("pref_novel_auto_scroll", false)

    /**
     * 自动滚动速度（**档位 ×10** 的整数，10..100 = 档位 1.0..10.0）。
     *
     * ## 刻度变更说明（重要，勿按旧语义使用）
     *
     * 键名沿用 `pref_novel_auto_scroll_speed`，因此**不需要迁移、老设置不会丢失**。
     * 但数值语义已变：
     *  - 旧：10..80，含义是「每帧滚动的**像素数**」—— 最慢档 10px/帧 ≈ 600px/s，
     *    约 1.8 秒一屏，对阅读而言过快（用户报告的"最慢档依旧过快"就是这个原因）；
     *  - 新：10..100，含义是「用户可见档位 ×10」，档位 1.0..10.0 步进 0.1，共 91 档。
     *
     * **读取方必须经 `NovelAutoScroll.pixelsPerFrame()` 换算成每帧像素**，不能把本值
     * 直接当像素传给 `NovelPagedView.startAutoScroll()` —— 那样最低档会几乎静止、
     * 最高档又比旧版最慢档还慢，等于两个方向都错。
     *
     * 默认 40（= 档位 4.0，约 3px/帧 ≈ 180px/s，一屏约 10 秒）更接近自然阅读节奏。
     */
    val autoScrollSpeed: Preference<Int> = preferenceStore.getInt("pref_novel_auto_scroll_speed", 40)

    /**
     * 排版刻度版本（见 [NovelTypography.TYPOGRAPHY_VERSION]）。
     *
     * - `0`（缺失）= 最初刻度：行距是**浮点倍数**（默认 1.5），段距是「0.1 行」（默认 19）
     * - `2` = 中间刻度：行距浮点（0.85~1.45），段距整数（0~10，0.15 em/单位）
     * - `3` = 旧整数刻度：行距 75~125、段距 0~60，基准居中
     * - `4` = 当前刻度：**逻辑值 -3.0~+3.0，基准 1.0，步进 0.1**（存 ×10 的整数）
     */
    private val typographyVersion: Preference<Int> = preferenceStore.getInt("pref_novel_typography_version", 0)

    private companion object {
        const val KEY_LINE_HEIGHT = "pref_novel_line_height"
        const val KEY_PARAGRAPH_SPACING = "pref_novel_paragraph_spacing_lines"
    }

    /**
     * 把历史刻度下保存的行距 / 段距迁移到当前刻度。幂等：版本号已是最新时什么都不做。
     *
     * 必须在读取 [lineHeight] / [paragraphSpacing] 之前调用一次（阅读器初始化时）。
     *
     * **必须按原始存储类型读，不能用新类型的 Preference 直接 get()**：老版本把行距存成
     * `Float`，而新刻度是 `Int`；`getInt()` 碰到 Float 会抛 `ClassCastException`，
     * 而 `AndroidPreference.get()` 捕获后会**把该键删掉并返回默认值** —— 用户设置就这样
     * 静默丢失了。所以这里统一走 [PreferenceStore.getAll] 拿原始对象，再按类型分派。
     *
     * 历史形态（版本号决定 `Int` 的语义）：
     * - 键不存在 → 从没设置过，直接落当前基准值（**不能**把内置默认值当旧值再换算，那会把
     *   新用户钉在极端上，这是实测抓到过的真实缺陷）。
     * - `Float` → v1/v2 的行距倍数，按版本区分刻度后换算。
     * - `Int` + version<=0 → v1 段距（0.1 行单位）
     * - `Int` + version==2 → v2 段距（0.15 em 单位）
     * - `Int` + version==3 → v3 大整数刻度
     * - `Int` + version>=4 → 已经是当前逻辑刻度，夹紧后保留
     */
    fun migrateTypographyIfNeeded() {
        val version = typographyVersion.get()
        if (!NovelTypography.needsMigration(version)) return

        val raw = preferenceStore.getAll()

        lineHeight.set(
            migrateLineHeightRaw(unwrap(raw[KEY_LINE_HEIGHT]), version),
        )
        paragraphSpacing.set(
            migrateParagraphSpacingRaw(unwrap(raw[KEY_PARAGRAPH_SPACING]), version),
        )
        typographyVersion.set(NovelTypography.TYPOGRAPHY_VERSION)
    }

    /**
     * 取出键的原始存储值。
     *
     * 两个实现返回的内容不同：`AndroidPreferenceStore.getAll()` 返回的是**原始值**
     * （Float / Int），而 `InMemoryPreferenceStore.getAll()` 返回的是 **`Preference` 对象**。
     * 这里统一拆包，让迁移逻辑对两种实现都成立。
     */
    private fun unwrap(value: Any?): Any? = when (value) {
        null -> null
        is Preference<*> -> if (value.isSet()) value.get() else null
        else -> value
    }

    /** 行距：原始存储对象 → 当前逻辑刻度（×10 整数）。 */
    internal fun migrateLineHeightRaw(raw: Any?, version: Int): Int = when (raw) {
        // 从没设置过：直接落基准（不是把默认值当旧值换算）。
        null -> NovelTypography.STORED_DEFAULT
        // v1/v2：浮点倍数。v1 的默认是 1.5、v2 的默认是 1.0，换算路径不同。
        is Float -> if (version <= 0) {
            NovelTypography.legacyLineSpacingToStored(raw)
        } else {
            NovelTypography.multiplierToStored(raw)
        }
        is Int -> when {
            version <= 0 -> NovelTypography.legacyLineSpacingToStored(raw.toFloat())
            version == 2 -> NovelTypography.multiplierToStored(raw.toFloat())
            version == 3 -> NovelTypography.v3LineSpacingToLogical(raw)
            else -> NovelTypography.clampStored(raw)
        }
        else -> NovelTypography.STORED_DEFAULT
    }

    /** 段距：原始存储对象 → 当前逻辑刻度（×10 整数）。 */
    internal fun migrateParagraphSpacingRaw(raw: Any?, version: Int): Int = when (raw) {
        null -> NovelTypography.STORED_DEFAULT
        // v1：单位是「0.1 行」（默认 19），与行高耦合，偏移只保留一小部分。
        is Int -> when {
            version <= 0 -> NovelTypography.legacyParagraphSpacingToStored(raw)
            version == 2 -> NovelTypography.v2UnitsToStored(raw)
            version == 3 -> NovelTypography.v3ParagraphSpacingToLogical(raw)
            else -> NovelTypography.clampStored(raw)
        }
        // 老版本把段距存成浮点的情形不存在，但也不能因此把用户设置清掉：落基准。
        is Float -> NovelTypography.STORED_DEFAULT
        else -> NovelTypography.STORED_DEFAULT
    }
}
