package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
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
import eu.kanade.presentation.components.HomeTabLayoutDefaults
import eu.kanade.presentation.components.relativeDateText
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.Clock

/**
 * 仪表盘顶部（轻量，不占大块）：标题「阅读中心」+ 搜索入口 + 「设置」入口。
 *
 * ## 为什么不再显示日期
 *
 * 旧实现标题下方有一行 `relativeDateText(today)`，当天显示为「今天」。而正文第一块
 * （[eu.kanade.presentation.dashboard.components.ReadingStatsCard]）当时也自带一个
 * 「今日」标题、其下第一个数值的标签同样是「今日」—— 屏幕上因此出现**两处**「今天」，
 * 用户反馈「今日阅读上方有重复的今天」。两处都已按需求删除：本文件去掉日期行，
 * 统计卡去掉标题行。日期本身不承载任何统计口径（口径全部来自 `GetReadingStats`），
 * 删除它不影响任何数字。
 *
 * ## 设置入口
 *
 * 旧的 MoreScreen（分类 / 数据与储存 / 设置 / 关于）一级目录已经并入唯一的新版设置主页。
 * 这个齿轮按钮现在直接打开 SettingsScreen；分类管理仍在设置的 Library 分类中，不再有
 * “进入旧版设置后再点一次设置”的中间页。图标与搜索按钮同一行、同一 IconButton 规格。
 *
 * [onOpenMore] 为 null 时不渲染该按钮（保留"无入口"的调用场景，例如预览）。
 */
@Composable
fun DashboardHeader(
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMore: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(HomeTabLayoutDefaults.PrimaryHeaderHeight)
            .padding(
                start = MaterialTheme.padding.medium,
                end = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // 标题区让出右侧两个按钮的位置：0.72f 而不是原来的 0.82f，
        // 否则长标题会顶到「搜索 / 更多」两个按钮上。
        Text(
            text = stringResource(MR.strings.dashboard_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = stringResource(MR.strings.label_settings),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
