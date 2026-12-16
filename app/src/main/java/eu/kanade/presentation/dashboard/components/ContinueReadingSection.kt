package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.novel.NovelCover
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.sharedCover
import eu.kanade.tachiyomi.ui.dashboard.ContinueComic
import eu.kanade.tachiyomi.ui.dashboard.ContinueNovel
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/** 继续阅读卡片宽度。 */
private val CardWidth = 132.dp

/** 卡片标题行上「类型图标」的尺寸。 */
private val TypeIconSize = 14.dp

/** 继续阅读卡片标题固定占用的行数（一行/两行/超长都占同样的高度）。 */
private const val TITLE_LINES = 2

/**
 * 占位用不换行空格（U+00A0）。
 *
 * 用「不换行空格」而不用真的空格：空字符串或普通空格在 Text 里可能被折叠成 0 宽度，
 * 而 U+00A0 一定有一个字符的宽度，能稳定撑住行高；同时它不会换行，
 * 因此占位行永远是"短的一行"，不会被折成两行破坏"固定高度"的目的。
 */
private const val NON_BREAKING_SPACE = "\u00A0"

/**
 * 继续阅读：**漫画与小说混排在同一个横向滚动行**里。
 *
 * ## 相对旧实现的三处改动（对应需求 1）
 *
 * 1. **单行布局**：旧实现是两组独立的 `LazyRow`（先「漫画」一组、再「小说」一组），
 *    垂直方向占两行卡片高度。现在合并成一个 `LazyRow`，两者按 `readAt` 交错排列。
 * 2. **去掉「漫画」「小说」文字标签**：旧实现每组上方有一行 `GroupLabel`
 *    （`dashboard_comics` / `dashboard_novels`），既占垂直空间又与底栏标签重复。
 * 3. **类型用图标表示**：在「继续阅读」标题**下方**一行直接显示两个类型图标（漫画 / 小说），
 *    卡片标题行上也各带一个同款小图标 —— 因此去掉文字标签后仍然一眼能分辨类型。
 *
 * ## 排序
 *
 * 混排后必须有**统一的时间序**，否则"最近的阅读"会被分组边界割裂。
 * 这里用 `readAt`（漫画取历史行的 `readAt`，小说取 `lastReadAt`）降序：
 * 最近读过的排最前，与用户对"继续阅读"的直觉一致。
 * `readAt` 缺失的条目排在最后（不用 0 冒充时间戳，避免它们被误认为"很久以前读过"）。
 *
 * ## 数据来源（未改动）
 *
 * - 漫画：`HistoryRepository.getHistory("")`（每本最近一次章节 + readAt + coverData）；
 * - 小说：`NovelLibraryStore.novels` 中 `lastReadAt` 非空的降序前 N 本；
 * - 两个列表独立可空：`null` = 该块查询失败（该组空态），`emptyList` = 确实没有记录。
 *   两者都为空/null 时显示整块空态。
 *
 * ## 性能
 *
 * 合并只发生在**已经截断的小列表**上（每组最多 6 条，见 `DashboardViewModel.CONTINUE_LIMIT`），
 * 因此这里的一次排序开销可忽略；`LazyRow` 的 `key` 用带类型前缀的字符串，
 * 避免漫画 id 与小说 id 相同（两个独立命名空间，完全可能撞号）导致 key 冲突。
 */
