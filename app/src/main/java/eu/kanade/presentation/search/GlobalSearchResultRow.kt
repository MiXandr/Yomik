package eu.kanade.presentation.search

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.novel.NovelCover
import eu.kanade.tachiyomi.ui.search.core.HighlightRange
import eu.kanade.tachiyomi.ui.search.core.SearchHit
import eu.kanade.tachiyomi.ui.search.core.SearchKind
import eu.kanade.tachiyomi.ui.search.core.SearchMatchType
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.novel.model.Novel
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Localised section title for a [SearchKind]. */
@Composable
fun searchSectionTitle(kind: SearchKind): String = when (kind) {
    SearchKind.NOVEL -> stringResource(MR.strings.label_novels)
    SearchKind.MANGA -> stringResource(MR.strings.label_local_manga)
    SearchKind.NOVEL_CHAPTER -> stringResource(MR.strings.global_search_section_novel_chapters)
    SearchKind.MANGA_CHAPTER -> stringResource(MR.strings.global_search_section_manga_chapters)
    SearchKind.SETTING -> stringResource(MR.strings.global_search_section_settings)
}

/**
 * One global-search result row.
 *
 * The title is always the text the match was evaluated against (file name, chapter name or
 * setting name) and the highlight ranges come from the matcher — the UI never guesses matches
 * with string replacement. Chapter rows show the owning file as a subtitle (never as the
 * highlighted title), settings rows show the screen/group breadcrumb and their icon.
 */
@Composable
fun GlobalSearchResultRow(
    hit: SearchHit,
    novel: Novel?,
    manga: Manga?,
    rootUri: String,
    settingIcon: ImageVector?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val doc = hit.doc
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchLeading(hit, novel, manga, rootUri, settingIcon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            HighlightedSearchText(
                text = doc.title,
                ranges = hit.highlights,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
            )
            val subtitle = subtitleFor(hit)
            val badge = badgeFor(hit.matchType)
            if (subtitle != null || badge != null) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (badge != null) {
                        if (subtitle != null) Spacer(Modifier.width(8.dp))
                        MatchBadge(badge)
                    }
                }
            }
            if (hit.keywordText != null) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(MR.strings.global_search_keyword_prefix),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    HighlightedSearchText(
                        text = hit.keywordText,
                        ranges = hit.keywordHighlights,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            if (hit.extraMatchCount > 0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(MR.strings.global_search_more_chapters, hit.extraMatchCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Accent-coloured, background-tinted highlight of the exact matcher ranges (no font changes). */
@Composable
fun HighlightedSearchText(
    text: String,
    ranges: List<HighlightRange>,
    style: TextStyle,
    maxLines: Int = 1,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val annotated = remember(text, ranges, accent) {
        buildAnnotatedString {
            append(text)
            if (ranges.isNotEmpty()) {
                // Colour + a low-alpha accent wash only: no font family/size/weight/line-height
                // change, so the text metrics and baseline stay exactly the same.
                val span = SpanStyle(color = accent, background = accent.copy(alpha = 0.16f))
                for (range in ranges) {
                    val start = range.start.coerceIn(0, text.length)
                    val end = range.end.coerceIn(start, text.length)
                    if (end > start) addStyle(span, start, end)
                }
            }
        }
    }
    Text(
        text = annotated,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun subtitleFor(hit: SearchHit): String? {
    val doc = hit.doc
    return when (doc.kind) {
        SearchKind.NOVEL, SearchKind.MANGA -> null
        SearchKind.NOVEL_CHAPTER, SearchKind.MANGA_CHAPTER -> {
            val parent = doc.parentTitle ?: return null
            val ordinal = doc.ordinal
            val total = doc.total
            when {
                ordinal != null && total != null && total > 0 ->
                    stringResource(MR.strings.global_search_chapter_subtitle, parent, ordinal, total)
                ordinal != null ->
                    stringResource(MR.strings.global_search_chapter_subtitle_short, parent, ordinal)
                else -> parent
            }
        }
        SearchKind.SETTING -> doc.breadcrumb
    }
}

@Composable
private fun badgeFor(type: SearchMatchType): String? = when (type) {
    SearchMatchType.FILE_PINYIN_FULL, SearchMatchType.CHAPTER_PINYIN_FULL ->
        stringResource(MR.strings.global_search_match_full_pinyin)
    SearchMatchType.FILE_PINYIN_INITIALS, SearchMatchType.CHAPTER_PINYIN_INITIALS ->
        stringResource(MR.strings.global_search_match_initials)
    SearchMatchType.FUZZY -> stringResource(MR.strings.global_search_match_fuzzy)
    SearchMatchType.SETTING_KEYWORD -> stringResource(MR.strings.global_search_match_keyword)
    else -> null
}

@Composable
private fun MatchBadge(text: String) {
    val accent = MaterialTheme.colorScheme.primary
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = accent,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.10f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun SearchLeading(
    hit: SearchHit,
    novel: Novel?,
    manga: Manga?,
    rootUri: String,
    settingIcon: ImageVector?,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier.size(width = 40.dp, height = 56.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (hit.doc.kind) {
            SearchKind.NOVEL, SearchKind.NOVEL_CHAPTER -> {
                if (novel != null) {
                    NovelCover(
                        novel = novel,
                        rootUri = rootUri,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(shape),
                    )
                } else {
                    CoverFallback()
                }
            }
            SearchKind.MANGA, SearchKind.MANGA_CHAPTER -> {
                if (manga != null) {
                    MangaCover.Book(
                        data = manga.asMangaCover(),
                        modifier = Modifier.fillMaxSize(),
                        contentDescription = manga.title,
                    )
                } else {
                    CoverFallback()
                }
            }
            SearchKind.SETTING -> {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = settingIcon ?: Icons.Outlined.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverFallback() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
