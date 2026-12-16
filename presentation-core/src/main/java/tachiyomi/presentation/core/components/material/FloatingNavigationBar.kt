package tachiyomi.presentation.core.components.material

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 悬浮胶囊式底部导航容器。
 *
 * ## 形态
 *
 * 一条横向圆角胶囊，**左右留边**、**底部避开系统导航区**，因此视觉上脱离屏幕边缘，
 * 呈现"悬浮"而不是传统贴边工具栏。圆角半径取高度的一半，形成完整胶囊轮廓，
 * 而不是"大圆角矩形"。
 *
 * ## 尺寸依据（不是照搬参考图）
 *
 * - 高度 [FloatingNavigationBarDefaults.Height]（68dp）：介于 M3 `NavigationBar`
 *   的 80dp 与传统 48dp 工具栏之间。本项目底栏只有图标、没有文字标签，
 *   68dp 在 360dp 宽的手机上是"舒适而不臃肿"的值。
 * - 左右留边 20dp：在 360dp 屏幕上约占 5.5%，既明显悬浮又不浪费可用宽度。
 * - 选中高亮 56×44dp：明显大于图标（22dp），同时给相邻项目留出空隙。
 *
 * ## 与系统导航模式的适配
 *
 * 容器自身调用 [navigationBarsPadding]：手势导航（底部 inset ≈ 24dp）与三键导航
 * （≈48dp）都会自动把胶囊抬到系统导航区之上，不需要任何分支判断。
 *
 * 因为整个槽位高度（含 inset）都由 Scaffold 参与测量，页面内容会被自动抬升，
 * **不会**被胶囊遮挡。
 */
@Composable
fun FloatingNavigationBar(
    modifier: Modifier = Modifier,
    height: Dp = FloatingNavigationBarDefaults.Height,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable RowScope.() -> Unit,
) {
    val capsuleShape = RoundedCornerShape(percent = FloatingNavigationBarDefaults.CAPSULE_CORNER_PERCENT)

    Box(
        modifier = modifier
            .fillMaxWidth()
            // 系统导航区（手势 / 三键）由这里各自消化，见 KDoc。
            .navigationBarsPadding()
            .padding(
                start = FloatingNavigationBarDefaults.HorizontalInset,
                end = FloatingNavigationBarDefaults.HorizontalInset,
                bottom = FloatingNavigationBarDefaults.BottomMargin,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                // 阴影很浅：只用来把胶囊从页面背景里"抬"起来一点，不做夸张投影。
                .shadow(elevation = 8.dp, shape = capsuleShape)
                .clip(capsuleShape)
                // 半透明材质：内容从胶囊下方穿过时能透出来一点，强化"悬浮"而不是"贴底栏"。
                .background(containerColor.copy(alpha = FloatingNavigationBarDefaults.CONTAINER_ALPHA))
                .selectableGroup()
                .padding(horizontal = FloatingNavigationBarDefaults.ContentHorizontalPadding),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * 胶囊内的单个导航项目。
 *
 * 选中态是**独立的圆角高亮块**（不是 Material3 的 `NavigationBarItem` 指示器）：
 * 后者依赖 M3 `NavigationBar` 提供的布局参数，脱离它之后只剩图标换色、没有位移动画。
 * 这里直接用 [Box] 画背景，因此选中块的大小、圆角、颜色都能精确控制，
 * 也就能满足"高亮块不能过小、又不能和相邻项目挤在一起"的要求。
 *
 * ## 动画
 *
 * 高亮块颜色与图标颜色各自独立做 `tween`/`spring` 过渡，图标再轻微缩放。
 * 三者都是单值动画，不参与布局测量（缩放走 `graphicsLayer`），因此切换时
 * **不会**引起胶囊重新布局，也不会掉帧。
 */
@Composable
fun RowScope.FloatingNavigationBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val highlightColor = animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSurface.copy(alpha = FloatingNavigationBarDefaults.HIGHLIGHT_ALPHA)
        } else {
            Color.Transparent
        },
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = FloatingNavigationBarDefaults.COLOR_TRANSITION_MILLIS,
        ),
        label = "navHighlightColor",
    )
    val contentColor = animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = FloatingNavigationBarDefaults.COLOR_TRANSITION_MILLIS,
        ),
        label = "navIconColor",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.94f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "navIconScale",
    )
    val interactionSource = remember { MutableInteractionSource() }

    // 高亮块始终参与测量（只有颜色变化），因此切换时不会引起布局跳动。
    // 左右各有 [FloatingNavigationBarDefaults.HighlightSlotGap] 的间距：
    // 高亮块比槽位窄，所以即便相邻项同时进入选中态也不会贴在一起。
    Box(
        modifier = modifier
            .weight(1f)
            .height(FloatingNavigationBarDefaults.HighlightHeight)
            .padding(horizontal = FloatingNavigationBarDefaults.HighlightSlotGap)
            .clip(RoundedCornerShape(percent = FloatingNavigationBarDefaults.HIGHLIGHT_CORNER_PERCENT))
            .background(highlightColor.value)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(
                    bounded = true,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides contentColor.value,
        ) {
            Box(
                modifier = Modifier.graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            ) {
                icon()
            }
        }
    }
}

