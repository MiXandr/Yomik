package eu.kanade.tachiyomi.ui.novels.reader

import android.app.Activity
import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.hippo.unifile.UniFile
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.novel.epub.BlockType
import eu.kanade.tachiyomi.data.novel.epub.EpubContent
import eu.kanade.tachiyomi.data.novel.epub.EpubNovelParser
import eu.kanade.tachiyomi.data.novel.epub.EpubTextStyle
import eu.kanade.tachiyomi.data.novel.epub.EpubTocNode
import eu.kanade.tachiyomi.data.novel.epub.NovelTocLeaf
import eu.kanade.tachiyomi.data.novel.epub.NovelTocNode
import eu.kanade.tachiyomi.data.novel.epub.buildNovelTocTree
import eu.kanade.tachiyomi.data.stats.ReadingTimeTracker
import eu.kanade.tachiyomi.ui.novels.NovelDetailScreen
import eu.kanade.tachiyomi.ui.novels.search.NovelSearchScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.novel.content.ChapterTooLargeException
import tachiyomi.domain.novel.content.LargeTxtIndex
import tachiyomi.domain.novel.content.LargeTxtIndexCache
import tachiyomi.domain.novel.content.NovelChapterLocator
import tachiyomi.domain.novel.content.NovelChapterTitles
import tachiyomi.domain.novel.content.NovelContentCache
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.domain.novel.content.ParsedNovel
import tachiyomi.domain.novel.content.TextEncodingDetector
import tachiyomi.domain.novel.content.TxtNovelParser
import tachiyomi.domain.novel.content.TxtParagraphs
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.novel.service.NovelEncodingOverrideStore
import tachiyomi.domain.novel.service.NovelConversionMode
import tachiyomi.domain.novel.service.NovelReaderPreferences
import tachiyomi.domain.novel.service.NovelReaderTheme
import tachiyomi.domain.novel.service.NovelTextAlign
import tachiyomi.domain.novel.service.NovelTocExpansionStore
import tachiyomi.domain.novel.service.NovelTypography
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import tachiyomi.domain.stats.model.ReadingModule
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.nio.charset.Charset

/** 目录树里所有**可展开**（有子节点）的路径集合，用于校验持久化状态是否仍然有效。 */
private fun expandableTocPaths(nodes: List<NovelTocNode>): Set<String> {
    val out = HashSet<String>()
    fun walk(list: List<NovelTocNode>) {
        for (node in list) {
            if (node.children.isNotEmpty()) {
                out += node.path
                walk(node.children)
            }
        }
    }
    walk(nodes)
    return out
}

/** 顶部工具栏 / 底部控制区的显隐动画时长（毫秒）：短促、不拖慢操作。 */
private const val CONTROLS_ANIM_MS = 180

/**
 * 工具栏自动隐藏的滚动阈值（0.0.2 需求 7）。
 *
 * 需求建议"初始设置为 40～60dp，具体根据实际测试调整"，这里取 **48dp**（区间中值）：
 *  - 小于它：手指在屏幕上轻微移动/抖动就会把工具栏收掉，用户想点按钮时工具栏已经消失；
 *  - 大于它：快速滑动一整屏之后工具栏仍然挂在屏幕上，用户必须先点一下才能继续沉浸阅读，
 *    正是需求要解决的"误触呼出后必须再点一次"的问题。
 *
 * 48dp 在 1080×2400 的机器上约 144px，约等于 1.5 行正文高度 —— 与"有意滑动"和
 * "手指抖动"之间的自然分界一致。
 */
private const val TOOLBAR_AUTO_HIDE_THRESHOLD_DP = 48

/**
 * 工具栏无操作自动隐藏的延时（0.0.2 需求 7 第 3 条：约 3 秒）。
 *
 * 3 秒足够用户看清工具栏并决定点哪个按钮（Material 的 tooltip/短提示也是这个量级），
 * 又不会让工具栏长期占用阅读空间。
 */
private const val TOOLBAR_AUTO_HIDE_DELAY_MS = 3000L

/**
 * 选择高亮/手柄的着色必须来自「阅读器当前背景 vs 前景」的对比，而不是盲用应用级
 * MaterialTheme.primary：应用是浅色主题时 primary 是深色，在读者切到 Dark/AMOLED
 * 后会变成深色手柄压在深色纸面上（几乎看不见）；反过来也不行。这里在 primary 对
 * 当前阅读背景对比不足 3:1 时退回阅读器前景色，保证所有阅读主题下都清晰可辨。
 */
private fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

data class ReaderChapter(
    val title: String,
    val filePath: String,
    val startOffset: Int,
    val endOffset: Int,
    val internalHref: String? = null,
    val read: Boolean = false,
    val position: Double = 0.0,
)

/** A single piece of rendered chapter content (a text paragraph or an inline image). */
sealed interface ChapterItem {
    /**
     * A text block carrying the structured XHTML info: [headingLevel] (1..6, 0 = body),
     * [blockType] (paragraph/heading/list/quote/hr), [listMarker], [indentLevel],
     * [anchors] (jump targets), [links] (clickable ranges) and the computed CSS [style].
     */
    data class Text(
        val text: String,
        val isHeading: Boolean = false,
        val headingLevel: Int = if (isHeading) 1 else 0,
        val blockType: BlockType = if (isHeading) BlockType.HEADING else BlockType.PARAGRAPH,
        val listMarker: String? = null,
        val indentLevel: Int = 0,
        val anchors: List<String> = emptyList(),
        val links: List<eu.kanade.tachiyomi.data.novel.epub.TextLink> = emptyList(),
        val style: EpubTextStyle = EpubTextStyle.NONE,
    ) : ChapterItem
    data class Image(val bytes: ByteArray) : ChapterItem
}

/** Maps a parsed EPUB block to the reader's [ChapterItem], preserving the structured info. */
private fun EpubContent.toChapterItem(): ChapterItem = when (this) {
    is EpubContent.Text -> ChapterItem.Text(
        text = text,
        isHeading = isHeading,
        headingLevel = headingLevel,
        blockType = blockType,
        listMarker = listMarker,
        indentLevel = indentLevel,
        anchors = anchors,
        links = links,
        style = style,
    )
    is EpubContent.Image -> ChapterItem.Image(bytes)
}

/** A loaded chapter in the continuous reading window. */
data class LoadedChapter(
    val index: Int,
    val title: String,
    val items: List<ChapterItem>,
)

private data class ViewMarksInput(
    val spec: ChapterSpec?,
    val highlights: List<tachiyomi.domain.novel.annotation.NovelHighlight>,
    val notes: List<tachiyomi.domain.novel.annotation.NovelNoteMark>,
    val bookmarks: List<tachiyomi.domain.novel.annotation.NovelBookmarkMark>,
    val index: Int,
    val novel: Novel?,
)

/**
 * 搜索命中后的精确落点请求（ViewModel 侧表示）。
 *
 * [ordinal] 是目标章节里**文本块**的下标（图片块不计，与搜索索引同一口径）；
 * [textPrefix] 是该段落开头的一小段原文，用于在视图侧复核落点没被排版/内容变化带歪；
 * [fallbackFraction] 是该段落在本章的估算位置，只有在序号与前缀都对不上时才使用，
 * 保证「宁可落点差一点，也不能落到错误的章节/正文」。
 *
 * 视图侧对应 `NovelPagedView.SegmentLanding`（在视图文件里定义，避免 ViewModel 依赖 View）。
 */
data class ReaderLanding(
    val ordinal: Int,
    val textPrefix: String,
    val fallbackFraction: Float,
)

/**
 * ViewModel 侧落点 → 视图侧落点。
 *
 * 两个类型在各自模块里定义（ViewModel 不依赖 View，View 不依赖 ViewModel），字段完全一致，
 * 这里只做一次显式转换，避免把 `NovelPagedView.SegmentLanding` 泄漏进 ViewModel 层。
 */
private fun ReaderLanding.toSegmentLanding(): SegmentLanding =
    SegmentLanding(ordinal = ordinal, textPrefix = textPrefix, fallbackFraction = fallbackFraction)

/**
 * Whether reaching the end of chapter [index] should be credited as one completed chapter.
 *
 * Two independent reasons to skip the credit:
 *  - the chapter was already read in a previous session ([chapterRead], from the persisted
 *    `novel_chapters.read` flag snapshotted by `loadChapters`);
 *  - the chapter was already credited earlier in THIS session ([alreadyCredited]), because
 *    [chapterRead] is a snapshot and does not update when a chapter is marked read.
 *
 * Extracted as a pure function so the "credit exactly once" rule is directly unit-testable.
 */
internal fun shouldCreditChapterCompletion(
    chapterRead: Boolean,
    index: Int,
    alreadyCredited: Set<Int>,
): Boolean = !chapterRead && index !in alreadyCredited

/**
 * 阅读器的启动来源 —— 决定**退出阅读器后返回哪一层**。
 *
 * 为什么要显式记录而不是"判断当前页面名"：需求五明确禁止按页面名硬编码返回目标，因为
 * 同一份阅读器会被多个入口复用，返回目标取决于**用户是怎么进来的**，而不是"上一页叫什么"。
 *
 * **注意**：按用户最终要求，**任何入口退出阅读器都回到小说主界面**（书库），
 * 因此本枚举已不影响"返回几层"。它保留下来是为了记录"为什么进来"，供将来需要区分
 * （例如从搜索结果进来时想保留搜索页）时使用。
 *
 * 枚举里只保留**实际会被构造**的值 —— 之前有一个 `START_READING` 取值在行为统一后
 * 变成了死代码（没有任何地方构造它），已删除，避免后人误以为它还有独立语义。
 */
enum class NovelReaderEntry {
    /** 顶部「继续阅读」/ 右下角悬浮「继续阅读」：恢复上次位置。 */
    RESUME,

    /** 在目录里点了某个章节/叶子。 */
    TOC_CHAPTER,

    /** 全库搜索结果跨书跳转。 */
    SEARCH_HIT,

    /** 仪表盘「继续阅读」等外部入口。 */
    EXTERNAL,
}

class NovelReaderScreen(
    private val novelId: Long,
    private val initialChapterHref: String? = null,
    /**
     * 详情页目录点击的目标章节下标（0-based，对应阅读器自己的章节列表）。
     *
     * TXT 单文件的每一章共用同一个 `relativePath`，因此不能靠 href 定位章节 —— 旧实现
     * 上传 href，阅读器只在 EPUB 的 `internalHref` 上匹配，TXT 点任何章节都会落回
     * 「上次阅读位置」。这里显式传下标，TXT/目录型小说都能精确跳转。
     */
    private val initialChapterIndex: Int? = null,
    /** 由全库搜索结果跨书进入时的命中章节（0-based）。 */
    private val initialHitChapterIndex: Int? = null,
    /** 与 [initialHitChapterIndex] 配套的正文块序号（搜索契约：`ChapterDoc.segments` 下标）。 */
    private val initialHitParagraphOrdinal: Int? = null,
    /** 命中段落原文（用于视图侧前缀复核，防止序号失效时落错段）。 */
    private val initialHitParagraphText: String? = null,
    /** 命中段落的章内估算位置（序号/前缀都失配时兜底）。 */
    private val initialHitFallbackFraction: Float = 0f,
    /** 启动来源；决定退出阅读器时返回哪一层（见 [NovelReaderEntry]）。 */
    private val entry: NovelReaderEntry = NovelReaderEntry.EXTERNAL,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<NovelReaderViewModel>(
            factory = NovelReaderViewModel.Factory,
            extras = CreationExtras {
                set(NovelReaderViewModel.NOVEL_ID_KEY, novelId)
                set(NovelReaderViewModel.INITIAL_CHAPTER_KEY, initialChapterHref)
                set(NovelReaderViewModel.INITIAL_CHAPTER_INDEX_KEY, initialChapterIndex)
                set(NovelReaderViewModel.INITIAL_HIT_INDEX_KEY, initialHitChapterIndex)
                set(NovelReaderViewModel.INITIAL_HIT_ORDINAL_KEY, initialHitParagraphOrdinal)
                set(NovelReaderViewModel.INITIAL_HIT_TEXT_KEY, initialHitParagraphText)
                set(NovelReaderViewModel.INITIAL_HIT_FRACTION_KEY, initialHitFallbackFraction)
            },
        )

        /**
         * 退出阅读器的**唯一**实现：阅读器内返回按钮与 Android 系统返回键都必须走这里。
         *
         * 之前系统返回键走 Voyager 默认的单层 pop()，而内置返回按钮走下面这套按来源判定的
         * 逻辑 —— 两者行为不一致（需求五明确要求一致）。用同一个 lambda 消掉这个分歧。
         *
         * **返回目标由进入来源决定**（用户最终口径）：
         *  - 在目录里点了某个章节进来 → 退出必须回到**这本书的目录/详情页**，
         *    并且目录展开状态与滚动位置保持原样；
         *  - 通过「继续阅读」悬浮按钮（或顶部按钮）进来 → 退出回到**小说书库主界面**；
         *  - 搜索结果/仪表盘等外部入口 → 也回书库。
         *
         * 曾经为了满足"按钮进入后回主界面"而把**所有**入口统一成回书库，结果把
         * "点章节退出回目录页"也一并弄坏了 —— 那是一次过度修正，现按来源重新分流。
         */
        val exitReader: () -> Unit = {
            viewModel.flush()
            when (entry) {
                // 目录点章节：只弹出阅读器本身 → 落到上一层，即该书的目录/详情页。
                // Voyager 会复用同一个 NovelDetailScreen 实例，因此展开状态与滚动位置
                // 天然保留，不会重建页面。
                NovelReaderEntry.TOC_CHAPTER -> navigator.pop()
                // 「继续阅读」按钮 / 搜索命中 / 外部入口：连同详情页一起退掉，回书库。
                else -> navigator.popUntil { screen ->
                    screen !is NovelReaderScreen && screen !is NovelDetailScreen
                }
            }
        }
        // 系统返回键：Voyager 的 Screen 默认不拦截，这里显式接管，保证与内置按钮同源。
        BackHandler(enabled = true, onBack = exitReader)

        val novel by viewModel.novel.collectAsStateWithLifecycle()
        val chapters by viewModel.chapters.collectAsStateWithLifecycle()
        val tocTree by viewModel.tocTree.collectAsStateWithLifecycle()
        val tocExpanded by viewModel.tocExpanded.collectAsStateWithLifecycle()
        val currentIndex by viewModel.currentIndex.collectAsStateWithLifecycle()
        val currentSpec by viewModel.currentSpec.collectAsStateWithLifecycle()
        val prevSpec by viewModel.prevSpec.collectAsStateWithLifecycle()
        val nextSpec by viewModel.nextSpec.collectAsStateWithLifecycle()
        val contentGeneration by viewModel.contentGeneration.collectAsStateWithLifecycle()
        val loading by viewModel.loading.collectAsStateWithLifecycle()
        val error by viewModel.error.collectAsStateWithLifecycle()

        val font by viewModel.fontSize.collectAsStateWithLifecycle()
        // 显示值（滑块与数字，每帧跟手）
        val lineHeight by viewModel.lineHeight.collectAsStateWithLifecycle()
        val paragraphSpacing by viewModel.paragraphSpacing.collectAsStateWithLifecycle()
        // 排版值（正文实际按它重排，节流推进以保证拖动流畅）
        val layoutLineHeight by viewModel.layoutLineHeight.collectAsStateWithLifecycle()
        val layoutParagraphSpacing by viewModel.layoutParagraphSpacing.collectAsStateWithLifecycle()
        // 断行参数的排版值：正文按它们重排（显示值只给滑块/数字），避免拖动期间
        // 每帧写偏好 → 监听器 → 整页重组 → 三章排版重启的连锁卡顿。
        val layoutFontSize by viewModel.layoutFontSize.collectAsStateWithLifecycle()
        val layoutHorizontalPadding by viewModel.layoutHorizontalPadding.collectAsStateWithLifecycle()
        val layoutFirstLineIndent by viewModel.layoutFirstLineIndent.collectAsStateWithLifecycle()
        val layoutLetterSpacing by viewModel.layoutLetterSpacing.collectAsStateWithLifecycle()
        val horizontalPadding by viewModel.horizontalPadding.collectAsStateWithLifecycle()
        val theme by viewModel.theme.collectAsStateWithLifecycle()
        val keepScreenOn by viewModel.keepScreenOn.collectAsStateWithLifecycle()
        val fullscreen by viewModel.fullscreen.collectAsStateWithLifecycle()
        val textAlign by viewModel.textAlign.collectAsStateWithLifecycle()
        val firstLineIndent by viewModel.firstLineIndent.collectAsStateWithLifecycle()
        val letterSpacing by viewModel.letterSpacing.collectAsStateWithLifecycle()
        val fontFamily by viewModel.fontFamily.collectAsStateWithLifecycle()
        val customBackground by viewModel.customBackground.collectAsStateWithLifecycle()
        val customForeground by viewModel.customForeground.collectAsStateWithLifecycle()
        val autoPage by viewModel.autoPage.collectAsStateWithLifecycle()
        val autoPageIntervalMs by viewModel.autoPageIntervalMs.collectAsStateWithLifecycle()
        val autoScroll by viewModel.autoScroll.collectAsStateWithLifecycle()
        val autoScrollSpeed by viewModel.autoScrollSpeed.collectAsStateWithLifecycle()
        val tapPageTurn by viewModel.tapPageTurn.collectAsStateWithLifecycle()
        val underlineStyle by viewModel.underlineStyle.collectAsStateWithLifecycle()
        val conversionMode by viewModel.conversionMode.collectAsStateWithLifecycle()
        val pinyinAnnotation by viewModel.pinyinAnnotation.collectAsStateWithLifecycle()
        // 「滑动自动隐藏工具栏」开关（0.0.2 需求 7 补充）：与其它阅读偏好同一套 collect 方式，
        // 值来自持久化的 Preference，因此退出阅读/重启应用后仍然生效。
        val toolbarSwipeAutoHide by viewModel.toolbarSwipeAutoHide.collectAsStateWithLifecycle()
        // P1-3：正文菜单里的编码覆盖（override=用户选择，effective=实际生效的编码名）。
        val encodingOverride by viewModel.encodingOverride.collectAsStateWithLifecycle()
        val effectiveEncoding by viewModel.effectiveEncoding.collectAsStateWithLifecycle()

        NovelReaderContent(
            viewModel = viewModel,
            novel = novel,
            chapters = chapters,
            tocTree = tocTree,
            tocExpanded = tocExpanded,
            currentIndex = currentIndex,
            currentSpec = currentSpec,
            prevSpec = prevSpec,
            nextSpec = nextSpec,
            contentGeneration = contentGeneration,
            loading = loading,
            error = error,
            pendingFraction = viewModel.pendingFraction,
            overallProgress = viewModel.overallProgress,
            font = font,
            lineHeight = lineHeight,
            paragraphSpacing = paragraphSpacing,
            layoutLineHeight = layoutLineHeight,
            layoutParagraphSpacing = layoutParagraphSpacing,
            layoutFontSize = layoutFontSize,
            layoutHorizontalPadding = layoutHorizontalPadding,
            layoutFirstLineIndent = layoutFirstLineIndent,
            layoutLetterSpacing = layoutLetterSpacing,
            horizontalPadding = horizontalPadding,
            theme = theme,
            keepScreenOn = keepScreenOn,
            fullscreen = fullscreen,
            textAlign = textAlign,
            firstLineIndent = firstLineIndent,
            letterSpacing = letterSpacing,
            fontFamily = fontFamily,
            customBackground = customBackground,
            customForeground = customForeground,
            autoPage = autoPage,
            autoPageIntervalMs = autoPageIntervalMs,
            autoScroll = autoScroll,
            autoScrollSpeed = autoScrollSpeed,
            tapPageTurn = tapPageTurn,
            underlineStyle = underlineStyle,
            conversionMode = conversionMode,
            pinyinAnnotation = pinyinAnnotation,
            toolbarSwipeAutoHide = toolbarSwipeAutoHide,
            onBack = exitReader,
            onOpenChapter = { index -> viewModel.openChapter(index) },
            onOpenTocNode = viewModel::openTocNode,
            onLinkClick = viewModel::onLinkClick,
            onPrevious = viewModel::previous,
            onNext = viewModel::next,
            onPositionChange = viewModel::onPositionChange,
            onTakeInitialFraction = viewModel::takePendingInitialFraction,
            onTakeReplayFraction = viewModel::takeReplayFraction,
            onTakeInitialAnchor = viewModel::takePendingInitialAnchor,
            onTakeInitialLanding = viewModel::takePendingInitialLanding,
            onChapterRequested = viewModel::onChapterRequested,
            onSeekInChapter = viewModel::seekInChapter,
            onSeekToOverallProgress = viewModel::seekToOverallProgress,
            onOpenSearch = {
                // 进入独立搜索界面：默认范围=当前小说（novelId 与其标题），点中结果后
                // 用 pop 回到阅读器再定位，保证只存在一个阅读器实例、进度不丢。
                viewModel.flush()
                navigator.push(
                    NovelSearchScreen(
                        novelId = novelId,
                        novelTitle = novel?.title,
                        onOpenHit = { hit ->
                            navigator.pop()
                            if (hit.novelId == novelId) {
                                // 默认范围（当前小说）：直接在本阅读器内定位，进度/章节状态原地更新。
                                viewModel.openSearchHit(
                                    chapterIndex = hit.chapterIndex,
                                    paragraphOrdinal = hit.paragraphOrdinal,
                                    paragraphText = hit.paragraphText,
                                    fallbackFraction = hit.withinChapterFraction,
                                )
                            } else {
                                // 全库范围命中其它小说：当前 ViewModel 绑定的是另一本书的章节表，
                                // 绝不能把它的 chapterIndex 套进来（会落到完全错误的章节）。
                                // 改为开一个新的阅读器实例，并把命中信息作为初始定位参数带过去。
                                navigator.pop()
                                navigator.push(
                                    NovelReaderScreen(
                                        novelId = hit.novelId,
                                        initialHitChapterIndex = hit.chapterIndex,
                                        initialHitParagraphOrdinal = hit.paragraphOrdinal,
                                        initialHitParagraphText = hit.paragraphText,
                                        initialHitFallbackFraction = hit.withinChapterFraction,
                                        entry = NovelReaderEntry.SEARCH_HIT,
                                    ),
                                )
                            }
                        },
                        onBack = { navigator.pop() },
                    ),
                )
            },
            onFlush = viewModel::flush,
            onRetry = viewModel::retry,
            onFontChange = viewModel::setFont,
            onLineHeightChange = viewModel::setLineHeight,
            onParagraphSpacingChange = viewModel::setParagraphSpacing,
            onTypographyCommit = viewModel::commitTypography,
            onHorizontalPaddingChange = viewModel::setHorizontalPadding,
            onThemeChange = viewModel::setTheme,
            onKeepScreenOnChange = viewModel::setKeepScreenOn,
            onFullscreenChange = viewModel::setFullscreen,
            onTextAlignChange = viewModel::setTextAlign,
            onFirstLineIndentChange = viewModel::setFirstLineIndent,
            onLetterSpacingChange = viewModel::setLetterSpacing,
            onFontFamilyChange = viewModel::setFontFamily,
            onAutoPageChange = viewModel::setAutoPage,
            onAutoPageIntervalChange = viewModel::setAutoPageInterval,
            onAutoScrollChange = viewModel::setAutoScroll,
            onAutoScrollSpeedChange = viewModel::setAutoScrollSpeed,
            onTapPageTurnChange = viewModel::setTapPageTurn,
            onUnderlineStyleChange = viewModel::setUnderlineStyle,
            onConversionModeChange = viewModel::setConversionMode,
            onPinyinAnnotationChange = viewModel::setPinyinAnnotation,
            onToolbarSwipeAutoHideChange = viewModel::setToolbarSwipeAutoHide,
            encodingOverride = encodingOverride,
            effectiveEncoding = effectiveEncoding,
            onEncodingOverrideChange = viewModel::setEncodingOverride,
            onToggleTocNode = viewModel::toggleTocNode,
            onRevealToc = viewModel::revealTocFor,
        )

        // 阅读时长只统计真正处于前台阅读的时间：进入前台开始计时，离开前台立即结算。
        //
        // 两个必须处理的事实：
        // 1. 小说阅读器是同一 Activity 内 push 出来的 Screen，本 effect 挂载时宿主已经处于
        //    STARTED/RESUMED，不会再有 ON_START → 挂载时按当前状态补一次 onReaderEntered。
        // 2. 小说实体是异步加载的（initialize() 里才有 _novel），首次挂载时还是 null。用
        //    `novel?.id` 作为 key，等实体就绪后重新执行一次；此时 tracker 会以相同 target
        //    幂等返回，不会重复开段。
        val lifecycleOwner = LocalLifecycleOwner.current
        val novelId = novel?.id
        DisposableEffect(lifecycleOwner, novelId) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.onReaderEntered()
                    Lifecycle.Event.ON_STOP -> viewModel.onReaderLeft()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            if (novelId != null && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                viewModel.onReaderEntered()
            }
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                // 换 key（实体就绪）重挂载时也会走到这里；tracker 的结算幂等，不会丢也不会重。
                viewModel.onReaderLeft()
            }
        }
    }
}

