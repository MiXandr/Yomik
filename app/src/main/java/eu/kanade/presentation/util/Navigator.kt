package eu.kanade.presentation.util

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.core.stack.StackEvent
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.transitions.ScreenTransitionContent
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance

/**
 * For invoking back press to the parent activity
 */
val LocalBackPress: ProvidableCompositionLocal<(() -> Unit)?> = staticCompositionLocalOf { null }

/**
 * 当前导航栈的 [SharedTransitionScope]（供"封面 → 详情页"这类共享元素转场使用）。
 *
 * ## 为什么用 CompositionLocal 而不是给每个页面传参
 *
 * 共享元素的两端分处**两个不同的 Screen**（列表页与详情页），而页面之间唯一共享的东西
 * 就是导航容器本身。Voyager 的 `ScreenTransition` 是所有页面共同的父级，因此在这里建立
 * [SharedTransitionLayout] 并把 scope 往下发，可以让任意深度的页面按需参与转场，
 * 不需要改动每个页面的构造签名（`MangaScreen(mangaId)` 这类既有 API 保持原样）。
 *
 * 为 `null` 时表示当前组合不在共享元素容器内（例如单测预览、独立 Activity），
 * 调用方必须**降级为普通 `Modifier`**，绝不能假设它一定存在。
 */
val LocalSharedTransitionScope: ProvidableCompositionLocal<SharedTransitionScope?> = staticCompositionLocalOf { null }

/**
 * 当前页面对应的 [AnimatedContentScope]（共享元素的状态必须绑定到它所属的动画容器）。
 *
 * 与 [LocalSharedTransitionScope] 同时可用时才启用共享元素；任一为 null 即降级。
 */
val LocalNavAnimatedVisibilityScope: ProvidableCompositionLocal<AnimatedContentScope?> =
    staticCompositionLocalOf { null }

interface Tab : cafe.adriel.voyager.navigator.tab.Tab {
    suspend fun onReselect(navigator: Navigator) {}
}

abstract class Screen : Screen {

    override val key: ScreenKey = uniqueScreenKey
}

interface AssistContentScreen {
    fun onProvideAssistUrl(): String?
}

@Composable
fun DefaultNavigatorScreenTransition(
    navigator: Navigator,
    modifier: Modifier = Modifier,
) {
    val slideDistance = rememberSlideDistance()
    ScreenTransition(
        navigator = navigator,
        transition = {
            materialSharedAxisX(
                forward = navigator.lastEvent != StackEvent.Pop,
                slideDistance = slideDistance,
            )
        },
        modifier = modifier,
    )
}

/**
 * 导航容器：统一的页面转场 + 共享元素容器。
 *
 * ## 共享元素（容器变形）转场
 *
 * 外层套 [SharedTransitionLayout]，内层仍是原来的 [AnimatedContent]（[transition] 决定
 * 具体转场——本站默认是 material shared-axis X，与之前完全一致）。
 * 页面内部通过 [LocalSharedTransitionScope] + [LocalNavAnimatedVisibilityScope] 把
 * `Modifier.sharedElement(...)` 挂到需要连续过渡的元素上（漫画/小说封面）。
 *
 * ## 为什么不会破坏既有导航与返回逻辑
 *
 * - [SharedTransitionLayout] 只提供作用域，不接管测量与返回；`BackHandler`、
 *   `navigator.pop()`、`saveableState` 的分层与之前逐字一致；
 * - 没有匹配到共享元素对（例如从深链/通知直接进详情页、或源封面已被回收）时，
 *   Compose 不做任何共享元素动画，剩下的就是原来的 shared-axis 位移 —— 这就是需求要求的
 *   "没有可靠来源时降级为普通转场"；
 * - 快速连续点击/返回：`AnimatedContent` 本来就会自动中断进行中的动画并转向新目标，
 *   共享元素状态由框架按 key 管理，不需要我们手工取消。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ScreenTransition(
    navigator: Navigator,
    transition: AnimatedContentTransitionScope<Screen>.() -> ContentTransform,
    modifier: Modifier = Modifier,
    content: ScreenTransitionContent = { it.Content() },
) {
    SharedTransitionLayout(modifier = modifier) {
        // 捕获到局部变量：在下方的 AnimatedContent content lambda 里，
        // `this` 已经是 AnimatedContentScope，必须显式引用外层 SharedTransitionScope。
        val sharedScope = this
        AnimatedContent(
            targetState = navigator.lastItem,
            transitionSpec = transition,
            label = "transition",
        ) { screen ->
            androidx.compose.runtime.CompositionLocalProvider(
                LocalSharedTransitionScope provides sharedScope,
                LocalNavAnimatedVisibilityScope provides this,
            ) {
                navigator.saveableState("transition", screen) {
                    content(screen)
                }
            }
        }
    }

    BackHandler(enabled = navigator.canPop, onBack = navigator::pop)
}
