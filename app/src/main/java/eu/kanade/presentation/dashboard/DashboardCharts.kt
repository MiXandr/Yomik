package eu.kanade.presentation.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 最近 7 天阅读时长柱状图（Compose Canvas 自绘）。
 *
 * 数据全部来自统计契约的 `last7Days`（固定 7 项、旧→新、空天补 0），无数据时由调用方显示空态
 * —— 这里绝不填充占位数值。颜色只用 `MaterialTheme.colorScheme`，因此深色 / AMOLED /
 * 动态取色自动兼容。
 */
@Composable
fun WeeklyActivityChart(
    days: List<ReadingDay>,
    labels: List<String>,
    modifier: Modifier = Modifier,
) {
    if (days.isEmpty()) return
    val maxMs = days.maxOf { it.durationMs }.coerceAtLeast(1L)
    val barColor = MaterialTheme.colorScheme.primary
    // 占位柱（当天 0 阅读）：0.28 在浅色卡片上几乎不可见，抬到 0.42 才既能看出"这天有柱子"
    // 又明显弱于真实数据柱。颜色仍来自 colorScheme.primary，不引入新色值。
    val barColorMuted = MaterialTheme.colorScheme.primary.copy(alpha = BAR_MUTED_ALPHA)
    val todayColor = MaterialTheme.colorScheme.tertiary

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
        ) {
            val count = days.size
            val slot = size.width / count
            val barWidth = slot * BAR_WIDTH_RATIO
            val gap = (slot - barWidth) / 2f
            days.forEachIndexed { index, day ->
                val ratio = (day.durationMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
                // 0 值也画一条 1dp 基线柱：让「这天没有阅读」在图中可见，而不是留空被误读为缺数据。
                val barHeight = (size.height * ratio)
                    .coerceAtLeast(if (day.durationMs > 0L) 2.dp.toPx() else 1.dp.toPx())
                val isToday = index == count - 1
                val color = when {
                    isToday -> todayColor
                    day.durationMs > 0L -> barColor
                    else -> barColorMuted
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(index * slot + gap, size.height - barHeight),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(barWidth / 4f, barWidth / 4f),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.extraSmall),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            labels.forEachIndexed { index, label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (index == days.lastIndex) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

/**
 * 最近 30 天阅读热力条（Compose Canvas 自绘）。
 *
 * 每格对应 `last30Days` 的一天（固定 30 项、旧→新、空天补 0），颜色深浅 = 当日时长相对
 * 30 天内最大值的比例；0 值用 `surfaceVariant`（不是伪造的颜色块）。
 */
@Composable
fun MonthlyHeatStrip(
    days: List<ReadingDay>,
    modifier: Modifier = Modifier,
) {
    if (days.isEmpty()) return
    val maxMs = days.maxOf { it.durationMs }.coerceAtLeast(1L)
    val filled = MaterialTheme.colorScheme.primary
    // 空格子用 outlineVariant 而不是 surfaceVariant：surfaceVariant 与浅色卡片底色几乎同色，
    // 30 格会连成一片"看不见的网格"；outlineVariant 已被浅色对比度下限抬到对卡片 1.75:1，
    // 能看出格子边界但明显弱于真实数据格（仍不是伪造的数据色块）。
    val empty = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        ) {
            val count = days.size
            val slot = size.width / count
            val cellWidth = slot * HEAT_CELL_RATIO
            val gap = (slot - cellWidth) / 2f
            val radius = CornerRadius(cellWidth / 3f, cellWidth / 3f)
            days.forEachIndexed { index, day ->
                val ratio = (day.durationMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
                val color = if (day.durationMs <= 0L) {
                    empty
                } else {
                    // 最低 0.35 保证「有阅读」在浅色主题下也看得见，随比例加深到 1.0。
                    filled.copy(alpha = HEAT_MIN_ALPHA + (1f - HEAT_MIN_ALPHA) * ratio)
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(index * slot + gap, (size.height - cellWidth) / 2f),
                    size = Size(cellWidth, cellWidth),
                    cornerRadius = radius,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.extraSmall),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val first = days.firstOrNull()?.let { formatReadingDayShort(it.day) }.orEmpty()
            val last = days.lastOrNull()?.let { formatReadingDayShort(it.day) }.orEmpty()
            if (first.isNotEmpty()) {
                Text(
                    text = first,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (last.isNotEmpty()) {
                Text(
                    text = last,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 漫画 / 小说时长对比条（Canvas 自绘的水平占比条）。
 *
 * 只按真实时长比例分割；两色来自 `colorScheme.primary`（漫画）与 `colorScheme.tertiary`
 * （小说），不硬编码色值。两者均为 0 时由调用方显示空态。
 */
@Composable
fun ModuleComparisonBar(
    comicMs: Long,
    novelMs: Long,
    modifier: Modifier = Modifier,
) {
    val total = comicMs + novelMs
    if (total <= 0L) return
    val comicColor = MaterialTheme.colorScheme.primary
    val novelColor = MaterialTheme.colorScheme.tertiary
    val comicFraction = comicMs.toFloat() / total.toFloat()

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            when {
                comicFraction >= 1f -> drawRect(color = comicColor)
                comicFraction <= 0f -> drawRect(color = novelColor)
                else -> {
                    val split = size.width * comicFraction
                    drawRect(color = comicColor, topLeft = Offset.Zero, size = Size(split, size.height))
                    drawRect(
                        color = novelColor,
                        topLeft = Offset(split, 0f),
                        size = Size(size.width - split, size.height),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.small),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.large),
        ) {
            ComparisonLegend(color = comicColor, label = stringResource(MR.strings.dashboard_comics), ms = comicMs)
            ComparisonLegend(color = novelColor, label = stringResource(MR.strings.dashboard_novels), ms = novelMs)
        }
    }
}

@Composable
private fun ComparisonLegend(
    color: Color,
    label: String,
    ms: Long,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(10.dp)) { drawCircle(color = color) }
        Column(modifier = Modifier.padding(start = MaterialTheme.padding.small)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = rememberDurationText(ms),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 柱宽占比（相对每根柱的槽位宽度）。 */
private const val BAR_WIDTH_RATIO = 0.52f

/** 柱状图里"当天 0 阅读"占位柱的透明度（见 [WeeklyActivityChart] 的说明）。 */
private const val BAR_MUTED_ALPHA = 0.42f

/** 热力格宽度占比（相对每格槽位宽度）。 */
private const val HEAT_CELL_RATIO = 0.86f

/** 热力格「有阅读」时的最低透明度。 */
private const val HEAT_MIN_ALPHA = 0.35f
