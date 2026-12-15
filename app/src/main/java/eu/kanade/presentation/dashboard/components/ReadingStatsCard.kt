package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import eu.kanade.presentation.dashboard.rememberDurationText
import tachiyomi.domain.stats.model.ReadingStats
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 核心数据卡：今日 / 本周 / 本月 / 累计 + 今日章节 / 累计章节 + 连续天数 / 最长连续。
 *
 * 所有数值来自 [ReadingStats]（`GetReadingStats` 的输出），本组件不做任何计算 / 估算。
 * `stats == null` 表示该块查询失败 → 只显示该块空态，不影响其它块。
 *
 * 「含历史累计」标注：当 [ReadingStats.includesBaseline] 为 true 时必现（spec §2.4）：
 * 会话日志是本轮新增的，历史每日时长无法重建，只有 lifetime 总量能承接既有数据。
 */
@Composable
fun ReadingStatsCard(
    stats: ReadingStats?,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        when {
            stats == null -> BlockEmpty(
                title = stringResource(MR.strings.dashboard_today),
                message = stringResource(MR.strings.dashboard_empty_stats),
            )
            !stats.hasAnyRecord -> Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
                Text(
                    text = stringResource(MR.strings.dashboard_today),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(MaterialTheme.padding.small))
                Text(
                    text = stringResource(MR.strings.dashboard_empty_stats),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(MR.strings.dashboard_empty_stats_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                )
            }
            else -> StatsContent(stats)
        }
    }
}

@Composable
private fun StatsContent(stats: ReadingStats) {
    Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
        // 这里**不再**有「今日」标题行（需求 4）。
        //
        // 旧实现在这里放了一个 `dashboard_today` 标题，而紧随其后的第一行
        // `DurationCell` 的 label 也是 `dashboard_today` —— 同一块卡片里「今日」出现两次，
        // 再加上仪表盘顶部的日期行（当天即「今天」），屏幕上就是三处「今天」。
        // 顶部日期行与这里的标题行都属于纯重复标签，已一并删除；
        // 数值的 label（下面的 `dashboard_today`）保留 —— 它是唯一说明"这个数字是什么"的文案。
        //
        // 第一行：今日 / 本周 / 本月
        Row(modifier = Modifier.fillMaxWidth()) {
            DurationCell(
                value = rememberDurationText(stats.todayMs),
                label = stringResource(MR.strings.dashboard_today),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            DurationCell(
                value = rememberDurationText(stats.weekMs),
                label = stringResource(MR.strings.dashboard_week),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            DurationCell(
                value = rememberDurationText(stats.monthMs),
                label = stringResource(MR.strings.dashboard_month),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(MaterialTheme.padding.small))

        // 第二行：累计 / 今日章节 / 累计章节
        Row(modifier = Modifier.fillMaxWidth()) {
            DurationCell(
                value = rememberDurationText(stats.totalMs),
                label = stringResource(MR.strings.dashboard_total),
                accent = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f),
            )
            DurationCell(
                value = stats.todayChapters.toString(),
                label = stringResource(MR.strings.dashboard_today_chapters),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            DurationCell(
                value = stats.totalChapters.toString(),
                label = stringResource(MR.strings.dashboard_total_chapters),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
        }

        // 累计含历史累计的诚实标注（不伪造历史每日数据，只说明口径）。
        //
        // 本轮修正：标注里给出**两个真实数字**而不是一句笼统的"含历史累计"。
        // 用户报告的"今日与累计不一致"，本质上是因为旧 UI 只有一个 `totalMs`，
        // 而它 = 会话日志 + 历史基线，用户无法看出"今天的时长到底进没进累计"。
        // 现在明确写出：
        //   累计 = 本次改造后真实记录 X + 升级前历史余量 Y
        // 其中 X 与「今日/本周/本月」同源，因此 X >= 今日恒成立，加减关系可验证。
        if (stats.includesBaseline) {
            Text(
                text = stringResource(
                    MR.strings.dashboard_total_breakdown,
                    rememberDurationText(stats.recordedTotalMs),
                    rememberDurationText(stats.legacyBaselineMs),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MaterialTheme.padding.small),
            )
        }

        Spacer(Modifier.height(MaterialTheme.padding.small))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(MaterialTheme.padding.small))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            StreakCell(
                value = stats.currentStreakDays,
                label = stringResource(MR.strings.dashboard_current_streak),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            StreakCell(
                value = stats.longestStreakDays,
                label = stringResource(MR.strings.dashboard_longest_streak),
                accent = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DurationCell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(vertical = MaterialTheme.padding.extraSmall),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun StreakCell(
    value: Int,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.Start) {
        Text(
            text = stringResource(
                if (value == 1) MR.strings.dashboard_streak_value_one else MR.strings.dashboard_streak_value,
                value,
            ),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 块级空态：只在卡片内部占位，不挤掉其它块。 */
@Composable
internal fun BlockEmpty(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(MaterialTheme.padding.medium)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
        )
    }
}
