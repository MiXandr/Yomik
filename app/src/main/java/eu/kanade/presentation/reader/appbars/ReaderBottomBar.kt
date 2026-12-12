package eu.kanade.presentation.reader.appbars

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 漫画阅读器底部区域的**透明留白容器**（按钮栏已删除，但高度保留）。
 *
 * ## 为什么保留"原工具栏的高度"
 *
 * 上一轮把这里压成 8dp，结果是进度条被**整体往下推了约一个工具栏**，用户实测反馈
 * 「看起来像后期额外改过的组件，与原生 Mihon 风格不一致」。本轮据此回退：
 *
 *  - 这里重新**占住原工具栏那一块高度**（48dp = M3 `IconButton` 的标准触摸高度，
 *    正是原版四个按钮所在行的实际高度），并吃掉 `navigationBars` 内边距；
 *  - 于是上方 `ChapterNavigator`（进度条）**回到原版 Mihon 的垂直位置** ——
 *    既没有被推到底边贴边，也没有被抬高；
 *  - 这块区域**纯透明**：不画 `backgroundColor`、没有按钮、没有分隔线。
 *    所以进度条视觉上是一条"浮在正文之上"的控件，而不是压在一块灰板上。
 *
 * ## 明确**不**做的事
 *
 * - **不恢复**底部的阅读模式 / 阅读方向 / 裁边 / 设置四个按钮（用户要求保持删除）；
 * - **不**在这里画任何底色或占位图形（那会退回到"一条横贯屏幕的灰色空带"，已实测否定）；
 * - **不**改动进度条自身的尺寸、形状、交互与视觉（那是 `ChapterNavigator` 的事，本轮未动）。
 *
 * 高度取 48dp 的理由：原版 `ReaderBottomBar` 是一行 `IconButton`，M3 的 `IconButton`
 * 默认最小尺寸就是 48dp，因此这就是"原工具栏高度"的准确值，不是估算值。
 */
@Composable
fun ReaderBottomBar(
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .height(48.dp),
    )
}
