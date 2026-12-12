package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import eu.kanade.presentation.components.relativeDateText
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.Clock

/**
 * 仪表盘顶部（轻量，不占大块）：标题「阅读中心」+ 今天日期 + 搜索入口 + 「更多」入口。
 *
 * 日期直接用系统时钟（本地时区），不参与任何统计口径 —— 统计口径全部由
 * `GetReadingStats` 提供，UI 不自己算任何数字。
 *
 * ## 为什么「更多」在这里
 *
 * 本轮按用户要求把底部导航固定为 **漫画 / 仪表盘 / 小说** 三项，底栏不再有「更多」。
 * 但「更多」页本身（分类 / 数据与储存 / 扩展 / 设置 / 关于）**仍然需要可达** ——
 * 用户明确要求把它移到仪表盘右上角。因此这里在搜索按钮右侧补一个「更多」图标按钮，
 * 与搜索按钮同一行、同一 `IconButton` 规格（48dp 触摸区、中性色 tint），
 * 保持与既有顶栏视觉一致，不引入新的按钮样式。
 *
 * [onOpenMore] 为 null 时不渲染该按钮（保留"无入口"的调用场景，例如预览）。
 */
@Composable
fun DashboardHeader(
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMore: (() -> Unit)? = null,
) {
    val today = remember { Clock.System.now().toEpochMilliseconds() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = MaterialTheme.padding.medium,
                end = MaterialTheme.padding.small,
                top = MaterialTheme.padding.medium,
                bottom = MaterialTheme.padding.extraSmall,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // 标题区让出右侧两个按钮的位置：0.72f 而不是原来的 0.82f，
        // 否则长标题会顶到「搜索 / 更多」两个按钮上。
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(MR.strings.dashboard_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = relativeDateText(today),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
            )
        }
        IconButton(onClick = onOpenSearch) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = stringResource(MR.strings.action_search),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onOpenMore != null) {
            IconButton(onClick = onOpenMore) {
                Icon(
                    // 与底栏原先「更多」用的是同一个图标语义（Menu），
                    // 用户从底栏位置迁移到右上角后仍能一眼认得。
                    imageVector = Icons.Outlined.Menu,
                    contentDescription = stringResource(MR.strings.label_more),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
