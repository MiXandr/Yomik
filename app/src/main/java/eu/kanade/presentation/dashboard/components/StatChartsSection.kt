package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import eu.kanade.presentation.dashboard.ModuleComparisonBar
import eu.kanade.presentation.dashboard.MonthlyHeatStrip
import eu.kanade.presentation.dashboard.WeeklyActivityChart
import eu.kanade.presentation.dashboard.formatReadingDayKey
import eu.kanade.presentation.dashboard.formatReadingDayShort
import eu.kanade.presentation.theme.LocalReadingCenterColors
import tachiyomi.domain.stats.model.ReadingStats
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 活动图表区：最近 7 天柱状（Canvas 自绘）+ 最近 30 天热力条 + 漫画/小说时长对比。
 *
 * 数据全部来自 [ReadingStats.last7Days] / [last30Days] / comic*、novel* 字段；
 * 无数据（`hasAnyRecord == false`）或 `stats == null` 时只显示该块空态，不画任何伪造图形。
 *
 * 「按天统计自 yyyy-MM-dd 起」：当 [ReadingStats.firstRecordedDay] 非空时标注，
 * 明确告知按天数据的起点（历史每日时长不可重建，见 spec §2.4）。
 */
@Composable
fun StatChartsSection(
    stats: ReadingStats?,
    modifier: Modifier = Modifier,
) {
    AnalyticsCard(modifier = modifier) {
        if (stats == null || !stats.hasAnyRecord) {
            BlockEmpty(
                title = stringResource(MR.strings.dashboard_last_7_days),
                message = stringResource(MR.strings.dashboard_empty_stats),
            )
        } else {
            ChartsContent(stats)
        }
    }
}

@Composable
private fun ChartsContent(stats: ReadingStats) {
    val colors = LocalReadingCenterColors.current
    Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
        Text(
            text = stringResource(MR.strings.dashboard_last_7_days),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(MaterialTheme.padding.small))
        if (stats.last7Days.isNotEmpty()) {
            val labels = remember(stats.last7Days) {
                stats.last7Days.map { formatReadingDayShort(it.day) }
            }
            WeeklyActivityChart(days = stats.last7Days, labels = labels)
        } else {
            EmptyLine()
        }

        Spacer(Modifier.height(MaterialTheme.padding.medium))
        HorizontalDivider(color = colors.divider)
        Spacer(Modifier.height(MaterialTheme.padding.medium))

        Text(
            text = stringResource(MR.strings.dashboard_last_30_days),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(MaterialTheme.padding.small))
        if (stats.last30Days.isNotEmpty()) {
            MonthlyHeatStrip(days = stats.last30Days)
        } else {
            EmptyLine()
        }

        // 诚实标注：按天统计的真实起点（历史每日时长不可重建）
        stats.firstRecordedDay?.let { day ->
            Text(
                text = stringResource(MR.strings.dashboard_since_date, formatReadingDayKey(day)),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = MaterialTheme.padding.small),
            )
        }

        if (stats.comicTotalMs + stats.novelTotalMs > 0L) {
            Spacer(Modifier.height(MaterialTheme.padding.medium))
            HorizontalDivider(color = colors.divider)
            Spacer(Modifier.height(MaterialTheme.padding.medium))
            Text(
                text = stringResource(MR.strings.dashboard_comic_vs_novel),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(MaterialTheme.padding.small))
            ModuleComparisonBar(comicMs = stats.comicTotalMs, novelMs = stats.novelTotalMs)
        }
    }
}

@Composable
private fun EmptyLine() {
    val colors = LocalReadingCenterColors.current
    Text(
        text = stringResource(MR.strings.dashboard_empty_stats),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textSecondary,
    )
}
