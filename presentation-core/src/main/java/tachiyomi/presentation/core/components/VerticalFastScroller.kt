package tachiyomi.presentation.core.components

import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastLastOrNull
import androidx.compose.ui.util.fastMaxBy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.sample
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/**
 * Draws vertical fast scroller to a lazy list
 *
 * Set key with [STICKY_HEADER_KEY_PREFIX] prefix to any sticky header item in the list.
 */
@Composable
fun VerticalFastScroller(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    thumbAllowed: () -> Boolean = { true },
    thumbColor: Color = MaterialTheme.colorScheme.primary,
    topContentPadding: Dp = Dp.Hairline,
    bottomContentPadding: Dp = Dp.Hairline,
    endContentPadding: Dp = Dp.Hairline,
    content: @Composable () -> Unit,
) {
    // 在 @Composable 上下文里取一次密度（measure/layout 块内不能再调 @Composable）
    val thumbEdgeInsetPx = with(LocalDensity.current) { ThumbEdgeInset.roundToPx() }
    SubcomposeLayout(modifier = modifier) { constraints ->
        val contentPlaceable = subcompose("content", content).map { it.measure(constraints) }
        val contentHeight = contentPlaceable.fastMaxBy { it.height }?.height ?: 0
        val contentWidth = contentPlaceable.fastMaxBy { it.width }?.width ?: 0

        val scrollerConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val scrollerPlaceable = subcompose("scroller") {
            val layoutInfo = listState.layoutInfo
            if (layoutInfo.visibleItemsInfo.isEmpty() || layoutInfo.totalItemsCount == 0) return@subcompose

            val thumbTopPadding = with(LocalDensity.current) { topContentPadding.toPx() }
            var thumbOffsetY by remember(thumbTopPadding) { mutableFloatStateOf(thumbTopPadding) }

            val dragInteractionSource = remember { MutableInteractionSource() }
            val isThumbDragged by dragInteractionSource.collectIsDraggedAsState()
            val scrolled = remember {
                MutableSharedFlow<Unit>(
                    extraBufferCapacity = 1,
                    onBufferOverflow = BufferOverflow.DROP_OLDEST,
                )
            }

            // listState.isScrollInProgress occasionally flickers
            val scrollStateTracker = remember { MutableData(listState.isScrollInProgress) }
            val stableScrollInProgress = scrollStateTracker.value || listState.isScrollInProgress
            scrollStateTracker.value = listState.isScrollInProgress
            val anyScrollInProgress = stableScrollInProgress || isThumbDragged

            val thumbBottomPadding = with(LocalDensity.current) { bottomContentPadding.toPx() }
            val heightPx = contentHeight.toFloat() -
                thumbTopPadding -
                thumbBottomPadding -
                listState.layoutInfo.afterContentPadding
            val thumbHeightPx = with(LocalDensity.current) { ThumbLength.toPx() }
            val trackHeightPx = heightPx - thumbHeightPx

            val visibleItems = layoutInfo.visibleItemsInfo
            // 列表真实可视范围（item 坐标）。旧实现用 contentHeight 近似视口底：当列表底部留白
            // 是通过 LazyColumn 的 modifier padding 施加时（小说详情 = Scaffold 底部内边距 +
            // 悬浮按钮留白 88dp），item 坐标原点在列表内层视口顶部，contentHeight 比真实视口底
            // 多出「顶部内边距 + 底部留白」。剩余可滚动量因此被少算；目录折叠成少量顶层分组时
            // 误差占比很大 —— 拇指提前到底，继续下滑时 remainingSections 变成负数，
            // thumbOffsetY 冲出轨道/屏幕（真机实测：折叠 EPUB 目录滑到「0901-1000」拇指即到底，
            // 再滑就滑出界面）。viewportEndOffset 在两种 padding 接法下都是真实可视区底。
            val viewportStart = layoutInfo.viewportStartOffset
            val viewportEnd = layoutInfo.viewportEndOffset
            val viewportHeightPx = (viewportEnd - viewportStart).coerceAtLeast(1)
            val topItem = visibleItems.fastFirstOrNull {
                it.bottom >= viewportStart &&
                    (it.key as? String)?.startsWith(STICKY_HEADER_KEY_PREFIX)?.not() ?: true
            } ?: visibleItems.first()
            val bottomItem = visibleItems.fastLastOrNull {
                it.top <= viewportEnd &&
                    (it.key as? String)?.startsWith(STICKY_HEADER_KEY_PREFIX)?.not() ?: true
            } ?: visibleItems.last()

            val topHiddenProportion = ((viewportStart - topItem.top).toFloat() / topItem.size.coerceAtLeast(1))
                .coerceIn(0f, 1f)
            val bottomHiddenProportion = ((bottomItem.bottom - viewportEnd).toFloat() / bottomItem.size.coerceAtLeast(1))
                .coerceIn(0f, 1f)
            val previousSections = topHiddenProportion + topItem.index
            val remainingSections = bottomHiddenProportion + (layoutInfo.totalItemsCount - (bottomItem.index + 1))
            val scrollableSections = previousSections + remainingSections

            val layoutChangeTracker = remember { MutableData(scrollableSections) }
            val layoutChanged = !anyScrollInProgress && abs(layoutChangeTracker.value - scrollableSections) > 0.1
            layoutChangeTracker.value = scrollableSections

            // 拖动中估算"总可滚动区段"时必须**冻结**，否则每帧随可见项变化而漂移：
            // 拇指已经拖到某个位置，而分母（maxRemainingSections）在变，
            // 下一帧算出的目标条目就会来回跳 —— 表现是"拖了没反应 / 松手后弹回去"。
            // `layoutChanged` 已排除"正在滚动/拖动"的时刻，所以这里只在手势结束后才允许更新。
            val estimateConfidence = remember { MutableData(remainingSections) }
            if (layoutChanged) estimateConfidence.value = remainingSections
            val maxRemainingSections = remember(estimateConfidence.value) { scrollableSections }
            estimateConfidence.value = max(estimateConfidence.value, remainingSections)

            if (maxRemainingSections < 0.5) return@subcompose

            // When thumb dragged
            LaunchedEffect(thumbOffsetY) {
                if (layoutInfo.totalItemsCount == 0 || !isThumbDragged) return@LaunchedEffect
                val thumbProportion = (thumbOffsetY - thumbTopPadding) / trackHeightPx
                if (thumbProportion <= 0.001f) {
                    estimateConfidence.value = -1f
                    listState.scrollToItem(index = 0, scrollOffset = 0)
                    scrolled.tryEmit(Unit)
                    return@LaunchedEffect
                }
                // 拖到最底：**直接滚到最后一项**，不经过估算。
                // 这是"进度条到底了但还能继续滑"最直接的来源：估算出的最后位置
                // 往往落在倒数几项，剩下的一截只能靠手动滑。
                if (thumbProportion >= 0.999f) {
                    listState.scrollToItem(index = layoutInfo.totalItemsCount - 1)
                    scrolled.tryEmit(Unit)
                    return@LaunchedEffect
                }
                val scrollRemainingSections = (1f - thumbProportion) * maxRemainingSections
                val currentSection = layoutInfo.totalItemsCount - scrollRemainingSections
                val scrollSectionIndex = currentSection.toInt().coerceAtMost(layoutInfo.totalItemsCount)
                val expectedScrollItem = visibleItems.find { it.index == scrollSectionIndex } ?: visibleItems.first()
                val scrollRelativeOffset = expectedScrollItem.size * (currentSection - scrollSectionIndex)
                val scrollSectionOffset = (scrollRelativeOffset - viewportHeightPx).roundToInt()
                val scrollItemIndex = scrollSectionIndex.coerceIn(0, layoutInfo.totalItemsCount - 1)
                // 修正 1：`(scrollSectionIndex - scrollItemIndex)` 恒为 0（上一行刚把 scrollSectionIndex
                // 夹进 [0, count-1] 并赋给 scrollItemIndex），所以这一项**从来没生效过**。
                // 修正 2：跨出可见区后不能用 `bottomItem.size`（那是某一项的高度）去乘"差了几项"，
                // 列表项高度不一致时会产生系统性偏移。这里改用可见区的**平均项高**，
                // 它是当前唯一可得的、与真实布局一致的估计。
                val visibleSpan = (bottomItem.bottom - topItem.top).toFloat()
                val visibleCount = (bottomItem.index - topItem.index + 1).coerceAtLeast(1)
                val avgItemSize = (visibleSpan / visibleCount).toInt().coerceAtLeast(1)
                val scrollItemOffset = scrollSectionOffset +
                    (scrollSectionIndex - scrollItemIndex) * avgItemSize
                listState.scrollToItem(index = scrollItemIndex, scrollOffset = scrollItemOffset)
                scrolled.tryEmit(Unit)
            }

            // When list scrolled
            if (layoutInfo.totalItemsCount != 0 && !isThumbDragged) {
                // 夹在 [0,1]：列表突然变短（展开→折叠）/估算尚未刷新时也绝不让拇指跑出轨道。
                val proportion = (1f - remainingSections / maxRemainingSections).coerceIn(0f, 1f)
                thumbOffsetY = trackHeightPx * proportion + thumbTopPadding
                if (stableScrollInProgress) scrolled.tryEmit(Unit)
            }

            // Thumb alpha
            val alpha = remember { Animatable(0f) }
            val isThumbVisible = alpha.value > 0f
            LaunchedEffect(scrolled, alpha) {
                scrolled
                    .sample(0.1.seconds)
                    .collectLatest {
                        if (thumbAllowed()) {
                            alpha.snapTo(1f)
                            delay(ScrollBarVisibilityDuration)
                            alpha.animateTo(0f, animationSpec = ImmediateFadeOutAnimationSpec)
                        } else {
                            alpha.animateTo(0f, animationSpec = ImmediateFadeOutAnimationSpec)
                        }
                    }
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(0, thumbOffsetY.roundToInt()) }
                    .then(
                        // Recompose opts
                        if (isThumbVisible && !listState.isScrollInProgress) {
                            Modifier.draggable(
                                interactionSource = dragInteractionSource,
                                orientation = Orientation.Vertical,
                                state = rememberDraggableState { delta ->
                                    val newOffsetY = thumbOffsetY + delta
                                    thumbOffsetY = newOffsetY.coerceIn(
                                        thumbTopPadding,
                                        thumbTopPadding + trackHeightPx,
                                    )
                                },
                            )
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        // Exclude thumb from gesture area only when needed
                        if (isThumbVisible && !isThumbDragged && !listState.isScrollInProgress) {
                            Modifier.systemGestureExclusion()
                        } else {
                            Modifier
                        },
                    )
                    .height(ThumbLength)
                    .padding(horizontal = 8.dp)
                    .padding(end = endContentPadding)
                    .width(ThumbThickness)
                    .alpha(alpha.value)
                    .background(color = thumbColor, shape = ThumbShape),
            )
        }.map { it.measure(scrollerConstraints) }
        val scrollerWidth = scrollerPlaceable.fastMaxBy { it.width }?.width ?: 0

        layout(contentWidth, contentHeight) {
            contentPlaceable.fastForEach {
                it.place(0, 0)
            }
            scrollerPlaceable.fastForEach {
                // 2026-11-12 用户反馈：「最右侧的漫画和进度条会有一点点重叠」。
                // 原实现把滚动条**贴死右边缘**（contentWidth - scrollerWidth），
                // 而网格最后一列卡片本身也贴右边缘 → 拇指压在卡片上。
                // 现在整体左移 ThumbEdgeInset，让拇指与卡片之间留出可见间隙。
                it.placeRelative(contentWidth - scrollerWidth - thumbEdgeInsetPx, 0)
            }
        }
    }
}

