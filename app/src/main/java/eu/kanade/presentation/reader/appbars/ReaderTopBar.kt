package eu.kanade.presentation.reader.appbars

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 漫画阅读器顶部栏。
 *
 * ## 按钮整理（需求 3）
 *
 * 旧实现的右侧是一个**收藏/书签**图标（`Icons.Outlined.Bookmark`），点一下切换本章书签。
 * 用户要求「删除顶部导航栏右侧现有的按钮（看起来属于收藏类功能）」—— 即删除它。
 *
 * 书签功能本身**没有消失**：章节书签仍可从以下既有入口操作，因此这不是功能删除，
 * 只是移除了阅读界面上的一个常驻按钮：
 *  - 书架/详情页的章节列表长按与滑动动作（`LibraryPreferences.ChapterSwipeAction`）；
 *  - `MangaScreen` 的章节项菜单。
 *
 * ## 设置入口上移
 *
 * 旧实现的设置按钮在**右下角**（`ReaderBottomBar` 最右一个）。用户要求把它移到右上角，
 * 并删除底部那三个独立按钮（阅读模式 / 方向 / 裁边）。现在：
 *  - 右上角第一个（也是唯一一个）常驻按钮就是**设置**；
 *  - 阅读模式、阅读方向、裁边、双页、缩放等全部收进设置对话框的对应分页
 *    （`ReadingModePage` 已含阅读模式与方向，`PagerViewerSettings`/`WebtoonViewerSettings`
 *    已含裁边），因此没有任何功能失去入口；
 *  - 原有的溢出菜单（WebView / 浏览器 / 分享）保持不变，它们只对 HTTP 源出现。
 */
@Composable
fun ReaderTopBar(
    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    AppBar(
        modifier = modifier,
        backgroundColor = Color.Transparent,
        title = mangaTitle,
        subtitle = chapterTitle,
        navigateUp = navigateUp,
        actions = {
            AppBarActions(
                actions = buildList {
                    // 设置：唯一的常驻按钮，放在最右（视觉上与其他应用的"阅读设置"一致）。
                    add(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_settings),
                            icon = Icons.Outlined.Settings,
                            onClick = onOpenSettings,
                        ),
                    )
                    onOpenInWebView?.let {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_open_in_web_view),
                                onClick = it,
                            ),
                        )
                    }
                    onOpenInBrowser?.let {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_open_in_browser),
                                onClick = it,
                            ),
                        )
                    }
                    onShare?.let {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_share),
                                onClick = it,
                            ),
                        )
                    }
                },
            )
        },
    )
}
