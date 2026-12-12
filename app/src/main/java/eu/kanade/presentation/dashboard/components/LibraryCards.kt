package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.dashboard.percentText
import eu.kanade.tachiyomi.ui.dashboard.ComicLibrarySummary
import eu.kanade.tachiyomi.ui.dashboard.NovelLibrarySummary
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/** 我的漫画书库：条目数 / 章节已读 / 章节总数 / 在读 / 已读完 / 缺失章节项。 */
@Composable
fun MyComicLibraryCard(
    summary: ComicLibrarySummary?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LibraryCardContainer(
        title = stringResource(MR.strings.dashboard_comic_library),
        icon = Icons.Outlined.CollectionsBookmark,
        onOpen = onOpen,
        modifier = modifier,
    ) {
        when {
            summary == null -> EmptyHint(stringResource(MR.strings.dashboard_empty_stats))
            summary.isEmpty -> EmptyHint(stringResource(MR.strings.comic_library_empty_message))
            else -> ComicLibraryBody(summary)
        }
    }
}

@Composable
private fun ComicLibraryBody(summary: ComicLibrarySummary) {
    Text(
        text = stringResource(MR.strings.dashboard_entries_count, summary.totalEntries),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(MaterialTheme.padding.small))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        MetricPair(
            first = summary.readChapters.toString(),
            firstLabel = stringResource(MR.strings.dashboard_chapters_read),
            second = summary.totalChapters.toString(),
            secondLabel = stringResource(MR.strings.dashboard_chapters_total),
            modifier = Modifier.weight(1f),
        )
        MetricPair(
            first = summary.inProgress.toString(),
            firstLabel = stringResource(MR.strings.dashboard_in_progress),
            second = summary.completed.toString(),
            secondLabel = stringResource(MR.strings.dashboard_completed),
            modifier = Modifier.weight(1f),
        )
    }
    Spacer(Modifier.height(MaterialTheme.padding.small))
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(
            progress = { summary.progressFraction },
            modifier = Modifier
                .weight(1f)
                .height(6.dp),
        )
        Text(
            text = percentText(summary.progressFraction),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = MaterialTheme.padding.small),
        )
    }
    if (summary.missingChapters > 0) {
        Text(
            text = stringResource(MR.strings.dashboard_missing_chapters, summary.missingChapters),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = MaterialTheme.padding.small),
        )
    }
}

/** 我的小说书库：条目数 / 章节总数 / 在读 / 已读完 / 收藏数 / 缺失章节项。 */
@Composable
fun MyNovelLibraryCard(
    summary: NovelLibrarySummary?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LibraryCardContainer(
        title = stringResource(MR.strings.dashboard_novel_library),
        icon = Icons.Outlined.AutoStories,
        onOpen = onOpen,
        modifier = modifier,
    ) {
        when {
            summary == null -> EmptyHint(stringResource(MR.strings.dashboard_empty_stats))
            summary.isEmpty -> EmptyHint(stringResource(MR.strings.novel_library_empty_message))
            else -> NovelLibraryBody(summary)
        }
    }
}

@Composable
private fun NovelLibraryBody(summary: NovelLibrarySummary) {
    Text(
        text = stringResource(MR.strings.dashboard_entries_count, summary.totalNovels),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
        text = stringResource(MR.strings.dashboard_chapters_count, summary.totalChapters),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(MaterialTheme.padding.small))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        MetricPair(
            first = summary.inProgress.toString(),
            firstLabel = stringResource(MR.strings.dashboard_in_progress),
            second = summary.completed.toString(),
            secondLabel = stringResource(MR.strings.dashboard_completed),
            modifier = Modifier.weight(1f),
        )
        MetricPair(
            first = summary.favorites.toString(),
            firstLabel = stringResource(MR.strings.novel_category_favorites),
            second = summary.missingChapters.toString(),
            secondLabel = stringResource(MR.strings.dashboard_missing_chapters, summary.missingChapters),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LibraryCardContainer(
    title: String,
    icon: ImageVector,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = MaterialTheme.padding.small),
                )
                TextButton(onClick = onOpen) {
                    Text(text = stringResource(MR.strings.dashboard_view_library))
                }
            }
            Spacer(Modifier.height(MaterialTheme.padding.small))
            content()
        }
    }
}

@Composable
private fun MetricPair(
    first: String,
    firstLabel: String,
    second: String,
    secondLabel: String,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier) {
        Metric(first = first, label = firstLabel)
        Spacer(Modifier.width(MaterialTheme.padding.medium))
        Metric(first = second, label = secondLabel)
    }
}

@Composable
private fun Metric(first: String, label: String) {
    Column {
        Text(
            text = first,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}
