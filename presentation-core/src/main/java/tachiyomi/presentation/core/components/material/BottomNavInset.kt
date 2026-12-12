package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 悬浮底部导航在**内容底部**需要避让的高度。
 *
 * ## 为什么需要这个值
 *
 * 悬浮胶囊是**叠加**在内容之上的（不占 Scaffold 的 `bottomBar` 槽位），因此内容可以一直铺到
 * 屏幕底边、从胶囊下方穿过 —— 这正是"胶囊下面不留空、内容正常显示"的效果。
 * 代价是：滚动到列表末尾时，最后一项会被胶囊压住。
 *
 * 所以需要让内容在**末尾**额外留出「胶囊高度 + 悬浮间距 + 系统导航区」的余量：
 * 平时内容从胶囊下方穿过，滚到底时最后一项刚好停在胶囊上沿之上。
 *
 * 值为 `0.dp` 表示当前没有悬浮导航（平板 NavigationRail 或无底栏页面），调用方照常渲染。
 */
val LocalBottomNavContentPadding: ProvidableCompositionLocal<Dp> = staticCompositionLocalOf { 0.dp }

/**
 * 悬浮导航实际占用的总高度（含系统导航区）。
 *
 * 只在这里算一次，供 `HomeScreen` 与 [FloatingNavigationBar] 共用，避免两处各写一份而漂移。
 */
@Composable
fun floatingNavigationBarOccupiedHeight(): Dp {
    val density = LocalDensity.current
    val insetPx = WindowInsets.navigationBars.getBottom(density)
    val inset = with(density) { insetPx.toDp() }

    return FloatingNavigationBarDefaults.Height +
        FloatingNavigationBarDefaults.BottomMargin +
        inset
}
