package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.AppControlDefaults
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 漫画页顶部的「本地 / 服务器」书架来源切换。
 *
 * ## 为什么放在这里（而不是继续留在底部导航栏）
 *
 * 用户要求：底栏固定为**漫画 / 仪表盘 / 小说**三项并均分宽度，移除原本的「服务器可见性」
 * 入口；服务器可见性开启后，改为在**漫画页顶部**提供两个分类切换按钮，关闭时不出现服务器入口。
 *
 * 因此本组件是"服务器可见性"在 UI 上的**唯一**入口体现：
 *  - [serverVisible] 为 false → 整条切换栏都不渲染（连"本地"按钮也不画）。
 *    只剩一个选项的切换栏没有意义，且用户明确要求关闭时"恢复正常的漫画页面展示"；
 *  - [serverVisible] 为 true → 两个按钮并列，选中态用 M3 原生 `SegmentedButton` 呈现。
 *
 * ## 复用与零重复
 *
 * - 用的是 Material3 原生 [SingleChoiceSegmentedButtonRow] + [SegmentedButton]
 *   （与「分类」页的漫画/小说切换同一套组件、同一套代码形态），**没有**自造切换控件；
 * - 组件本身**无状态**：只接收 `serverSelected` 与两个回调，不持有任何页面数据。
 *   是否显示服务器一侧由调用方决定，组件只负责发出"用户选了哪一侧"。
 *
 * ## 切换语义（本轮变更）
 *
 * 切换动作**不再**是 Voyager 的 Tab 切换。漫画页是一个单一页面框架，本组件只是把
 * "当前显示哪份书架数据"这个状态交给调用方（`ComicLibraryPage`）：页面顶部的工具栏、
 * 状态栏区域、背景、底部导航在切换时全部保持不动，只有书架主体的数据内容被替换 ——
 * 也就是说，这里只是同一个漫画页内的**数据源切换**，不是两个独立页面之间的导航。
 *
 * ## 视觉
 *
 * 左右内边距与同一屏的工具栏保持一致（`MaterialTheme.padding.small`），
 * 上下留 `extraSmall`，因此贴在工具栏下方时不会出现额外的大块留白。
 */
@Composable
fun MangaSourceSwitch(
    serverVisible: Boolean,
    serverSelected: Boolean,
    onSelectLocal: () -> Unit,
    onSelectServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 服务器可见性关闭：不渲染切换栏，也不留占位高度。
    if (!serverVisible) return

    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = MaterialTheme.padding.small,
                end = MaterialTheme.padding.small,
                top = MaterialTheme.padding.extraSmall,
                bottom = MaterialTheme.padding.extraSmall,
            ),
    ) {
        val options = listOf(
            // false = 本地漫画（左），true = 服务器漫画（右）。
            false to stringResource(MR.strings.label_manga_source_local),
            true to stringResource(MR.strings.label_manga_source_server),
        )
        options.forEachIndexed { index, (isServer, label) ->
            SegmentedButton(
                colors = AppControlDefaults.segmentedButtonColors(),
                selected = serverSelected == isServer,
                onClick = { if (isServer) onSelectServer() else onSelectLocal() },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                label = { Text(label) },
            )
        }
    }
}
