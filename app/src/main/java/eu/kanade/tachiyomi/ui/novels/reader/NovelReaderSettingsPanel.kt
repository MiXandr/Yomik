package eu.kanade.tachiyomi.ui.novels.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.launch
import tachiyomi.domain.novel.content.TextEncodingDetector
import tachiyomi.domain.novel.service.NovelConversionMode
import tachiyomi.domain.novel.service.NovelReaderTheme
import tachiyomi.domain.novel.service.NovelTextAlign
import tachiyomi.domain.novel.service.NovelTypography
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 阅读设置面板的吸附档位（面板高度 = 可用高度 × [fraction]）。
 *
 * - [HALF]：半屏预览档（48%）——打开面板默认停在这里，上方仍有一半以上正文可见，
 *   调字号 / 行距 / 段距 / 边距 / 字间距 / 对齐 / 缩进 / 字体 / 主题时能直接看到正文实时重排。
 * - [FULL]：完整设置档（88%）——需要一次看全所有设置项时向上拖动吸附到这里。
 *
 * 两档之间拖动是连续跟手的；只有松手时才吸附到最近的档位。
 */
internal enum class SettingsPanelStop(val fraction: Float) {
    HALF(0.48f),
    FULL(0.88f),
    ;

    fun px(screenHeightPx: Float): Float = screenHeightPx * fraction
}

/** 顶部 handle 区高度：拖拽小条 + 标题 + 关闭按钮独占这一整块。 */
private val HandleHeight = 56.dp

/**
 * 面板范围内的触摸不再下发给正文：命中测试在面板这个节点终止，兄弟节点（正文
 * AndroidView）收不到这次事件。面板之外的区域没有这个修饰符，正文照常可翻页/滚动。
 * 与仓库内 `ReaderBottomBar`、`BrowseSourceScreen` 的既有写法一致。
 */
private fun Modifier.blockPassThroughTouches(): Modifier = pointerInput(Unit) {}

/**
 * 小说阅读设置面板：阅读器根 `Box` 内自绘的**可拖动多档位底部面板**。
 *
 * 相对原来的 `ModalBottomSheet` 版本，差异只有两点，其余（设置项、顺序、回调、实时性）完全一致：
 *
 * 1. **没有 scrim 遮罩**。面板只是叠在正文之上的一块 [Surface]（`surfaceContainerHigh`
 *    + 顶部 20.dp 圆角 + tonalElevation），不压暗正文，参数改动在面板打开状态下就能
 *    看到正文实时重排。
 * 2. **高度可拖动**。默认 [SettingsPanelStop.HALF]（48%），可向上拖到 [SettingsPanelStop.FULL]
 *    （88%）。只有顶部 handle 区挂垂直拖拽手势（拖动 `snapTo` 跟手、松手 spring `animateTo`
 *    吸附最近档位），面板主体只负责 `verticalScroll`，两者手势天然不冲突。
 *
 * 所有设置值都由阅读器 ViewModel 参数传入、通过回调落库，面板自身不持有任何设置状态：
 * 改变面板高度不会丢失设置，关闭面板后正文排版即最终设置（正文按 ViewModel 参数流自动重排）。
 *
 * ## 国际化（P1-9）
 *
 * 面板里**没有**任何硬编码文案：全部走 `MR.strings.novel_*` 正式资源。
 * 尤其注意主题名必须与 `SettingsNovelReaderScreen` 用**同一批 key**（`novel_theme_sepia` 等），
 * 否则会出现"设置页写『护眼（米黄）』、阅读面板写『护眼』"这种同一选项两套文案的问题。
 */
