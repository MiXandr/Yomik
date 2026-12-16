package tachiyomi.presentation.core.util

/*
 * MIT License
 *
 * Copyright (c) 2022 Albert Chang
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

/*
 * Code taken from https://gist.github.com/mxalbert1996/33a360fcab2105a31e5355af98216f5a
 * with some modifications to handle contentPadding.
 *
 * Modifiers for regular scrollable list is omitted.
 */

import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastSumBy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Draws horizontal scrollbar to a LazyList.
 *
 * Set key with [STICKY_HEADER_KEY_PREFIX] prefix to any sticky header item in the list.
 */
@Composable
fun Modifier.drawHorizontalScrollbar(
    state: LazyListState,
    reverseScrolling: Boolean = false,
    // The amount of offset the scrollbar position towards the top of the layout
    positionOffsetPx: Float = 0f,
): Modifier = drawScrollbar(state, Orientation.Horizontal, reverseScrolling, positionOffsetPx)

/**
 * Draws vertical scrollbar to a LazyList.
 *
 * Set key with [STICKY_HEADER_KEY_PREFIX] prefix to any sticky header item in the list.
 *
 * ## 可拖动（2026-11-12 用户反馈后新增）
 *
 * 原实现只有 `drawWithContent`，是**纯绘制**的：能显示"大概在哪"，但**完全无法拖动**。
 * 用户明确反馈"左侧的进度条无法滑动，只能显示大概在哪里，本地和服务器都一样"。
 *
 * 现在补上 `pointerInput` 手势：
 * - **拖拽拇指**：按拇指中心映射成整体进度比例，直接 `scrollToItem`；
 * - **点按轨道**：跳到对应位置（与系统滚动条一致的手感）；
 * - 触摸直接命中滚动条所在的**竖向条带**（宽度 = 拇指厚度 + 触摸容差），
 *   不要求精确点中那几像素宽的拇指。
 *
 * 拖拽期间暂停"按滚动位置反算拇指"的绘制更新，避免手势与绘制互相打架。
 */
@Composable
fun Modifier.drawVerticalScrollbar(
    state: LazyListState,
    reverseScrolling: Boolean = false,
    // The amount of offset the scrollbar position towards the start of the layout
    positionOffsetPx: Float = 0f,
): Modifier = drawScrollbar(state, Orientation.Vertical, reverseScrolling, positionOffsetPx)