@Composable
fun ContinueReadingSection(
    comics: List<ContinueComic>?,
    novels: List<ContinueNovel>?,
    novelRootUri: String,
    onOpenComic: (Long, Long) -> Unit,
    onOpenNovel: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 合并成一个有序列表：用密封类型承载"漫画/小说"两种条目，排序后统一渲染。
    val entries: List<ContinueEntry> = remember(comics, novels) {
        buildList {
            comics?.forEach { add(ContinueEntry.Comic(it)) }
            novels?.forEach { add(ContinueEntry.Novel(it)) }
        }.sortedByDescending { it.sortKey }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SectionTitle(stringResource(MR.strings.dashboard_continue_reading))
        // 标题下方：两个类型图标（不再用「漫画」「小说」文字标签）。
        ContinueTypeIcons()

        if (entries.isEmpty()) {
            Text(
                text = stringResource(MR.strings.dashboard_empty_continue),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = MaterialTheme.padding.extraLarge,
                    vertical = MaterialTheme.padding.small,
                ),
            )
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                items(
                    items = entries,
                    key = { it.key },
                ) { entry ->
                    when (entry) {
                        is ContinueEntry.Comic -> ContinueComicCard(
                            item = entry.item,
                            onClick = { onOpenComic(entry.item.mangaId, entry.item.chapterId) },
                        )
                        is ContinueEntry.Novel -> ContinueNovelCard(
                            item = entry.item,
                            rootUri = novelRootUri,
                            onClick = { onOpenNovel(entry.item.novel.id) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 继续阅读的条目（漫画 / 小说）。
 *
 * `sortKey` 用各自真实的上次阅读时间；缺失时用 [Long.MIN_VALUE] 而不是 0 ——
 * 0 会被排到"1970 年"，在降序里恰好落到底部，但那只是巧合，用 MIN_VALUE 表达
 * "未知时间应排在最后"这一**意图**，将来改成升序也不会错。
 */
private sealed interface ContinueEntry {
    val key: String
    val sortKey: Long

    data class Comic(val item: ContinueComic) : ContinueEntry {
        override val key: String get() = "comic_${item.mangaId}"
        override val sortKey: Long get() = item.readAt ?: Long.MIN_VALUE
    }

    data class Novel(val item: ContinueNovel) : ContinueEntry {
        override val key: String get() = "novel_${item.novel.id}"
        override val sortKey: Long get() = item.novel.lastReadAt ?: Long.MIN_VALUE
    }
}

/**
 * 「继续阅读」标题下方的类型图例：漫画 / 小说各一个图标。
 *
 * 只显示图标、不显示文字 —— 图标本身已是全应用统一的类型符号
 * （`CollectionsBookmark` 用于「本地漫画」，`AutoStories` 用于「小说」，
 * 与底部导航栏完全一致），因此去掉文字后不会产生歧义，同时省掉一行文字的高度。
 */
@Composable
private fun ContinueTypeIcons() {
    Row(
        modifier = Modifier.padding(
            start = MaterialTheme.padding.medium,
            end = MaterialTheme.padding.medium,
            bottom = MaterialTheme.padding.extraSmall,
        ),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TypeIcon(Icons.Outlined.CollectionsBookmark, stringResource(MR.strings.dashboard_comics))
        TypeIcon(Icons.Outlined.AutoStories, stringResource(MR.strings.dashboard_novels))
    }
}

@Composable
private fun TypeIcon(icon: ImageVector, contentDescription: String) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        modifier = Modifier.size(TypeIconSize),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(
            start = MaterialTheme.padding.extraLarge,
            end = MaterialTheme.padding.extraLarge,
            top = MaterialTheme.padding.medium,
            bottom = MaterialTheme.padding.extraSmall,
        ),
    )
}

@Composable
private fun ContinueComicCard(
    item: ContinueComic,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .width(CardWidth)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column {
            MangaCover.Book(
                // MangaCover.Book 内部自带 aspectRatio(2/3)，这里只给宽度即可得到正确的竖版封面。
                // 共享元素来源端：从「继续阅读」卡片进详情页时封面连续放大。
                // 注意这里用的是 manga_<id>（**详情页**的 key），而不是小说那套 novel_<id>；
                // 点击卡片进的是阅读器（Activity）而非详情页，因此这个 key 只有在
                // 点封面进入 MangaScreen 时才会配对 —— 这正是需求里"按来源位置决定转场"的落点。
                modifier = Modifier
                    .fillMaxWidth()
                    .sharedCover("manga_${item.mangaId}"),
                data = item.cover,
                contentDescription = item.title,
                // **整个卡片（含封面）都直接恢复阅读**（0.0.2 需求 3）。
                //
                // 旧实现把封面单独接到详情页（`onClickDetail`）：封面占卡片面积的一多半，
                // 用户点「继续阅读」时很自然会点到封面，于是"继续阅读"变成了"进详情页"。
                // 现在封面与卡片同一行为：有有效阅读记录就直接回到上次读到的位置；
                // 记录失效时由 DashboardTab 的 ComicOpenTarget 决定退回详情页，
                // 因此"没有有效记录"的默认逻辑仍然成立。
                onClick = onClick,
            )
            Column(modifier = Modifier.padding(MaterialTheme.padding.small)) {
                CardTitleWithTypeIcon(
                    title = item.title,
                    icon = Icons.Outlined.CollectionsBookmark,
                    iconDescription = stringResource(MR.strings.dashboard_comics),
                )
                // 三行元信息位置固定（章节号 / 阅读进度 / 日期），缺失的用占位行填充，
                // 因此漫画卡与小说卡、有日期与无日期的卡片高度完全一致。
                CardMetaLine(
                    text = if (item.chapterNumber > -1) {
                        stringResource(
                            MR.strings.dashboard_chapter_number,
                            formatChapterNumber(item.chapterNumber),
                        )
                    } else {
                        null
                    },
                )
                CardMetaLine(text = null) // 漫画卡没有"阅读进度"行，留空占位对齐小说卡
                CardMetaLine(text = item.readAt?.let { relativeDateText(it) })
            }
        }
    }
}

@Composable
private fun ContinueNovelCard(
    item: ContinueNovel,
    rootUri: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .width(CardWidth)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column {
            NovelCover(
                novel = item.novel,
                rootUri = rootUri,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(MangaCover.Book.ratio)
                    .clip(MaterialTheme.shapes.medium)
                    // 共享元素来源端：从仪表盘卡片进入小说详情页时封面连续放大。
                    // key 与 NovelDetailScreen 的目标端一致（novel_<id>）。
                    .sharedCover("novel_${item.novel.id}")
                    // **封面与卡片同一行为：直接恢复阅读**（0.0.2 需求 3）。
                    // 旧实现封面单独接详情页，而封面占了卡片一半以上的面积 ——
                    // 点「继续阅读」最常点到的地方反而是"进详情页"。
                    .clickable(onClick = onClick),
            )
            Column(modifier = Modifier.padding(MaterialTheme.padding.small)) {
                CardTitleWithTypeIcon(
                    title = item.novel.title,
                    icon = Icons.Outlined.AutoStories,
                    iconDescription = stringResource(MR.strings.dashboard_novels),
                )
                // 三行元信息位置固定，与漫画卡一一对应（章节号位置 → 进度 / 日期），
                // 因此两类卡片混排时高度与各行的垂直位置完全对齐。
                CardMetaLine(
                    // 小说阅读进度：与阅读器底部「全书进度」、小说详情页**同一函数、同一精度**
                    // （3 位小数）。旧实现是 `.toInt()`，0.4% 与 0.9% 都显示 0%，短篇多、
                    // 单本长时尤其失真。
                    text = stringResource(
                        MR.strings.dashboard_percent_str,
                        NovelProgress.formatPercent(
                            item.novel.readingProgress.coerceIn(0.0, 1.0) * 100.0,
                        ),
                    ),
                )
                CardMetaLine(text = null) // 漫画卡的第一行是章节号，这里留空对齐
                CardMetaLine(text = item.novel.lastReadAt?.let { relativeDateText(it) })
            }
        }
    }
}

/**
 * 卡片标题 + 类型小图标（同一行），**标题区域固定两行高**。
 *
 * ## 为什么不用「按字符数截断」
 *
 * 需求要求"不要简单地通过固定字符数量截断，因为不同字符的实际宽度并不相同"，
 * 并且"不要在英文单词中间随意截断 / 中文按合理字符边界换行"。
 * 这些正好是 Android 文本排版引擎（ICU 换行规则）**本来就做的事**：
 *
 *  - `softWrap = true`（默认）+ 不设 `maxLines` 之外的任何截断 → 框架按**单词边界**
 *    折行（英文不会把 `Chapter` 拆成 `Cha` / `pter`），中文按 CJK 字符边界折行，
 *    中英混排/数字/标点走同一套 UAX #14 规则；
 *  - 唯一需要的"降级处理"是超长不可断词（例如一长串无空格的文件名/哈希）——
 *    框架在整行放不下一个词时会强制在词内断行，这是合理且必须的兜底，
 *    否则那个词会被整段裁掉、信息损失更大；
 *  - `maxLines = 2` + `TextOverflow.Ellipsis` 负责"超过两行在第二行末尾省略"。
 *
 * 因此**不需要**自写截断器，也就不存在"按字符数切"带来的宽度误差。
 *
 * ## 固定两行高
 *
 * `minLines = 2` 是这件事的关键：只有 [maxLines] 时，一行标题只占一行高度，
 * 于是同一行卡片里"短名卡片"比"长名卡片"矮一截、下方进度/日期整体上移
 * （这正是用户反馈的"参差不齐"）。
 * 加上 `minLines = 2` 后：一行标题占满两行、两行标题正好两行、超过两行被省略号截断 ——
 * 三种情况占用**完全相同**的高度，卡片高度因而不受文件名长度影响。
 */
@Composable
private fun CardTitleWithTypeIcon(
    title: String,
    icon: ImageVector,
    iconDescription: String,
) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = title.ifBlank { NON_BREAKING_SPACE },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            // 固定两行：minLines 撑起一行标题的高度，maxLines + Ellipsis 截止两行。
            minLines = TITLE_LINES,
            maxLines = TITLE_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = icon,
            contentDescription = iconDescription,
            modifier = Modifier
                .padding(start = 4.dp)
                .size(TypeIconSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 卡片标题下方的**单行**元信息（章节号 / 阅读进度 / 日期）。
 *
 * [text] 为 null 时也照样占一行高度（用不换行空格填充），这样"有章节号"与
 * "没有章节号"的卡片高度一致 —— 否则漫画卡（有章节号）与小说卡（有进度）之间，
 * 以及缺少日期的卡片，都会各自短一截，整行卡片边线就参差不齐。
 */
@Composable
private fun CardMetaLine(text: String?) {
    Text(
        text = text?.takeIf { it.isNotBlank() } ?: NON_BREAKING_SPACE,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = 1,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
