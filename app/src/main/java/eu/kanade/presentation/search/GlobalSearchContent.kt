package eu.kanade.presentation.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.UpIcon
import eu.kanade.tachiyomi.ui.search.GlobalSearchUiState
import eu.kanade.tachiyomi.ui.search.core.SearchHit
import eu.kanade.tachiyomi.ui.search.core.SearchKind
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Content of the global smart search screen.
 *
 * Layout:
 *  - a pill search field with back / clear actions (focus requested on entry, keyboard hidden on
 *    scroll and on leaving the screen);
 *  - empty query -> compact history (or a one-line hint when there is no history) — never a
 *    listing of the whole library;
 *  - non-empty query -> results grouped into the five fixed sections, ordered within each section
 *    by the matcher's P0..P10 ranking, with a small indexing footer while the chapter layer is
 *    still being assembled.
 */
@Composable
fun GlobalSearchContent(
    state: GlobalSearchUiState,
    rootUri: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClearQuery: () -> Unit,
    onClearHistory: () -> Unit,
    onSelectHistory: (String) -> Unit,
    onOpenResult: (SearchHit) -> Unit,
    onLocateResult: (SearchHit) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val textFieldState = rememberTextFieldState(initialText = state.query)

    // Leaving the screen must not leave the IME open over the previous screen.
    DisposableEffect(Unit) {
        onDispose { keyboard?.hide() }
    }
    // Focus the field once on entry (the keyboard follows focus).
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
    // Every text change is forwarded to the ViewModel, which owns the debounce + cancellation.
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { onQueryChange(it) }
    }
    // Keep the field in sync when the query is changed programmatically (history tap / clear).
    LaunchedEffect(state.query) {
        if (textFieldState.text.toString() != state.query) {
            textFieldState.setTextAndPlaceCursorAtEnd(state.query)
        }
    }
    // New query -> back to the top of the result list.
    LaunchedEffect(state.query) {
        if (listState.firstVisibleItemIndex > 0) {
            listState.scrollToItem(0)
        }
    }
    // Scrolling dismisses the keyboard so more results fit on screen.
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) focusManager.clearFocus()
    }

    val dismissKeyboard = {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    Scaffold(
        topBar = { _ ->
            GlobalSearchTopBar(
                textFieldState = textFieldState,
                focusRequester = focusRequester,
                onBack = {
                    dismissKeyboard()
                    onBack()
                },
                onSubmit = {
                    onSubmit()
                    focusManager.clearFocus()
                },
                onClear = {
                    textFieldState.clearText()
                    onClearQuery()
                },
            )
        },
    ) { contentPadding ->
        Box(
            modifier = Modifier
                .padding(contentPadding)
                .fillMaxSize(),
        ) {
            when {
                state.query.isBlank() -> HistoryOrHint(
                    history = state.history,
                    onSelectHistory = { q ->
                        dismissKeyboard()
                        onSelectHistory(q)
                    },
                    onClearHistory = onClearHistory,
                )

                state.error -> SearchError(onRetry = onRetry)

                state.results.isNotEmpty() -> SearchResults(
                    state = state,
                    rootUri = rootUri,
                    listState = listState,
                    onOpenResult = { hit ->
                        dismissKeyboard()
                        onOpenResult(hit)
                    },
                    onLocateResult = onLocateResult,
                )

                state.searching || state.indexing -> SearchLoading(
                    text = if (state.searching) {
                        stringResource(MR.strings.global_search_searching)
                    } else {
                        stringResource(MR.strings.global_search_indexing)
                    },
                )

                else -> NoResults()
            }
        }
    }
}

@Composable
private fun GlobalSearchTopBar(
    textFieldState: TextFieldState,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                UpIcon()
            }
            Spacer(Modifier.width(4.dp))
            BasicTextField(
                state = textFieldState,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .focusRequester(focusRequester),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = {
                    onSubmit()
                    focusManager.clearFocus()
                },
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorator = { inner ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (textFieldState.text.isEmpty()) {
                                Text(
                                    text = stringResource(MR.strings.global_search_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                        if (textFieldState.text.isNotEmpty()) {
                            IconButton(onClick = onClear, modifier = Modifier.size(40.dp)) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(MR.strings.global_search_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            Spacer(Modifier.width(10.dp))
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SearchResults(
    state: GlobalSearchUiState,
    rootUri: String,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onOpenResult: (SearchHit) -> Unit,
    onLocateResult: (SearchHit) -> Unit,
) {
    // Results arrive already sorted by the matcher; grouping by kind keeps that order inside
    // each section and renders the five sections in their fixed order.
    val grouped = remember(state.results) { state.results.groupBy { it.doc.kind } }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        for (kind in SearchKind.entries) {
            val hits = grouped[kind] ?: continue
            if (hits.isEmpty()) continue
            item(key = "header:${kind.name}", contentType = "section_header") {
                SearchSectionHeader(kind = kind, count = hits.size)
            }
            items(
                count = hits.size,
                key = { index -> hits[index].doc.id },
                contentType = { index -> "result:${hits[index].doc.kind.name}" },
            ) { index ->
                val hit = hits[index]
                val fileId = hit.doc.parentId
                GlobalSearchResultRow(
                    hit = hit,
                    novel = fileId?.let { state.novels[it] },
                    manga = fileId?.let { state.mangas[it] },
                    rootUri = rootUri,
                    settingIcon = hit.doc.settingId?.let { state.settings[it]?.icon },
                    onClick = { onOpenResult(hit) },
                    onLongClick = { onLocateResult(hit) },
                )
            }
        }
        if (state.indexing) {
            item(key = "indexing_footer", contentType = "footer") {
                IndexingFooter()
            }
        }
    }
}

@Composable
private fun SearchSectionHeader(kind: SearchKind, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = searchSectionTitle(kind),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        )
    }
}

@Composable
private fun IndexingFooter() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(MR.strings.global_search_indexing),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HistoryOrHint(
    history: List<String>,
    onSelectHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    if (history.isEmpty()) {
        EmptyHint()
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(MR.strings.global_search_history),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClearHistory) {
                Text(
                    text = stringResource(MR.strings.global_search_clear_history),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            items(
                count = history.size,
                key = { index -> history[index] },
            ) { index ->
                val query = history[index]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectHistory(query) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = query,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            item(key = "history_hint") {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(MR.strings.global_search_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyHint() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(MR.strings.global_search_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(MR.strings.global_search_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SearchLoading(text: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            strokeWidth = 2.5.dp,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NoResults() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(MR.strings.no_results_found),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(MR.strings.global_search_no_results_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SearchError(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(MR.strings.global_search_error),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onRetry) {
            Text(text = stringResource(MR.strings.action_retry))
        }
    }
}
