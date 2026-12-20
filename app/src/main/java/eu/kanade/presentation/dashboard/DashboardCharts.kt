package eu.kanade.presentation.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.LocalReadingCenterColors
import tachiyomi.domain.stats.model.ReadingDay
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 最近 7 天阅读时长柱状图（Compose Canvas 自绘）。
 *
 * 数据全部来自统计契约的 `last7Days`（固定 7 项、旧→新、空天补 0），无数据时由调用方显示空态
 * —— 这里绝不填充占位数值。视觉颜色只取阅读中心自己的主题色板：真实阅读日使用纵向冰霜蓝
 * 微渐变，零值仅画一根低亮度基线柱；今天只强调日期标签，不强制成为最亮的柱子。
 */
@Composable
fun WeeklyActivityChart(
    days: List<ReadingDay>,
    labels: List<String>,
    modifier: Modifier = Modifier,
) {
    if (days.isEmpty()) return
    val maxMs = days.maxOf { it.durationMs }.coerceAtLeast(1L)
    val colors = LocalReadingCenterColors.current

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .drawWithCache {
                    val count = days.size
                    val slot = size.width / count
                    val barWidth = slot * BAR_WIDTH_RATIO
                    val leftInset = (slot - barWidth) / 2f
                    val emptyHeight = EmptyBarHeight.toPx()
                    val minimumActiveHeight = MinimumActiveBarHeight.toPx()
                    val radius = minOf(barWidth / 4f, MaxBarCornerRadius.toPx())
                    val corner = CornerRadius(radius, radius)
                    val spread = BarGlowSpread.toPx()
                    val sheenTopInset = 0.7.dp.toPx()
                    val sheenHeight = SheenHeight.toPx()
                    val glowStart = colors.blue.copy(alpha = BAR_GLOW_ALPHA)
                    val glowEnd = colors.blue.copy(alpha = 0f)
                    // Brushes depend on card width and the bar geometry, not on the scroll frame.
                    // Cache them in drawWithCache so scrolling does not allocate a gradient per bar.
                    val activeBars = days.mapIndexed { index, day ->
                        if (day.durationMs <= 0L) {
                            null
                        } else {
                            val left = index * slot + leftInset
                            val barHeight = (size.height * activityFraction(day.durationMs, maxMs))
                                .coerceAtLeast(minimumActiveHeight)
                            val top = size.height - barHeight
                            val glowTop = (top - spread).coerceAtLeast(0f)
                            val inset = minOf(SheenMinInset.toPx(), barWidth / 3f)
                            val visibleWidth = barWidth - inset * 2f
                            BarPaint(
                                left = left,
                                top = top,
                                height = barHeight,
                                glowLeft = left - spread,
                                glowTop = glowTop,
                                glowWidth = barWidth + spread * 2f,
                                glowHeight = size.height - glowTop,
                                glowRadius = CornerRadius(barWidth / 2f + spread, barWidth / 2f + spread),
                                glowBrush = Brush.verticalGradient(
                                    colors = listOf(glowStart, glowEnd),
                                    startY = top,
                                    endY = size.height,
                                ),
                                barBrush = Brush.verticalGradient(
                                    colors = listOf(colors.blue, colors.blueSoft),
                                    startY = top,
                                    endY = size.height,
                                ),
                                sheenLeft = left + inset,
                                sheenTop = top + sheenTopInset,
                                sheenWidth = visibleWidth.coerceAtLeast(0f),
                                sheenBrush = if (visibleWidth > 0f) {
                                    Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, colors.sheen, Color.Transparent),
                                        startX = left + inset,
                                        endX = left + barWidth - inset,
                                    )
                                } else {
                                    null
                                },
                                sheenHeight = sheenHeight,
                            )
                        }
                    }
                    onDrawBehind {
                        days.forEachIndexed { index, day ->
                            val left = index * slot + leftInset
                            val paint = activeBars[index]
                            if (day.durationMs <= 0L || paint == null) {
                                // A 2dp quiet baseline says "this date exists and had no reading"; it is not
                                // a filled bar and never competes with real data.
                                drawRoundRect(
                                    color = colors.barEmpty,
                                    topLeft = Offset(left, size.height - emptyHeight),
                                    size = Size(barWidth, emptyHeight),
                                    cornerRadius = CornerRadius(emptyHeight / 2f, emptyHeight / 2f),
                                )
                            } else {
                                // Very low-opacity ambient light around real bars only. It fades towards the
                                // baseline and never becomes a neon outline.
                                drawRoundRect(
                                    brush = paint.glowBrush,
                                    topLeft = Offset(paint.glowLeft, paint.glowTop),
                                    size = Size(paint.glowWidth, paint.glowHeight),
                                    cornerRadius = paint.glowRadius,
                                )
                                drawRoundRect(
                                    brush = paint.barBrush,
                                    topLeft = Offset(paint.left, paint.top),
                                    size = Size(barWidth, paint.height),
                                    cornerRadius = corner,
                                )
                                paint.sheenBrush?.let { sheenBrush ->
                                    drawRect(
                                        brush = sheenBrush,
                                        topLeft = Offset(paint.sheenLeft, paint.sheenTop),
                                        size = Size(paint.sheenWidth, paint.sheenHeight),
                                    )
                                }
                            }
                        }
                    }
                },
        ) {
            // Drawing is installed by drawWithCache; the Canvas content stays empty.
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.extraSmall),
        ) {
            labels.forEachIndexed { index, label ->
                val isToday = index == days.lastIndex
                // Every label shares the bar's equal slot, so the weekday sits directly under its
                // own column instead of drifting towards neighbours as the list changes.
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isToday) colors.textPrimary else colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

/**
 * 最近 30 天阅读热力条（Compose Canvas 自绘）。
 *
 * 每格对应 `last30Days` 的一天（固定 30 项、旧→新、空天补 0），颜色深浅 = 当日时长相对
 * 30 天内最大值的比例。零值是暖/冷中性灰；真实阅读日由柔和冰霜蓝明度梯度表示，不描边、
 * 不加逐格光晕。浅色主题使用自身较深的钢蓝梯度，在象牙底上保持同样清晰的活跃度层级。
 */
@Composable
fun MonthlyHeatStrip(
    days: List<ReadingDay>,
    modifier: Modifier = Modifier,
) {
    if (days.isEmpty()) return
    val maxMs = days.maxOf { it.durationMs }.coerceAtLeast(1L)
    val colors = LocalReadingCenterColors.current

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .drawWithCache {
                    val count = days.size
                    val slot = size.width / count
                    val cellWidth = slot * HEAT_CELL_RATIO
                    val gap = (slot - cellWidth) / 2f
                    val radius = CornerRadius(cellWidth / 3f, cellWidth / 3f)
                    val cellColors = days.map { day ->
                        if (day.durationMs <= 0L) {
                            colors.heatEmpty
                        } else {
                            lerp(colors.heatLow, colors.heatHigh, activityFraction(day.durationMs, maxMs))
                        }
                    }
                    val top = (size.height - cellWidth) / 2f
                    onDrawBehind {
                        days.forEachIndexed { index, _ ->
                            drawRoundRect(
                                color = cellColors[index],
                                topLeft = Offset(index * slot + gap, top),
                                size = Size(cellWidth, cellWidth),
                                cornerRadius = radius,
                            )
                        }
                    }
                },
        ) {
            // Drawing is installed by drawWithCache; the Canvas content stays empty.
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
                    color = colors.textSecondary,
                )
            }
            if (last.isNotEmpty()) {
                Text(
                    text = last,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

/**
 * 漫画 / 小说时长对比条（Canvas 自绘的水平占比条）。
 *
 * 先画一条低亮度 track，再只按真实时长比例绘制非零的类型：漫画冰霜蓝、小说雾紫粉，
 * 两者都是纵向微渐变。0 类型的宽度严格为 0，所以不会出现虚假的填充段；图例圆点使用同
 * 一组渐变色（零值则是中性灰），用来说明颜色而不替代数据。
 */
@Composable
fun ModuleComparisonBar(
    comicMs: Long,
    novelMs: Long,
    modifier: Modifier = Modifier,
) {
    val total = comicMs + novelMs
    if (total <= 0L) return
    val colors = LocalReadingCenterColors.current

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .drawWithCache {
                    val radius = size.height / 2f
                    val widths = moduleWidths(size.width, comicMs, novelMs)
                    val comicBrush = Brush.verticalGradient(
                        colors = listOf(colors.blue, colors.blueSoft),
                        startY = 0f,
                        endY = size.height,
                    )
                    val novelBrush = Brush.verticalGradient(
                        colors = listOf(colors.mauve, colors.mauveSoft),
                        startY = 0f,
                        endY = size.height,
                    )
                    val sheenTop = 0.6.dp.toPx()
                    val sheenHeight = SheenHeight.toPx()
                    fun sheenBrush(left: Float, width: Float): Brush? {
                        val inset = minOf(SheenMinInset.toPx(), width / 3f)
                        val visibleWidth = width - inset * 2f
                        if (visibleWidth <= 0f) return null
                        return Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, colors.sheen, Color.Transparent),
                            startX = left + inset,
                            endX = left + width - inset,
                        )
                    }
                    val comicSheen = sheenBrush(0f, widths.comic)
                    val novelSheen = sheenBrush(widths.comic, widths.novel)
                    onDrawBehind {
                        drawRoundRect(
                            color = colors.track,
                            cornerRadius = CornerRadius(radius, radius),
                        )
                        if (widths.comic > 0f) {
                            drawRect(
                                brush = comicBrush,
                                topLeft = Offset(0f, 0f),
                                size = Size(widths.comic, size.height),
                            )
                        }
                        comicSheen?.let { brush ->
                            val inset = minOf(SheenMinInset.toPx(), widths.comic / 3f)
                            drawRect(
                                brush = brush,
                                topLeft = Offset(inset, sheenTop),
                                size = Size((widths.comic - inset * 2f).coerceAtLeast(0f), sheenHeight),
                            )
                        }
                        if (widths.novel > 0f) {
                            drawRect(
                                brush = novelBrush,
                                topLeft = Offset(widths.comic, 0f),
                                size = Size(widths.novel, size.height),
                            )
                        }
                        novelSheen?.let { brush ->
                            val inset = minOf(SheenMinInset.toPx(), widths.novel / 3f)
                            drawRect(
                                brush = brush,
                                topLeft = Offset(widths.comic + inset, sheenTop),
                                size = Size((widths.novel - inset * 2f).coerceAtLeast(0f), sheenHeight),
                            )
                        }
                    }
                },
        ) {
            // Drawing is installed by drawWithCache; the Canvas content stays empty.
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.small),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.large),
        ) {
            ComparisonLegend(
                accent = colors.blue,
                softAccent = colors.blueSoft,
                label = stringResource(MR.strings.dashboard_comics),
                ms = comicMs,
            )
            ComparisonLegend(
                accent = colors.mauve,
                softAccent = colors.mauveSoft,
                label = stringResource(MR.strings.dashboard_novels),
                ms = novelMs,
            )
        }
    }
}