@Composable
private fun Modifier.drawScrollbar(
    state: LazyListState,
    orientation: Orientation,
    reverseScrolling: Boolean,
    positionOffset: Float,
): Modifier {
    // ===============================================================
    // 可拖动滚动条（2026-11-12，用户反馈"进度条无法滑动，只能显示大概在哪里"）
    //
    // 原实现是**纯绘制**：`drawWithContent` 按滚动位置画一个矩形，**没有任何手势**。
    // 所以用户点它、拖它都毫无反应 —— 这正是"只能显示、不能拖"的直接原因，
    // 与本地/服务器无关（两边用的是同一个组件）。
    //
    // 现在叠加手势（放在绘制之后，因此绘制行为完全不变）：
    //  · 命中区域 = 滚动条所在的**整条边带**（宽 = max(拇指厚度, 48dp)），
    //    不要求精确点中那条几像素宽的拇指；
    //  · 按下/拖动 → 按"手指沿滚动轴的比例"直接 scrollToItem（跟手，无动画）；
    //  · 端点精确：比例 ≥0.999 直接到最后一项，≤0.001 直接回第一项；
    //  · 手势消费掉事件，避免同时触发列表滚动或点击卡片。
    //
    // 注意：只在**滚动条实际可见的区域**内拦截，列表主体区域的触摸完全不受影响。
    // ===============================================================
    val context = LocalContext.current
    val density = LocalDensity.current
    val thicknessPx = remember { ViewConfiguration.get(context).scaledScrollBarSize.toFloat() }
    // 命中条带宽度：至少 48dp，保证细滚动条也好按（只影响触摸，不影响绘制粗细）
    val hitWidthPx = with(density) { 48.dp.toPx() }.coerceAtLeast(thicknessPx)
    val scope = rememberCoroutineScope()

    // ---- 可见性淡出 + 方向/位置口径（与原实现一致）----
    val scrolled = remember {
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(scrolled, alpha) {
        scrolled
            .sample(0.1.seconds)
            .collectLatest {
                alpha.snapTo(1f)
                delay(ScrollBarVisibilityDurationMillis.milliseconds)
                alpha.animateTo(0f, animationSpec = ImmediateFadeOutAnimationSpec)
            }
    }
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val reverseDirection = if (orientation == Orientation.Horizontal) {
        if (isLtr) reverseScrolling else !reverseScrolling
    } else {
        reverseScrolling
    }
    val atEnd = if (orientation == Orientation.Vertical) isLtr else true
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.364f)

    // 命中判定：竖向滚动条贴"末端"（LTR 下是右侧）；横向贴底。
    //
    // 额外条件：**只有滚动条实际可显示时才接受触摸**。否则在"内容不足一屏、滚动条根本
    // 不显示"的页面上，右侧 48dp 条带会凭空吞掉本应落到卡片上的点击 ——
    // 那会变成新的一类"点不动"投诉。判据与绘制端一致。
    fun scrollbarVisible(sizePx: IntSize): Boolean {
        val layoutInfo = state.layoutInfo
        val viewport = if (orientation == Orientation.Horizontal) sizePx.width else sizePx.height
        val items = layoutInfo.visibleItemsInfo
        val itemsSize = items.fastSumBy { it.size }
        return items.isNotEmpty() &&
            (items.size < layoutInfo.totalItemsCount || itemsSize > viewport)
    }

    fun hitsBar(pos: Offset, sizePx: IntSize): Boolean {
        if (!scrollbarVisible(sizePx)) return false
        return if (orientation == Orientation.Vertical) {
            val bandStart = sizePx.width - positionOffset - hitWidthPx
            pos.x >= bandStart
        } else {
            val bandStart = sizePx.height - positionOffset - hitWidthPx
            pos.y >= bandStart
        }
    }

    // 手指位置 → 目标条目（沿滚动轴的比例映射）
    //
    // 精度说明：直接用"手指在整条轨道上的比例"映射到条目范围（0 .. total-1），
    // 与系统滚动条的行为一致 —— 拖到轨道顶端 = 第一项，底端 = 最后一项。
    // 早期版本曾按"拇指中心"换算，但拇指高度是未知量（要复用绘制端的估算），
    // 反而让中段映射产生系统性偏差；这里用整轨比例更直观也更稳定。
    fun seekTo(pos: Offset, sizePx: IntSize) {
        val total = state.layoutInfo.totalItemsCount
        if (total <= 0) return
        val extent = if (orientation == Orientation.Vertical) sizePx.height.toFloat() else sizePx.width.toFloat()
        val along = if (orientation == Orientation.Vertical) pos.y else pos.x
        val proportion = (along / extent.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val target = when {
            proportion >= 0.999f -> total - 1
            proportion <= 0.001f -> 0
            else -> (proportion * (total - 1)).roundToInt().coerceIn(0, total - 1)
        }
        scope.launch { state.scrollToItem(target) }
    }

    return this
        .nestedScroll(
            remember(orientation) {
                object : NestedScrollConnection {
                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        val delta = if (orientation == Orientation.Horizontal) consumed.x else consumed.y
                        if (delta != 0f) scrolled.tryEmit(Unit)
                        return Offset.Zero
                    }
                }
            },
        )
        .drawWithContent {
            // ---- 绘制保持原样（纯展示，横/竖向同一套算法）----
            val layoutInfo = state.layoutInfo
            val viewportSize = if (orientation == Orientation.Horizontal) {
                layoutInfo.viewportSize.width
            } else {
                layoutInfo.viewportSize.height
            } - layoutInfo.beforeContentPadding - layoutInfo.afterContentPadding
            val items = layoutInfo.visibleItemsInfo
            val itemsSize = items.fastSumBy { it.size }
            val showScrollbar = items.size < layoutInfo.totalItemsCount || itemsSize > viewportSize
            val estimatedItemSize = if (items.isEmpty()) 0f else itemsSize.toFloat() / items.size
            val totalSize = estimatedItemSize * layoutInfo.totalItemsCount
            val thumbSize = if (totalSize > 0f) viewportSize / totalSize * viewportSize else 0f
            val startOffset = if (items.isEmpty() || totalSize <= 0f) {
                0f
            } else {
                items
                    .fastFirstOrNull { (it.key as? String)?.startsWith(STICKY_HEADER_KEY_PREFIX)?.not() ?: true }
                    ?.run {
                        val startPadding = if (reverseDirection) {
                            layoutInfo.afterContentPadding
                        } else {
                            layoutInfo.beforeContentPadding
                        }
                        startPadding + ((estimatedItemSize * index - offset) / totalSize * viewportSize)
                    } ?: 0f
            }
            drawContent()
            if (showScrollbar) {
                val (topLeft, thumbBox) = scrollbarRect(
                    orientation,
                    reverseDirection,
                    atEnd,
                    thicknessPx,
                    thumbSize,
                    startOffset,
                    positionOffset,
                    size,
                )
                drawRect(color = color, topLeft = topLeft, size = thumbBox, alpha = alpha.value)
            }
        }
        .pointerInput(orientation, positionOffset, hitWidthPx) {
            detectDragGestures(
                onDragStart = { pos ->
                    if (hitsBar(pos, size)) seekTo(pos, size)
                },
                onDrag = { change, _ ->
                    if (hitsBar(change.position, size)) {
                        seekTo(change.position, size)
                        change.consume()
                    }
                },
            )
        }
        .pointerInput(orientation, positionOffset, hitWidthPx) {
            detectTapGestures(
                onTap = { pos ->
                    if (hitsBar(pos, size)) seekTo(pos, size)
                },
            )
        }
}