class NovelReaderViewModel(
    private val novelId: Long,
    /** When set (EPUB detail-screen chapter tap), the reader opens this chapter (href) instead of resuming. */
    private val initialChapterHref: String? = null,
    /** Exact chapter index passed by the detail screen (works for TXT/folder novels too). */
    private val initialChapterIndex: Int? = null,
    /**
     * 由全库搜索结果跨书进入：命中章节下标 / 正文块序号 / 段落原文 / 章内估算位置。
     * 命中信息优先于「恢复上次阅读位置」，否则用户点了结果却回到上次停下的地方。
     */
    private val initialHitChapterIndex: Int? = null,
    private val initialHitParagraphOrdinal: Int? = null,
    private val initialHitParagraphText: String? = null,
    private val initialHitFallbackFraction: Float = 0f,
    private val repository: NovelRepository = Injekt.get(),
    private val readerPreferences: NovelReaderPreferences = Injekt.get(),
    private val cache: NovelContentCache = Injekt.get(),
    private val context: android.content.Context = Injekt.get(),
    private val localLibraryRoot: LocalLibraryRoot = Injekt.get(),
    private val readingTimeTracker: ReadingTimeTracker = Injekt.get(),
    private val tocExpansionStore: NovelTocExpansionStore = Injekt.get(),
) : ViewModel() {

    private val _novel = MutableStateFlow<Novel?>(null)
    val novel: StateFlow<Novel?> = _novel.asStateFlow()

    private val _chapters = MutableStateFlow<List<ReaderChapter>>(emptyList())
    val chapters: StateFlow<List<ReaderChapter>> = _chapters.asStateFlow()

    /** 目录树（共享 [NovelTocNode]：EPUB 保留原始层级；TXT/目录小说为无层级的叶子列表）。 */
    private val _tocTree = MutableStateFlow<List<NovelTocNode>>(emptyList())
    val tocTree: StateFlow<List<NovelTocNode>> = _tocTree.asStateFlow()

    /** 已展开的目录节点路径集合（按 [NovelTocNode.path]，跨目录开关保持）。 */
    private val _tocExpanded = MutableStateFlow<Set<String>>(emptySet())
    val tocExpanded: StateFlow<Set<String>> = _tocExpanded.asStateFlow()

    /** EPUB 原始 TOC 树（spine 兜底时为 null），由 [loadChapters] 填充后构建 [tocTree]。 */
    private var epubTocTree: List<EpubTocNode>? = null

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val chapterCache = mutableMapOf<Int, LoadedChapter>()
    private val specCache = mutableMapOf<Int, ChapterSpec>()

    /**
     * Content blocks (image + optional short caption) of the leading cover page(s) dropped by
     * [loadChapters]; prepended to the first real chapter so the cover renders as the first block
     * of a continuous strip instead of a degenerate one-image chapter.
     */
    private var leadingCoverItems: List<ChapterItem> = emptyList()

    /** 每章最近一次阅读位置（0..1），切回该章时恢复，而不是总回到章首。 */
    private val chapterFractions = mutableMapOf<Int, Float>()
    private var seekJob: Job? = null

    /** Neighbor chapters currently being loaded (dedupes concurrent preloads on rapid crossings). */
    private val neighborLoads = mutableSetOf<Int>()

    /**
     * Chapters already credited with a completion in THIS reading session.
     *
     * [ReaderChapter.read] is a snapshot taken by `loadChapters`, so after a chapter is marked read
     * the in-memory flag stays `false` until the novel is reopened. Without this set, scrolling
     * back over a chapter already credited (or crossing its end twice) would credit the same
     * chapter to the reading statistics again. Cleared by [retry] because that re-runs the load.
     */
    private val creditedChapters = mutableSetOf<Int>()

    /**
     * 已读章节下标（`novel_chapters.read` 的内存投影）。
     *
     * [ReaderChapter.read] 是 [loadChapters] 的快照；本会话新读完一章时同步更新这里，
     * 整体进度即可按最新已读记录增长。它和当前打开章节 [_currentIndex] 完全独立。
     */
    private val readChapterIndices = mutableSetOf<Int>()

    /** 按阅读顺序第一个还没有读完的章节；全部读完时为 null。 */
    private var firstUnreadChapterIndex: Int? = null

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    // 与 LocalLibraryRoot 保持一致：novelLibraryRoot 未显式设置时回退到默认存储目录，
    // 否则默认配置（未设置小说 root）下列表能扫描到小说但阅读器打不开文件。
    private val rootUri = MutableStateFlow(localLibraryRoot.getRootUri())

    /**
     * 字号 / 左右边距 / 首行缩进 / 字间距的**显示值**（滑块与数字，每帧跟手）。
     *
     * 与行距 / 段距采用同一套架构（显示值 → 节流的排版值 → 防抖落盘）。这四个参数与行距
     * 的区别是它们**影响断行**（必须整章重排，而不仅是重算几何），所以历史上直接写
     * SharedPreferences——但那条链路是"每帧一次磁盘写 + 监听器 + 整页重组 + 三章排版重启"，
     * 拖动期间持续掉帧（审计 P-1）。现在拖动期间只动内存状态，落盘合并到静默后一次。
     */
    private val _fontSize = MutableStateFlow(readerPreferences.fontSize.get())
    val fontSize: StateFlow<Int> = _fontSize.asStateFlow()

    private val _horizontalPadding = MutableStateFlow(readerPreferences.horizontalPadding.get())
    val horizontalPadding: StateFlow<Int> = _horizontalPadding.asStateFlow()

    private val _firstLineIndent = MutableStateFlow(readerPreferences.firstLineIndent.get())
    val firstLineIndent: StateFlow<Int> = _firstLineIndent.asStateFlow()

    private val letterSpacingFlow = MutableStateFlow(readerPreferences.letterSpacing.get())
    val letterSpacing: StateFlow<Int> = letterSpacingFlow.asStateFlow()

    /**
     * 行距 / 段落间距的**显示值**（大整数标度，见 [NovelTypography]）。
     *
     * 拖动滑块时它每帧更新，所以滑块和数字完全跟手。
     *
     * 为什么不直接用 `readerPreferences.lineHeight.stateIn(...)`：每次变化都写
     * SharedPreferences 会造成一串连锁代价（同步磁盘 IO → 监听器 → keyFlow → 整页重组 →
     * 重建 ChapterDoc），一帧做不完。
     */
    private val lineSpacingFlow = MutableStateFlow(readerPreferences.lineHeight.get())
    val lineHeight: StateFlow<Int> = lineSpacingFlow.asStateFlow()

    private val _paragraphSpacing = MutableStateFlow(readerPreferences.paragraphSpacing.get())
    val paragraphSpacing: StateFlow<Int> = _paragraphSpacing.asStateFlow()

    /**
     * 行距 / 段落间距的**排版值**：正文实际按它重排。
     *
     * 与显示值分开是为了**节流**：重排一章的 StaticLayout 需要上百毫秒，远超一帧的 16ms 预算。
     * 如果每帧都重排，拖动会掉到个位数帧率（比"松手才更新"更卡）。所以：
     *
     * - 显示值每帧变（滑块跟手、数字实时）；
     * - 排版值最多每 [TYPOGRAPHY_LAYOUT_THROTTLE_MS] 更新一次 —— 拖动几百毫秒的手势里能看到
     *   3~5 次正文刷新，观感就是"跟着手指实时变化"；
     * - 松手 / 退出时调用 [commitTypography]，把排版值立即同步到最终值，保证**最终结果精确**，
     *   不会停在某个中间节流值上。
     */
    private val layoutLineSpacingFlow = MutableStateFlow(readerPreferences.lineHeight.get())
    val layoutLineHeight: StateFlow<Int> = layoutLineSpacingFlow.asStateFlow()

    private val layoutParagraphSpacingFlow = MutableStateFlow(readerPreferences.paragraphSpacing.get())
    val layoutParagraphSpacing: StateFlow<Int> = layoutParagraphSpacingFlow.asStateFlow()

    /**
     * 字号 / 边距 / 缩进 / 字间距的**排版值**：正文实际按它整章重排。
     *
     * 与行距/段距的排版流同构：拖动滑块时显示值每帧变，排版值由 [scheduleLayoutTypography]
     * 的 in-flight 守卫合并推进；松手时 [commitTypography] 立即对齐，最终版式精确。
     */
    private val _layoutFontSize = MutableStateFlow(readerPreferences.fontSize.get())
    val layoutFontSize: StateFlow<Int> = _layoutFontSize.asStateFlow()

    private val _layoutHorizontalPadding = MutableStateFlow(readerPreferences.horizontalPadding.get())
    val layoutHorizontalPadding: StateFlow<Int> = _layoutHorizontalPadding.asStateFlow()

    private val _layoutFirstLineIndent = MutableStateFlow(readerPreferences.firstLineIndent.get())
    val layoutFirstLineIndent: StateFlow<Int> = _layoutFirstLineIndent.asStateFlow()

    private val _layoutLetterSpacing = MutableStateFlow(readerPreferences.letterSpacing.get())
    val layoutLetterSpacing: StateFlow<Int> = _layoutLetterSpacing.asStateFlow()

    /** 防抖落盘任务：拖动期间反复改动只保留最后一次写盘。 */
    private var typographyPersistJob: Job? = null

    /** 节流重排任务：保证上一轮重排跑完 + 间隔够久，才开始下一轮。 */
    private var typographyLayoutJob: Job? = null

    val theme = readerPreferences.theme.stateIn(viewModelScope)
    val keepScreenOn = readerPreferences.keepScreenOn.stateIn(viewModelScope)
    val fullscreen = readerPreferences.fullscreen.stateIn(viewModelScope)
    val textAlign = readerPreferences.textAlign.stateIn(viewModelScope)
    val fontFamily = readerPreferences.fontFamily.stateIn(viewModelScope)
    val customBackground = readerPreferences.customBackground.stateIn(viewModelScope)
    val customForeground = readerPreferences.customForeground.stateIn(viewModelScope)
    val autoPage = readerPreferences.autoPage.stateIn(viewModelScope)
    val autoPageIntervalMs = readerPreferences.autoPageIntervalMs.stateIn(viewModelScope)
    val autoScroll = readerPreferences.autoScroll.stateIn(viewModelScope)
    val autoScrollSpeed = readerPreferences.autoScrollSpeed.stateIn(viewModelScope)
    val tapPageTurn = readerPreferences.tapPageTurn.stateIn(viewModelScope)
    val underlineStyle = readerPreferences.underlineStyle.stateIn(viewModelScope)
    val conversionMode = readerPreferences.conversionMode.stateIn(viewModelScope)
    val pinyinAnnotation = readerPreferences.pinyinAnnotation.stateIn(viewModelScope)

    /**
     * 「滑动自动隐藏工具栏」开关（0.0.2 需求 7 补充）。
     *
     * 与其它阅读偏好同一套 stateIn 用法：写值走 Preference，退出阅读/重启应用后仍然生效。
     */
    val toolbarSwipeAutoHide = readerPreferences.toolbarSwipeAutoHide.stateIn(viewModelScope)

    /** Shared text-anchor repository controller for lookup pinyin, highlights, notes and bookmarks. */
    val annotations = ReaderAnnotationController(
        novelId = novelId,
        scope = viewModelScope,
        context = context,
    )

    private var suppressCompletionOnce: Boolean = false

    /**
     * Navigates to an anchor's verified text position. Never paints unverified ranges: if quote/context
     * recovery fails, bookmarks/highlights fall back to view position only and notify the user.
     */
    fun jumpToAnchor(
        anchor: tachiyomi.domain.novel.annotation.TextAnchorV1,
        flashColorArgb: Int,
        allowFractionFallback: Boolean = true,
    ) {
        viewModelScope.launch {
            val novel = _novel.value ?: return@launch
            val chapterList = _chapters.value
            val targetIndex = ReaderAnnotationUiLogic.candidateChapterIndex(
                anchor = anchor,
                novelFormat = novel.format,
                novelType = novel.type,
                chapters = chapterList,
            )
            if (targetIndex !in chapterList.indices) {
                annotations.emitFeedback(context.stringResource(MR.strings.novel_anchor_orphaned))
                return@launch
            }
            suppressCompletionOnce = true
            val targetSpec = try {
                if (targetIndex == _currentIndex.value && _currentSpec.value?.index == targetIndex) {
                    _currentSpec.value
                } else {
                    flush()
                    seekJob?.cancel()
                    val loaded = getOrBuildSpec(targetIndex, chapterList) ?: return@launch
                    val f = anchor.fallbackFraction.coerceIn(0f, 1f)
                    pendingInitialFraction = f
                    pendingInitialAnchor = null
                    pendingInitialLanding = null
                    pendingReplayFraction = null
                    _currentIndex.value = targetIndex
                    chapterFractions[targetIndex] = f
                    _pendingFraction.value = f
                    _currentSpec.value = loaded
                    _contentGeneration.value += 1
                    refreshNeighborSpecs(targetIndex, chapterList)
                    loaded
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                annotations.emitFeedback(e.message ?: context.stringResource(MR.strings.novel_anchor_orphaned))
                return@launch
            }

            val resolved = annotations.resolveOne(anchor, targetSpec)
            val first = resolved.firstRange
            if (first != null && resolved.status != tachiyomi.domain.novel.annotation.AnchorResolutionStatus.ORPHANED) {
                annotations.postJump(
                    ExactJumpRequest(
                        token = 0L,
                        chapterIndex = targetIndex,
                        segmentIndex = first.block,
                        rawOffsetInBody = first.rawStart,
                        flashSpans = ReaderAnnotationUiLogic.toViewRanges(resolved.ranges, flashColorArgb),
                        fallbackFraction = anchor.fallbackFraction.coerceIn(0f, 1f),
                    ),
                )
            } else {
                annotations.postJump(
                    ExactJumpRequest(
                        token = 0L,
                        chapterIndex = targetIndex,
                        segmentIndex = if (allowFractionFallback) -1 else -1,
                        rawOffsetInBody = 0,
                        flashSpans = emptyList(),
                        fallbackFraction = anchor.fallbackFraction.coerceIn(0f, 1f),
                    ),
                )
                annotations.emitFeedback(context.stringResource(MR.strings.novel_jump_position_changed))
            }
        }
    }

    /** 写回开关（Compose 层的 Switch/Checkbox 回调直接调它）。 */
    fun setToolbarSwipeAutoHide(enabled: Boolean) {
        readerPreferences.toolbarSwipeAutoHide.set(enabled)
    }

    private var saveJob: Job? = null
    private var saveScheduled = false

    private val _pendingFraction = MutableStateFlow(0f)

    /** Live fraction (0..1) within the current chapter; exposed for the TOC progress display. */
    val pendingFraction: StateFlow<Float> = _pendingFraction.asStateFlow()

    /**
     * 整本小说的**整体阅读进度**（0..1）—— 底部百分比与落库的 `reading_progress` 的唯一口径。
     *
     * 由 [NovelProgress.nextOverall] 按已读章节记录计算，并保留历史最高值；当前打开章节
     * 只用于判断是否处于尚未读完的阅读前沿。回看已读章节不会降低它。
     */
    private val _overallProgress = MutableStateFlow(0.0)
    val overallProgress: StateFlow<Double> = _overallProgress.asStateFlow()

    /** 按已读章节记录重算整体进度（已读集合/阅读前沿/章内位置变化时调用）。 */
    private fun refreshOverallProgress() {
        val chapters = _chapters.value
        if (chapters.isEmpty()) {
            _overallProgress.value = 0.0
            return
        }
        val index = _currentIndex.value.coerceIn(chapters.indices)
        _overallProgress.value = NovelProgress.nextOverall(
            storedProgress = _overallProgress.value,
            readChapterCount = readChapterIndices.size,
            chapterCount = chapters.size,
            firstUnreadChapterIndex = firstUnreadChapterIndex,
            currentChapterIndex = index,
            currentFraction = _pendingFraction.value,
            currentChapterRead = index in readChapterIndices,
        )
    }

    /** 用一次章节加载的结果重建已读集合与阅读前沿。 */
    private fun setReadChapters(chapters: List<ReaderChapter>) {
        readChapterIndices.clear()
        chapters.forEachIndexed { index, chapter ->
            if (chapter.read) readChapterIndices += index
        }
        firstUnreadChapterIndex = chapters.indices.firstOrNull { it !in readChapterIndices }
    }

    /** 本会话确认读完一章后，立即把该章纳入已读集合并刷新整体进度。 */
    private fun rememberChapterRead(index: Int) {
        readChapterIndices += index
        firstUnreadChapterIndex = _chapters.value.indices.firstOrNull { it !in readChapterIndices }
        refreshOverallProgress()
    }

    // --- Page-based (StaticLayout) reading state ------------------------------------------------

    private val _currentSpec = MutableStateFlow<ChapterSpec?>(null)
    val currentSpec: StateFlow<ChapterSpec?> = _currentSpec.asStateFlow()

    private val notesAndBookmarks: StateFlow<Pair<List<tachiyomi.domain.novel.annotation.NovelNoteMark>, List<tachiyomi.domain.novel.annotation.NovelBookmarkMark>>> =
        combine(annotations.notes, annotations.bookmarks) { nt, bm -> nt to bm }
            .stateIn(viewModelScope, SharingStarted.Eagerly, Pair(emptyList(), emptyList()))

    /** Resolved display-independent raw ranges for the currently visible chapter. */
    val viewMarks: StateFlow<ChapterViewMarks> = combine(
        _currentSpec,
        annotations.highlights,
        notesAndBookmarks,
        _currentIndex,
        _novel,
    ) { spec, hl, nb, idx, n -> ViewMarksInput(spec, hl, nb.first, nb.second, idx, n) }
        .map { input ->
            annotations.resolveChapterMarks(
                spec = input.spec,
                chapterIndex = input.index,
                novel = input.novel,
                chapters = _chapters.value,
                allHighlights = input.highlights,
                allNotes = input.notes,
                allBookmarks = input.bookmarks,
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            ChapterViewMarks(emptyList(), emptyList(), emptyList()),
        )

    private val _prevSpec = MutableStateFlow<ChapterSpec?>(null)
    val prevSpec: StateFlow<ChapterSpec?> = _prevSpec.asStateFlow()

    private val _nextSpec = MutableStateFlow<ChapterSpec?>(null)
    val nextSpec: StateFlow<ChapterSpec?> = _nextSpec.asStateFlow()

    /** Bumped on every chapter open/seek so the paged view re-applies the starting fraction. */
    private val _contentGeneration = MutableStateFlow(0)
    val contentGeneration: StateFlow<Int> = _contentGeneration.asStateFlow()

    /** Requested starting fraction (0..1) for the chapter being opened (resume/seek/0). */
    private var pendingInitialFraction: Float? = null

    /**
     * **横竖屏 / 尺寸变化后的位置重放**（0.0.2 需求 2 的设备实测补充）。
     *
     * ## 实测发现的真实缺陷
     *
     * 旋转屏幕会销毁并重建 Activity，`AndroidView.factory` 因此重新执行、创建一个**全新的**
     * `NovelPagedView`。新视图调用 `onTakeInitialFraction()` 时，`pendingInitialFraction`
     * 还停留在**打开这本书时**的值（本次测试是 0f，即章首）—— 于是旋转后正文跳回第一段，
     * 用户看到"转个屏位置就丢了"。
     *
     * 视图内部那套 anchor 还原只覆盖"同一个 View 实例内的尺寸变化"，**覆盖不到 View 实例被
     * 重建**这条路径。这里补的正是这一条：视图从零开始建时，把**刚刚读到的实时位置**
     * （[_pendingFraction]，由 `onScrollFraction` 每次滚动更新）作为起始位置交出去。
     *
     * ## 为什么用 fraction 而不是锚点
     *
     * 重建后新视图还没有任何文档，拿不到"段索引 + 字符偏移"；而旋转后章节内容与
     * 排版参数（字号/行距/边距）都没变，只是列宽变了，fraction 换算回新几何的误差
     * 远小于"直接跳回章首"。视图内部随后仍会用 anchor 做精确对齐
     * （同一实例内的尺寸变化路径）。
     */
    private var pendingReplayFraction: Float? = null

    /**
     * 视图重建（旋转/尺寸变化）时应当使用的起始位置。
     *
     * 与 [takePendingInitialFraction] 的区别：那个是"打开/跳转"的显式请求，用完即清；
     * 这个是"重新建视图时接着上次读"的重放值，优先于它，且同样只消费一次。
     */
    fun takeReplayFraction(): Float? = pendingReplayFraction.also { pendingReplayFraction = null }

    /** Requested XHTML anchor id to land at when opening/seeking (TOC fragment or internal link). */
    private var pendingInitialAnchor: String? = null

    /** Requested exact text-block landing (search hit); null for normal opens/seeks. */
    private var pendingInitialLanding: ReaderLanding? = null

    /** The paged view reads this when it opens a new chapter to position the first page. */
    fun takePendingInitialFraction(): Float? = pendingInitialFraction

    /** The paged view reads (and clears) this when applying an anchor landing position. */
    fun takePendingInitialAnchor(): String? = pendingInitialAnchor.also { pendingInitialAnchor = null }

    /** The paged view reads (and clears) this when applying an exact search-hit landing. */
    fun takePendingInitialLanding(): ReaderLanding? = pendingInitialLanding.also { pendingInitialLanding = null }

    // 注意：启动 initialize() 的 init 块必须放在**全部实例字段之后**（见类末尾靠近 onCleared
    // 的那一个）。放在这里会在 encodingOverrides/largeCache/_encodingOverride/epubParser 等
    // 字段尚未赋值时就启动加载，产生 "overrideOf on a null object reference" 的快速打开竞态。

    private suspend fun initialize() {
        _error.value = null
        _loading.value = true
        // 旧排版刻度（行距 default 1.5 / 段距 default 19 且段距乘行高）一次性迁移到新刻度。
        // 幂等，且必须在下面任何排版参数被读取之前执行，否则用户会先看到旧值的一帧再跳变。
        readerPreferences.migrateTypographyIfNeeded()
        // 迁移可能刚改写了 prefs，而内存状态是在构造期读的（早于迁移），这里必须重新同步，
        // 否则新装用户的第一帧会用"迁移前的默认值"排版，与落盘值不一致。
        // 显示值与排版值都要同步：只同步一个会让滑块数字和正文版式对不上。
        lineSpacingFlow.value = readerPreferences.lineHeight.get()
        _paragraphSpacing.value = readerPreferences.paragraphSpacing.get()
        layoutLineSpacingFlow.value = lineSpacingFlow.value
        layoutParagraphSpacingFlow.value = _paragraphSpacing.value
        try {
            val n = repository.getNovelById(novelId)
            if (n == null) {
                _loading.value = false
                _error.value = "Novel not found (id=$novelId)"
                logcat(LogPriority.ERROR) { "NovelReader: novel not found id=$novelId" }
                return
            }
            logcat(LogPriority.INFO) {
                "NovelReader: open id=$novelId type=${n.type} format=${n.format} path=${n.relativePath}"
            }
            _novel.value = n
            // 旧数据可能只有整本进度；把它作为历史最高值带入，绝不在打开时清零或回退。
            _overallProgress.value = if (n.readingProgress.isFinite()) {
                n.readingProgress.coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            repository.markOpened(n.id)
            lastActiveAt = System.currentTimeMillis()

            if (n.format == NovelFormat.EPUB && n.metadataStatus != MetadataStatus.PARSED) {
                applyEpubMetadata(n)
            }

            val list = loadChapters(n)
            logcat(LogPriority.INFO) { "NovelReader: loaded ${list.size} chapters id=$novelId" }
            _chapters.value = list
            setReadChapters(list)
            buildTocTree(list)
            refreshOverallProgress()
            if (list.isEmpty()) {
                _loading.value = false
                _error.value = "No chapters could be loaded"
                repository.setMetadataStatus(n.id, MetadataStatus.FAILED)
                return
            }
            if (n.metadataStatus == MetadataStatus.FAILED) {
                repository.setMetadataStatus(n.id, MetadataStatus.PENDING)
            }

            // 全库搜索跨书进入时的命中目标（章节下标 / 块序号 / 段落原文 / 估算位置）。
            // 优先级最高：用户点了某条结果，就应当落到那一段，而不是「上次读到哪」。
            val hitIndex = initialHitChapterIndex?.takeIf { it in list.indices }
            val resume = when {
                hitIndex != null -> Resume(
                    hitIndex,
                    (initialHitFallbackFraction).coerceIn(0f, 1f),
                )
                // 详情页目录点章节：显式下标优先（TXT 单文件每章共用一个 relativePath，
                // 用 href 永远只能匹配到第一章）。EPUB 从目录树进来时仍走 href，因为
                // 阅读器会丢弃封面页，两边的章节下标可能相差 1~N。
                initialChapterIndex != null && initialChapterIndex in list.indices -> {
                    Resume(initialChapterIndex, chapterFractions[initialChapterIndex] ?: 0f)
                }
                initialChapterHref != null -> {
                    val i = list.indexOfFirst { it.internalHref == initialChapterHref }
                    if (i >= 0) Resume(i, chapterFractions[i] ?: 0f) else resolveResume(n, list)
                }
                else -> resolveResume(n, list)
            }
            if (hitIndex != null && initialHitParagraphOrdinal != null) {
                pendingInitialLanding = ReaderLanding(
                    ordinal = initialHitParagraphOrdinal,
                    textPrefix = initialHitParagraphText.orEmpty().trim().take(LANDING_PREFIX_CHARS),
                    fallbackFraction = initialHitFallbackFraction.coerceIn(0f, 1f),
                )
            }
            _currentIndex.value = resume.index
            pendingInitialFraction = resume.fraction
            // 恢复阅读：章内 fraction 与整本百分比在同一处初始化，保证首帧底部百分比就是
            // 上次离开时的位置（不是 0%，也不是当前章节的局部进度）。
            _pendingFraction.value = resume.fraction.coerceIn(0f, 1f)
            chapterFractions[resume.index] = _pendingFraction.value
            refreshOverallProgress()
            // 经详情页/目录点击带锚点的章节（href 含 #fragment）时，正文定位到锚点所在块
            // 而不是章首/上次位置。
            pendingInitialAnchor = initialChapterHref?.substringAfter('#', "")?.takeIf { it.isNotBlank() }
            loadCurrentChapterPaged(resume.index)
            _loading.value = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _loading.value = false
            _error.value = e.message ?: e.javaClass.simpleName
            logcat(LogPriority.ERROR, e) { "NovelReader: failed to open id=$novelId" }
        }
    }

    fun retry() {
        _error.value = null
        _loading.value = true
        _novel.value = null
        _chapters.value = emptyList()
        chapterCache.clear()
        // A retry re-runs loadChapters, so the persisted read flags are re-read; the session
        // credit set must not leak across that reload.
        creditedChapters.clear()
        readChapterIndices.clear()
        firstUnreadChapterIndex = null
        _overallProgress.value = 0.0
        epubTocTree = null
        _tocTree.value = emptyList()
        _tocExpanded.value = emptySet()
        viewModelScope.launch { initialize() }
    }

    /**
     * 打开章节 [index]；[anchor] 非空时（目录锚点/内部链接）正文定位到该锚点所在块，
     * 否则恢复到该章上次阅读位置（首次为章首）。
     *
     * [fractionOverride] 非空时用它作为章内落点（整本百分比跳转的反算结果），而不是该章
     * 上次记录的位置 —— 否则「跳到 75%」会被「这章上次读到 20%」覆盖。
     */
    fun openChapter(index: Int, anchor: String? = null, fractionOverride: Float? = null) {
        if (index !in chapters.value.indices) return
        flush()
        seekJob?.cancel()
        _currentIndex.value = index
        // 恢复该章上次阅读位置（若曾读过）；首次进入为 0。跳转时以反算值为准。
        val startFraction = (fractionOverride ?: chapterFractions[index] ?: 0f).coerceIn(0f, 1f)
        pendingInitialFraction = startFraction
        pendingInitialAnchor = anchor
        pendingInitialLanding = null
        // 显式打开章节：上一次滚动留下的"重建重放"值属于**旧位置**，必须作废，
        // 否则重组时它会盖掉本次指定的起始位置（例如点「下一章」却落到目标章一半）。
        pendingReplayFraction = null
        // 章节切换后立刻按新章节 + 该章位置重算整本百分比，不等第一帧滚动回调；
        // 否则切章瞬间底部会短暂显示上一章的进度（用户明确要求「切章后不能重置成局部进度」）。
        _pendingFraction.value = startFraction
        chapterFractions[index] = startFraction
        refreshOverallProgress()
        seekJob = viewModelScope.launch { loadCurrentChapterPaged(index) }
    }

    /**
     * 跳到整本小说的 [progress]（0..1）位置 —— 底部百分比点击输入后调用。
     *
     * 关键设计（用户明确要求「不能简单地把百分比乘以文件字节数」）：
     *  - 先 flush 掉当前进度，避免跳转过程中被上一次位置覆盖；
     *  - 用 [NovelProgress.resolve] 在**真实章节结构**上反算「目标章 + 章内比例」，
     *    章节数与 `_chapters` 完全一致（EPUB 已剔除封面页、TXT 已按识别结果切分）；
     *  - 100% 落到最后一章末尾，0% 落到第一章章首（见 [NovelProgress.resolve] 的边界语义）；
     *  - 跳转后立刻同步 `_currentIndex` / `_pendingFraction` / 整本百分比 / 章节目录状态，
     *    因此目录高亮、页码标题、进度条、底部百分比在同一帧内一致；
     *  - 复用既有 `loadCurrentChapterPaged`（内部有 spec 缓存与相邻章预热），不新增全文解析，
     *    也不为了算总进度重新扫描文件。
     */
    fun seekToOverallProgress(progress: Double) {
        val chapters = _chapters.value
        if (chapters.isEmpty()) return
        flush()
        val target = NovelProgress.resolve(progress, chapters.size)
        openChapter(target.chapterIndex, fractionOverride = target.fraction)
        logcat(LogPriority.INFO) {
            "NovelReader: seek to ${NovelProgress.formatPercent(progress * 100)}% " +
                "-> chapter ${target.chapterIndex + 1}/${chapters.size} @ ${target.fraction}"
        }
    }

    /**
     * 打开搜索命中的准确位置：切到命中章节，并把章内落点定位到命中的那个正文块。
     *
     * [fallbackFraction] 是搜索侧按正文显示宽度估算的章内位置，仅在视图按序号/前缀都
     * 找不到目标块时兜底使用（例如文件在搜索后被外部改动）。
     */
    fun openSearchHit(chapterIndex: Int, paragraphOrdinal: Int, paragraphText: String, fallbackFraction: Float) {
        val chapters = _chapters.value
        if (chapterIndex !in chapters.indices) return
        flush()
        seekJob?.cancel()
        _currentIndex.value = chapterIndex
        pendingInitialFraction = fallbackFraction.coerceIn(0f, 1f)
        // 目标块首部的稳定前缀：去掉首尾空白后取前若干字符，空白归一化，避免同一段落多次
        // 出现时靠序号仍能命中，而序号失配时前缀还能兜底。
        pendingInitialLanding = ReaderLanding(
            ordinal = paragraphOrdinal,
            textPrefix = paragraphText.trim().take(LANDING_PREFIX_CHARS),
            fallbackFraction = fallbackFraction.coerceIn(0f, 1f),
        )
        pendingInitialAnchor = null
        pendingReplayFraction = null
        _pendingFraction.value = fallbackFraction.coerceIn(0f, 1f)
        refreshOverallProgress()
        seekJob = viewModelScope.launch { loadCurrentChapterPaged(chapterIndex) }
    }

    fun onChapterRequested(index: Int, forward: Boolean) {
        val chapters = _chapters.value
        if (index !in chapters.indices) return
        seekJob?.cancel()
        _currentIndex.value = index
        val startFraction = if (forward) 0f else 1f
        pendingInitialFraction = startFraction
        pendingInitialAnchor = null
        pendingInitialLanding = null
        pendingReplayFraction = null
        _pendingFraction.value = startFraction
        chapterFractions[index] = startFraction
        refreshOverallProgress()
        seekJob = viewModelScope.launch { loadCurrentChapterPaged(index) }
    }

    fun previous() = openChapter(currentIndex.value - 1)

    /** Explicit "next chapter" is a completion of the current one even if the last tick was short. */
    fun next() {
        markChapterRead(currentIndex.value)
        // 「下一章」是开始读新章：无论这一章以前读到过哪里，都从章首进入。
        openChapter(currentIndex.value + 1, fractionOverride = 0f)
    }

    // --- TOC tree ------------------------------------------------------------

    /**
     * 由阅读章节列表与（EPUB）原始 TOC 树构建共享目录树（与小说主页导航同一实现，见
     * [buildNovelTocTree]）：保留原始层级、按去掉锚点后的 href 匹配章节、追加未被树覆盖的章节。
     * TXT / 目录小说没有原始层级，直接生成无层级的叶子列表（不人为编造层级）。
     */
    private fun buildTocTree(chapters: List<ReaderChapter>) {
        val leaves = chapters.map { NovelTocLeaf(it.title, it.internalHref) }
        val tree = buildNovelTocTree(epubTocTree, leaves)
        _tocTree.value = tree
        // 恢复该小说已保存的展开状态（首次进入时为空集合 = 全部收缩）。
        // 传入可展开路径集合，顺带丢弃已失效（节点被删除/结构变化）的条目。
        _tocExpanded.value = tocExpansionStore.expandedPaths(novelId, expandableTocPaths(tree))
    }

    /**
     * 展开/折叠一个目录节点（按路径切换，不重置其他分支）。
     *
     * 与小说主页目录**共用同一份持久化状态**（[NovelTocExpansionStore]），因此：
     * 在阅读器里展开的分支，退出到主页目录时仍然是展开的，反之亦然。
     */
    fun toggleTocNode(path: String) {
        val current = _tocExpanded.value
        val next = if (path in current) current - path else current + path
        _tocExpanded.value = next
        tocExpansionStore.setExpandedPaths(novelId, next)
    }

    /**
     * 打开目录时确保当前章节可见：把当前章节所有祖先节点路径并入展开集合
     * （只增不减，不折叠任何用户已展开的分支）。
     */
    fun revealTocFor(index: Int) {
        val ancestors = tocAncestorPathsOf(index)
        if (ancestors.isNotEmpty()) {
            _tocExpanded.value = _tocExpanded.value + ancestors
        }
    }

    /** 当前章节所在叶子节点的全部祖先路径（不含自身）。 */
    private fun tocAncestorPathsOf(index: Int): Set<String> {
        val result = mutableSetOf<String>()
        fun walk(nodes: List<NovelTocNode>): Boolean {
            for (node in nodes) {
                if (node.chapterIndex == index) return true
                if (walk(node.children)) {
                    // 目标在该节点的子树中找到：该节点是当前章节的祖先。
                    result += node.path
                    return true
                }
            }
            return false
        }
        walk(_tocTree.value)
        return result
    }

    /**
     * 打开目录中的一个节点：有阅读目标的节点跳转章节（href 带锚点时定位到锚点所在块），
     * 纯分组节点由 UI 展开/折叠、不会走到这里。
     */
    fun openTocNode(node: NovelTocNode) {
        val index = node.chapterIndex ?: return
        val anchor = node.href?.substringAfter('#', "")?.takeIf { it.isNotBlank() }
        openChapter(index, anchor)
    }

    /**
     * XHTML 内部链接（正文 `<a href=...>`）：`#fragment` 纯锚点 = 当前文件内定位；
     * 相对路径 = 同文件锚点定位或跨文件打开目标章节并定位锚点；未知目标安全降级（不崩溃、不跳转）。
     */
    fun onLinkClick(href: String) {
        val chapters = _chapters.value
        val index = currentIndex.value.coerceIn(chapters.indices)
        val current = chapters.getOrNull(index) ?: return
        val currentHref = current.internalHref
        // 纯片段链接（<a href="#id">）：不解析路径，直接在当前章节内定位锚点。
        if (href.startsWith('#')) {
            val anchor = href.substringAfter('#').takeIf { it.isNotBlank() } ?: return
            pendingInitialFraction = chapterFractions[index] ?: 0f
            pendingInitialAnchor = anchor
            _contentGeneration.value += 1
            return
        }
        val resolved = if (currentHref == null) {
            href
        } else {
            EpubNovelParser.resolveHref(currentHref.substringBeforeLast('/', ""), href)
        }
        val targetFile = resolved.substringBefore('#')
        val anchor = resolved.substringAfter('#', "").takeIf { it.isNotBlank() }
        if (targetFile == currentHref?.substringBefore('#')) {
            // 同一文件内的锚点：不切章，只把正文定位到锚点所在块。
            if (anchor != null) {
                pendingInitialFraction = chapterFractions[index] ?: 0f
                pendingInitialAnchor = anchor
                _contentGeneration.value += 1
            }
            return
        }
        val targetIndex = chapters.indexOfFirst { it.internalHref?.substringBefore('#') == targetFile }
        if (targetIndex >= 0) {
            openChapter(targetIndex, anchor)
        } else {
            logcat(LogPriority.WARN) { "NovelReader: internal link target not found: $resolved" }
        }
    }

    /** Called by the paged view with the derived chapter index + within-chapter fraction. */
    fun onPositionChange(index: Int, fraction: Float) {
        val chapters = _chapters.value
        val previousIndex = _currentIndex.value
        // Fraction of the chapter being left, captured before [onScrollFraction] overwrites it.
        val previousFraction = _pendingFraction.value
        val switched = index in chapters.indices && index != previousIndex
        if (switched) {
            // 只有「向后翻过章末」才算上一章读完；往回翻/中途切换一律不算。
            if (index > previousIndex && previousFraction >= CHAPTER_COMPLETE_FRACTION) {
                markChapterRead(previousIndex)
            }
            _currentIndex.value = index
            readingTimeTracker.onChapterChanged(
                entryId = _novel.value?.id ?: return,
                chapterId = null,
            )
        }
        // Update the live fraction of the (possibly new) current chapter BEFORE persisting, so the
        // immediate save after a chapter switch stores the new chapter with its own position
        // instead of the outgoing chapter's fraction.
        onScrollFraction(fraction)
        if (switched) {
            flush()
            // The view derived the new chapter itself (continuous boundary crossing).
            // Publish its already-built spec as current so setContent does not revert.
            specCache[index]?.let { _currentSpec.value = it }
            refreshNeighborSpecs(index, chapters)
        }
    }

    /**
     * Marks chapter [index] as fully read (`novel_chapters.read`, an existing column) and records
     * one completed chapter for the dashboard statistics.
     *
     * Only called on a genuine "reached the end of the chapter" transition, so re-opening the same
     * chapter never inflates the count. `updateChapterReadState` returns false (silently) when the
     * chapter cannot be identified unambiguously — single-file TXT novels share one
     * `relative_path` for every chapter, in which case we deliberately record nothing rather than
     * mark the wrong chapter. It also never throws, so reading is unaffected either way.
     */
    private fun markChapterRead(index: Int) {
        val chapters = _chapters.value
        if (index !in chapters.indices) return
        val novelId = _novel.value?.id ?: return
        val chapter = chapters[index]
        val position = (chapterFractions[index] ?: 1f).toDouble().coerceIn(0.0, 1.0)
        if (!shouldCreditChapterCompletion(chapter.read || index in readChapterIndices, index, creditedChapters)) {
            return
        }
        readingTimeTracker.onChapterCompleted()
        // Credit immediately (not on write success): the completion really happened, and a
        // transient DB failure must not make a later crossing credit the same chapter twice.
        creditedChapters += index
        // 已读记录与当前章节下标是两套状态：先更新已读集合，让整体进度在这一刻就只增不减；
        // 落库仍由下面的 updateChapterReadState 完成，失败时历史高水位仍能保护已保存的进度。
        rememberChapterRead(index)
        viewModelScope.launch {
            repository.updateChapterReadState(
                novelId = novelId,
                chapterPath = chapter.internalHref ?: chapter.filePath,
                read = true,
                position = position,
                // Single-file TXT gives every chapter the same relative_path; the chapter's index
                // in this list is the scanner's sort_index, which disambiguates them.
                sortIndex = if (chapter.internalHref == null) index.toLong() else null,
            )
        }
    }

    /** Called by the paged view on every scroll tick with the within-chapter fraction (0..1). */
    fun onScrollFraction(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        _pendingFraction.value = f
        chapterFractions[currentIndex.value] = f
        // 同时登记"视图被重建（旋转/尺寸变化）后应当回到哪里"（0.0.2 需求 2）。
        // 视图实例重建时拿不到锚点，只能用这个实时值接着读；见 takeReplayFraction。
        pendingReplayFraction = f
        // 整本百分比与翻页/滚动同一帧更新（不额外重排、不读数据库，纯算术）。
        refreshOverallProgress()
        if (!saveScheduled) {
            saveScheduled = true
            saveJob = viewModelScope.launch {
                delay(800)
                saveScheduled = false
                flush()
            }
        }
    }

    /** Loads the chapter [index] and publishes its render spec (text + decoded images). */
    private suspend fun loadCurrentChapterPaged(index: Int) {
        val chapters = _chapters.value
        if (index !in chapters.indices) return
        val spec = try {
            getOrBuildSpec(index, chapters)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _loading.value = false
            _error.value = if (e is ChapterTooLargeException) {
                context.stringResource(
                    MR.strings.novel_chapter_too_large,
                    (e.chapterBytes / (1024 * 1024)).coerceAtLeast(1).toInt(),
                    (e.limitBytes / (1024 * 1024)).toInt(),
                )
            } else {
                e.message ?: e.javaClass.simpleName
            }
            logcat(LogPriority.ERROR, e) { "NovelReader: failed to render chapter $index" }
            return
        } ?: return
        _currentSpec.value = spec
        _contentGeneration.value += 1
        refreshNeighborSpecs(index, chapters)
    }

    /** Builds (once) and caches the render spec for [index] (bitmap decode happens on IO). */
    private suspend fun getOrBuildSpec(index: Int, chapters: List<ReaderChapter>): ChapterSpec? {
        specCache[index]?.let { return it }
        val n = _novel.value ?: return null
        if (index !in chapterCache) {
            chapterCache[index] = loadChapterContent(n, index, chapters[index])
        }
        val loaded = chapterCache[index] ?: return null
        val spec = buildChapterSpec(loaded, chapters)
        specCache[index] = spec
        // Keep only the current chapter and its immediate neighbors: raw chapter content (text +
        // image bytes) and decoded bitmaps must not accumulate for the whole book across a long
        // reading session ("长时间阅读不会越来越卡").
        val window = (_currentIndex.value - 1)..(_currentIndex.value + 1)
        specCache.keys.retainAll { it in window }
        chapterCache.keys.retainAll { it in window }
        return spec
    }

    /**
     * Publishes the adjacent chapters' specs (prev/next) so the paged view can pre-build their
     * documents and swap chapters instantly at boundaries (no decode/IO wait).
     */
    private fun refreshNeighborSpecs(index: Int, chapters: List<ReaderChapter>) {
        listOf(index - 1, index + 1).forEach { i ->
            if (i !in chapters.indices) {
                if (_currentIndex.value == index) {
                    if (i == index - 1) _prevSpec.value = null else _nextSpec.value = null
                }
                return@forEach
            }
            if (!neighborLoads.add(i)) return@forEach
            viewModelScope.launch {
                try {
                    val spec = getOrBuildSpec(i, chapters)
                    // Publish only if the chapter that was current when this load started still is:
                    // otherwise a stale (earlier) task could overwrite the fresh neighbor spec after
                    // a rapid A->B->C crossing, and the paged view would be left without the real
                    // neighbor document (backward/forward switch would silently fail).
                    if (_currentIndex.value == index) {
                        if (i == index - 1) _prevSpec.value = spec else _nextSpec.value = spec
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Neighbor preloading is best-effort; opening that chapter will surface the
                    // explicit error (e.g. ChapterTooLargeException) instead of crashing here.
                    logcat(LogPriority.WARN, e) { "NovelReader: neighbor chapter $i preload failed" }
                } finally {
                    neighborLoads.remove(i)
                }
            }
        }
    }

    /**
     * Builds a ChapterSpec from a loaded chapter: structured text blocks keep their XHTML info
     * (heading level / semantic kind / CSS style / anchors / links — the paged view resolves them
     * against the reader's global settings); images become full-width blocks with intrinsic
     * dimensions (decoded on IO, never on the main thread). First-line indentation is resolved in
     * the view from the reader's global setting or the book's CSS text-indent.
     */
    private suspend fun buildChapterSpec(ch: LoadedChapter, chapters: List<ReaderChapter>): ChapterSpec =
        withContext(Dispatchers.IO) {
            val blocks = mutableListOf<ChapterSpec.BlockSpec>()
            // The first real chapter renders the dropped leading cover page(s) first, so the book
            // opens on a full-width cover that flows directly into the chapter content (a
            // continuous strip) instead of a degenerate one-image chapter.
            val items = if (ch.index == 0) leadingCoverItems + ch.items else ch.items
            items.forEach { item ->
                when (item) {
                    is ChapterItem.Text -> {
                        if (item.blockType == BlockType.HR) {
                            // `<hr/>`：分隔线块（不是空文本行）。
                            blocks += ChapterSpec.BlockSpec.Hr
                        } else {
                            blocks += ChapterSpec.BlockSpec.Text(
                                text = item.text,
                                isHeading = item.isHeading,
                                headingLevel = item.headingLevel,
                                style = item.style,
                                blockType = item.blockType,
                                listMarker = item.listMarker,
                                indentLevel = item.indentLevel,
                                anchors = item.anchors,
                                links = item.links,
                            )
                        }
                    }
                    is ChapterItem.Image -> {
                        val (bmp, iw, ih) = decodeImageWithDims(item.bytes)
                        blocks += ChapterSpec.BlockSpec.Image(bmp, iw, ih)
                    }
                }
            }
            ChapterSpec(
                index = ch.index,
                title = ch.title,
                prevTitle = chapters.getOrNull(ch.index - 1)?.title,
                nextTitle = chapters.getOrNull(ch.index + 1)?.title,
                blocks = blocks,
                // 标题拆分在 ViewModel 侧算一次（纯函数、无 IO），视图侧只负责排版。
                titleParts = NovelChapterTitles.split(ch.title),
            )
        }

    /**
     * Decodes a chapter image with bounds-first sampling (large images are not fully decoded).
     * Returns (bitmap, intrinsicWidth, intrinsicHeight); intrinsic dims come from the header
     * even when the bitmap itself cannot be decoded (e.g. SVG).
     *
     * Sampling is driven by the **longest edge** plus a total-pixel budget, not by the short edge;
     * see [NovelImageSampling] for why the old `&&` condition failed to downsample tall images.
     */
    private fun decodeImageWithDims(bytes: ByteArray): Triple<Bitmap?, Int, Int> = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val iw = bounds.outWidth
        val ih = bounds.outHeight
        // Decode at the display size (the full view width), so rendering is 1:1 with no upscale.
        val target = context.resources.displayMetrics.widthPixels.coerceAtLeast(100)
        val sample = NovelImageSampling.compute(
            width = iw,
            height = ih,
            targetLongEdge = target,
        )
        val bmp = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
        Triple(bmp, iw, ih)
    }.getOrElse { Triple(null, 0, 0) }

    /**
     * 跳转到当前章节内部的 [fraction]（0..1）：进度条以当前章节为单位，起点=章首，终点=章尾。
     * 同步更新章内实时进度与会话内位置记录，再提升内容代次，分页视图据此重新定位（不跨章节）。
     */
    fun seekInChapter(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        pendingInitialFraction = f
        // 滑块拖动是显式 seek：清掉上一次滚动留下的重放值，否则重组时旧位置会把刚设置的
        // 位置盖回去（表现为拖动后正文不动、松手拇指弹回）。
        pendingReplayFraction = null
        _pendingFraction.value = f
        chapterFractions[currentIndex.value] = f
        refreshOverallProgress()
        _contentGeneration.value += 1
    }

    private var pendingSave: ReaderSave? = null
    private var saveWorker: Job? = null

    fun flush() {
        // 排版参数也可能还有未落盘的防抖任务（例如用户拖完滑块立刻退出），先立刻写入。
        commitTypography()
        val save = readerSave() ?: return
        pendingSave = save
        if (saveWorker?.isActive != true) {
            saveWorker = viewModelScope.launch {
                while (isActive) {
                    val s = pendingSave ?: break
                    pendingSave = null
                    persistSave(s)
                    val delta = pendingReadingDelta
                    if (delta > 0L) {
                        pendingReadingDelta = 0L
                        repository.addReadingTime(s.novelId, delta)
                    }
                }
            }
        }
    }

    /** Computes the current reading-position snapshot (used by [flush] and the final [onCleared] save). */
    private fun readerSave(): ReaderSave? {
        val n = _novel.value ?: return null
        val now = System.currentTimeMillis()
        if (lastActiveAt > 0L) {
            pendingReadingDelta += (now - lastActiveAt).coerceIn(0L, 5 * 60_000L)
        }
        lastActiveAt = now

        val chapters = _chapters.value
        if (chapters.isEmpty()) return null
        val index = currentIndex.value.coerceIn(chapters.indices)
        val chapter = chapters[index]
        val withinFraction = _pendingFraction.value.toDouble().coerceIn(0.0, 1.0)

        // 整体进度来自已读记录；当前章节/章内位置只决定是否在阅读前沿继续累加。
        refreshOverallProgress()

        // 这里只能**推导**状态（阅读器不知道这本书以前是否已经读完），所以它是给
        // `NovelRepository.updateReaderPosition` 的**请求值**，不是最终值：
        // 该实现用 `ReadingStatusTransition` 单调推进后落库，已完成的书不会被降级，
        // `completed_at` 也只在首次完成时写入（P1-2）。不要在这里为了"顺手修正状态"
        // 而补写数据库状态。
        val status = if (!suppressCompletionOnce && index >= chapters.size - 1 && withinFraction >= 0.99) {
            ReadingStatus.COMPLETED
        } else {
            ReadingStatus.READING
        }
        suppressCompletionOnce = false

        return ReaderSave(
            novelId = n.id,
            // R-01：单文件 TXT 的每个虚拟章节共享同一个 filePath，光写路径无法定位当前章节
            // （详情页只能匹配到第一章，读到 3.4% 仍显示"前言"）。
            // 这里写入**能独立定位当前章节的定位符**（见 [NovelChapterLocator]）：
            //  - 单文件 TXT → `书名.txt#i/<章节序号>`（旧 `#@<字节偏移>` 仍可读取）；
            //  - EPUB       → `书名.epub#e/<href>`；
            //  - 目录型小说 → 相对路径（唯一，与既有数据格式一致）。
            chapterPath = saveLocator(n, chapter, index),
            // 当前版本对 TXT 使用 `#i/<章节序号>`，所以这里对**所有格式**都保存章内比例；
            // 章节由定位符直接确定，不再需要从“整文件比例”反算章节。
            position = withinFraction,
            chapterIndex = index,
            status = status,
        )
    }

    /**
     * 当前章节的持久化定位符（R-01）。
     *
     * 只有单文件 TXT 需要特殊处理（其余情况路径本身唯一）。整体进度不再表示章节位置后，
     * 当前位置必须独立记录章节序号，详情页才能正确显示“当前章节”。
     */
    private fun saveLocator(novel: Novel, chapter: ReaderChapter, chapterIndex: Int): String {
        if (novel.format == NovelFormat.EPUB && chapter.internalHref != null) {
            return NovelChapterLocator.forEpubHref(novel.relativePath, chapter.internalHref)
        }
        if (novel.type == NovelType.SINGLE_FILE && chapter.startOffset >= 0) {
            return NovelChapterLocator.forTxtIndex(novel.relativePath, chapterIndex)
        }
        return chapter.internalHref ?: chapter.filePath
    }

    private suspend fun persistSave(save: ReaderSave) {
        repository.updateReaderPosition(
            novelId = save.novelId,
            chapterPath = save.chapterPath,
            position = save.position,
            chapterIndex = save.chapterIndex,
            status = save.status,
        )
    }

    private data class ReaderSave(
        val novelId: Long,
        val chapterPath: String,
        val position: Double,
        val chapterIndex: Int,
        val status: ReadingStatus,
    )

    private var cachedParsed: ParsedNovel? = null
    private var cachedLargeIndex: LargeTxtIndex? = null
    private val largeCache: LargeTxtIndexCache = Injekt.get()

    /**
     * 用户手动指定的编码（P1-3）。`null` = 未指定，走自动检测。
     *
     * 覆盖按**书**生效（见 [NovelEncodingOverrideStore] 的作用范围说明）；对单文件 TXT 而言
     * 它恰好等价于章节级，因为整本书只有一个文件、一套编码。
     */
    private val encodingOverrides: NovelEncodingOverrideStore = Injekt.get()

    /** 当前书的编码覆盖（可观察，供正文菜单显示/切换）。 */
    private val _encodingOverride = MutableStateFlow<String?>(null)
    val encodingOverride: StateFlow<String?> = _encodingOverride.asStateFlow()

    /** 实际生效的编码名（覆盖优先，其次自动检测结果），仅用于菜单展示。 */
    private val _effectiveEncoding = MutableStateFlow<String?>(null)
    val effectiveEncoding: StateFlow<String?> = _effectiveEncoding.asStateFlow()

    /** 解析出该书的覆盖 charset；名称无效时返回 null（回退自动检测，绝不静默读成乱码）。 */
    private fun overrideCharset(): Charset? {
        val name = _encodingOverride.value ?: return null
        return TextEncodingDetector.forName(name)
    }
    private val epubParser = EpubNovelParser()
    private var lastActiveAt: Long = 0L
    private var pendingReadingDelta: Long = 0L

    private suspend fun applyEpubMetadata(novel: Novel) = withContext(Dispatchers.IO) {
        val file = resolveFile(novel.relativePath) ?: return@withContext
        val metadata = epubParser.parseMetadata(context, file)
        // The scanner already extracts the EPUB cover at scan time; only fall back when missing.
        val coverPath = novel.coverPath ?: epubParser.readCover(context, file)?.let { saveCover(novel, it) }
        repository.updateMetadata(
            novelId = novel.id,
            title = metadata.title?.ifBlank { null } ?: novel.title,
            author = metadata.author,
            coverPath = coverPath,
            status = MetadataStatus.PARSED,
        )
    }

    private fun saveCover(novel: Novel, bytes: ByteArray): String? {
        return try {
            val dir = File(context.cacheDir, "novel_covers").apply { mkdirs() }
            val file = File(dir, "cover_${novel.relativePath.hashCode()}.jpg")
            file.writeBytes(bytes)
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun loadChapters(novel: Novel): List<ReaderChapter> = withContext(Dispatchers.IO) {
        // P1-3：用户手动指定的编码优先于自动检测（覆盖只影响解码，不写回检测结果）。
        _encodingOverride.value = encodingOverrides.overrideOf(novel.id)
        val override = overrideCharset()
        // 先清空：上一次打开的书（或上一次失败的解码）不能把编码名留在 UI 上。
        // 旧实现在这里**不清空**，切书后若新书走了不写 _effectiveEncoding 的分支
        // （EPUB / 目录型 / 提前 return），面板会显示上一本书的编码 —— 属于"显示错误信息"。
        _effectiveEncoding.value = null
        // 所有格式都必须把数据库里的 per-chapter read/position 读回来：
        // 它们才是整体进度与目录已读状态的事实来源，不能只对目录型小说生效。
        val persistedChapters = repository.getChaptersAsFlow(novel.id).first()
        when {
            novel.format == NovelFormat.EPUB -> {
                val file = resolveFile(novel.relativePath) ?: return@withContext emptyList()
                val parsed = epubParser.parseChaptersWithToc(context, file)
                // EPUB 的内容文档按规范是 UTF-8（EpubNovelParser 全程用 Charsets.UTF_8 解码），
                // 因此这里如实标注 UTF-8，而不是留空让 UI 显示「—」。
                _effectiveEncoding.value = TextEncodingDetector.UTF8.name()
                val all = parsed.chapters
                epubTocTree = parsed.tocTree
                val persistedByHref = persistedChapters.associateBy {
                    it.relativePath.substringBefore('#')
                }
                val kept = mutableListOf<ReaderChapter>()
                val leading = mutableListOf<ChapterItem>()
                var dropped = 0
                for (ch in all) {
                    // Only chapters that can still be leading cover pages need their XHTML parsed
                    // here: the moment the first real chapter is kept, the rest are indexed by href
                    // only and their content is parsed lazily on demand. Reading every chapter's
                    // blocks up front made opening an EPUB cost a full-book parse + image read.
                    val blocks = if (kept.isEmpty() && dropped < EpubNovelParser.MAX_LEADING_COVER_PAGES) {
                        epubParser.readChapterBlocks(context, file, ch.href)
                    } else {
                        null
                    }
                    if (blocks != null && EpubNovelParser.isCoverLike(blocks)) {
                        dropped++
                        blocks.forEach { block -> leading += block.toChapterItem() }
                    } else {
                        val saved = persistedByHref[ch.href.substringBefore('#')]
                        kept += ReaderChapter(
                            title = ch.title,
                            filePath = novel.relativePath,
                            startOffset = -1,
                            endOffset = -1,
                            internalHref = ch.href,
                            read = saved?.read ?: false,
                            position = saved?.position ?: 0.0,
                        )
                    }
                }
                leadingCoverItems = leading
                kept
            }
            novel.type == NovelType.SINGLE_FILE -> {
                val file = resolveFile(novel.relativePath) ?: return@withContext emptyList()
                // 统一章节表：扫描器、详情页与阅读器对所有大小的单文件 TXT 都使用同一套流式字节索引，
                // 消除旧版 >4MB 用字节偏移、<=4MB 用 UTF-16 字符下标的单位混装和两套标题规则分歧。
                val persistedByIndex = persistedChapters.associateBy { it.sortIndex.toInt() }
                val index = indexCached(file, override)
                cachedLargeIndex = index
                cachedParsed = null
                _effectiveEncoding.value = index.charset.name()
                index.chapters.mapIndexed { chapterIndex, ch ->
                    val saved = persistedByIndex[chapterIndex]
                    ReaderChapter(
                        title = ch.title,
                        filePath = novel.relativePath,
                        startOffset = ch.startByte,
                        endOffset = ch.endByte,
                        read = saved?.read ?: false,
                        position = saved?.position ?: 0.0,
                    )
                }
            }
            else -> {
                // 目录型小说：每章一个独立文件，**逐文件**自动检测（或按书覆盖）。
                // 旧实现这里不写 _effectiveEncoding → 面板永远显示「—」。
                // 这里取第一章的真实编码作为"本书当前编码"的代表，并在无法读取时明确置空
                // （由 UI 显示「识别中…/未知」，而不是假装有个值）。
                val firstChapter = persistedChapters.firstOrNull()
                _effectiveEncoding.value = firstChapter?.let { chapter ->
                    runCatching {
                        val chapterFile = resolveFile(chapter.relativePath) ?: return@runCatching null
                        val sample = readByteRange(
                            chapterFile,
                            0L,
                            minOf(chapterFile.length(), ENCODING_SAMPLE_BYTES.toLong()),
                        )
                        (override ?: TextEncodingDetector.detect(sample)).name()
                    }.getOrNull()
                }
                persistedChapters.map { ch ->
                    ReaderChapter(ch.title, ch.relativePath, -1, -1, read = ch.read, position = ch.position)
                }
            }
        }
    }

    private suspend fun loadChapterContent(
        novel: Novel,
        index: Int,
        chapter: ReaderChapter,
    ): LoadedChapter = withContext(
        Dispatchers.IO,
    ) {
        val file = resolveFile(chapter.filePath)
        val items: List<ChapterItem> = when {
            file == null -> emptyList()
            chapter.internalHref != null -> {
                val blocks = epubParser.readChapterBlocks(context, file, chapter.internalHref)
                val mapped = blocks.map { block -> block.toChapterItem() }
                if (mapped.isEmpty()) {
                    listOf(ChapterItem.Text(epubParser.readChapterText(context, file, chapter.internalHref)))
                } else {
                    mapped
                }
            }
            else -> {
                val text = loadChapterTextRaw(file, chapter)
                // A raw physical line is not a paragraph: hard-wrapped TXT would otherwise turn
                // every wrapped line into its own indented, spaced block. TxtParagraphs merges
                // wrap continuations and keeps blank lines / indented lines as real breaks.
                TxtParagraphs.split(text)
                    .map { ChapterItem.Text(it) }
            }
        }
        LoadedChapter(index, chapter.title, items)
    }

    private fun loadChapterTextRaw(file: UniFile, chapter: ReaderChapter): String {
        val large = cachedLargeIndex
        if (large != null && chapter.endOffset >= chapter.startOffset && chapter.startOffset >= 0) {
            val length = (chapter.endOffset - chapter.startOffset).toLong()
            TxtNovelParser.requireMaterializableChapterSize(length)
            if (length == 0L) return ""
            val range = readByteRange(file, chapter.startOffset.toLong(), length)
            return TextEncodingDetector.decode(range, large.charset)
        }
        // Small single-file TXT: the full parse is already resident, so slice the chapter out of
        // memory instead of re-reading the whole file from disk for every chapter load.
        val parsed = cachedParsed
        if (parsed != null && chapter.endOffset > 0 && chapter.startOffset in 0 until chapter.endOffset) {
            val end = chapter.endOffset.coerceAtMost(parsed.text.length)
            return parsed.text.substring(chapter.startOffset.coerceAtMost(end), end)
        }
        // Directory chapters and any path that missed the streaming index must not silently read
        // an unbounded file into a ByteArray first.
        TxtNovelParser.requireMaterializableChapterSize(file.length())
        val bytes = readBytes(file)
        return if (chapter.endOffset <= 0) {
            TextEncodingDetector.decode(bytes, TextEncodingDetector.detect(bytes))
        } else {
            val parsed2 = parseCached(file, bytes)
            val end = chapter.endOffset.coerceAtMost(parsed2.text.length)
            parsed2.text.substring(chapter.startOffset.coerceAtMost(end), end)
        }
    }

    private fun parseCached(file: UniFile, bytes: ByteArray, override: Charset? = null): ParsedNovel {
        val size = file.length()
        val mtime = file.lastModified()
        val key = file.uri.toString()
        // 有覆盖时**不读也不写缓存**：缓存条目的 key 只有 (path,size,mtime,version)，
        // 不含编码。若复用同一 key，一次 Big5 覆盖会污染"自动检测"的缓存条目（反之亦然），
        // 用户切回自动后就再也看不到正确的检测结果。
        if (override == null) {
            cache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)?.let { return it }
        }
        val parsed = TxtNovelParser.parse(bytes, override)
        // Never cache an incomplete parse (a truncated first read would poison later opens).
        if (override == null && bytes.size.toLong() == size) {
            cache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, parsed)
        }
        return parsed
    }

    private fun indexCached(file: UniFile, override: Charset? = null): LargeTxtIndex {
        val size = file.length()
        val mtime = file.lastModified()
        val key = file.uri.toString()
        // 同上：有覆盖时不走共享缓存，避免把"按用户编码解出来的索引"写进自动检测的条目。
        if (override == null) {
            largeCache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)?.let { return it }
        }
        // Streamed, not buffered: the index is built straight from the file so a 96 MB TXT never
        // becomes a resident ByteArray. This is the OOM path the audit flagged (the threshold split
        // only the *read* path, not the *index* path).
        val index = TxtNovelParser.indexStreaming(UniFileByteSource(file), size, override)
        // Never cache an index built from a partially-readable file.
        if (override == null && index.totalBytes.toLong() == size) {
            largeCache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, index)
        }
        return index
    }

    private fun readByteRange(file: UniFile, start: Long, length: Long): ByteArray = try {
        file.openInputStream().use { input ->
            var remaining = start
            var failedSeek = false
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    val one = input.read()
                    if (one < 0) {
                        failedSeek = true
                        break
                    }
                    remaining--
                }
            }
            if (failedSeek || remaining != 0L) {
                ByteArray(0)
            } else {
                val size = length.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                val out = ByteArray(size)
                var offset = 0
                while (offset < size) {
                    val read = input.read(out, offset, size - offset)
                    if (read < 0) break
                    offset += read
                }
                if (offset == size) out else out.copyOf(offset)
            }
        }
    } catch (_: Exception) {
        ByteArray(0)
    }

    private fun resolveFile(relativePath: String): UniFile? {
        val uri = rootUri.value
        if (uri.isBlank()) return null
        return try {
            val root = UniFile.fromUri(context, uri.toUri())
            val novelDir = root?.findFile(NOVEL_DIR)
            relativePath.split('/').fold(novelDir) { acc, segment -> acc?.findFile(segment) }
        } catch (_: Exception) {
            null
        }
    }

    private fun readBytes(file: UniFile): ByteArray {
        val expected = file.length()
        var bytes = try {
            file.openInputStream().use { it.readBytes() }
        } catch (_: Exception) {
            ByteArray(0)
        }
        if (expected > 0 && bytes.size.toLong() != expected) {
            // Transient short read (e.g. file still being written): retry once.
            logcat(LogPriority.WARN) { "NovelReader: short read ${bytes.size}/$expected, retrying ${file.name}" }
            bytes = try {
                file.openInputStream().use { it.readBytes() }
            } catch (_: Exception) {
                ByteArray(0)
            }
        }
        return bytes
    }

    private fun resolveResume(novel: Novel, chapters: List<ReaderChapter>): Resume {
        val path = novel.currentChapterPath ?: return Resume(0, 0f)
        val position = novel.currentChapterPosition
        val target = NovelChapterLocator.parse(path)
        if (novel.format == NovelFormat.EPUB) {
            // R-01：新记录带 `#e/<href>` 标记，直接按 href 定位（EPUB 的 href 天然唯一）。
            // 旧记录（纯路径）继续走原来的匹配，保持兼容。
            val href = (target as? NovelChapterLocator.Target.EpubHref)?.href ?: path
            val index = chapters.indexOfFirst { it.internalHref == href }
            return if (index >= 0) Resume(index, position.toFloat().coerceIn(0f, 1f)) else Resume(0, 0f)
        }
        if (novel.type == NovelType.SINGLE_FILE) {
            when (target) {
                // 当前版本：直接记录章节序号，彻底独立于整体阅读进度。
                is NovelChapterLocator.Target.TxtIndex -> {
                    val index = target.chapterIndex.takeIf { it in chapters.indices }
                    if (index != null) {
                        return Resume(index, position.toFloat().coerceIn(0f, 1f))
                    }
                }
                // 旧版定位符：按章节起始字节偏移定位；继续兼容已保存的数据。
                is NovelChapterLocator.Target.TxtOffset -> {
                    val index = chapters.indexOfFirst { it.startOffset.toLong() == target.byteOffset }
                        .takeIf { it >= 0 }
                        // 偏移落在两章之间（文件被编辑/解析器版本变化）：取包含该偏移的章节。
                        ?: chapters.indexOfLast { it.startOffset.toLong() <= target.byteOffset }
                            .takeIf { it >= 0 }
                    if (index != null) {
                        return Resume(index, txtChapterFraction(novel, chapters[index], position))
                    }
                }
                else -> Unit
            }
            // 旧记录（没有章节定位标记）退回"按整文件比例反算"，行为与修复前一致。
            val large = cachedLargeIndex
            if (large != null && large.totalBytes > 0) {
                // P0（审计 R2-1）：position 是**按整文件比例**存的，最后一章读到底时
                // withinFraction == 1.0 → position == 1.0 → offset == totalBytes。
                // 而每章的区间是 [startOffset, endOffset) 半开区间，**不包含** totalBytes，
                // 于是 indexOfFirst 对每一章都返回 -1，直接落到下面的 `Resume(0, 0f)`：
                // "读完最后一页再打开，回到第一章第一页"，并且下一次 flush 会把
                // reading_progress 写成 ~0.0（书架/仪表盘显示"已读完 · 0%"）。
                // 修法：offset 夹到文件内最后一个字节，匹配不到时退回最后一章。
                val total = large.totalBytes
                val offset = (position * total).toInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                val index = chapters.indexOfFirst {
                    offset in
                        it.startOffset until it.endOffset.coerceAtLeast(it.startOffset + 1)
                }
                if (index >= 0) {
                    val chapter = chapters[index]
                    val length = (chapter.endOffset - chapter.startOffset).coerceAtLeast(1)
                    val fraction = ((offset - chapter.startOffset).toDouble() / length).toFloat().coerceIn(0f, 1f)
                    return Resume(index, fraction)
                }
                // 没有任何章节覆盖该 offset（索引与章节表不一致 / 位置在文件尾之后）：
                // 位置 > 0 时退到最后一章末尾，绝不把用户丢回第一章。
                if (position > 0.0 && chapters.isNotEmpty()) {
                    return Resume(chapters.lastIndex, 1f)
                }
                return Resume(0, 0f)
            }
            val parsed = cachedParsed
            if (parsed != null && parsed.text.isNotEmpty()) {
                // 同上（P0 审计 R2-1）：char 偏移也要夹到最后一个字符。
                val len = parsed.text.length
                val offset = (position * len).toInt().coerceIn(0, (len - 1).coerceAtLeast(0))
                val index = chapters.indexOfFirst {
                    offset in
                        it.startOffset until it.endOffset.coerceAtLeast(it.startOffset + 1)
                }
                if (index >= 0) {
                    val chapter = chapters[index]
                    val length = (chapter.endOffset - chapter.startOffset).coerceAtLeast(1)
                    val fraction = ((offset - chapter.startOffset).toDouble() / length).toFloat().coerceIn(0f, 1f)
                    return Resume(index, fraction)
                }
                if (position > 0.0 && chapters.isNotEmpty()) {
                    return Resume(chapters.lastIndex, 1f)
                }
            }
            return Resume(0, 0f)
        }
        // 目录型小说：路径唯一。带标记的新值同样兼容（解析回路径）。
        val plainPath = when (target) {
            is NovelChapterLocator.Target.TxtIndex -> target.relativePath
            is NovelChapterLocator.Target.TxtOffset -> target.relativePath
            is NovelChapterLocator.Target.EpubHref -> target.relativePath
            is NovelChapterLocator.Target.PathOnly -> target.relativePath
            null -> path
        }
        val index = chapters.indexOfFirst { it.filePath == plainPath }
        return if (index >= 0) Resume(index, position.toFloat().coerceIn(0f, 1f)) else Resume(0, 0f)
    }

    /**
     * 单文件 TXT：把已保存的**整文件比例**换回指定章节内的位置。
     *
     * 仅用于旧版 `#@<byteOffset>` 记录（当时 `current_chapter_position` 仍按整文件比例保存）。
     * 当前版本的 `#i/<章节序号>` 记录本身已保存章内比例，不需要这个换算。
     */
    private fun txtChapterFraction(novel: Novel, chapter: ReaderChapter, position: Double): Float {
        val length = (chapter.endOffset - chapter.startOffset).coerceAtLeast(1)
        val total = totalSizeOf(novel)
        if (total <= 0) return 0f
        val offset = (position * total).toInt()
            .coerceIn(chapter.startOffset, (chapter.endOffset - 1).coerceAtLeast(chapter.startOffset))
        return ((offset - chapter.startOffset).toDouble() / length).toFloat().coerceIn(0f, 1f)
    }

    /** 单文件 TXT 的总长度（字节或字符，取决于当前是否走大文件流式索引）。 */
    private fun totalSizeOf(novel: Novel): Int {
        if (novel.type != NovelType.SINGLE_FILE) return 0
        cachedLargeIndex?.let { if (it.totalBytes > 0) return it.totalBytes }
        cachedParsed?.let { return it.text.length }
        return 0
    }

    /**
     * 字号变更：显示值立即变（滑块跟手），整章重排由节流守卫合并推进，落盘防抖。
     * 与 [setLineHeight] 同一套架构；此前每帧直写 SharedPreferences（审计 P-1）。
     * 范围与设置面板滑块一致（12..32）。
     */
    fun setFont(v: Int) {
        val value = v.coerceIn(FONT_SIZE_MIN, FONT_SIZE_MAX)
        if (value == _fontSize.value) return
        _fontSize.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }

    /**
     * 行距变更：**立即生效**（正文立刻按新值重排），落盘走防抖。
     *
     * 拖动滑块时这个方法每帧都会被调用。如果每帧都写 SharedPreferences，就会触发
     * 磁盘 IO → 监听器 → keyFlow → 整页重组 → 重建文档 的连锁反应，从而卡顿。
     * 因此这里只更新内存状态（正文立刻重排），磁盘写入排队合并（见 [schedulePersistTypography]）。
     */
    fun setLineHeight(v: Int) {
        val value = NovelTypography.clampStored(v)
        if (value == lineSpacingFlow.value) return
        lineSpacingFlow.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }

    /**
     * 段落间距变更：显示值立刻变，排版节流跟随，落盘防抖。
     */
    fun setParagraphSpacing(v: Int) {
        // 段距有自己的范围（1.0..4.0），不能用行距的 clampStored，否则 3.5 会被夹回 3.0。
        val value = NovelTypography.clampParaStored(v)
        if (value == _paragraphSpacing.value) return
        _paragraphSpacing.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }

    /**
     * 节流重排：把排版值推进到最新显示值。
     *
     * **不再有 60ms 等待**：行距 / 段距变化现在走 `NovelPagedView` 的"只重算几何"快速路径
     * （不重排任何文字，微秒级），所以可以每帧都真正更新正文。这里只保留一个 in-flight 守卫，
     * 用来合并同一帧内的多次调用（Compose 一帧内可能触发多次），并且**永远读取最新值**，
     * 因此不会出现旧值覆盖新值。
     */
    private fun scheduleLayoutTypography() {
        if (typographyLayoutJob?.isActive == true) return
        typographyLayoutJob = viewModelScope.launch {
            // 立刻推进，不等待：每次推进永远读取**最新**显示值（in-flight 守卫只负责合并
            // 同一帧内的多次调用），不会用旧值覆盖新值。行距/段距走"只重算几何"的快速路径，
            // 字号/边距/缩进/字间距触发整章重排——由 NovelPagedView 的分帧排版预算消化。
            layoutLineSpacingFlow.value = lineSpacingFlow.value
            layoutParagraphSpacingFlow.value = _paragraphSpacing.value
            _layoutFontSize.value = _fontSize.value
            _layoutHorizontalPadding.value = _horizontalPadding.value
            _layoutFirstLineIndent.value = _firstLineIndent.value
            _layoutLetterSpacing.value = letterSpacingFlow.value
        }
    }

    /**
     * 防抖落盘：拖动期间连续变化只保留最后一次写入（约 300 ms 静默后写）。
     *
     * 用取消上一个任务的方式重新计时，因此**最终一定写入最后一次的值**，不会旧值覆盖新值。
     */
    private fun schedulePersistTypography() {
        typographyPersistJob?.cancel()
        typographyPersistJob = viewModelScope.launch {
            delay(TYPOGRAPHY_PERSIST_DEBOUNCE_MS)
            persistTypographyNow()
        }
    }

    /**
     * 提交（松手 / 退出阅读器 / 面板关闭时调用）：把排版值和磁盘值都立刻对齐到最终值。
     *
     * 这一步保证"节流"不会让最终结果停在某个中间值上——松手后的排版与数字完全一致。
     */
    fun commitTypography() {
        typographyLayoutJob?.cancel()
        typographyLayoutJob = null
        layoutLineSpacingFlow.value = lineSpacingFlow.value
        layoutParagraphSpacingFlow.value = _paragraphSpacing.value
        _layoutFontSize.value = _fontSize.value
        _layoutHorizontalPadding.value = _horizontalPadding.value
        _layoutFirstLineIndent.value = _firstLineIndent.value
        _layoutLetterSpacing.value = letterSpacingFlow.value
        typographyPersistJob?.cancel()
        typographyPersistJob = null
        persistTypographyNow()
    }

    /**
     * 把排版值写入 SharedPreferences。
     *
     * 只在**值真的变了**时写：`flush()` 每 5 秒 + 每次滚动防抖都会调用本方法（经由
     * `commitTypography`），而排版设置几乎从不变化 —— 无条件下写会让每次滚动都白白触发
     * 一次 `edit().apply()`（以及可能的下游监听/重组）。这里先读一次比较，命中即跳过。
     */
    private fun persistTypographyNow() {
        val line = lineSpacingFlow.value
        if (readerPreferences.lineHeight.get() != line) readerPreferences.lineHeight.set(line)
        val para = _paragraphSpacing.value
        if (readerPreferences.paragraphSpacing.get() != para) readerPreferences.paragraphSpacing.set(para)
        val font = _fontSize.value
        if (readerPreferences.fontSize.get() != font) readerPreferences.fontSize.set(font)
        val padding = _horizontalPadding.value
        if (readerPreferences.horizontalPadding.get() != padding) readerPreferences.horizontalPadding.set(padding)
        val indent = _firstLineIndent.value
        if (readerPreferences.firstLineIndent.get() != indent) readerPreferences.firstLineIndent.set(indent)
        val spacing = letterSpacingFlow.value
        if (readerPreferences.letterSpacing.get() != spacing) readerPreferences.letterSpacing.set(spacing)
    }

    /** 左右边距（0..64dp，与设置面板滑块一致）：显示值立即变，重排/落盘与 [setFont] 同链路。 */
    fun setHorizontalPadding(v: Int) {
        val value = v.coerceIn(HORIZONTAL_PADDING_MIN, HORIZONTAL_PADDING_MAX)
        if (value == _horizontalPadding.value) return
        _horizontalPadding.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }

    fun setTheme(v: NovelReaderTheme) = readerPreferences.theme.set(v)
    fun setKeepScreenOn(v: Boolean) = readerPreferences.keepScreenOn.set(v)
    fun setFullscreen(v: Boolean) = readerPreferences.fullscreen.set(v)
    fun setTextAlign(v: NovelTextAlign) = readerPreferences.textAlign.set(v)

    /** 首行缩进（0..4 全角字符，与设置面板滑块一致）。 */
    fun setFirstLineIndent(v: Int) {
        val value = v.coerceIn(FIRST_LINE_INDENT_MIN, FIRST_LINE_INDENT_MAX)
        if (value == _firstLineIndent.value) return
        _firstLineIndent.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }

    /** 字间距（0..12，单位 0.01em，与设置面板滑块一致）。 */
    fun setLetterSpacing(v: Int) {
        val value = v.coerceIn(LETTER_SPACING_MIN, LETTER_SPACING_MAX)
        if (value == letterSpacingFlow.value) return
        letterSpacingFlow.value = value
        scheduleLayoutTypography()
        schedulePersistTypography()
    }
    fun setFontFamily(v: String) = readerPreferences.fontFamily.set(v)
    fun setAutoPage(v: Boolean) = readerPreferences.autoPage.set(v)
    fun setAutoPageInterval(v: Int) = readerPreferences.autoPageIntervalMs.set(v)
    fun setAutoScroll(v: Boolean) = readerPreferences.autoScroll.set(v)
    fun setAutoScrollSpeed(v: Int) = readerPreferences.autoScrollSpeed.set(v)
    fun setTapPageTurn(v: Boolean) = readerPreferences.tapPageTurn.set(v)
    fun setUnderlineStyle(v: NovelUnderlineStyle) = readerPreferences.underlineStyle.set(v)
    fun setConversionMode(v: NovelConversionMode) {
        readerPreferences.conversionMode.set(v)
        if (v != NovelConversionMode.ORIGINAL) {
            viewModelScope.launch(Dispatchers.Default) { NovelChineseConversion.warmUp() }
        }
    }
    fun setPinyinAnnotation(v: Boolean) {
        readerPreferences.pinyinAnnotation.set(v)
        if (v) viewModelScope.launch(Dispatchers.Default) { NovelPinyin.warmUp() }
    }

    /**
     * 设置/清除本书的文字编码覆盖（P1-3）：`null` = 恢复自动检测。
     *
     * 覆盖变化必须**重新解码整本书**（切章边界与正文都按编码解的），因此这里：
     * 1. 先 flush 当前阅读位置（编码切换不能顺手丢掉进度）；
     * 2. 清空 parsed/index 与章节缓存（否则会拿旧编码解出来的章节继续显示 = 半本书乱码）；
     * 3. 持久化用户选择；
     * 4. 重新 `initialize()`，回到同一章同一位置（`resolveResume` 用的 position 是文件比例，
     *    与编码无关，因此切换编码不会把用户扔回第一章）。
     */
    fun setEncodingOverride(encodingName: String?) {
        val n = _novel.value ?: return
        val requested = NovelEncodingOverrideStore.normalize(encodingName)
        if (requested == NovelEncodingOverrideStore.normalize(_encodingOverride.value)) return
        flush()
        encodingOverrides.setOverride(n.id, requested)
        _encodingOverride.value = requested
        // 解码结果变了：所有与"解码后文本"绑定的缓存都必须失效。
        chapterCache.clear()
        specCache.clear()
        cachedParsed = null
        cachedLargeIndex = null
        _currentSpec.value = null
        _prevSpec.value = null
        _nextSpec.value = null
        // 保留当前章节与章内位置：resume 走 novels.current_chapter_path/position，
        // 章节结构在覆盖后可能变化，resolveResume 会按字节比例重新定位到对应章节。
        _loading.value = true
        viewModelScope.launch { initialize() }
    }

    /**
     * 阅读器进入前台（Compose 生命周期 ON_START）：开始累计有效阅读时长。
     * 时长只统计真正处于前台阅读的时间——离开前台即 [onReaderLeft] 结算，后台不累加。
     */
    fun onReaderEntered() {
        val novel = _novel.value ?: return
        readingTimeTracker.onReaderEntered(
            module = ReadingModule.NOVEL,
            entryId = novel.id,
            chapterId = null,
        )
    }

    /** 阅读器离开前台（ON_STOP）：立刻结算并落库，不丢也不重复计。 */
    fun onReaderLeft() {
        readingTimeTracker.onReaderLeft()
    }

    /**
     * 崩溃尽量不丢进度：每 5 秒把当前位置写入数据库（flush），把进程被杀时的丢失窗口
     * 缩到 5 秒内；正常退出由 DisposableEffect/onCleared 的 flush 兜底。
     */
    private var periodicFlushJob: Job? = null

    init {
        periodicFlushJob = viewModelScope.launch {
            while (isActive) {
                delay(5_000)
                flush()
            }
        }
    }

    /**
     * 启动章节加载（TXT 快速打开空引用修复）。
     *
     * 这个 init 块必须留在**所有实例字段声明之后**：Kotlin 按源码顺序执行字段初始化与 init
     * 块。`encodingOverrides` / `largeCache` / `_encodingOverride` / `_effectiveEncoding` /
     * `epubParser` 等字段都在类的中后部声明；旧代码把 `viewModelScope.launch { initialize() }`
     * 放在字段清单位于其后的位置（原第 896 行附近），而 viewModelScope 默认使用
     * `Dispatchers.Main.immediate` —— 主线程构造 ViewModel 时会**同步**执行协程体直到首个
     * 挂起。SQLDelight 同步驱动的 `awaitAsOneOrNull()` 可以不挂起地返回，于是 initialize()
     * 在构造尚未完成时就走到了 `loadChapters()` 的 `withContext(Dispatchers.IO)`，IO 线程读取
     * `encodingOverrides.overrideOf(novel.id)` 时字段仍为 null —— 偶发空引用；重试时 ViewModel
     * 早已构造完毕，所以重试总能成功。
     *
     * 两重保证：
     *  1. 块位置在最后（其后只有成员函数/伴生对象，没有字段初始化）；
     *  2. 使用非 immediate 的 [Dispatchers.Main]，把启动投递到主线程消息队列，构造一定先结束。
     */
    init {
        // Phrase-dictionary loading is one-time JVM work; keep it off the frame that enables
        // pinyin/opens the reader. It does not touch files or preferences.
        viewModelScope.launch(Dispatchers.Default) { NovelPinyin.warmUp() }
        viewModelScope.launch(Dispatchers.Main) { initialize() }
    }

    override fun onCleared() {
        periodicFlushJob?.cancel()
        saveWorker?.cancel()
        // viewModelScope is cancelled before onCleared() runs (androidx clears closeables first),
        // so launches inside flush() would never execute here; write the final position and the
        // accumulated reading time on a detached IO scope so exiting the reader cannot lose them.
        val save = readerSave()
        val delta = pendingReadingDelta
        pendingReadingDelta = 0L
        if (save != null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                persistSave(save)
                if (delta > 0L) repository.addReadingTime(save.novelId, delta)
            }
        }
        super.onCleared()
    }

    private data class Resume(val index: Int, val fraction: Float)

    companion object {
        const val NOVEL_DIR = "novel"

        // 断行参数的有效范围（与设置面板滑块一致；VM 侧 clamp 是防外部调用越界的兜底）。
        const val FONT_SIZE_MIN = 12
        const val FONT_SIZE_MAX = 32
        const val HORIZONTAL_PADDING_MIN = 0
        const val HORIZONTAL_PADDING_MAX = 64
        const val FIRST_LINE_INDENT_MIN = 0
        const val FIRST_LINE_INDENT_MAX = 4
        const val LETTER_SPACING_MIN = 0
        const val LETTER_SPACING_MAX = 12

        /**
         * 搜索命中落点用的段落文本前缀长度：足够区分同章内不同段落，又不会因为超长而
         * 在排版侧做无谓的大字符串比较。
         */
        const val LANDING_PREFIX_CHARS = 32

        /**
         * 章内进度达到该值即视为「读到了章末」，用于把该章标记为已完成。
         * 与目录面板显示完成状态的既有阈值（`chapterProgress` 里的 0.99）保持一致。
         */
        const val CHAPTER_COMPLETE_FRACTION = 0.99f

        /**
         * 排版参数落盘防抖窗口（毫秒）。
         *
         * 拖动期间正文已经实时重排，这里只决定"什么时候把最终值写进 SharedPreferences"。
         * 300 ms 既能让拖动结束后的写入及时落地，又足以把一次拖动的几十次变更合并成 1 次。
         */
        const val TYPOGRAPHY_PERSIST_DEBOUNCE_MS = 300L

        /**
         * 目录型小说「当前编码」探测的采样字节数。
         *
         * 目录型小说每章一个文件、可能各用不同编码，没有单一"整本编码"。为了给 UI 一个
         * 真实且开销可忽略的代表值，只读**第一章的前 16 KB** 做检测：
         * `TextEncodingDetector.detect` 本身也只对前 64 KB 打分，16 KB 已足够区分
         * UTF-8 / GB18030 / Big5 / UTF-16，且不会为了显示一个编码名而把大文件读进内存。
         */
        const val ENCODING_SAMPLE_BYTES = 16 * 1024

        val NOVEL_ID_KEY = CreationExtras.Key<Long>()
        val INITIAL_CHAPTER_KEY = CreationExtras.Key<String?>()
        val INITIAL_CHAPTER_INDEX_KEY = CreationExtras.Key<Int?>()
        val INITIAL_HIT_INDEX_KEY = CreationExtras.Key<Int?>()
        val INITIAL_HIT_ORDINAL_KEY = CreationExtras.Key<Int?>()
        val INITIAL_HIT_TEXT_KEY = CreationExtras.Key<String?>()
        val INITIAL_HIT_FRACTION_KEY = CreationExtras.Key<Float>()
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                NovelReaderViewModel(
                    novelId = get(NOVEL_ID_KEY)!!,
                    initialChapterHref = get(INITIAL_CHAPTER_KEY),
                    initialChapterIndex = get(INITIAL_CHAPTER_INDEX_KEY),
                    initialHitChapterIndex = get(INITIAL_HIT_INDEX_KEY),
                    initialHitParagraphOrdinal = get(INITIAL_HIT_ORDINAL_KEY),
                    initialHitParagraphText = get(INITIAL_HIT_TEXT_KEY),
                    initialHitFallbackFraction = get(INITIAL_HIT_FRACTION_KEY) ?: 0f,
                )
            }
        }
    }
}