@Composable
private fun ComparisonLegend(
    accent: Color,
    softAccent: Color,
    label: String,
    ms: Long,
) {
    val colors = LocalReadingCenterColors.current
    val hasData = ms > 0L

    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            modifier = Modifier
                .size(10.dp)
                .drawWithCache {
                    val brush = if (hasData) {
                        Brush.verticalGradient(
                            colors = listOf(accent, softAccent),
                            startY = 0f,
                            endY = size.height,
                        )
                    } else {
                        null
                    }
                    onDrawBehind {
                        if (brush != null) {
                            drawCircle(brush = brush)
                        } else {
                            drawCircle(color = colors.barEmpty)
                        }
                    }
                },
        ) {
            // Drawing is installed by drawWithCache; the Canvas content stays empty.
        }
        Column(modifier = Modifier.padding(start = MaterialTheme.padding.small)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (hasData) accent else colors.textSecondary,
            )
            Text(
                text = rememberDurationText(ms),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (hasData) colors.textPrimary else colors.textSecondary,
            )
        }
    }
}

/**
 * A positive duration maps to a finite 0..1 visual fraction. Zero and invalid thresholds always
 * return exactly zero; this helper is used only for drawing, never for a statistic.
 */
internal fun activityFraction(durationMs: Long, maxMs: Long): Float {
    if (durationMs <= 0L || maxMs <= 0L) return 0f
    return (durationMs.toDouble() / maxMs.toDouble()).coerceIn(0.0, 1.0).toFloat()
}