@Composable
internal fun NovelReaderSettingsPanel(
    visible: Boolean,
    onDismiss: () -> Unit,
    font: Int,
    lineHeight: Int,
    paragraphSpacing: Int,
    horizontalPadding: Int,
    theme: NovelReaderTheme,
    keepScreenOn: Boolean,
    fullscreen: Boolean,
    textAlign: NovelTextAlign,
    firstLineIndent: Int,
    letterSpacing: Int,
    fontFamily: String,
    autoPage: Boolean,
    autoPageIntervalMs: Int,
    autoScroll: Boolean,
    autoScrollSpeed: Int,
    tapPageTurn: Boolean,
    underlineStyle: NovelUnderlineStyle,
    conversionMode: NovelConversionMode,
    pinyinAnnotation: Boolean,
    /** 「滑动自动隐藏工具栏」开关（0.0.2 需求 7 补充）。 */
    toolbarSwipeAutoHide: Boolean,
    /** 用户手动指定的编码名；`null` = 自动检测。 */
    encodingOverride: String?,
    /** 当前**实际生效**的编码名（覆盖优先，其次自动检测结果）。 */
    effectiveEncoding: String?,
    onFontChange: (Int) -> Unit,
    onLineHeightChange: (Int) -> Unit,
    onParagraphSpacingChange: (Int) -> Unit,
    onTypographyCommit: () -> Unit,
    onHorizontalPaddingChange: (Int) -> Unit,
    onThemeChange: (NovelReaderTheme) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onFullscreenChange: (Boolean) -> Unit,
    onTextAlignChange: (NovelTextAlign) -> Unit,
    onFirstLineIndentChange: (Int) -> Unit,
    onLetterSpacingChange: (Int) -> Unit,
    onFontFamilyChange: (String) -> Unit,
    onAutoPageChange: (Boolean) -> Unit,
    onAutoPageIntervalChange: (Int) -> Unit,
    onAutoScrollChange: (Boolean) -> Unit,
    onAutoScrollSpeedChange: (Int) -> Unit,
    onTapPageTurnChange: (Boolean) -> Unit,
    onUnderlineStyleChange: (NovelUnderlineStyle) -> Unit,
    onConversionModeChange: (NovelConversionMode) -> Unit,
    onPinyinAnnotationChange: (Boolean) -> Unit,
    onToolbarSwipeAutoHideChange: (Boolean) -> Unit,
    onEncodingOverrideChange: (String?) -> Unit,
) {
    // 面板高度（px）：唯一的高度状态。拖动 snapTo 跟手，展开/收起/吸附用 animateTo。
    val heightPx = remember { Animatable(0f) }
    // 是否仍挂载：收起动画跑完才摘除，避免关闭时面板瞬间消失。
    var mounted by remember { mutableStateOf(visible) }
    val scope = rememberCoroutineScope()

    // 原来由 ModalBottomSheet 提供返回键关闭，自绘面板自己接管（纯覆盖层，不进导航栈）。
    BackHandler(enabled = visible, onBack = onDismiss)

    // 覆盖层只用来量取阅读器根 Box 的可用高度；它本身没有任何指针修饰符，
    // 面板之外（正文区域）的触摸照常下发给正文视图。
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val screenHeightPx = with(density) { maxHeight.toPx() }
        val halfPx = SettingsPanelStop.HALF.px(screenHeightPx)
        val fullPx = SettingsPanelStop.FULL.px(screenHeightPx)

        // 每次展开都从默认档 HALF 开始（打开即可边看正文边调）；收起 → 先动画到 0 再摘除。
        LaunchedEffect(visible, screenHeightPx) {
            if (screenHeightPx <= 0f) return@LaunchedEffect
            if (visible) {
                mounted = true
                heightPx.animateTo(halfPx, spring(stiffness = Spring.StiffnessLow))
            } else if (mounted) {
                heightPx.animateTo(0f, spring(stiffness = Spring.StiffnessLow))
                mounted = false
            }
        }

        if (!mounted) return@BoxWithConstraints

        val panelHeight = with(density) { heightPx.value.toDp() }

        // 松手吸附：取离当前高度最近的档位（HALF / FULL），不会因拖拽误收起面板。
        val snapToNearest: () -> Unit = {
            val current = heightPx.value
            val target = if (abs(current - halfPx) <= abs(current - fullPx)) halfPx else fullPx
            scope.launch {
                heightPx.animateTo(target, spring(stiffness = Spring.StiffnessLow))
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(panelHeight)
                .blockPassThroughTouches(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            tonalElevation = 3.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
                SettingsHandle(
                    screenHeightPx = screenHeightPx,
                    halfPx = halfPx,
                    fullPx = fullPx,
                    heightPx = heightPx,
                    onDismiss = onDismiss,
                    onReleased = snapToNearest,
                )
                // 主体占满 handle 以下的剩余高度；Box 只是承载 weight 的轻量容器，
                // 真正的设置列表在 SettingsBody 里，拖动改高度时其入参不变、可被跳过。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    SettingsBody(
                        font = font,
                        lineHeight = lineHeight,
                        paragraphSpacing = paragraphSpacing,
                        horizontalPadding = horizontalPadding,
                        theme = theme,
                        keepScreenOn = keepScreenOn,
                        fullscreen = fullscreen,
                        textAlign = textAlign,
                        firstLineIndent = firstLineIndent,
                        letterSpacing = letterSpacing,
                        fontFamily = fontFamily,
                        autoPage = autoPage,
                        autoPageIntervalMs = autoPageIntervalMs,
                        autoScroll = autoScroll,
                        autoScrollSpeed = autoScrollSpeed,
                        tapPageTurn = tapPageTurn,
                        underlineStyle = underlineStyle,
                        conversionMode = conversionMode,
                        pinyinAnnotation = pinyinAnnotation,
                        toolbarSwipeAutoHide = toolbarSwipeAutoHide,
                        encodingOverride = encodingOverride,
                        effectiveEncoding = effectiveEncoding,
                        onFontChange = onFontChange,
                        onLineHeightChange = onLineHeightChange,
                        onParagraphSpacingChange = onParagraphSpacingChange,
                        onTypographyCommit = onTypographyCommit,
                        onHorizontalPaddingChange = onHorizontalPaddingChange,
                        onThemeChange = onThemeChange,
                        onKeepScreenOnChange = onKeepScreenOnChange,
                        onFullscreenChange = onFullscreenChange,
                        onTextAlignChange = onTextAlignChange,
                        onFirstLineIndentChange = onFirstLineIndentChange,
                        onLetterSpacingChange = onLetterSpacingChange,
                        onFontFamilyChange = onFontFamilyChange,
                        onAutoPageChange = onAutoPageChange,
                        onAutoPageIntervalChange = onAutoPageIntervalChange,
                        onAutoScrollChange = onAutoScrollChange,
                        onAutoScrollSpeedChange = onAutoScrollSpeedChange,
                        onTapPageTurnChange = onTapPageTurnChange,
                        onUnderlineStyleChange = onUnderlineStyleChange,
                        onConversionModeChange = onConversionModeChange,
                        onPinyinAnnotationChange = onPinyinAnnotationChange,
                        onToolbarSwipeAutoHideChange = onToolbarSwipeAutoHideChange,
                        onEncodingOverrideChange = onEncodingOverrideChange,
                    )
                }
            }
        }
    }
}