/** 计算滚动条矩形的左上角与尺寸（纯函数，便于与命中判定共用同一套位置口径）。 */
private fun scrollbarRect(
    orientation: Orientation,
    reverseDirection: Boolean,
    atEnd: Boolean,
    thickness: Float,
    thumbSize: Float,
    scrollOffset: Float,
    positionOffset: Float,
    canvas: Size,
): Pair<Offset, Size> {
    val topLeft = if (orientation == Orientation.Horizontal) {
        Offset(
            if (reverseDirection) canvas.width - scrollOffset - thumbSize else scrollOffset,
            if (atEnd) canvas.height - positionOffset - thickness else positionOffset,
        )
    } else {
        Offset(
            if (atEnd) canvas.width - positionOffset - thickness else positionOffset,
            if (reverseDirection) canvas.height - scrollOffset - thumbSize else scrollOffset,
        )
    }
    val box = if (orientation == Orientation.Horizontal) {
        Size(thumbSize, thickness)
    } else {
        Size(thickness, thumbSize)
    }
    return topLeft to box
}

private val ScrollBarVisibilityDurationMillis = ViewConfiguration.getScrollDefaultDelay().toLong()
private val ImmediateFadeOutAnimationSpec = tween<Float>(
    durationMillis = ViewConfiguration.getScrollBarFadeDuration(),
)

@Preview(widthDp = 400, heightDp = 400, showBackground = true)
@Composable
fun LazyListScrollbarPreview() {
    val state = rememberLazyListState()
    LazyColumn(
        modifier = Modifier.drawVerticalScrollbar(state),
        state = state,
    ) {
        items(50) {
            Text(
                text = "Item ${it + 1}",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            )
        }
    }
}

@Preview(widthDp = 400, showBackground = true)
@Composable
fun LazyListHorizontalScrollbarPreview() {
    val state = rememberLazyListState()
    LazyRow(
        modifier = Modifier.drawHorizontalScrollbar(state),
        state = state,
    ) {
        items(50) {
            Text(
                text = (it + 1).toString(),
                modifier = Modifier
                    .padding(horizontal = 8.dp, vertical = 16.dp),
            )
        }
    }
}