/**
 * 悬浮胶囊导航的尺寸常量。
 *
 * 集中放在这里是为了让"高度 / 留边 / 高亮块"这三个**互相耦合**的值只在一处定义：
 * 高亮块的高度必须小于胶囊高度，左右留边必须大于 0，改任何一个都要一起看。
 */
object FloatingNavigationBarDefaults {

    /** 胶囊高度。不含系统导航 inset（那部分由 [navigationBarsPadding] 另行叠加）。 */
    val Height: Dp = 64.dp

    /** 胶囊左右与屏幕边缘的距离。 */
    val HorizontalInset: Dp = 20.dp

    /**
     * 胶囊底部与系统导航区之间的距离（纯悬浮呼吸距离）。
     *
     * 用户反馈「太靠底」，因此从 10dp 提到 16dp：胶囊离手势条更远，悬浮感更强，
     * 同时内容仍能从胶囊下方正常显示（这里不是 Scaffold 预留的高度）。
     */
    val BottomMargin: Dp = 16.dp

    /** 胶囊内部的额外左右内边距，让高亮块不会贴到胶囊圆角上。 */
    val ContentHorizontalPadding: Dp = 10.dp

    /** 选中高亮块：明显大于图标，但给相邻项目留出空隙。 */
    val HighlightHeight: Dp = 44.dp

    /**
     * 高亮块与槽位边缘的水平间距。
     *
     * 1080px 宽的屏幕上每个槽位约 308px（102dp），去掉两侧 12dp 后高亮块约 78dp，
     * 与相邻高亮块之间保留 24dp —— 选中的"方块"能看清，又不会和邻居挤在一起。
     */
    val HighlightSlotGap: Dp = 12.dp

    /** 导航图标尺寸。 */
    val IconSize: Dp = 24.dp

    /** 圆角百分比：50% = 完整胶囊轮廓。 */
    const val CAPSULE_CORNER_PERCENT: Int = 50

    /** 高亮块圆角百分比（44dp 高时约 17dp 观感）。 */
    const val HIGHLIGHT_CORNER_PERCENT: Int = 40

    /** 高亮块透明度：用 `onSurface` 的低透明度做中性高亮，深/浅主题都协调，且不鲜艳。 */
    const val HIGHLIGHT_ALPHA: Float = 0.10f

    /**
     * 胶囊底色透明度。
     *
     * 半透明是"悬浮"的关键：内容从胶囊下方滚过时能隐约透出，胶囊才像浮在内容之上，
     * 而不是又一条贴在底部的实心栏。深/浅主题都用同一比例（底色本身已随主题变化）。
     */
    const val CONTAINER_ALPHA: Float = 0.92f

    /** 颜色过渡时长。轻量、有反馈，但不拖沓。 */
    const val COLOR_TRANSITION_MILLIS: Int = 180
}