@Composable
private fun rememberColumnWidthSums(
    columns: GridCells,
    horizontalArrangement: Arrangement.Horizontal,
    contentPadding: PaddingValues,
) = remember<Density.(Constraints) -> List<Int>>(
    columns,
    horizontalArrangement,
    contentPadding,
) {
    { constraints ->
        require(constraints.maxWidth != Constraints.Infinity) {
            "LazyVerticalGrid's width should be bound by parent"
        }
        val horizontalPadding = contentPadding.calculateStartPadding(LayoutDirection.Ltr) +
            contentPadding.calculateEndPadding(LayoutDirection.Ltr)
        val gridWidth = constraints.maxWidth - horizontalPadding.roundToPx()
        with(columns) {
            calculateCrossAxisCellSizes(
                gridWidth,
                horizontalArrangement.spacing.roundToPx(),
            ).toMutableList().apply {
                for (i in 1..<size) {
                    this[i] += this[i - 1]
                }
            }
        }
    }
}

/*
    VerticalGridFastScroller was written with a regularity assumption, so it is slightly inaccurate for layouts with
    varying row sizes.
 */
// TODO: Ideally rewrite VerticalGridFastScroller to use similar logic as VerticalFastScroller
@Composable
fun VerticalGridFastScroller(
    state: LazyGridState,
    columns: GridCells,
    arrangement: Arrangement.Horizontal,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    thumbAllowed: () -> Boolean = { true },
    thumbColor: Color = MaterialTheme.colorScheme.primary,
    topContentPadding: Dp = Dp.Hairline,
    bottomContentPadding: Dp = Dp.Hairline,
    endContentPadding: Dp = Dp.Hairline,
    content: @Composable () -> Unit,
) {
    val slotSizesSums = rememberColumnWidthSums(
        columns = columns,
        horizontalArrangement = arrangement,
        contentPadding = contentPadding,
    )

    // 同上：在 @Composable 上下文取密度，供 layout 块内缩进拇指
    val thumbEdgeInsetPx = with(LocalDensity.current) { ThumbEdgeInset.roundToPx() }
    SubcomposeLayout(modifier = modifier) { constraints ->
        val contentPlaceable = subcompose("content", content).map { it.measure(constraints) }
        val contentHeight = contentPlaceable.fastMaxBy { it.height }?.height ?: 0
        val contentWidth = contentPlaceable.fastMaxBy { it.width }?.width ?: 0

        val scrollerConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val scrollerPlaceable = subcompose("scroller") {
            val layoutInfo = state.layoutInfo
            // ---------------------------------------------------------------
            // **滚动条显示条件（审计 R18 · 书架滚动条专项）**
            //
            // 旧实现：
            // ```
            // val showScroller = remember(columns, layoutInfo.totalItemsCount) {
            //     layoutInfo.visibleItemsInfo.size < layoutInfo.totalItemsCount
            // }
            // ```
            // `remember` 的 key 只有 `columns` 与 `totalItemsCount`，但计算里用到的
            // `visibleItemsInfo` **不在 key 里**。首次组合时列表尚未测量
            // （`visibleItemsInfo` 为空、`totalItemsCount` 可能已就绪），
            // 于是算出 `0 < N` = true 或 `0 < 0` = false，并**被缓存住**；
            // 只要之后 `totalItemsCount` 不再变化，这个结果就永远不重算。
            // 后果：电脑漫画（数据异步到达、首次组合时 count=0）**滚动条完全不出现**，
            // 用户看到"进度条完全滑不了"。
            //
            // 现在：判定不再缓存，每次组合直接用当前 layoutInfo 计算。
            // 这个计算只是两次字段读取 + 一次比较，成本可忽略。
            // ---------------------------------------------------------------
            val showScroller = layoutInfo.totalItemsCount > 0 &&
                layoutInfo.visibleItemsInfo.size < layoutInfo.totalItemsCount
            if (!showScroller) return@subcompose
            val thumbTopPadding = with(LocalDensity.current) { topContentPadding.toPx() }
            var thumbOffsetY by remember(thumbTopPadding) { mutableFloatStateOf(thumbTopPadding) }

            val dragInteractionSource = remember { MutableInteractionSource() }
            val isThumbDragged by dragInteractionSource.collectIsDraggedAsState()
            val scrolled = remember {
                MutableSharedFlow<Unit>(
                    extraBufferCapacity = 1,
                    onBufferOverflow = BufferOverflow.DROP_OLDEST,
                )
            }

            val thumbBottomPadding = with(LocalDensity.current) { bottomContentPadding.toPx() }
            val heightPx = contentHeight.toFloat() -
                thumbTopPadding -
                thumbBottomPadding -
                state.layoutInfo.afterContentPadding
            val thumbHeightPx = with(LocalDensity.current) { ThumbLength.toPx() }
            val trackHeightPx = heightPx - thumbHeightPx

            val columnCount = remember(columns) { slotSizesSums(constraints).size.coerceAtLeast(1) }
            // **不要**用 `remember(columns)` 缓存 scrollRange：它的计算依赖
            // `visibleItemsInfo`（当前可见项的高度分布），而 visibleItemsInfo 的变化
            // 不在 key 里。缓存住就会让"总范围"永久固定在**首次组合那一刻**的估算上，
            // 之后无论怎么滚都不再更新 —— 拇指位置与真实进度从此系统性错位。
            // 该计算是纯算术（几次字段读取 + 除法），每次组合重算成本可忽略。
            val scrollRange = computeGridScrollRange(state = state, columnCount = columnCount)

            // When thumb dragged
            LaunchedEffect(thumbOffsetY) {
                if (layoutInfo.totalItemsCount == 0 || !isThumbDragged) return@LaunchedEffect
                val visibleItems = state.layoutInfo.visibleItemsInfo
                if (visibleItems.isEmpty()) return@LaunchedEffect
                val scrollRatio = (thumbOffsetY - thumbTopPadding) / trackHeightPx

                // 拖到最底：**直接滚到最后一项**，不经过任何估算。
                // 旧实现把拇指比例乘上"估算总范围"再除以平均行高得到行号，
                // 只要总范围被低估，算出的行号就永远小于最后一行 ——
                // 于是"拇指已经到底，列表还剩一截可以继续滑"。
                // 这里显式兜住端点，保证两端是精确的。
                if (scrollRatio >= 0.999f) {
                    state.scrollToItem(index = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                    scrolled.tryEmit(Unit)
                    return@LaunchedEffect
                }
                if (scrollRatio <= 0.001f) {
                    state.scrollToItem(index = 0, scrollOffset = 0)
                    scrolled.tryEmit(Unit)
                    return@LaunchedEffect
                }

                val startChild = visibleItems.first()
                val endChild = visibleItems.last()
                val laidOutArea = (endChild.offset.y + endChild.size.height) - startChild.offset.y
                val laidOutRows = 1 + abs(endChild.index - startChild.index) / columnCount
                val avgSizePerRow = laidOutArea.toFloat() / laidOutRows

                val scrollAmt = scrollRatio * (scrollRange.toFloat() - heightPx).coerceAtLeast(1f)
                val rowNumber = (scrollAmt / avgSizePerRow).toInt()
                val rowOffset = scrollAmt - rowNumber * avgSizePerRow

                // 行号必须夹进合法范围：否则 `columnCount * rowNumber` 可能越界，
                // 被 LazyGrid 静默忽略 → 表现是"拖到底部却完全没有反应"。
                val maxRow = ((layoutInfo.totalItemsCount - 1) / columnCount).coerceAtLeast(0)
                val safeRow = rowNumber.coerceIn(0, maxRow)

                state.scrollToItem(
                    index = (columnCount * safeRow).coerceAtMost(layoutInfo.totalItemsCount - 1),
                    scrollOffset = rowOffset.roundToInt(),
                )
                scrolled.tryEmit(Unit)
            }

            // When list scrolled
            LaunchedEffect(state.firstVisibleItemScrollOffset) {
                if (state.layoutInfo.totalItemsCount == 0 || isThumbDragged) return@LaunchedEffect
                val scrollOffset = computeGridScrollOffset(state = state, columnCount = columnCount)
                /*
                    LazyGridItemInfo doesn't always give the accurate height of the object, so we clamp the proportion
                    at 1 to ensure that there are no issues due to this -- ideally we would correctly compute the value
                 */
                val extraScrollRange = (scrollRange.toFloat() - heightPx).coerceAtLeast(1f)
                val proportion = (scrollOffset.toFloat() / extraScrollRange).coerceAtMost(1f)
                thumbOffsetY = trackHeightPx * proportion + thumbTopPadding
                scrolled.tryEmit(Unit)
            }

            // Thumb alpha
            val alpha = remember { Animatable(0f) }
            val isThumbVisible = alpha.value > 0f
            LaunchedEffect(scrolled, alpha) {
                scrolled
                    .sample(0.1.seconds)
                    .collectLatest {
                        if (thumbAllowed()) {
                            alpha.snapTo(1f)
                            delay(ScrollBarVisibilityDuration)
                            alpha.animateTo(0f, animationSpec = ImmediateFadeOutAnimationSpec)
                        } else {
                            alpha.animateTo(0f, animationSpec = ImmediateFadeOutAnimationSpec)
                        }
                    }
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(0, thumbOffsetY.roundToInt()) }
                    .then(
                        // Recompose opts
                        if (isThumbVisible && !state.isScrollInProgress) {
                            Modifier.draggable(
                                interactionSource = dragInteractionSource,
                                orientation = Orientation.Vertical,
                                state = rememberDraggableState { delta ->
                                    val newOffsetY = thumbOffsetY + delta
                                    thumbOffsetY = newOffsetY.coerceIn(
                                        thumbTopPadding,
                                        thumbTopPadding + trackHeightPx,
                                    )
                                },
                            )
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        // Exclude thumb from gesture area only when needed
                        if (isThumbVisible && !isThumbDragged && !state.isScrollInProgress) {
                            Modifier.systemGestureExclusion()
                        } else {
                            Modifier
                        },
                    )
                    .height(ThumbLength)
                    .padding(end = endContentPadding)
                    .width(ThumbThickness)
                    .alpha(alpha.value)
                    .background(color = thumbColor, shape = ThumbShape),
            )
        }.map { it.measure(scrollerConstraints) }
        val scrollerWidth = scrollerPlaceable.fastMaxBy { it.width }?.width ?: 0

        layout(contentWidth, contentHeight) {
            contentPlaceable.fastForEach {
                it.place(0, 0)
            }
            scrollerPlaceable.fastForEach {
                // 2026-11-12 用户反馈：「最右侧的漫画和进度条会有一点点重叠」。
                // 原实现把滚动条**贴死右边缘**（contentWidth - scrollerWidth），
                // 而网格最后一列卡片本身也贴右边缘 → 拇指压在卡片上。
                // 现在整体左移 ThumbEdgeInset，让拇指与卡片之间留出可见间隙。
                it.placeRelative(contentWidth - scrollerWidth - thumbEdgeInsetPx, 0)
            }
        }
    }
}

// TODO: not sure why abs corrections are in the following functions; these can probably be removed

private fun computeGridScrollOffset(state: LazyGridState, columnCount: Int): Int {
    if (state.layoutInfo.totalItemsCount == 0) return 0
    val visibleItems = state.layoutInfo.visibleItemsInfo
    val startChild = visibleItems.first()
    val endChild = visibleItems.last()
    val laidOutArea = (endChild.offset.y + endChild.size.height) - startChild.offset.y
    val laidOutRows = 1 + abs(endChild.index - startChild.index) / columnCount
    val avgSizePerRow = laidOutArea.toFloat() / laidOutRows

    val rowsBefore = min(startChild.index, endChild.index).coerceAtLeast(0) / columnCount
    return (rowsBefore * avgSizePerRow - startChild.offset.y).roundToInt()
}

/**
 * 网格总可滚动范围（px）。
 *
 * ## 为什么旧实现会让"进度条到底了但还能继续滑"
 *
 * 旧实现用**当前可见行的平均高度**乘以总行数来估算总范围：
 * ```
 * avgSizePerRow = laidOutArea / laidOutRows        // 只看屏幕上这几行
 * scrollRange   = endSpacing + avgSizePerRow * totalRows
 * ```
 * 只要列表里有**高度不一致的行**（漫画封面比例不同、章节标题行、占位/加载行），
 * 平均值就会被当前屏幕上的样本带偏：屏幕上的行偏矮 ⇒ 总范围被低估 ⇒
 * 进度条按这个偏小的范围换算比例，于是**进度条已经到底（100%），列表却还剩一大截没滚完**。
 * 用户看到的就是"进度条滑到底了，漫画还能接着滑"。短漫画因为总行数少、几乎一屏就能看完，
 * 偏差绝对量小，所以不容易察觉。
 *
 * ## 现在的做法（**仍基于估算，但补了下界保护**）
 *
 * 保留原有的"可见行平均高 × 总行数"估算 —— LazyGrid 在滚动到未知区域前**确实无法知道**
 * 未渲染行的真实高度，所以严格精确的总范围在当前 Compose API 下拿不到。
 * 但补了两条保护：
 *
 * 1. **可见项为空时返回 0**（旧实现会在 `visibleItems.first()` 上抛异常）；
 * 2. **单调下界**：范围至少 ≥ `已真实滚过的偏移 + 一屏高度`。
 *    这保证拇指不会因为范围被低估而提前贴到底部 —— 而"到底了还能滑"的主要观感
 *    恰恰来自拇指提前到底。真正"拖到底必须滚到底"由拖动分支的 `>= 0.999f` 直接
 *    `scrollToItem(最后一项)` 兜住（见那里的说明），不依赖本函数的精度。
 */
private fun computeGridScrollRange(state: LazyGridState, columnCount: Int): Int {
    if (state.layoutInfo.totalItemsCount == 0) return 0
    val visibleItems = state.layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return 0

    val startChild = visibleItems.first()
    val endChild = visibleItems.last()
    val laidOutArea = (endChild.offset.y + endChild.size.height) - startChild.offset.y
    val laidOutRows = 1 + abs(endChild.index - startChild.index) / columnCount
    val avgSizePerRow = laidOutArea.toFloat() / laidOutRows

    val totalRows = 1 + (state.layoutInfo.totalItemsCount - 1) / columnCount
    val endSpacing = avgSizePerRow - endChild.size.height
    val estimate = (endSpacing + avgSizePerRow * totalRows).roundToInt()

    // 下界保护：至少要把"已真实滚过的距离 + 一屏"算进去，否则拇指会提前到底。
    val scrolledAlready = computeGridScrollOffset(state, columnCount)
    val minSane = scrolledAlready + (laidOutArea + endSpacing).toInt()
    return max(estimate, minSane).coerceAtLeast(1)
}

private class MutableData<T>(var value: T)

object Scroller {
    const val STICKY_HEADER_KEY_PREFIX = "sticky:"
}

private val ThumbLength = 48.dp
private val ThumbThickness = 12.dp
private val ThumbShape = RoundedCornerShape(ThumbThickness / 2)

/**
 * 滚动条相对屏幕右边缘**向内缩进**的距离。
 *
 * 用户反馈「最右侧的漫画和进度条会有一点点重叠」：原实现把拇指贴死在右边缘，
 * 而网格最后一列的卡片也贴右边缘，于是拇指盖在卡片封面上。
 * 缩进 12dp（= 拇指自身宽度）后，拇指左侧紧贴最后一列卡片的右边界，两者不再重叠。
 */
private val ThumbEdgeInset = 12.dp

private val ScrollBarVisibilityDuration = 2.seconds
private val ImmediateFadeOutAnimationSpec = tween<Float>(
    durationMillis = ViewConfiguration.getScrollBarFadeDuration(),
)

private val LazyListItemInfo.top: Int
    get() = offset

private val LazyListItemInfo.bottom: Int
    get() = offset + size
