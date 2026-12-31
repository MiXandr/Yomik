package eu.kanade.presentation.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** 可快速切换到的另一种内容类型（按钮图标/文案表示目标类型）。 */
enum class BookSwitchTarget {
    COMIC,
    NOVEL,
}

/**
 * 小说 / 漫画详情页共用的同名作品切换按钮。
 *
 * 固定为 48dp 图标按钮，放在两个详情页工具栏动作区的最右侧（最后一个动作），
 * 不使用会随语言、字号或内容变化的文字标签，因此两页切换后按钮处于同一个窗口坐标，
 * 可以原地连续点击来回切换。章节统计头不再承载切换入口。
 */
@Composable
fun BookSwitchButton(
    target: BookSwitchTarget,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isComic = target == BookSwitchTarget.COMIC
    IconButton(
        onClick = onClick,
        modifier = modifier.size(48.dp),
    ) {
        Icon(
            imageVector = if (isComic) {
                Icons.Filled.CollectionsBookmark
            } else {
                Icons.AutoMirrored.Filled.MenuBook
            },
            contentDescription = stringResource(
                if (isComic) MR.strings.chapter_switch_to_comic else MR.strings.chapter_switch_to_novel,
            ),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}
