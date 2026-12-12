package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.ui.dashboard.ComicLibrarySummary
import eu.kanade.tachiyomi.ui.dashboard.NovelLibrarySummary
import eu.kanade.tachiyomi.ui.dashboard.ScanPhase
import eu.kanade.tachiyomi.ui.dashboard.ScanStatus
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 书库状态：漫画扫描 / 小说扫描各自状态、上次扫描时间、异常/缺失项。
 *
 * 只读展示扫描器状态，**不会**触发扫描；唯一会真正扫描的是「重新扫描」按钮
 * （用户显式点击 → ViewModel.rescan()）。
 *
 * 上次扫描时间只显示本进程内**真实观测到**的完成时刻；未观测到显示「未知」，
 * 绝不编造时间（扫描器的 lastScanAt 是 private，不为此改动扫描器）。
 */
@Composable
fun LibraryStatusSection(
    comicScan: ScanStatus?,
    novelScan: ScanStatus?,
    comicSummary: ComicLibrarySummary?,
    novelSummary: NovelLibrarySummary?,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(MR.strings.dashboard_library_status),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRescan) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(MR.strings.dashboard_quick_scan),
                        modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
                    )
                }
            }

            ScanRow(
                label = stringResource(MR.strings.dashboard_comic_scan),
                icon = Icons.Outlined.CollectionsBookmark,
                status = comicScan,
                missingCount = comicSummary?.missingChapters ?: 0,
            )
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
            )
            ScanRow(
                label = stringResource(MR.strings.dashboard_novel_scan),
                icon = Icons.Outlined.AutoStories,
                status = novelScan,
                missingCount = novelSummary?.missingChapters ?: 0,
            )
        }
    }
}

@Composable
private fun ScanRow(
    label: String,
    icon: ImageVector,
    status: ScanStatus?,
    missingCount: Int,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = MaterialTheme.padding.small),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = phaseText(status?.phase),
                    style = MaterialTheme.typography.bodySmall,
                    color = phaseColor(status?.phase),
                    modifier = Modifier.padding(start = MaterialTheme.padding.small),
                )
            }
            Text(
                text = status?.lastScanAt?.let {
                    stringResource(MR.strings.dashboard_last_scan, relativeTimeSpanString(it))
                } ?: stringResource(MR.strings.dashboard_last_scan_unknown),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (missingCount > 0) {
                Text(
                    text = stringResource(MR.strings.dashboard_missing_chapters, missingCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                )
            }
        }
    }
}

@Composable
private fun phaseText(phase: ScanPhase?): String = when (phase) {
    ScanPhase.SCANNING -> stringResource(MR.strings.dashboard_scanning)
    ScanPhase.NO_ROOT -> stringResource(MR.strings.dashboard_scan_no_root)
    ScanPhase.NO_NOVEL_DIR -> stringResource(MR.strings.dashboard_scan_no_novel_dir)
    ScanPhase.ERROR -> stringResource(MR.strings.dashboard_scan_error)
    ScanPhase.IDLE, null -> stringResource(MR.strings.dashboard_scan_idle)
}

@Composable
private fun phaseColor(phase: ScanPhase?): Color = when (phase) {
    ScanPhase.ERROR, ScanPhase.NO_ROOT, ScanPhase.NO_NOVEL_DIR -> MaterialTheme.colorScheme.error
    ScanPhase.SCANNING -> MaterialTheme.colorScheme.primary
    ScanPhase.IDLE, null -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 快捷功能：漫画书库、小说书库、阅读历史、电脑漫画、扫描刷新。 */
@Composable
fun QuickActionsSection(
    onOpenLocalComics: () -> Unit,
    onOpenComputerComics: () -> Unit,
    onOpenNovels: () -> Unit,
    onOpenHistory: () -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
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
            Text(
                text = stringResource(MR.strings.dashboard_quick_actions),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = MaterialTheme.padding.small),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                QuickAction(
                    label = stringResource(MR.strings.dashboard_quick_local_manga),
                    icon = Icons.Outlined.CollectionsBookmark,
                    onClick = onOpenLocalComics,
                    modifier = Modifier.weight(1f),
                )
                QuickAction(
                    label = stringResource(MR.strings.dashboard_quick_computer_manga),
                    icon = Icons.Outlined.Computer,
                    onClick = onOpenComputerComics,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MaterialTheme.padding.small),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                QuickAction(
                    label = stringResource(MR.strings.dashboard_novels),
                    icon = Icons.Outlined.AutoStories,
                    onClick = onOpenNovels,
                    modifier = Modifier.weight(1f),
                )
                QuickAction(
                    label = stringResource(MR.strings.dashboard_quick_history),
                    icon = Icons.Outlined.History,
                    onClick = onOpenHistory,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 单个快捷入口（M3 原生 Surface + ripple）。 */
@Composable
private fun QuickAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = MaterialTheme.padding.small,
                vertical = MaterialTheme.padding.small,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
            )
        }
    }
}
