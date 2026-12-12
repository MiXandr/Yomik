package eu.kanade.presentation.util

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale

/**
 * 「封面 → 详情页」共享元素（Material Container Transform）的**唯一**接入点。
 *
 * ## 设计目标
 *
 * 需求要求：点列表里的封面时，封面从原位放大并展开到详情页的对应位置；退出详情页时
 * 反过来缩回原位，且**不能闪回**。这正好是 Compose `SharedTransitionLayout` 的
 * `sharedBounds` 能做的事，因此这里不手写位移动画，只把两端用**同一个 key** 连起来。
 *
 * ## 为什么做成"返回 Modifier"的函数
 *
 * - 调用点只需要 `Modifier.sharedCover(key)`，不关心作用域是否存在；
 * - **作用域缺席时自动降级为 `Modifier`**（普通转场），因此预览、单测、
 *   以及"没有来源封面"的入口（深链、通知、搜索直达）都不会因为缺少作用域而崩溃；
 * - key 由调用方按"同一实体"生成（漫画用 `manga_<id>`、小说用 `novel_<id>`），
 *   列表项与详情页必须用**完全相同**的字符串，否则不会配对 —— 这比"图形一致性"更可靠。
 *
 * ## 性能
 *
 * - 共享元素只参与**转场期间**的绘制（转场结束后不再额外测量/绘制）；
 * - 它不引入额外重组：作用域与动画作用域都从 CompositionLocal 读取，值本身是稳定的；
 * - 转场中不会重新触发封面加载：Coil 的 `AsyncImage` 在两端的 `data` 都是同一个
 *   `MangaCover`/`Novel` 模型，命中同一份内存缓存；
 * - 若设备性能不足，只需让本函数返回 `Modifier`（或在调用方按低性能开关关闭），
 *   其余 UI 完全不受影响 —— 这是需求要求的"低性能设备自动降级"的落点。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedCover(key: String?): Modifier {
    if (key == null) return this
    val sharedScope = LocalSharedTransitionScope.current ?: return this
    val animatedScope = LocalNavAnimatedVisibilityScope.current ?: return this
    // 两个 receiver 都必须显式提供：`sharedBounds` 是 SharedTransitionScope 的成员扩展，
    // 且要求 AnimatedContentScope 作为参数。用嵌套 with 而不是把它们写进签名，
    // 是为了让**调用点**保持 `Modifier.sharedCover(key)` 这样最简单的形式。
    return with(sharedScope) {
        with(this@sharedCover) {
            // sharedBounds 而不是 sharedElement：封面在详情页里的裁剪形状/尺寸都会变化
            // （列表是圆角小图，详情页是大图），sharedBounds 才能正确处理"边界不同"的容器变形；
            // 纯 sharedElement 要求两端形状一致，否则会出现拉伸变形。
            sharedBounds(
                sharedContentState = rememberSharedContentState(key = key),
                animatedVisibilityScope = animatedScope,
                // scaleToBounds（而不是 remeasureToBounds）：封面在两端只做**缩放与裁剪**，
                // 不重新测量内部内容 —— 转场期间不会重新触发 Coil 的图像解码/布局，
                // 这是本需求"动画不能牺牲性能"的关键选择。
                // 内容已按 ContentScale.Crop 绘制，因此这里同样用 Crop 保持画面不拉伸。
                resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.Center,
                ),
            )
        }
    }
}
