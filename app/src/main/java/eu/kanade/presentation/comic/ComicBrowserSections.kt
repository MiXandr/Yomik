package eu.kanade.presentation.comic

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import tachiyomi.presentation.core.components.material.padding as materialPadding

/**
 * 漫画浏览界面（本地/远程通用）的分区标题。
 * 用于 LibraryGrid / RemoteBrowse 等以「文件夹 / 单漫画」分栏的网格顶部。
 */
@Composable
fun ComicSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier.padding(
            horizontal = MaterialTheme.materialPadding.medium,
            vertical = MaterialTheme.materialPadding.small,
        ),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
}