@Composable
private fun NovelReaderContent(
    viewModel: NovelReaderViewModel,
    novel: Novel?,
    chapters: List<ReaderChapter>,
    tocTree: List<NovelTocNode>,
    tocExpanded: Set<String>,
    currentIndex: Int,
    currentSpec: ChapterSpec?,
    prevSpec: ChapterSpec?,
    nextSpec: ChapterSpec?,
    contentGeneration: Int,
    loading: Boolean,
    error: String?,
    pendingFraction: StateFlow<Float>,
    overallProgress: StateFlow<Double>,
    font: Int,
    lineHeight: Int,
    paragraphSpacing: Int,
    layoutLineHeight: Int,
    layoutParagraphSpacing: Int,
    /** 字号排版值（正文按它重排；[font] 是滑块显示值）。 */
    layoutFontSize: Int,
    layoutHorizontalPadding: Int,
    layoutFirstLineIndent: Int,
    layoutLetterSpacing: Int,
    horizontalPadding: Int,
    theme: NovelReaderTheme,
    keepScreenOn: Boolean,
    fullscreen: Boolean,
    textAlign: NovelTextAlign,
    firstLineIndent: Int,
    letterSpacing: Int,
    fontFamily: String,
    customBackground: String,
    customForeground: String,
    autoPage: Boolean,
    autoPageIntervalMs: Int,
    autoScroll: Boolean,
    autoScrollSpeed: Int,
    tapPageTurn: Boolean,
    underlineStyle: NovelUnderlineStyle,
    conversionMode: NovelConversionMode,
    pinyinAnnotation: Boolean,
    /** 「滑动自动隐藏工具栏」开关（0.0.2 需求 7 补充）：关闭时只取消滑动触发，保留延时隐藏。 */
    toolbarSwipeAutoHide: Boolean,
    /** P1-3：用户手动指定的编码名；`null` = 自动检测。 */
    encodingOverride: String?,
    /** 实际生效的编码名（覆盖优先），用于菜单展示。 */
    effectiveEncoding: String?,
    /** P1-3：切换/清除编码覆盖（`null` = 恢复自动检测）。 */
    onEncodingOverrideChange: (String?) -> Unit,
    onBack: () -> Unit,
    onOpenChapter: (Int) -> Unit,
    onOpenTocNode: (NovelTocNode) -> Unit,
    onLinkClick: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPositionChange: (Int, Float) -> Unit,
    onTakeInitialFraction: () -> Float?,
    /** 视图重建（旋转/尺寸变化）后接着上次读的位置；见 `takeReplayFraction`。 */
    onTakeReplayFraction: () -> Float?,
    onTakeInitialAnchor: () -> String?,
    onTakeInitialLanding: () -> ReaderLanding?,
    onChapterRequested: (Int, Boolean) -> Unit,
    onSeekInChapter: (Float) -> Unit,
    onSeekToOverallProgress: (Double) -> Unit,
    onOpenSearch: () -> Unit,
    onFlush: () -> Unit,
    onRetry: () -> Unit,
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
    /** 「滑动自动隐藏工具栏」开关变更（持久化见 NovelReaderPreferences.toolbarSwipeAutoHide）。 */
    onToolbarSwipeAutoHideChange: (Boolean) -> Unit,
    onToggleTocNode: (String) -> Unit,
    onRevealToc: (Int) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    // 主题 → 背景/文字色；自定义色（预留，非空时覆盖主题色）。
    //
    // 颜色定义**不在本函数内**，而是取自 `novelThemeColors()` —— 设置面板的主题预览
    // 调用的是同一个函数，因此"预览看到的"与"正文实际渲染的"结构上不可能不一致。
    val (defaultBg, defaultFg) = novelThemeColors(theme)
    val background = Color(customBackground.hexToColorOr(defaultBg))
    val foreground = Color(customForeground.hexToColorOr(defaultFg))

    DisposableEffect(keepScreenOn, fullscreen) {
        val activity = context as? Activity
        if (keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller?.show(WindowInsetsCompat.Type.systemBars())
            onFlush()
        }
    }

    var controlsVisible by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var pagedView by remember { mutableStateOf<NovelPagedView?>(null) }
    val interactionScope = rememberCoroutineScope()
    val selectionSnapshot by viewModel.annotations.selection.collectAsStateWithLifecycle()
    val handleDragging by viewModel.annotations.handleDragging.collectAsStateWithLifecycle()
    val activeOverlay by viewModel.annotations.overlay.collectAsStateWithLifecycle()
    val lookupState by viewModel.annotations.lookupState.collectAsStateWithLifecycle()
    val viewMarks by viewModel.viewMarks.collectAsStateWithLifecycle()
    val allHighlights by viewModel.annotations.highlights.collectAsStateWithLifecycle()
    val allNotes by viewModel.annotations.notes.collectAsStateWithLifecycle()
    val allBookmarks by viewModel.annotations.bookmarks.collectAsStateWithLifecycle()
    val feedback by viewModel.annotations.feedback.collectAsStateWithLifecycle()
    val pendingJump by viewModel.annotations.pendingJump.collectAsStateWithLifecycle()
    // 复制成功的轻量反馈（需求 5）：2 秒后自动消失，用主题内的小提示条而不是 Toast/系统菜单。
    var copiedHint by remember { mutableStateOf(false) }
    val clipboard = remember(context) {
        context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    }
    LaunchedEffect(copiedHint) {
        if (copiedHint) {
            kotlinx.coroutines.delay(2000)
            copiedHint = false
        }
    }

    // --- 工具栏自动隐藏（0.0.2 需求 7）----------------------------------------
    //
    // 需求要点：点击屏幕中央呼出工具栏后，用户**继续正常上下滑动阅读**就应当自动收起，
    // 恢复沉浸式阅读；没有操作则约 3 秒后收起；轻微抖动/极短距离不触发；拖动进度条、
    // 点设置、打开弹窗期间不触发。
    //
    // 判定全部放在这一层（Compose），而不是 NovelPagedView 内部：
    //  - 阅读器知道"哪些是阅读控制交互"（滑块、设置面板、目录、跳转框），
    //    视图只知道自己被滚动了多少；
    //  - 滚动距离用**像素累计**而不是"是否滚动过"：需求明确"不要因为手指抖动或极短
    //    距离移动就立即隐藏"，因此需要一个 40~60dp 的阈值（见 TOOLBAR_AUTO_HIDE_THRESHOLD_DP）。
    val density = LocalDensity.current
    val autoHideThresholdPx = remember(density) {
        with(density) { TOOLBAR_AUTO_HIDE_THRESHOLD_DP.dp.toPx() }
    }
    // 阅读区域高度（px）：用于把"章内 fraction 增量"换算成像素位移。
    // 取本地配置的屏幕高度即可（阅读器是满屏的），不需要向 View 追问实测高度 ——
    // 这里只需要量级正确，阈值本身已经留了 48dp 的余量。
    //
    // 注意：`LocalConfiguration.current` 是 @Composable 调用，必须放在组合体内直接求值，
    // 不能塞进 `remember { }` 的 lambda（那里不是 @Composable 上下文，会编译失败）。
    val configuration = LocalConfiguration.current
    val viewportHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }
    // 已累计的有效滚动距离（px）。达到阈值即隐藏，然后清零。
    var scrollAccumulatedPx by remember { mutableStateOf(0f) }
    // "用户刚刚有操作"的信号，用来重置 3 秒无操作计时。
    // 这是一个事件流而不是 snapshot 状态：旧实现 scrollTick++ 后又在组合期把它当
    // LaunchedEffect key 读取，于是工具栏可见时每滚动一个 tick 都会重组整个
    // NovelReaderContent → AndroidView.update → setContent → invalidate，滚动时白画一整帧，
    // 也是控制栏"不跟手"的直接来源之一（审计 R-1）。
    val scrollActivity = remember { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    // 上一次收到的滚动位置（用于求每次变化的增量）。
    var lastScrollFraction by remember { mutableStateOf<Float?>(null) }
    // 是否正在进行"阅读控制交互"（进度条/设置/目录/跳转）——期间禁止自动隐藏。
    //
    // 需求 7 第 6/7 条：用户正在拖进度条、点设置按钮、或打开了设置/目录/跳转弹窗时，
    // 工具栏必须保持可见，不能在操作过程中突然消失。
    var sliderInteracting by remember { mutableStateOf(false) }
    val interactingWithControls = showSettings || showToc || showJumpDialog || sliderInteracting

    // 阅读滚动 → 累计距离 → 达阈值则收起工具栏。
    //
    // 用 pendingFraction 的**变化量**而不是绝对值：章节内 fraction 在 0..1 之间，
    // 乘上一章的可滚动像素就得到真实位移。这样慢速滑动（每次 1~2px）也会正确累计，
    // 而手指抖动（每次 < 1px 且方向反复）不会在短时间内攒够 48dp。
    LaunchedEffect(controlsVisible, interactingWithControls, toolbarSwipeAutoHide) {
        if (!controlsVisible || interactingWithControls || !toolbarSwipeAutoHide) {
            scrollAccumulatedPx = 0f
            lastScrollFraction = null
            return@LaunchedEffect
        }
        pendingFraction.collect { f ->
            val last = lastScrollFraction
            lastScrollFraction = f
            if (last == null) return@collect
            // 阅读器内可滚动像素的近似值：一屏高度。fraction 是"章内可滚动比例"，
            // 乘以它就把比例增量换算成像素位移，量级与实际手指移动一致。
            val deltaPx = kotlin.math.abs(f - last) * viewportHeightPx
            if (deltaPx <= 0f) return@collect
            scrollAccumulatedPx += deltaPx
            // 任何真实位移都算"有效操作"，重置 3 秒无操作计时。
            scrollActivity.tryEmit(Unit)
            if (scrollAccumulatedPx >= autoHideThresholdPx) {
                scrollAccumulatedPx = 0f
                controlsVisible = false
            }
        }
    }

    // 无操作 3 秒后自动收起（需求 7 第 3 条）。任何一次"有效操作"都会重置计时：
    //  - 呼出/收起工具栏、滚动（scrollAccumulatedPx 变化）、打开/关闭面板都算有效操作；
    //  - 正在与控制交互（拖进度条、设置面板打开）时不计时，避免用户操作到一半工具栏消失。
    LaunchedEffect(controlsVisible, interactingWithControls) {
        if (!controlsVisible || interactingWithControls) return@LaunchedEffect
        // 每个 scrollActivity 事件都会让 first() 返回、循环重开一次 3 秒等待；没有事件时超时收起。
        // 不用 scrollTick 作为 key，避免滚动事件触发整块 Content 重组。
        while (true) {
            val activity = kotlinx.coroutines.withTimeoutOrNull(TOOLBAR_AUTO_HIDE_DELAY_MS) {
                scrollActivity.first()
            }
            if (activity == null) {
                controlsVisible = false
                break
            }
        }
    }

    // 点击工具栏上的任何按钮都算一次有效操作（需求：点完「下一章」后 3 秒计时重新开始）。
    //  - 发一个 scrollActivity 事件重置无操作计时；
    //  - 清掉累计的滚动距离并丢弃上一次 fraction，避免按钮导致的程序化跳转（章内 fraction
    //    大跨度变化）被上面的滑动回调误判成"用户滑动"，立刻把工具栏收起。
    val noteToolbarInteraction: () -> Unit = {
        scrollActivity.tryEmit(Unit)
        scrollAccumulatedPx = 0f
        lastScrollFraction = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(background),
    ) {
        when {
            error != null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(MR.strings.novel_open_failed),
                        color = foreground,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = error,
                        color = foreground.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(
                        colors = AppControlDefaults.buttonColors(),
                        onClick = onRetry,
                        modifier = Modifier.padding(top = 16.dp),
                    ) {
                        Text(stringResource(MR.strings.action_retry))
                    }
                }
            }
            loading -> {
                // Never a blank screen while the reader initialises (chapter index + first chapter
                // spec can take a moment on cold start): show the book title with a spinner on the
                // reader's own background so the transition into the content is not a white flash.
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    if (!novel?.title.isNullOrBlank()) {
                        Text(
                            text = novel?.title.orEmpty(),
                            color = foreground.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                }
            }
            novel == null -> {}
            chapters.isEmpty() -> {
                Text(
                    text = stringResource(MR.strings.novel_no_chapters),
                    color = foreground,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            else -> {
                val density = LocalDensity.current
                val textPaint = remember { TextPaint().apply { isAntiAlias = true } }
                // 自研工具栏的唯一输入：View 里当前选区的屏幕包围盒。null = 无选区或正在拖手柄。
                var selectionUi by remember { mutableStateOf<NovelSelectionUi?>(null) }

                // Inner BackHandler registers after the reader-exit handler: close card/panel or
                // clear selection first, never exit the whole reader while an overlay is active.
                val transientPanelOpen = activeOverlay is ReaderOverlayUi.HighlightColors ||
                    activeOverlay is ReaderOverlayUi.Lookup ||
                    activeOverlay is ReaderOverlayUi.NoteBubble ||
                    activeOverlay is ReaderOverlayUi.HighlightBubble ||
                    activeOverlay is ReaderOverlayUi.BookmarkBubble
                BackHandler(enabled = transientPanelOpen || selectionSnapshot != null) {
                    if (transientPanelOpen) {
                        viewModel.annotations.closeTransientOverlay()
                    } else {
                        pagedView?.clearSelectionFromAction()
                        viewModel.annotations.dismissEverythingTransient()
                    }
                }

                LaunchedEffect(pendingJump, currentSpec, pagedView) {
                    val req = pendingJump ?: return@LaunchedEffect
                    val pv = pagedView ?: return@LaunchedEffect
                    if (currentSpec?.index == req.chapterIndex) {
                        pv.requestExactLanding(
                            segmentIndex = req.segmentIndex,
                            rawOffsetInBody = req.rawOffsetInBody,
                            flashSpans = req.flashSpans,
                            fallbackFraction = req.fallbackFraction,
                        )
                        viewModel.annotations.consumeJump(req.token)
                    }
                }

                LaunchedEffect(viewMarks, pagedView) {
                    pagedView?.setPersistentHighlights(viewMarks.highlights)
                    pagedView?.setNoteUnderlineSpans(viewMarks.noteUnderlines)
                    pagedView?.setBookmarkMarkers(viewMarks.bookmarkMarkers)
                }

                LaunchedEffect(feedback?.id) {
                    val current = feedback ?: return@LaunchedEffect
                    kotlinx.coroutines.delay(3500)
                    viewModel.annotations.clearFeedback(current.id)
                }
                // Chapter-pull indicator styling: theme accent + the existing chapter strings, so
                // the overlay matches the reader's own design language (no new strings needed).
                val accentArgb = MaterialTheme.colorScheme.primary.toArgb()
                val selectionTintArgb = if (contrastRatio(Color(accentArgb), background) >= 3f) {
                    accentArgb
                } else {
                    foreground.toArgb()
                }
                val nextChapterLabel = stringResource(MR.strings.novel_next_chapter)
                val prevChapterLabel = stringResource(MR.strings.novel_previous_chapter)
                // 三个选项必须映射到三个**不同**的行为，否则用户看到的就是"选哪个都一样"。
                //
                // 历史缺陷：这里原来只区分 CENTER 与"其它"，于是「左对齐」和「两端对齐」
                // 落到同一个 ALIGN_NORMAL，设置里三个选项只有两种效果。
                //
                // 现在：
                // - LEFT   → ALIGN_NORMAL（左对齐，右边参差）
                // - CENTER → ALIGN_CENTER（居中）
                // - JUSTIFY→ 仍用 ALIGN_NORMAL 断行，但绘制时把每行**拉满列宽**
                //            （见 NovelPagedView 的 justifyText：中文整行本就是满的，
                //             差别体现在每段最后一行之外的行，以及西文段落）
                val alignment = when (textAlign) {
                    NovelTextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                    else -> Layout.Alignment.ALIGN_NORMAL
                }
                val justify = textAlign == NovelTextAlign.JUSTIFY
                // StaticLayout-paginated page view: one page per screen, tap left/right to turn.
                // Progress is page-exact and updates on every page turn (real time).
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        NovelPagedView(
                            context = ctx,
                            onPositionChange = { index, fraction -> onPositionChange(index, fraction) },
                            onToggleControls = { controlsVisible = !controlsVisible },
                            onChapterRequested = { index, forward -> onChapterRequested(index, forward) },
                            onLinkClick = onLinkClick,
                        ).also { pagedView = it }
                    },
                    update = { view ->
                        val anchorChapter = chapters.getOrNull(currentIndex)
                        view.setChapterAnchorContext(
                            chapterKey = if (novel != null && anchorChapter != null) {
                                ReaderAnnotationUiLogic.chapterKeyFor(
                                    format = novel.format,
                                    type = novel.type,
                                    internalHref = anchorChapter.internalHref,
                                    filePath = anchorChapter.filePath,
                                    byteStart = anchorChapter.startOffset,
                                    fallbackIndex = currentIndex,
                                )
                            } else {
                                currentIndex.toString()
                            },
                            contentRef = ReaderAnnotationUiLogic.contentRefFor(anchorChapter?.internalHref),
                            chapterTitle = anchorChapter?.title ?: currentSpec?.title.orEmpty(),
                            sourceSize = novel?.fileSize ?: 0L,
                            sourceMtime = novel?.dateModified ?: 0L,
                        )
                        view.setPersistentHighlights(viewMarks.highlights)
                        view.setNoteUnderlineSpans(viewMarks.noteUnderlines)
                        view.setBookmarkMarkers(viewMarks.bookmarkMarkers)
                        view.onMarkTapListener = viewModel.annotations::onMarkTap
                        view.setTransientBubbleState(
                            open = activeOverlay is ReaderOverlayUi.NoteBubble ||
                                activeOverlay is ReaderOverlayUi.HighlightBubble ||
                                activeOverlay is ReaderOverlayUi.BookmarkBubble,
                            onOutsideTap = { viewModel.annotations.closeTransientOverlay() },
                        )
                        view.setGestureStyle(accentArgb, nextChapterLabel, prevChapterLabel)
                        view.setTapPageTurn(tapPageTurn)
                        view.setThemeBackdrop(theme == NovelReaderTheme.TEXTURE)
                        // 文本选择：高亮/手柄颜色由当前主题推导；选区仍由 View 独占管理，
                        // 这里只接收它的屏幕包围盒，用于驱动自研的 Compose 选择工具栏。
                        view.setSelectionSupport(
                            highlightColor = selectionTintArgb and 0x00FFFFFF or (0x38 shl 24),
                            handleColor = selectionTintArgb,
                            onCopy = { text ->
                                clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
                                copiedHint = true
                            },
                            onCleared = {
                                copiedHint = false
                                selectionUi = null
                            },
                            onStarted = { copiedHint = false },
                            onUiChanged = { ui ->
                                selectionUi = ui
                                if (ui != null) {
                                    // 进入选择/结束拖手柄：收起阅读器的顶部与底部控制栏，
                                    // 避免它们遮挡选区和自研工具栏。
                                    copiedHint = false
                                    controlsVisible = false
                                }
                            },
                            onSelectionEvent = viewModel.annotations::onSelectionEvent,
                        )
                        view.setContent(
                            contentId = contentGeneration,
                            current = currentSpec,
                            prev = prevSpec,
                            next = nextSpec,
                            textPaint = textPaint.apply {
                                // 用**排版值**（节流推进）而不是显示值：拖动字号滑块时每帧都到这里，
                                // 直接用显示值会让 paint 每帧变 → 整章排版每帧重启（审计 P-1 的根因）。
                                textSize = with(density) { layoutFontSize.sp.toPx() }
                                color = foreground.toArgb()
                                // **字体族必须真正落到 paint 上**。
                                //
                                // 旧实现把列表项的值（"" / serif / monospace / sans-serif）
                                // 直接交给 Typeface.create(name, NORMAL)：这些是**字体族别名**，
                                // 必须走 Typeface.create(name, style) 才会解析到真正的族，
                                // 而且 NORMAL 会让 serif/monospace 看起来和默认几乎一样。
                                // 现在按族名显式构造，并在别名无效时回退，保证四个选项互不相同。
                                typeface = when (fontFamily.lowercase()) {
                                    "", "default" -> Typeface.DEFAULT
                                    "serif" -> Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                                    "monospace" -> Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                                    "sans-serif" -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                                    else -> Typeface.create(fontFamily, Typeface.NORMAL)
                                }
                            },
                            backgroundColor = background.toArgb(),
                            textColor = foreground.toArgb(),
                            // 以下 4 个参数同样用排版值：正文按节流推进的值重排，松手时
                            // commitTypography 立刻对齐到最终值（显示值只驱动滑块与数字）。
                            horizontalPadding = with(density) { layoutHorizontalPadding.dp.toPx() }.toInt(),
                            topPadding = with(density) { 24.dp.toPx() }.toInt(),
                            bottomPadding = with(density) { 24.dp.toPx() }.toInt(),
                            // 正文按**排版值**重排：它是节流推进的，保证拖动时不会每帧重建
                            // 整章 StaticLayout（那样会掉到个位数帧率）；松手时由 commitTypography
                            // 立刻对齐到最终值，所以最终版式与显示数字完全一致。
                            lineSpacingMultiple = NovelTypography.lineSpacingMultiplierOf(layoutLineHeight),
                            // 段落间距单位是「0.015 字号」的倍数（见 NovelTypography），
                            // 由视图按**字号**换算成像素——不乘行距，因此与行距完全正交。
                            paragraphSpacing = NovelTypography.clampParaStored(layoutParagraphSpacing),
                            alignment = alignment,
                            firstLineIndentCount = layoutFirstLineIndent.coerceIn(0, 4),
                            letterSpacingEm = layoutLetterSpacing / 100f,
                            fontFamilyName = fontFamily,
                            justify = justify,
                            // 重放优先：视图实例被重建（旋转/尺寸变化）时接着上次读的位置；
                            // 否则才用"打开/跳转"的显式请求。见 takeReplayFraction 的说明。
                            initialFraction = onTakeReplayFraction() ?: onTakeInitialFraction(),
                            initialAnchor = onTakeInitialAnchor(),
                            // 搜索命中落点：anchor 优先、其次精确块落点、最后才是 fraction
                            // （优先级由 NovelPagedView 内部保证）。
                            initialLanding = onTakeInitialLanding()?.toSegmentLanding(),
                            underlineStyle = underlineStyle,
                            conversionMode = conversionMode,
                            pinyinEnabled = pinyinAnnotation,
                        )
                    },
                )

                // 自动滚动 / 自动翻页：偏好或切章后（重新）启用。
                LaunchedEffect(autoPage, autoScroll, autoPageIntervalMs, autoScrollSpeed, contentGeneration) {
                    val v = pagedView ?: return@LaunchedEffect
                    when {
                        // 存储值是**档位 ×10**（10..100），必须经 NovelAutoScroll 换算成每帧像素；
                        // 直接把档位当像素会让最低档几乎静止、最高档比旧版最慢档还慢。
                        autoScroll -> v.startAutoScroll(NovelAutoScroll.pixelsPerFrame(autoScrollSpeed))
                        autoPage -> v.startAutoPage(autoPageIntervalMs.toLong())
                        else -> v.stopAuto()
                    }
                }

                // Always-visible reading progress: the current chapter's own progress (0..1 from
                // chapter start to chapter end), follows every page turn in real time.
                NovelProgressBar(
                    pendingFraction = pendingFraction,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // 复制成功的反馈（需求 5）：轻量、主题内、无系统菜单。
                //
                // 用 AnimatedVisibility 做透明度过渡而不是 Toast：Toast 是系统样式（白底/黑底、
                // 平台字体），在纸色或纯黑阅读主题上非常突兀；这里用阅读器自己的前景/背景色，
                // 与正文同色系，位置贴在进度条上方，不遮挡正在阅读的文字。
                AnimatedVisibility(
                    visible = copiedHint,
                    enter = fadeIn(tween(CONTROLS_ANIM_MS)),
                    exit = fadeOut(tween(CONTROLS_ANIM_MS)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 56.dp),
                ) {
                    Surface(
                        color = foreground.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.novel_copied),
                            color = foreground,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                        )
                    }
                }

                // 顶部工具栏：淡入 + 从顶部滑入，淡出 + 向上滑出。
                AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(tween(CONTROLS_ANIM_MS)) + slideInVertically(tween(CONTROLS_ANIM_MS)) { -it },
                    exit = fadeOut(tween(CONTROLS_ANIM_MS)) + slideOutVertically(tween(CONTROLS_ANIM_MS)) { -it },
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    Surface(
                        color = background.copy(alpha = 0.95f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.statusBarsPadding()) {
                            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = {
                                    noteToolbarInteraction()
                                    onBack()
                                }) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.ArrowBack,
                                        stringResource(MR.strings.action_back),
                                        tint = foreground,
                                    )
                                }
                                Text(
                                    text = if (chapters.isNotEmpty()) {
                                        "${currentIndex + 1}/${chapters.size} · ${chapters.getOrNull(
                                            currentIndex,
                                        )?.title.orEmpty()}"
                                    } else {
                                        ""
                                    },
                                    color = foreground,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                var bookmarkMenuOpen by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(
                                        onClick = {
                                            noteToolbarInteraction()
                                            bookmarkMenuOpen = true
                                        },
                                        modifier = Modifier.testTag("reader_bookmark_menu_button"),
                                    ) {
                                        Icon(
                                            Icons.Outlined.BookmarkBorder,
                                            stringResource(MR.strings.novel_current_position_bookmark),
                                            tint = foreground,
                                        )
                                    }
                                    androidx.compose.material3.DropdownMenu(
                                        expanded = bookmarkMenuOpen,
                                        onDismissRequest = { bookmarkMenuOpen = false },
                                    ) {
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(stringResource(MR.strings.novel_current_position_bookmark)) },
                                            onClick = {
                                                bookmarkMenuOpen = false
                                                val snap = pagedView?.currentReadingPositionSnapshot()
                                                viewModel.annotations.openNewBookmark(
                                                    snap,
                                                    chapters.getOrNull(currentIndex)?.title.orEmpty(),
                                                )
                                            },
                                            modifier = Modifier.testTag("bookmark_add_current"),
                                        )
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(stringResource(MR.strings.novel_open_annotations)) },
                                            onClick = {
                                                bookmarkMenuOpen = false
                                                viewModel.annotations.openAnnotationNotebook("all")
                                            },
                                            modifier = Modifier.testTag("open_notebook_menu"),
                                        )
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(stringResource(MR.strings.novel_bookmark_list_title)) },
                                            onClick = {
                                                bookmarkMenuOpen = false
                                                viewModel.annotations.openAnnotationNotebook("bookmarks")
                                            },
                                            modifier = Modifier.testTag("open_bookmark_manager_menu"),
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    noteToolbarInteraction()
                                    showToc = true
                                }) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.FormatListBulleted,
                                        stringResource(MR.strings.novel_toc),
                                        tint = foreground,
                                    )
                                }
                                // 全文搜索入口：与目录/设置同一行、同一 IconButton 规格（48dp 触摸区、
                                // 同色 tint、同样的点击反馈），保持现有原生工具栏视觉一致。
                                IconButton(onClick = {
                                    noteToolbarInteraction()
                                    onOpenSearch()
                                }) {
                                    Icon(
                                        Icons.Outlined.Search,
                                        stringResource(MR.strings.novel_search),
                                        tint = foreground,
                                    )
                                }
                                IconButton(onClick = {
                                    noteToolbarInteraction()
                                    showSettings = true
                                }) {
                                    Icon(
                                        Icons.Outlined.Settings,
                                        stringResource(MR.strings.novel_settings),
                                        tint = foreground,
                                    )
                                }
                                // 文字编码入口**已移入阅读设置面板**（需求：顶部导航栏不再单独显示编码入口）。
                                // 编码是"文件属性"而非"翻页操作"，放在设置里与其它显示/排版选项同处一栏更合理，
                                // 也避免了顶部一行挤五个图标。菜单实现见 NovelReaderSettingsPanel 的编码分组。
                            }
                        }
                    }
                }

                // 底部进度条/章节按钮区：淡入 + 从底部滑入，淡出 + 向下滑出。
                AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(tween(CONTROLS_ANIM_MS)) + slideInVertically(tween(CONTROLS_ANIM_MS)) { it },
                    exit = fadeOut(tween(CONTROLS_ANIM_MS)) + slideOutVertically(tween(CONTROLS_ANIM_MS)) { it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    Surface(
                        color = background.copy(alpha = 0.95f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp)) {
                            val liveFraction by pendingFraction.collectAsStateWithLifecycle()
                            val overall by overallProgress.collectAsStateWithLifecycle()
                            // 双进度数字：**左=本章、右=全书**。
                            //
                            // 两者数据源完全独立，因此不会互相冒充：
                            //  - 本章 = [pendingFraction]（当前章节文档内 0..1 的可滚动比例，
                            //    随翻页实时更新，切章后自动变成新章节的值 —— 绝不是章节序号）；
                            //  - 全书 = [overallProgress]（按已读章节记录 + 阅读前沿章内进度，
                            //    见 [NovelProgress.nextOverall]），与落库的 reading_progress 同一口径。
                            //
                            // 性能：两行都只读本作用域已有的两个 StateFlow，没有额外 collect、
                            // 没有额外重排；三个状态值变化时这个 Column 才会重组。
                            androidx.compose.foundation.layout.Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    // 本章进度：固定三位小数（见 NovelProgress.DECIMALS）。
                                    text = stringResource(
                                        MR.strings.novel_chapter_progress,
                                        NovelProgress.formatFraction(liveFraction),
                                    ),
                                    color = foreground.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    // 整体阅读进度：同样三位小数；回看已读章节不会降低。
                                    // 点击打开的是“按当前位置跳转”的输入框（见下方初始值），
                                    // 两者刻意不共用数值，避免把已读高水位当成当前章节位置。
                                    text = stringResource(
                                        MR.strings.novel_overall_progress,
                                        NovelProgress.format(overall),
                                    ),
                                    color = foreground.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(
                                            onClickLabel = stringResource(MR.strings.novel_progress_jump),
                                        ) { showJumpDialog = true }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                            // 进度条以当前章节为单位：起点=当前章节开头，终点=当前章节结尾。
                            var preview by remember { mutableStateOf<Float?>(null) }
                            Slider(
                                value = preview ?: liveFraction,
                                onValueChange = { value ->
                                    preview = value
                                    // 拖动进度条属于"正在使用阅读控制"，禁止自动隐藏（需求 7 第 6 条）。
                                    sliderInteracting = true
                                    onSeekInChapter(value) // real-time: content follows the thumb
                                },
                                onValueChangeFinished = {
                                    preview?.let(onSeekInChapter)
                                    preview = null
                                    sliderInteracting = false
                                },
                                colors = AppControlDefaults.sliderColors(),
                            )
                            androidx.compose.foundation.layout.Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                            ) {
                                TextButton(
                                    onClick = {
                                        noteToolbarInteraction()
                                        onPrevious()
                                    },
                                    enabled = currentIndex > 0,
                                ) {
                                    Text(stringResource(MR.strings.novel_previous_chapter), color = foreground)
                                }
                                TextButton(
                                    onClick = {
                                        noteToolbarInteraction()
                                        onNext()
                                    },
                                    enabled = currentIndex < chapters.lastIndex,
                                ) {
                                    Text(stringResource(MR.strings.novel_next_chapter), color = foreground)
                                }
                            }
                        }
                    }
                }

                // 自研文本选择工具栏：严格顺序 复制 → 查词 → 高亮 → 批注 → 书签（全选/取消选择收进 ⋮）。
                val effectiveSelectionUi = selectionUi ?: selectionSnapshot?.bounds?.let { NovelSelectionUi(it) }
                val toolbarOverlay = activeOverlay is ReaderOverlayUi.None || activeOverlay is ReaderOverlayUi.HighlightColors
                if (effectiveSelectionUi != null && selectionSnapshot != null && !handleDragging && toolbarOverlay) {
                    NovelSelectionToolbarOverlay(
                        selection = effectiveSelectionUi,
                        background = background,
                        foreground = foreground,
                        onCopy = {
                            pagedView?.copySelectionToClipboard()
                            selectionUi = null
                            viewModel.annotations.dismissEverythingTransient()
                            viewModel.annotations.onSelectionEvent(NovelSelectionEvent.Cleared("action"))
                        },
                        onLookup = {
                            viewModel.annotations.openLookup(
                                pagedView?.currentSelectionSnapshot() ?: selectionSnapshot,
                            )
                        },
                        onHighlight = { viewModel.annotations.toggleHighlightColors() },
                        onNote = {
                            viewModel.annotations.openNewNote(
                                pagedView?.currentSelectionSnapshot() ?: selectionSnapshot,
                            )
                        },
                        onBookmark = {
                            val snap = pagedView?.currentSelectionSnapshot() ?: selectionSnapshot
                            viewModel.annotations.openNewBookmarkEditor(
                                snap,
                                chapters.getOrNull(currentIndex)?.title.orEmpty(),
                            )
                        },
                        onSelectAll = { pagedView?.selectAllTextFromToolbar() },
                        onDismissSelection = {
                            pagedView?.clearSelectionFromAction()
                            viewModel.annotations.dismissEverythingTransient()
                        },
                        highlightPanelExpanded = activeOverlay is ReaderOverlayUi.HighlightColors,
                        onHighlightColor = { color ->
                            val snap = pagedView?.currentSelectionSnapshot() ?: selectionSnapshot
                            val blocks = ReaderAnnotationUiLogic.anchorBlocksForSpec(currentSpec)
                            interactionScope.launch {
                                viewModel.annotations.saveHighlightFromSelection(snap, color, blocks)
                            }
                            pagedView?.clearSelectionFromAction()
                        },
                        onRemoveHighlight = {
                            val snap = pagedView?.currentSelectionSnapshot() ?: selectionSnapshot
                            interactionScope.launch {
                                viewModel.annotations.deleteHighlightsIntersectingSelection(snap)
                            }
                            pagedView?.clearSelectionFromAction()
                        },
                        hasOverlappingHighlight = viewModel.annotations.overlappingHighlightFor(selectionSnapshot) != null ||
                            allHighlights.any { it.anchor.chapterIndexHint == currentIndex && it.anchor.chapterKey == selectionSnapshot?.anchor?.chapterKey },
                        activeHighlightColor = viewModel.annotations.overlappingHighlightFor(selectionSnapshot)?.colorArgb
                            ?: viewModel.annotations.lastHighlightColor.value,
                        onCustomColorClick = { viewModel.annotations.openCustomColorDialog() },
                    )
                }

                if (activeOverlay is ReaderOverlayUi.Lookup && !handleDragging && effectiveSelectionUi != null) {
                    LookupPinyinOverlay(
                        selectionBounds = effectiveSelectionUi.bounds,
                        state = lookupState,
                        background = background,
                        foreground = foreground,
                        onClose = { viewModel.annotations.closeTransientOverlay() },
                    )
                }

                feedback?.let { fb ->
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn(tween(CONTROLS_ANIM_MS)),
                        exit = fadeOut(tween(CONTROLS_ANIM_MS)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 56.dp),
                    ) {
                        Surface(
                            color = background,
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, foreground.copy(alpha = 0.2f)),
                            shadowElevation = 4.dp,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    text = fb.message,
                                    color = foreground,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (fb.undoAction != null && fb.undoLabel != null) {
                                    TextButton(
                                        onClick = {
                                            viewModel.annotations.clearFeedback(fb.id)
                                            fb.undoAction.invoke()
                                        },
                                    ) { Text(fb.undoLabel, color = foreground) }
                                }
                                TextButton(
                                    onClick = {
                                        viewModel.annotations.clearFeedback(fb.id)
                                        viewModel.annotations.openAnnotationNotebook("all")
                                    },
                                    modifier = Modifier.testTag("feedback_open_notebook"),
                                ) {
                                    Text(stringResource(MR.strings.novel_open_annotations), color = foreground)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 阅读设置面板：作为根 Box 的最后一个子节点叠在最上层（正文之上、不做 scrim 遮罩），
        // 关掉 ModalBottomSheet 后正文始终可见且可交互，调参时能实时看到正文重排效果。
        NovelReaderSettingsPanel(
            visible = showSettings,
            onDismiss = { showSettings = false },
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
            onUnderlineStyleChange = onUnderlineStyleChange,
            onConversionModeChange = onConversionModeChange,
            onPinyinAnnotationChange = onPinyinAnnotationChange,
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
            onToolbarSwipeAutoHideChange = onToolbarSwipeAutoHideChange,
            onEncodingOverrideChange = onEncodingOverrideChange,
        )
    }

    if (showToc) {
        NovelTocSheet(
            chapters = chapters,
            tocTree = tocTree,
            tocExpanded = tocExpanded,
            currentIndex = currentIndex,
            pendingFraction = pendingFraction,
            onRevealToc = onRevealToc,
            onToggleNode = onToggleTocNode,
            onOpenNode = { node ->
                showToc = false
                onOpenTocNode(node)
            },
            onDismiss = { showToc = false },
        )
    }

    if (showJumpDialog) {
        // 跳转输入框预填的是**当前阅读位置**（按章节序号 + 章内比例换算），
        // 不是按已读记录算出的整体进度；已读完 100 章后回到第 1 章时仍从 0% 开始跳转。
        val liveFraction by pendingFraction.collectAsStateWithLifecycle()
        NovelProgressJumpDialog(
            initialPercent = NovelProgress.format(
                NovelProgress.overall(currentIndex, liveFraction, chapters.size),
            ),
            background = background,
            foreground = foreground,
            onDismiss = { showJumpDialog = false },
            onConfirm = { percent ->
                showJumpDialog = false
                // 只在用户点确认后才执行跳转：输入过程中不改变任何阅读位置。
                onSeekToOverallProgress(percent / 100.0)
            },
        )
    }

    val accentForMarks = MaterialTheme.colorScheme.primary.toArgb()
    when (val ov = activeOverlay) {
        is ReaderOverlayUi.NoteEditor -> {
            ReaderNoteEditorDialog(
                titleText = stringResource(MR.strings.novel_selection_note),
                initialText = ov.initialText,
                quote = ov.quote,
                initialColorArgb = ov.initialColorArgb,
                defaultMarkerColor = accentForMarks,
                isNew = ov.noteId == null,
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeTransientOverlay() },
                onSave = { text, color ->
                    val ok = viewModel.annotations.saveNote(text, color)
                    if (ok) pagedView?.clearSelectionFromAction()
                    ok
                },
                onDelete = ov.noteId?.let { noteId ->
                    suspend {
                        viewModel.annotations.deleteNoteById(noteId)
                        viewModel.annotations.closeTransientOverlay()
                        pagedView?.clearSelectionFromAction()
                    }
                },
            )
        }
        is ReaderOverlayUi.BookmarkEditor -> {
            ReaderBookmarkEditorDialog(
                initialTitle = ov.initialTitle,
                initialRemark = ov.initialRemark,
                initialColorArgb = ov.initialColorArgb,
                quote = ov.quote,
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeTransientOverlay() },
                onSave = { title, remark, colorArgb ->
                    interactionScope.launch {
                        viewModel.annotations.saveBookmarkEditor(title, remark, colorArgb)
                        pagedView?.clearSelectionFromAction()
                    }
                },
            )
        }
        is ReaderOverlayUi.CustomColor -> {
            ReaderCustomColorDialog(
                initialColorArgb = viewModel.annotations.lastHighlightColor.value,
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeCustomColorDialog() },
                onApply = { color ->
                    val snap = pagedView?.currentSelectionSnapshot() ?: selectionSnapshot
                    val blocks = ReaderAnnotationUiLogic.anchorBlocksForSpec(currentSpec)
                    interactionScope.launch {
                        viewModel.annotations.saveHighlightFromSelection(snap, color, blocks)
                    }
                    pagedView?.clearSelectionFromAction()
                },
            )
        }
        is ReaderOverlayUi.Notebook -> {
            val defaultMarkerColor = accentForMarks
            NovelAnnotationNotebookSheet(
                initialTab = ov.initialTab,
                highlights = allHighlights,
                notes = allNotes,
                bookmarks = allBookmarks,
                currentChapterIndex = currentIndex,
                chapterIndexForKey = { key, hint ->
                    chapters.indexOfFirst { ch ->
                        novel != null && ReaderAnnotationUiLogic.chapterKeyFor(
                            novel.format, novel.type, ch.internalHref, ch.filePath, ch.startOffset, hint,
                        ) == key
                    }.takeIf { it >= 0 } ?: hint
                },
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeTransientOverlay() },
                onJumpBookmark = { bm ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(bm.anchor, accentForMarks, allowFractionFallback = true)
                },
                onEditBookmark = { bm -> viewModel.annotations.openEditBookmark(bm) },
                onDeleteBookmark = { id -> viewModel.annotations.deleteBookmarkById(id) },
                onJumpHighlight = { hl ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(hl.anchor, hl.colorArgb, allowFractionFallback = false)
                },
                onRecolorHighlight = { id, color ->
                    interactionScope.launch { viewModel.annotations.updateHighlightColorById(id, color) }
                },
                onDeleteHighlight = { id -> viewModel.annotations.deleteHighlightById(id) },
                onJumpNote = { note ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(note.anchor, note.colorArgb ?: defaultMarkerColor, allowFractionFallback = false)
                },
                onEditNote = { note -> viewModel.annotations.openEditNote(note) },
                onDeleteNote = { id -> interactionScope.launch { viewModel.annotations.deleteNoteById(id) } },
            )
        }
        is ReaderOverlayUi.NoteBubble -> {
            val note = allNotes.firstOrNull { it.id == ov.noteId }
            if (note != null) {
                NoteBubbleCardOverlay(
                    anchorBounds = ov.anchorBounds,
                    note = note,
                    defaultNoteColorArgb = viewModel.annotations.defaultNoteColorArgb,
                    background = background,
                    foreground = foreground,
                    onClose = { viewModel.annotations.closeTransientOverlay() },
                    onSaveEdit = { text, color ->
                        interactionScope.launch { viewModel.annotations.updateNoteInline(ov.noteId, text, color) }
                    },
                    onRecolor = { color ->
                        interactionScope.launch { viewModel.annotations.recolorNote(ov.noteId, color) }
                    },
                    onCustomColorClick = {
                        viewModel.annotations.openMarkColorPicker(
                            "note", note.id, note.colorArgb ?: viewModel.annotations.defaultNoteColorArgb, ov.anchorBounds,
                        )
                    },
                    onDelete = {
                        interactionScope.launch { viewModel.annotations.deleteNoteWithUndo(ov.noteId) }
                    },
                )
            }
        }
        is ReaderOverlayUi.HighlightBubble -> {
            val hl = allHighlights.firstOrNull { it.id == ov.highlightId }
            if (hl != null) {
                HighlightBubbleCardOverlay(
                    anchorBounds = ov.anchorBounds,
                    highlight = hl,
                    background = background,
                    foreground = foreground,
                    onClose = { viewModel.annotations.closeTransientOverlay() },
                    onRecolor = { color -> interactionScope.launch { viewModel.annotations.updateHighlightColorById(ov.highlightId, color) } },
                    onCustomColorClick = {
                        viewModel.annotations.openMarkColorPicker("highlight", hl.id, hl.colorArgb, ov.anchorBounds)
                    },
                    onAddNote = { viewModel.annotations.openNewNoteForHighlight(hl) },
                    onAddBookmark = { viewModel.annotations.addBookmarkForHighlight(hl) },
                    onCopyText = { viewModel.annotations.copyHighlightText(hl) },
                    onDelete = { interactionScope.launch { viewModel.annotations.deleteHighlightWithUndo(ov.highlightId) } },
                )
            }
        }
        is ReaderOverlayUi.BookmarkBubble -> {
            val bm = allBookmarks.firstOrNull { it.id == ov.bookmarkId }
            if (bm != null) {
                BookmarkBubbleCardOverlay(
                    anchorBounds = ov.anchorBounds,
                    bookmark = bm,
                    chapterTitle = bm.anchor.chapterTitleSnapshot.ifBlank {
                        chapters.getOrNull(bm.anchor.chapterIndexHint)?.title.orEmpty()
                    },
                    background = background,
                    foreground = foreground,
                    onClose = { viewModel.annotations.closeTransientOverlay() },
                    onSaveRemark = { remark -> interactionScope.launch { viewModel.annotations.updateBookmarkRemark(ov.bookmarkId, remark) } },
                    onRecolor = { color -> interactionScope.launch { viewModel.annotations.recolorBookmark(ov.bookmarkId, color) } },
                    onCustomColorClick = {
                        viewModel.annotations.openMarkColorPicker("bookmark", bm.id, bm.colorArgb, ov.anchorBounds)
                    },
                    onJump = {
                        viewModel.annotations.closeTransientOverlay()
                        viewModel.jumpToAnchor(bm.anchor, bm.colorArgb, allowFractionFallback = true)
                    },
                    onDelete = { interactionScope.launch { viewModel.annotations.deleteBookmarkWithUndo(ov.bookmarkId) } },
                )
            }
        }
        is ReaderOverlayUi.MarkColorPicker -> {
            ReaderHexColorPickerDialog(
                title = stringResource(MR.strings.novel_selection_custom_color),
                initialColorArgb = ov.initialColorArgb,
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeTransientOverlay() },
                onConfirm = { color -> viewModel.annotations.applyMarkColorFromPicker(ov.kind, ov.targetId, color) },
            )
        }
        is ReaderOverlayUi.MarksCenter -> {
            val chapterPairs = chapters.mapIndexed { idx, ch ->
                val key = if (novel != null) {
                    ReaderAnnotationUiLogic.chapterKeyFor(
                        novel.format, novel.type, ch.internalHref, ch.filePath, ch.startOffset, idx,
                    )
                } else {
                    idx.toString()
                }
                key to ch.title
            }
            ReaderMarksCenterSheet(
                chapterKeysAndTitles = chapterPairs,
                highlights = allHighlights,
                notes = allNotes,
                bookmarks = allBookmarks,
                defaultNoteColorArgb = viewModel.annotations.defaultNoteColorArgb,
                initialCategory = ov.initialCategory,
                background = background,
                foreground = foreground,
                onDismiss = { viewModel.annotations.closeTransientOverlay() },
                onJumpHighlight = { hl ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(hl.anchor, hl.colorArgb, allowFractionFallback = false)
                },
                onJumpNote = { note ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(note.anchor, note.colorArgb ?: viewModel.annotations.defaultNoteColorArgb, allowFractionFallback = false)
                },
                onJumpBookmark = { bm ->
                    viewModel.annotations.closeTransientOverlay()
                    viewModel.jumpToAnchor(bm.anchor, bm.colorArgb, allowFractionFallback = true)
                },
                onEditNote = { note -> viewModel.annotations.openNoteBubbleForItem(note.id) },
                onEditBookmark = { bm -> viewModel.annotations.openBookmarkBubbleForItem(bm.id) },
                onRecolorHighlight = { id, color ->
                    interactionScope.launch { viewModel.annotations.updateHighlightColorById(id, color) }
                },
                onDeleteHighlights = { ids -> viewModel.annotations.deleteMarksByKindBatch(ids, emptyList(), emptyList()) },
                onDeleteNotes = { ids -> viewModel.annotations.deleteMarksByKindBatch(emptyList(), ids, emptyList()) },
                onDeleteBookmarks = { ids -> viewModel.annotations.deleteMarksByKindBatch(emptyList(), emptyList(), ids) },
            )
        }
        else -> Unit
    }
}

