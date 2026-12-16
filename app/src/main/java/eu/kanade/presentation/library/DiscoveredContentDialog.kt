package eu.kanade.presentation.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import eu.kanade.tachiyomi.data.library.ScanDiscoveredItem
import eu.kanade.tachiyomi.data.library.ScanDiscoveryBatch
import eu.kanade.tachiyomi.data.library.ScanDiscoveryFailure
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * 「发现新内容」弹窗（第六阶段）。
 *
 * ## 为什么是独立文件 + 纯数据输入
 *
 * 漫画与小说共用同一个弹窗，因此这里不接收 `Manga`/`Novel`，只接收已经统一的
 * [ScanDiscoveryBatch]。两侧的差异只体现在每行的类型标签上。
 *
 * ## 关键约束（逐条对应需求 6.3）
 *
 * 1. **必须有最大高度**：列表区域用 `heightIn(max = ...)` 按屏幕实际高度计算，
 *    绝不随条目数无限增高（否则 100 个新增会把关闭按钮顶出屏幕）。
 * 2. **超过可视行数时列表内部独立滚动**：列表是 [LazyColumn]，滚动只发生在列表内部，
 *    标题与按钮固定不动。
 * 3. **行高固定**，`maxLines = 1` + `Ellipsis`，长文件名不会把行撑成两行
 *    （行高变化会让"可见约 20 行"这个计算失效，也会造成滚动跳动）。
 * 4. **失败项单独一段**，与成功新增明确区分（需求 6.4：不得混淆）。
 *
 * ## 为什么用 `BoxWithConstraints` 算可见行数
 *
 * 需求给的是"约 20 行"的参考值，但要"根据屏幕实际高度计算"。这里按
 * `maxHeight` 推算：弹窗最大占屏幕高度的 60%，向下取整到整行数，并夹在
 * [MIN_VISIBLE_ROWS]..[MAX_VISIBLE_ROWS] 之间 —— 小屏不会挤成 2 行，
 * 大屏也不会离谱地铺满整屏。
 */
@Composable
fun DiscoveredContentDialog(
    batch: ScanDiscoveryBatch,
    onDismiss: () -> Unit,
    onOpenItem: ((ScanDiscoveredItem) -> Unit)? = null,
) {
    // 行高（含上下内边距）。固定值，保证"可见行数"可计算、滚动不跳。
    // 取 36dp 是为了让常见手机上可见行数接近需求给的"约 20 行"参考值
    // （44dp 时实测只能露出 7~8 行，明显偏少）。
    val rowHeight = 36.dp
    val headerHeight = 128.dp
    val failureSectionReserve = if (batch.failures.isEmpty()) 0.dp else 92.dp

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            BoxWithConstraints {
                // 弹窗最大占屏幕高度的 82%：留出状态栏/导航栏安全区，
                // 同时把尽可能多的行放进可视区（需求 6.3：不要无限增高，
                // 也不要只露出几行就要求用户狂滚）。
                val maxDialogHeight = maxHeight * 0.82f
                val availableForList = (maxDialogHeight - headerHeight - failureSectionReserve)
                    .coerceAtLeast(rowHeight * 3)
                val visibleRows = (availableForList / rowHeight).toInt()
                    .coerceIn(MIN_VISIBLE_ROWS, MAX_VISIBLE_ROWS)
                val listMaxHeight = rowHeight * visibleRows

                val listState = rememberLazyListState()

                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
                        Text(
                            text = stringResource(MR.strings.discovered_content_title),
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text = buildCountLine(batch),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }

                    // 列表区域：固定最大高度 + 内部独立滚动（40/100 个都能正常浏览）。
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = rowHeight, max = listMaxHeight),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        items(
                            items = batch.items,
                            key = { item -> "${item.isComic}:${item.relativePath}" },
                            contentType = { item -> if (item.isComic) "comic" else "novel" },
                        ) { item ->
                            DiscoveredRow(
                                item = item,
                                onClick = onOpenItem?.let { open -> { open(item) } },
                            )
                        }
                    }

                    if (batch.failures.isNotEmpty()) {
                        FailureSection(batch.failures)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(MR.strings.action_close))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredRow(item: ScanDiscoveredItem, onClick: (() -> Unit)?) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 类型标签：让用户一眼区分漫画与小说（需求 6.4）。
            Text(
                text = stringResource(
                    if (item.isComic) {
                        MR.strings.discovered_content_type_comic
                    } else {
                        MR.strings.discovered_content_type_novel
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
                // 单行 + 省略：保证行高固定，滚动位置稳定。
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FailureSection(failures: List<ScanDiscoveryFailure>) {
    Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(MR.strings.discovered_content_failed, failures.size),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.error,
        )
        Text(
            text = failures.take(3).joinToString("\n") { "${it.name}：${it.reason}" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 标题下方的计数说明：明确区分漫画/小说，避免用户以为只有一类。 */
@Composable
private fun buildCountLine(batch: ScanDiscoveryBatch): String {
    val total = batch.items.size
    val parts = buildList {
        if (batch.comicCount > 0) {
            add(stringResource(MR.strings.discovered_content_count_comics, batch.comicCount))
        }
        if (batch.novelCount > 0) {
            add(stringResource(MR.strings.discovered_content_count_novels, batch.novelCount))
        }
    }
    return if (parts.isEmpty()) {
        stringResource(MR.strings.discovered_content_summary_all, total)
    } else {
        stringResource(
            MR.strings.discovered_content_summary_split,
            total,
            parts.joinToString(stringResource(MR.strings.discovered_content_separator)),
        )
    }
}

/** 至少显示几行（小屏也不能只露出 1~2 行）。 */
private const val MIN_VISIBLE_ROWS = 6

/**
 * 最多显示几行（超过就内部滚动）。
 *
 * 需求给的参考是"约 20 行"。这里取 20 作为上限：20 行 × 44dp = 880dp，
 * 已超过常见手机的竖屏可用高度，因此实际上由 60% 屏高约束先命中；
 * 平板/横屏时才会用到这个上界。
 */
private const val MAX_VISIBLE_ROWS = 20