/** Pixel widths for the two real reading modules; a zero-duration module gets exactly zero. */
internal data class ModuleWidths(val comic: Float, val novel: Float)

internal fun moduleWidths(totalWidth: Float, comicMs: Long, novelMs: Long): ModuleWidths {
    val total = comicMs + novelMs
    if (total <= 0L || totalWidth <= 0f) return ModuleWidths(0f, 0f)
    val comic = if (comicMs > 0L) {
        (totalWidth.toDouble() * comicMs.toDouble() / total.toDouble()).toFloat().coerceIn(0f, totalWidth)
    } else {
        0f
    }
    val novel = if (novelMs > 0L) (totalWidth - comic).coerceIn(0f, totalWidth) else 0f
    return ModuleWidths(comic, novel)
}

/** Adds only an ambient veil behind a real bar; callers draw the bar on top. */
private class BarPaint(
    val left: Float,
    val top: Float,
    val height: Float,
    val glowLeft: Float,
    val glowTop: Float,
    val glowWidth: Float,
    val glowHeight: Float,
    val glowRadius: CornerRadius,
    val glowBrush: Brush,
    val barBrush: Brush,
    val sheenLeft: Float,
    val sheenTop: Float,
    val sheenWidth: Float,
    val sheenHeight: Float,
    val sheenBrush: Brush?,
)