/**
 * 顶部 handle 区：拖拽小条 + 标题 + 关闭按钮。
 *
 * **只有这一块**挂垂直拖拽手势，内部不含任何可滚动内容，因此与面板主体的
 * `verticalScroll` 不产生手势竞争；拖动过程 `snapTo` 逐帧跟手，松手交给 [onReleased] 吸附。
 */
@Composable
private fun SettingsHandle(
    screenHeightPx: Float,
    halfPx: Float,
    fullPx: Float,
    heightPx: Animatable<Float, AnimationVector1D>,
    onDismiss: () -> Unit,
    onReleased: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(screenHeightPx) {
                detectVerticalDragGestures(
                    onDragStart = {
                        // 停掉进行中的吸附动画，避免动画与手势同时改高度。
                        scope.launch { heightPx.stop() }
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        // 向上拖（dragAmount < 0）→ 高度变大。
                        scope.launch {
                            heightPx.snapTo((heightPx.value - dragAmount).coerceIn(halfPx, fullPx))
                        }
                    },
                    onDragEnd = { onReleased() },
                    onDragCancel = { onReleased() },
                )
            },
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .background(
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(2.dp),
                    ),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(HandleHeight - 20.dp)
                .padding(start = 24.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(MR.strings.novel_settings),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(MR.strings.action_close),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * 面板主体：**只滚动、不参与拖拽**的设置列表。
 *
 * 单独抽成 @Composable，使得拖动改变面板高度时只需重新布局面板外框，
 * 这个列表的入参不变、可以被 Compose 跳过，不会跟着每一帧重组。
 */
@Composable
private fun SettingsBody(
    modifier: Modifier = Modifier,
    font: Int,
    lineHeight: Int,
    paragraphSpacing: Int,
    horizontalPadding: Int,
    theme: NovelReaderTheme,
    keepScreenOn: Boolean,
    fullscreen: Boolean,
    textAlign: NovelTextAlign,
    firstLineIndent: Int,
    letterSpacing: Int,
    fontFamily: String,
    autoPage: Boolean,
    autoPageIntervalMs: Int,
    autoScroll: Boolean,
    autoScrollSpeed: Int,
    tapPageTurn: Boolean,
    underlineStyle: NovelUnderlineStyle,
    conversionMode: NovelConversionMode,
    pinyinAnnotation: Boolean,
    toolbarSwipeAutoHide: Boolean,
    encodingOverride: String?,
    effectiveEncoding: String?,
    onFontChange: (Int) -> Unit,
    onLineHeightChange: (Int) -> Unit,
    onParagraphSpacingChange: (Int) -> Unit,
    onTypographyCommit: () -> Unit,
    onHorizontalPaddingChange: (Int) -> Unit,
    onThemeChange: (NovelReaderTheme) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onFullscreenChange: (Boolean) -> Unit,
    onTextAlignChange: (NovelTextAlign) -> Unit,
    onFirstLineIndentChange: (Int) -> Unit,
    onLetterSpacingChange: (Int) -> Unit,
    onFontFamilyChange: (String) -> Unit,
    onAutoPageChange: (Boolean) -> Unit,
    onAutoPageIntervalChange: (Int) -> Unit,
    onAutoScrollChange: (Boolean) -> Unit,
    onAutoScrollSpeedChange: (Int) -> Unit,
    onTapPageTurnChange: (Boolean) -> Unit,
    onUnderlineStyleChange: (NovelUnderlineStyle) -> Unit,
    onConversionModeChange: (NovelConversionMode) -> Unit,
    onPinyinAnnotationChange: (Boolean) -> Unit,
    onToolbarSwipeAutoHideChange: (Boolean) -> Unit,
    onEncodingOverrideChange: (String?) -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Text(
            text = stringResource(MR.strings.novel_font_size, font),
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            value = font.toFloat(),
            onValueChange = { onFontChange(it.toInt()) },
            valueRange = 12f..32f,
            colors = AppControlDefaults.sliderColors(),
        )

        Text(
            text = stringResource(MR.strings.novel_underline_style),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            NovelUnderlineStyle.optionsFor(underlineStyle).forEach { option ->
                FilterChip(
                    colors = AppControlDefaults.filterChipColors(),
                    selected = underlineStyle == option,
                    onClick = { onUnderlineStyleChange(option) },
                    label = { Text(stringResource(option.labelRes())) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        Text(
            text = stringResource(MR.strings.novel_chinese_conversion),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 4.dp),
        ) {
            NovelConversionMode.entries.forEach { option ->
                FilterChip(
                    colors = AppControlDefaults.filterChipColors(),
                    selected = conversionMode == option,
                    onClick = { onConversionModeChange(option) },
                    label = { Text(stringResource(option.labelRes())) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(MR.strings.novel_pinyin_annotation),
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = pinyinAnnotation,
                onCheckedChange = onPinyinAnnotationChange,
                colors = AppControlDefaults.switchColors(),
            )
        }

        // 行距：只控制**同一段落内部**相邻行的距离。拖动时正文实时跟随（见 TypographySlider）。
        // 值为逻辑刻度 1.0 .. 4.0（基准 1.0 = 最左 = 最小，步进 0.1）；实际倍数由 NovelTypography 映射，
        // 并按运行时字体度量夹住物理安全下限，因此任何逻辑值都不会让文字重叠或被裁切。
        TypographySlider(
            label = stringResource(MR.strings.novel_line_height_title),
            valueText = logicalLabel(lineHeight),
            value = lineHeight,
            positionOf = NovelTypography::lineSpacingToSliderPosition,
            valueOf = NovelTypography::lineSpacingFromSliderPosition,
            onChange = onLineHeightChange,
            onFinish = onTypographyCommit,
            formatValue = { logicalLabel(it) },
        )

        // 段落间距：只控制**段落与段落之间**的额外空白，与行距完全正交。
        TypographySlider(
            label = stringResource(MR.strings.novel_paragraph_spacing_title),
            valueText = paraLabel(paragraphSpacing),
            value = paragraphSpacing,
            positionOf = NovelTypography::paragraphSpacingToSliderPosition,
            valueOf = NovelTypography::paragraphSpacingFromSliderPosition,
            onChange = onParagraphSpacingChange,
            onFinish = onTypographyCommit,
            formatValue = { paraLabel(it) },
        )

        Text(
            text = stringResource(MR.strings.novel_horizontal_padding, horizontalPadding),
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            value = horizontalPadding.toFloat(),
            onValueChange = { onHorizontalPaddingChange(it.toInt()) },
            valueRange = 0f..64f,
            colors = AppControlDefaults.sliderColors(),
        )

        // 字体
        Text(stringResource(MR.strings.novel_font_family), style = MaterialTheme.typography.titleMedium)
        Row {
            FontFamilyOptions.forEach { (labelRes, value) ->
                FilterChip(
                    colors = AppControlDefaults.filterChipColors(),
                    selected = fontFamily == value,
                    onClick = { onFontFamilyChange(value) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }

        // 对齐
        Text(stringResource(MR.strings.novel_text_align), style = MaterialTheme.typography.titleMedium)
        NovelTextAlign.entries.forEach { option ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = textAlign == option,
                    onClick = { onTextAlignChange(option) },
                    colors = AppControlDefaults.radioButtonColors(),
                )
                Text(stringResource(option.labelRes()))
            }
        }

        // 首行缩进
        Text(
            text = stringResource(MR.strings.novel_first_line_indent_title) + " · " +
                stringResource(MR.strings.novel_first_line_indent_value, firstLineIndent),
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            value = firstLineIndent.toFloat(),
            onValueChange = { onFirstLineIndentChange(it.toInt()) },
            valueRange = 0f..4f,
            colors = AppControlDefaults.sliderColors(),
        )

        // 字间距（0～12，单位 0.01em）
        Text(
            text = stringResource(MR.strings.novel_letter_spacing_title) + " · " +
                stringResource(MR.strings.novel_letter_spacing_value, letterSpacingLabel(letterSpacing)),
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            value = letterSpacing.toFloat(),
            onValueChange = { onLetterSpacingChange(it.toInt()) },
            valueRange = 0f..12f,
            colors = AppControlDefaults.sliderColors(),
        )

        // 自动翻页
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(MR.strings.novel_auto_page), modifier = Modifier.weight(1f))
            Switch(checked = autoPage, onCheckedChange = onAutoPageChange, colors = AppControlDefaults.switchColors())
        }
        if (autoPage) {
            Text(
                text = stringResource(MR.strings.novel_auto_page_interval_title) + " · " +
                    stringResource(MR.strings.novel_auto_page_interval_seconds, autoPageIntervalMs / 1000),
                style = MaterialTheme.typography.titleMedium,
            )
            // 间隔范围 3–20 秒 → **1–120 秒**（需求 12：扩大合理范围）。
            //
            // 旧范围的 3 秒下限对慢读者过快，20 秒上限对"挂着慢慢翻"又太短。
            // 自动翻页的真实用途跨度很大：跟读约 5–15 秒，长时间挂着翻约 1–2 分钟。
            // 滑块以**秒**为单位（步进 1 秒），存储仍是毫秒 —— `value * 1000` 与
            // `NovelPagedView.startAutoPage(intervalMs)` 的入参严格 1:1，没有隐藏换算。
            val intervalSeconds = NovelAutoPage.secondsOf(autoPageIntervalMs)
            Slider(
                value = intervalSeconds.toFloat(),
                onValueChange = { onAutoPageIntervalChange(NovelAutoPage.millisOf(it.roundToInt())) },
                valueRange = NovelAutoPage.MIN_SECONDS.toFloat()..NovelAutoPage.MAX_SECONDS.toFloat(),
                // 1..120 秒、步进 1 秒 → 中间点 118 个。
                steps = NovelAutoPage.MAX_SECONDS - NovelAutoPage.MIN_SECONDS - 1,
                colors = AppControlDefaults.sliderColors(),
            )
        }

        // 自动滚动
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(MR.strings.novel_auto_scroll), modifier = Modifier.weight(1f))
            Switch(
                checked = autoScroll,
                onCheckedChange = onAutoScrollChange,
                colors = AppControlDefaults.switchColors(),
            )
        }
        if (autoScroll) {
            Text(
                text = stringResource(MR.strings.novel_auto_scroll_speed_title) + " · " +
                    stringResource(MR.strings.novel_auto_scroll_speed_value, speedLabel(autoScrollSpeed)),
                style = MaterialTheme.typography.titleMedium,
            )
            Slider(
                // 速度刻度是 1..10 的**逻辑档位**（存 ×10 整数，即 10..100）。
                // 旧刻度是 10..80 的「每帧像素」，最慢档 10px/帧 ≈ 600px/s，对长时间阅读仍然过快。
                // 现在 1..10 共 91 档（步进 0.1），实际像素速度由 NovelAutoScroll 换算，
                // 最低档约为 0.6px/帧（≈36px/s），真正做到「慢到可以一直开着读」。
                value = NovelAutoScroll.sliderPositionOf(autoScrollSpeed),
                onValueChange = { onAutoScrollSpeedChange(NovelAutoScroll.storedOfSliderPosition(it)) },
                valueRange = NovelAutoScroll.SLIDER_MIN..NovelAutoScroll.SLIDER_MAX,
                steps = NovelAutoScroll.SLIDER_STEPS,
                colors = AppControlDefaults.sliderColors(),
            )
        }

        Text(stringResource(MR.strings.novel_theme), style = MaterialTheme.typography.titleMedium)
        NovelReaderTheme.entries.forEach { option ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                // 整行可点：与阅读器其它设置行一致，避免只能点中小圆点才生效。
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onThemeChange(option) },
            ) {
                RadioButton(selected = theme == option, onClick = {
                    onThemeChange(option)
                }, colors = AppControlDefaults.radioButtonColors())
                Text(themeLabel(option), modifier = Modifier.weight(1f))
                // 每一种主题都给出**该主题真实配色**的缩略预览（原先只有 TEXTURE 有）。
                // 预览直接取自与正文完全同一套主题色定义（见 NovelThemeSwatch），
                // 因此「预览看到的」与「选中后正文变成的」永远一致。
                NovelThemeSwatch(option)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(MR.strings.novel_keep_screen_on), modifier = Modifier.weight(1f))
            Switch(
                checked = keepScreenOn,
                onCheckedChange = onKeepScreenOnChange,
                colors = AppControlDefaults.switchColors(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(MR.strings.novel_fullscreen), modifier = Modifier.weight(1f))
            Switch(
                checked = fullscreen,
                onCheckedChange = onFullscreenChange,
                colors = AppControlDefaults.switchColors(),
            )
        }

        // 点击两侧翻页：点击正文左右两侧翻页（章节无关，仅页面级点击翻页）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(MR.strings.novel_tap_page_turn), modifier = Modifier.weight(1f))
            Switch(
                checked = tapPageTurn,
                onCheckedChange = onTapPageTurnChange,
                colors = AppControlDefaults.switchColors(),
            )
        }

        // 滑动自动隐藏工具栏：只保留开关本身，不显示冗长说明。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(MR.strings.novel_toolbar_swipe_auto_hide),
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = toolbarSwipeAutoHide,
                onCheckedChange = onToolbarSwipeAutoHideChange,
                colors = AppControlDefaults.switchColors(),
            )
        }

        // 文字编码（从顶部导航栏移入本面板）。
        //
        // ## 为什么放在这里
        //
        // 编码是**文件属性**，不是翻页操作；它和字号/行距/主题一样属于"这本书怎么显示"。
        // 旧位置在正文顶部工具栏，与目录/搜索/设置挤在同一行，一行五个图标既拥挤又难以发现。
        //
        // ## 必须显示「当前实际编码」
        //
        // 旧实现的「自动识别」行显示 `effectiveEncoding ?: "—"`，而 `effectiveEncoding` 只在
        // **解码成功路径**里被赋值，一旦为 null 就永远显示 `—`，用户无法判断自动检测到底
        // 认出了什么、也看不出检测是否失败。这里改为：
        //  - 自动行始终显示**实际生效的编码名**（检测结果或"检测中/未知"的明确文案）；
        //  - 手动选中的编码高亮为选中态；
        //  - 底部再单独一行「当前编码」总览，切换后立即刷新。
        Text(
            text = stringResource(MR.strings.novel_text_encoding),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        // 当前实际生效的编码：无论自动还是手动，都明确显示，不再出现「当前：-」。
        Text(
            text = stringResource(
                MR.strings.novel_encoding_current,
                effectiveEncoding ?: stringResource(MR.strings.novel_encoding_unknown),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        // 自动检测
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onEncodingOverrideChange(null) },
        ) {
            RadioButton(selected = encodingOverride == null, onClick = {
                onEncodingOverrideChange(null)
            }, colors = AppControlDefaults.radioButtonColors())
            Text(
                // 自动行显示检测结果，让用户能判断"检测对不对"；未检测出时给出明确文案。
                text = stringResource(
                    MR.strings.novel_encoding_auto,
                    effectiveEncoding ?: stringResource(MR.strings.novel_encoding_unknown),
                ),
                modifier = Modifier.weight(1f),
            )
        }
        // 手动指定的候选编码：与阅读器自动检测的候选集合一致（见 TextEncodingDetector.SUPPORTED）。
        TextEncodingDetector.SUPPORTED.forEach { charset ->
            val name = charset.name()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onEncodingOverrideChange(name) },
            ) {
                RadioButton(selected = encodingOverride == name, onClick = {
                    onEncodingOverrideChange(name)
                }, colors = AppControlDefaults.radioButtonColors())
                Text(name, modifier = Modifier.weight(1f))
            }
        }

        Text("", modifier = Modifier.padding(bottom = 24.dp))
    }
}

