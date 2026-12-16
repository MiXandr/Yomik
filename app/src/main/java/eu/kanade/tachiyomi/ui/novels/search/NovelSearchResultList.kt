package eu.kanade.tachiyomi.ui.novels.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Side margin measured from the reference screenshot: very small (~2% of the width). */
private val RESULT_HORIZONTAL_PADDING = 12.dp

/** Compact item pitch: the reference has ~4 lines of air between 2-3 line items, no cards. */
private val RESULT_ITEM_VERTICAL_PADDING = 10.dp
private val RESULT_LINE_HEIGHT = 21.sp
private val RESULT_FONT_SIZE = 14.sp

/**
 * Scrollable list of search hits, closely following the reference screenshot.
 *
 * State is hoisted by the caller: this composable only renders [hits] and reports clicks, so a new
 * search snapshot never resets the scroll position, and a long list stays smooth ([LazyColumn]
 * with the stable [NovelSearchHit.key]).
 */
@Composable
fun NovelSearchResultList(
    hits: List<NovelSearchHit>,
    /** False when the search is limited to the current book (the book name is redundant there). */
    showNovelTitle: Boolean,
    onOpenHit: (NovelSearchHit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val highlighted = highlightColor()
    val metadata = metadataColor()
    val body = MaterialTheme.colorScheme.onBackground
    val divider = body.copy(alpha = 0.10f)
    val listState = rememberLazyListState()
    // Defence in depth: a duplicate key throws `Key "..." was already used` inside LazyColumn's
    // subcomposition and kills the process (real crash: Redmi K60, scrolled search results).
    // `NovelSearchHit.key` is now collision-free by construction, but the list must never be able
    // to take the app down even if a future change reintroduces a collision.
    val keys = remember(hits) { distinctKeys(hits) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        itemsIndexed(
            items = hits,
            key = { index, _ -> keys[index] },
            contentType = { _, _ -> "novel_search_result" },
        ) { index, hit ->
            NovelSearchResultItem(
                ordinal = index + 1,
                hit = hit,
                showNovelTitle = showNovelTitle,
                bodyColor = body,
                highlightColor = highlighted,
                metadataColor = metadata,
                onClick = { onOpenHit(hit) },
            )
            HorizontalDivider(thickness = 0.5.dp, color = divider)
        }
    }
}

/**
 * Keys for [NovelSearchResultList], guaranteed unique.
 *
 * Uses [NovelSearchHit.key] (globally unique by construction) and only disambiguates if that
 * invariant is ever violated, so the common path allocates nothing extra beyond the list itself.
 */
private fun distinctKeys(hits: List<NovelSearchHit>): List<String> {
    if (hits.size < 2) return hits.map { it.key }
    val seen = HashSet<String>(hits.size)
    var duplicated = false
    for (hit in hits) {
        if (!seen.add(hit.key)) {
            duplicated = true
            break
        }
    }
    if (!duplicated) return hits.map { it.key }
    val out = ArrayList<String>(hits.size)
    val used = HashSet<String>(hits.size)
    for ((index, hit) in hits.withIndex()) {
        var candidate = hit.key
        var suffix = 1
        while (!used.add(candidate)) {
            candidate = "${hit.key}#${suffix++}"
        }
        out += candidate
    }
    return out
}

/**
 * One result row, laid out like the reference: `1.` prefix, snippet with the keyword in red, then
 * the reading position in blue-grey **inline at the end of the snippet flow** (`(53.4% 书名)`), so
 * it wraps with the text instead of taking its own row.
 */
@Composable
private fun NovelSearchResultItem(
    ordinal: Int,
    hit: NovelSearchHit,
    showNovelTitle: Boolean,
    bodyColor: Color,
    highlightColor: Color,
    metadataColor: Color,
    onClick: () -> Unit,
) {
    // Progress always uses the shared model's one-decimal format; the i18n string only adds `%`.
    val percentText = stringResource(
        MR.strings.novel_progress_percent,
        NovelProgress.formatPercent(hit.overallProgress * 100.0),
    )
    // Building the annotated text is the only non-trivial work per row; remembering it by value
    // keeps re-scroll/re-measure passes allocation-free.
    val text = remember(hit, ordinal, showNovelTitle, percentText, bodyColor, highlightColor, metadataColor) {
        buildResultText(
            ordinal = ordinal,
            hit = hit,
            showNovelTitle = showNovelTitle,
            percentText = percentText,
            bodyColor = bodyColor,
            highlightColor = highlightColor,
            metadataColor = metadataColor,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                start = RESULT_HORIZONTAL_PADDING,
                end = RESULT_HORIZONTAL_PADDING,
                top = RESULT_ITEM_VERTICAL_PADDING,
                bottom = RESULT_ITEM_VERTICAL_PADDING,
            ),
    ) {
        Text(
            text = text,
            color = bodyColor,
            fontSize = RESULT_FONT_SIZE,
            lineHeight = RESULT_LINE_HEIGHT,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun buildResultText(
    ordinal: Int,
    hit: NovelSearchHit,
    showNovelTitle: Boolean,
    percentText: String,
    bodyColor: Color,
    highlightColor: Color,
    metadataColor: Color,
): AnnotatedString {
    val snippet = hit.snippet
    val start = hit.highlightStart.coerceIn(0, snippet.length)
    val end = hit.highlightEnd.coerceIn(start, snippet.length)
    return buildAnnotatedString {
        withStyle(SpanStyle(color = bodyColor)) {
            append("$ordinal. ")
            append(snippet, 0, start)
        }
        withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.Medium)) {
            append(snippet, start, end)
        }
        withStyle(SpanStyle(color = bodyColor)) {
            append(snippet, end, snippet.length)
            append(' ')
        }
        withStyle(SpanStyle(color = metadataColor)) {
            append('(')
            append(percentText)
            if (showNovelTitle && hit.novelTitle.isNotBlank()) {
                append(' ')
                append(hit.novelTitle)
            }
            append(')')
        }
    }
}

/** Saturated red for the matched keyword: the reference highlight reads as a strong red on black. */
@Composable
fun highlightColor(): Color = if (isDarkScheme()) Color(0xFFE5484D) else Color(0xFFC22C33)

/** Metadata uses the theme's neutral secondary ink in dark mode; the light treatment is unchanged. */
@Composable
fun metadataColor(): Color = if (isDarkScheme()) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF44688C)

@Composable
fun isDarkScheme(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f