/** Adds only an ambient veil behind a real bar; callers draw the bar on top. */
private fun DrawScope.drawReadingBarGlow(
    left: Float,
    width: Float,
    top: Float,
    bottom: Float,
    color: Color,
) {
    val spread = BarGlowSpread.toPx()
    val glowTop = (top - spread).coerceAtLeast(0f)
    val glowRadius = width / 2f + spread
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(color.copy(alpha = BAR_GLOW_ALPHA), color.copy(alpha = 0f)),
            startY = top,
            endY = bottom,
        ),
        topLeft = Offset(left - spread, glowTop),
        size = Size(width + spread * 2f, bottom - glowTop),
        cornerRadius = CornerRadius(glowRadius, glowRadius),
    )
}

/** One faint, horizontally-softened highlight on the top-facing edge of a filled shape. */
private fun DrawScope.drawTopSheen(
    left: Float,
    width: Float,
    top: Float,
    color: Color,
) {
    val inset = minOf(SheenMinInset.toPx(), width / 3f)
    val visibleWidth = width - inset * 2f
    if (visibleWidth <= 0f) return
    drawRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color.Transparent, color, Color.Transparent),
            startX = left + inset,
            endX = left + width - inset,
        ),
        topLeft = Offset(left + inset, top),
        size = Size(visibleWidth, SheenHeight.toPx()),
    )
}

/** Gradients are always vertical (top highlight → quieter bottom), never a flat neon colour. */
private fun DrawScope.drawModuleFill(
    left: Float,
    width: Float,
    top: Color,
    bottom: Color,
    sheen: Color,
) {
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(top, bottom),
            startY = 0f,
            endY = size.height,
        ),
        topLeft = Offset(left, 0f),
        size = Size(width, size.height),
    )
    drawTopSheen(left = left, width = width, top = 0.6.dp.toPx(), color = sheen)
}

/** 柱宽占比（相对每根柱的槽位宽度）。 */
private const val BAR_WIDTH_RATIO = 0.52f

/** 热力格宽度占比（相对每格槽位宽度）。 */
private const val HEAT_CELL_RATIO = 0.86f

/** 真实柱体周围环境光的不透明度；必须保持极低，最多是一层淡淡的气氛。 */
private const val BAR_GLOW_ALPHA = 0.085f

private val EmptyBarHeight = 2.dp
private val MinimumActiveBarHeight = 3.dp
private val MaxBarCornerRadius = 6.dp
private val BarGlowSpread = 3.dp
private val SheenMinInset = 6.dp
private val SheenHeight = 1.dp