/**
 * 一个排版滑块：**拖动时正文实时跟随，但磁盘只在松手时写一次**。
 *
 * ## 为什么是这个分工（卡顿根因与本次改动）
 *
 * 最初实现是 `Slider(value = lineHeight, onValueChange = onLineHeightChange)`，而
 * `onLineHeightChange` 直接写 SharedPreferences，于是**每一帧**都会：
 *
 * ```
 * SharedPreferences.edit(commit) → OnSharedPreferenceChangeListener → keyFlow 发射
 *   → stateIn 新值 → 整页 Compose 重组 → AndroidView.update
 *   → NovelPagedView.setContent(paramsChanged=true)
 *   → 当前章 + 前章 + 后章 三份 ChapterDoc 全部 StaticLayout 重排
 * ```
 *
 * 三章全量重排 + 同步磁盘写 + 整页重组，一帧做不完，所以滑块几乎拖不动。
 *
 * 现在把"更新排版"与"落盘"拆开：
 *
 * - `onValueChange`（拖动中，每帧）：只写本地 [preview] 状态 → 通过 `onChange` 触发正文重排。
 *   **不写 SharedPreferences**，所以没有磁盘 IO，也不会触发整页重组导致的连锁重排。
 *   正文实时跟随手指，这正是用户要的「改的时候实时改」。
 * - `onValueChangeFinished`（松手）：把最终值再提交一次，此时才落盘（`onChange` 内部负责写）。
 *
 * 为什么拖动中只重排**当前章**就够了：`NovelPagedView` 的当前章在屏幕外重排、相邻章懒重建
 * （见 `PendingRelayout`），拖动中不会把三章一起排一遍。
 *
 * 数值类型是 Int（大整数标度），滑块位置与数值通过 [positionOf] / [valueOf] 双向映射，
 * 显示值 == 存储值 == 参与排版的数字。
 */