/**
 * 点击底部百分比后弹出的原生输入界面：输入 0–100（支持小数）后跳转到整本对应位置。
 *
 * 行为约定（用户明确要求）：
 *  - 输入过程中**不**改变阅读位置；只有点击「跳转」才执行；
 *  - 取消不改变进度；
 *  - 负数 / 超过 100 / 非数字 / 多个小数点一律拒绝：确认按钮禁用并显示行内错误；
 *  - 打开时显示当前进度并预填，键盘直接可编辑；输入法「完成」等同确认。
 *
 * 校验逻辑复用 [NovelProgress.parsePercent]（纯函数，带单测），UI 只负责呈现。
 */
@Composable
private fun NovelProgressJumpDialog(
    initialPercent: String,
    background: Color,
    foreground: Color,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit,
) {
    var text by remember { mutableStateOf(initialPercent) }
    val parsed = remember(text) { NovelProgress.parsePercent(text) }
    val invalid = text.isNotBlank() && parsed == null
    var showError by remember { mutableStateOf(false) }

    fun submit() {
        val value = NovelProgress.parsePercent(text)
        if (value == null) {
            showError = true
        } else {
            onConfirm(value)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = foreground,
        textContentColor = foreground,
        title = { Text(stringResource(MR.strings.novel_progress_jump_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(MR.strings.novel_progress_jump_current, initialPercent),
                    color = foreground.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        showError = false
                    },
                    singleLine = true,
                    isError = showError || invalid,
                    placeholder = { Text(stringResource(MR.strings.novel_progress_jump_hint)) },
                    suffix = { Text("%") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showError || invalid) {
                    Text(
                        text = stringResource(MR.strings.novel_progress_jump_invalid),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = parsed != null) {
                Text(stringResource(MR.strings.novel_progress_jump_go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel), color = foreground)
            }
        },
    )
}

/**
 * 树形目录面板（阅读中）：使用共享的 [NovelTocRow]/[buildTocRows]（与小说主页导航同一实现）。
 *
 * - 行数据由 [buildTocRows] 从（树, 展开集合）一次性推导，与滚动进度无关；
 * - 每行以 [NovelTocNode.path] 作为 LazyColumn key，展开/折叠只增删受影响的分支行，
 *   不重置滚动位置与其他分支的展开状态；
 * - 打开面板时把当前章节的祖先分支并入展开集合（只增不减），并在列表稳定后滚动定位到
 *   当前章节所在行（仅首次，之后的展开/折叠不再跳回）。
 */
@Composable
private fun NovelTocSheet(
    chapters: List<ReaderChapter>,
    tocTree: List<NovelTocNode>,
    tocExpanded: Set<String>,
    currentIndex: Int,
    pendingFraction: StateFlow<Float>,
    onRevealToc: (Int) -> Unit,
    onToggleNode: (String) -> Unit,
    onOpenNode: (NovelTocNode) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val liveFraction by pendingFraction.collectAsStateWithLifecycle()
    val tocListState = rememberLazyListState()

    // 打开时确保当前章节可见（并入祖先路径，不折叠任何已展开分支）。
    LaunchedEffect(Unit) { onRevealToc(currentIndex) }

    // 可见行只依赖（树, 展开集合）；展开/折叠之外不会重建列表。
    val rows = remember(tocTree, tocExpanded) { buildTocRows(tocTree, tocExpanded) }
    val currentRowIndex = remember(tocTree, tocExpanded, currentIndex) {
        rows.indexOfFirst { it.node.chapterIndex == currentIndex }
    }

    // 首次打开定位到当前章节所在行；之后的操作保持滚动位置。
    var autoScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(currentRowIndex, rows.size) {
        if (!autoScrolled && currentRowIndex >= 0) {
            tocListState.scrollToItem(currentRowIndex)
            autoScrolled = true
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Text(
                text = stringResource(MR.strings.novel_toc),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            // 目录可能非常长（整本 EPUB/TXT 可达上千章）。共享的 VerticalFastScroller
            // 在右侧绘制明显的可拖动拇指并随 tocListState 滚动实时反映位置；它只覆盖
            // 列表右侧内边距区域（contentPadding.end），不遮挡标题/进度文字，也不拦截
            // 列表主体的滚动与点击。
            VerticalFastScroller(
                listState = tocListState,
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
            ) {
                LazyColumn(
                    state = tocListState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(end = 16.dp),
                ) {
                items(rows, key = { it.path }) { row ->
                    NovelTocRow(
                        row = row,
                        expanded = tocExpanded,
                        isCurrent = row.node.chapterIndex == currentIndex,
                        onToggle = onToggleNode,
                        onNodeClick = { node ->
                            if (node.chapterIndex != null) {
                                onOpenNode(node)
                            } else if (node.children.isNotEmpty()) {
                                onToggleNode(node.path)
                            }
                        },
                        trailing = @Composable { node ->
                            val index = node.chapterIndex
                            if (index != null && index in chapters.indices) {
                                val (read, position) = chapterProgress(
                                    chapters[index],
                                    index,
                                    currentIndex,
                                    liveFraction,
                                )
                                if (read || position > 0.0) {
                                    Text(
                                        // 目录行与底部进度同一精度（3 位小数），避免同一本书在两处
                                        // 显示两种精度（旧实现是 toInt()，0.5% 与 0.9% 都显示 0%）。
                                        text = stringResource(
                                            MR.strings.novel_progress_percent,
                                            NovelProgress.formatPercent(position * 100.0),
                                        ),
                                        color = if (index == currentIndex) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                            }
                        },
                    )
                }
                }
            }
        }
    }
}

/**
 * Always-visible thin reading progress bar showing the **current chapter's** progress (0..1 from
 * the chapter start to the chapter end). Collects [pendingFraction] in its own scope so only this
 * bar recomposes on every scroll tick (the reader content does not), and the bar follows the
 * finger in real time. Switching chapters automatically switches the bar to the new chapter.
 */
@Composable
private fun NovelProgressBar(
    pendingFraction: StateFlow<Float>,
    modifier: Modifier = Modifier,
) {
    val liveFraction by pendingFraction.collectAsStateWithLifecycle()
    val progress = liveFraction.coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { progress },
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
        trackColor = Color.Transparent,
    )
}

/**
 * Resolves the per-chapter read flag and progress fraction shown in the table of contents.
 *
 * Directory novels carry DB-backed [ReaderChapter.read]/[ReaderChapter.position] (their chapters
 * are separate files). Single-file TXT and EPUB chapters have no per-chapter row, so their state
 * is inferred from the current index: chapters before the current one are treated as read, the
 * current chapter uses the live [currentFraction], and everything after is unread.
 */
private fun chapterProgress(
    chapter: ReaderChapter,
    index: Int,
    currentIndex: Int,
    currentFraction: Float,
): Pair<Boolean, Double> {
    val directoryBacked = chapter.internalHref == null && chapter.startOffset < 0
    return if (directoryBacked) {
        chapter.read to chapter.position
    } else {
        when {
            index < currentIndex -> true to 1.0
            index == currentIndex -> (currentFraction >= 0.99) to currentFraction.toDouble().coerceIn(0.0, 1.0)
            else -> false to 0.0
        }
    }
}

/**
 * 解析 "AARRGGBB" / "#AARRGGBB"（或 6 位 RRGGBB）颜色字符串；空或非法返回 [fallback]。
 * 用于自定义背景/文字色（预留）。
 */
private fun String.hexToColorOr(fallback: Int): Int {
    if (isBlank()) return fallback
    val hex = removePrefix("#").trim()
    return runCatching {
        val value = hex.toLong(16).toInt()
        if (hex.length == 6) 0xFF000000.toInt() or value else value
    }.getOrDefault(fallback)
}
