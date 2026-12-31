package eu.kanade.presentation.chapters

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.domain.chapter.service.ChapterStats
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 小说 / 漫画**共用**的章节统计标题区域（统一章节管理，0.0.5-3）。
 *
 * 整个区域是一个点击目标：左侧显示章节总数 + 排序方向图标，点击切换正序/倒序；第二行
 * 显示阅读进度（`已读 a/b`），有缺章时把缺章数量**追加在同一行**（不额外增行、不改高度）。
 * 同名作品切换入口已移到两个详情页工具栏最右侧的固定 48dp 图标槽位（见
 * `BookSwitchButton`），不再随信息区/章节头高度或滚动位置移动。
 *
 * ## 固定高度
 *
 * 高度由内容决定但**与是否有缺章无关**：永远是「总数行 + 进度行」两行，缺章提示只是
 * 进度行里的另一段文字（同一行、同一字号）。`height(IntrinsicSize.Min)` +
 * 子区域 `fillMaxHeight()` 让点击区域撑满整行高度并垂直居中；字体放大时两行一起变高，
 * 仍不会出现有/无缺章之间的高度跳变。缺章不再额外输出独立列表项 / 分隔线。
 */
@Composable
fun ChapterOverviewHeader(
    stats: ChapterStats,
    descending: Boolean,
    hideMissingChapters: Boolean,
    onFlipSort: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            // 行高 = 内容固有高度：两行决定，与缺章提示无关。
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(shape)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onFlipSort,
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = pluralStringResource(
                        MR.plurals.manga_num_chapters,
                        count = stats.totalChapters,
                        stats.totalChapters,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = if (descending) {
                        Icons.Filled.ArrowDownward
                    } else {
                        Icons.Filled.ArrowUpward
                    },
                    contentDescription = stringResource(
                        if (descending) MR.strings.novel_sort_descending else MR.strings.novel_sort_ascending,
                    ),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        MR.strings.chapter_stats_read_progress,
                        stats.readChapters.coerceIn(0, stats.totalChapters),
                        stats.totalChapters,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 缺章信息与阅读进度同一行、同一字号：不新增行、不改变区域高度。
                if (!hideMissingChapters && stats.missingChapters > 0) {
                    Text(
                        text = pluralStringResource(
                            MR.plurals.missing_chapters,
                            count = stats.missingChapters,
                            stats.missingChapters,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error.copy(alpha = SECONDARY_ALPHA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