@Composable
private fun TypographySlider(
    label: String,
    valueText: String,
    value: Int,
    positionOf: (Int) -> Float,
    valueOf: (Float) -> Int,
    onChange: (Int) -> Unit,
    onFinish: () -> Unit,
    formatValue: (Int) -> String,
) {
    // 拖动中的本地位置（0..1）。null = 未在拖动，直接反映仓库里的真实值。
    var preview by remember { mutableStateOf<Float?>(null) }
    // 外部值变化（首次打开、迁移、其它入口改动）时丢弃陈旧预览；在同一组合阶段重置，
    // 避免 LaunchedEffect 晚一帧导致快速拖动时预览闪烁。
    var lastValue by remember { mutableStateOf(value) }
    if (value != lastValue) {
        lastValue = value
        preview = null
    }

    val position = preview ?: positionOf(value)
    val displayText = preview?.let { formatValue(valueOf(it)) } ?: valueText

    Text(text = label, style = MaterialTheme.typography.titleMedium)
    Text(
        text = displayText,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    Slider(
        value = position,
        onValueChange = { p ->
            preview = p
            // 实时预览：正文按节流后的新参数重排（不落盘）。
            onChange(valueOf(p))
        },
        onValueChangeFinished = {
            val p = preview ?: return@Slider
            preview = null
            // 松手：用最终值再提交一次，并让正文立刻对齐到最终版式（不留中间节流值）。
            onChange(valueOf(p))
            onFinish()
        },
        valueRange = 0f..1f,
        colors = AppControlDefaults.sliderColors(),
    )
}

/**
 * 主题缩略预览：**每一种**主题都画出该主题真实的背景 + 文字配色。
 *
 * ## 为什么之前只有「编织纹理」有预览
 *
 * 旧实现是一个 `if (option == NovelReaderTheme.TEXTURE) NovelThemeSwatch()`：只有纹理主题
 * 有缩略图，其余五种主题右侧是空白 —— 用户在列表里无法分辨「护眼（米黄）」和「白」到底
 * 差在哪，只能选中后回到正文才知道。
 *
 * ## 预览色与正文色的**唯一来源**
 *
 * 颜色不在这里重新定义，而是直接调用 [novelThemeColors]（阅读器正文用的同一个函数），
 * 因此预览不可能与真实阅读效果不一致 —— 这也是需求「预览应与该主题真实的背景、文字及
 * 配色保持一致」在代码结构上的保证，而不是靠两处常量碰巧写成一样。
 *
 * 纹理主题：铺同一张背景图（[NovelThemeBackdrop] 的兜底色 + 图片本身），文字色用
 * `NovelThemeBackdrop.TEXT_COLOR`，与正文完全一致。
 */
@Composable
private fun NovelThemeSwatch(theme: NovelReaderTheme) {
    // novelThemeColors() 返回 ARGB Int（与正文渲染同一套取值），这里转成 Compose Color。
    val (bgArgb, fgArgb) = novelThemeColors(theme)
    val bg = Color(bgArgb)
    val fg = Color(fgArgb)
    val isTexture = theme == NovelReaderTheme.TEXTURE

    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .size(width = 26.dp, height = 34.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                shape = RoundedCornerShape(4.dp),
            ),
    ) {
        if (isTexture) {
            // 纹理主题：真实背景图等比裁切铺满，所见即所得。
            Image(
                painter = painterResource(R.drawable.novel_theme_texture),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        // 三条文字示意线：用该主题的**正文色**，直接体现「底色 + 字色」的对比关系。
        Column(
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = 4.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(3) { index ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth(if (index == 2) 0.6f else 1f)
                        .height(2.dp)
                        .background(fg.copy(alpha = if (index == 2) 0.55f else 0.8f)),
                )
            }
        }
    }
}

/**
 * 字体选项（资源 key → Typeface 名称，空串 = 系统默认）。
 *
 * 用资源 key 而不是成品字符串：Composable 顶部不能安全地取 `stringResource`（需要 Composition
 * 上下文），因此把"取文案"的时机交给渲染点（`label = { Text(stringResource(labelRes)) }`），
 * 这样切换语言后面板会立即用新语言重绘。
 */
private val FontFamilyOptions: List<Pair<dev.icerock.moko.resources.StringResource, String>> = listOf(
    MR.strings.novel_font_family_default to "",
    MR.strings.novel_font_family_serif to "serif",
    MR.strings.novel_font_family_monospace to "monospace",
    MR.strings.novel_font_family_sans to "sans-serif",
)

/**
 * 主题名：**必须与设置页（`SettingsNovelReaderScreen`）落在同一批 string key 上**。
 *
 * P1-9 之前这里把 SEPIA 写成硬编码「护眼」、AMOLED 写成「纯黑」，而正式资源里是
 * 「护眼（米黄）」/「纯黑」——同一个选项在两个入口两套文案，非中文语言下还会直接露中文。
 */
@Composable
private fun themeLabel(theme: NovelReaderTheme): String = when (theme) {
    NovelReaderTheme.SYSTEM -> stringResource(MR.strings.novel_theme_system)
    NovelReaderTheme.WHITE -> stringResource(MR.strings.novel_theme_white)
    NovelReaderTheme.DARK -> stringResource(MR.strings.novel_theme_dark)
    NovelReaderTheme.SEPIA -> stringResource(MR.strings.novel_theme_sepia)
    NovelReaderTheme.AMOLED -> stringResource(MR.strings.novel_theme_amoled)
    NovelReaderTheme.TEXTURE -> stringResource(MR.strings.novel_theme_texture)
}

/** 对齐方式名（与设置页 `NovelTextAlign.labelRes()` 同一批 key）。 */
private fun NovelTextAlign.labelRes() = when (this) {
    NovelTextAlign.LEFT -> MR.strings.novel_text_align_left
    NovelTextAlign.JUSTIFY -> MR.strings.novel_text_align_justify
    NovelTextAlign.CENTER -> MR.strings.novel_text_align_center
}

/** Underline decoration labels shared by the in-reader panel and the global novel settings page. */
internal fun NovelUnderlineStyle.labelRes() = when (this) {
    NovelUnderlineStyle.NONE -> MR.strings.novel_underline_none
    NovelUnderlineStyle.SINGLE -> MR.strings.novel_underline_single
    NovelUnderlineStyle.DOUBLE -> MR.strings.novel_underline_double
    NovelUnderlineStyle.DASHED -> MR.strings.novel_underline_dashed
    NovelUnderlineStyle.DOUBLE_DASHED -> MR.strings.novel_underline_double_dashed
    NovelUnderlineStyle.WAVY -> MR.strings.novel_underline_wavy
}

/** Display-script labels shared by the in-reader panel and the global novel settings page. */
internal fun NovelConversionMode.labelRes() = when (this) {
    NovelConversionMode.ORIGINAL -> MR.strings.novel_conversion_original
    NovelConversionMode.SIMPLIFIED -> MR.strings.novel_conversion_simplified
    NovelConversionMode.TRADITIONAL -> MR.strings.novel_conversion_traditional
}

/**
 * 逻辑刻度标签：存储值（×10 整数）→ 用户看到的 `1.0` / `2.5` / `4.0`。
 *
 * 显示值与存储值只差一个固定的 ×10；范围 / 基准 / 步进全部由 [NovelTypography] 定义，
 * 二次校准只需改那里的锚点常量，界面上不需要跟着改。
 *
 * 用 `Locale.US` 固定小数点：数字格式不应随系统语言变化成 `1,0`（那会被误读成千位分隔）。
 */
private fun logicalLabel(stored: Int): String =
    String.format(java.util.Locale.US, "%.1f", NovelTypography.logicalOf(stored))

/**
 * 段距标签。**必须用段距自己的范围**（1.0..4.0）换算：
 * [NovelTypography.logicalOf] 夹在行距的 10..30，会把 3.5（存储 35）显示成 3.0。
 */
private fun paraLabel(stored: Int): String =
    String.format(java.util.Locale.US, "%.1f", NovelTypography.logicalOfParagraph(stored))

/** 字间距标签：存储值是 0.01em 的整数（6 → `0.06`）。 */
private fun letterSpacingLabel(stored: Int): String =
    String.format(java.util.Locale.US, "%.2f", stored / 100f)

/** 自动滚动档位标签：存储值（×10）→ 用户看到的 `1.0` / `4.5` / `10.0`。 */
private fun speedLabel(stored: Int): String = NovelAutoScroll.levelLabel(stored)
