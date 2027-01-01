package eu.kanade.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Data passed to the shared novel/comic detail header. Layout, cover dimensions, typography,
 * spacing and the progress bar live in [BookDetailHeader] so the two detail screens cannot
 * drift apart again.
 */
@Immutable
data class BookDetailHeaderModel(
    val title: String,
    val author: String?,
    /** Short factual lines (format, file size, chapter count, source, ...). */
    val metadata: List<String>,
    /** Optional error line (for example a corrupted local file). */
    val error: String? = null,
    /** Real reading progress in 0..1. Never a display placeholder. */
    val progress: Double,
    val currentChapter: String? = null,
)

/**
 * Shared top bar for novel and comic details: back button + the same 48dp action slots.
 * Extra actions (for example the comic chapter list/grid switch) are supplied by the caller.
 */
@Composable
fun BookDetailTopBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {},
        modifier = modifier,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(MR.strings.action_back),
                )
            }
        },
        actions = actions,
        scrollBehavior = scrollBehavior,
    )
}

/**
 * Shared detail header: 112dp × 2:3 cover, title/author/metadata column, reading progress bar
 * and current chapter. Both screens pass their own content through [model] and [cover].
 */
@Composable
fun BookDetailHeader(
    model: BookDetailHeaderModel,
    cover: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(112.dp)
                    .aspectRatio(2f / 3f)
                    .clip(MaterialTheme.shapes.extraSmall),
                contentAlignment = Alignment.Center,
            ) {
                cover()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = model.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                model.author?.takeIf { it.isNotBlank() }?.let { author ->
                    Text(
                        text = author,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                model.metadata.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                model.error?.takeIf { it.isNotBlank() }?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        ReadingProgressBar(
            progress = model.progress,
            modifier = Modifier.padding(top = 12.dp),
        )

        // Once everything is finished there is no current reading position to advertise.
        model.currentChapter?.takeIf { it.isNotBlank() && model.progress < 1.0 }?.let { chapter ->
            Text(
                text = stringResource(MR.strings.novel_current_chapter, chapter),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * The one progress bar used by both detail pages. The stop indicator is intentionally omitted:
 * a dot fixed at the far end looked like a filled endpoint even when the value was 0%.
 */
@Composable
fun ReadingProgressBar(
    progress: Double,
    modifier: Modifier = Modifier,
) {
    val fraction = if (progress.isFinite()) progress.coerceIn(0.0, 1.0).toFloat() else 0f
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            drawStopIndicator = {},
        )
        Text(
            text = stringResource(
                MR.strings.novel_reading_progress,
                NovelProgress.formatPercent(fraction * 100.0),
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/**
 * The single "Start reading" / "Continue reading" action for both detail pages. Using one
 * extended FAB keeps its height, shape, colours and placement identical.
 */
@Composable
fun BookDetailReadingButton(
    hasProgress: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
        text = {
            Text(
                stringResource(
                    if (hasProgress) {
                        MR.strings.novel_continue_reading
                    } else {
                        MR.strings.novel_start_reading
                    },
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
}
