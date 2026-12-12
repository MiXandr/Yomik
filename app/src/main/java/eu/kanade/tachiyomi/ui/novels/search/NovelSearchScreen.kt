package eu.kanade.tachiyomi.ui.novels.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.presentation.util.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Full-text search over the novel library (Phase 4 + 5 of the novel reader round).
 *
 * @param novelId `null` = the screen was opened from the library, so the initial scope is the whole
 *   library and the scope toggle is hidden; non-null = opened from the reader, so it starts on the
 *   current book and the toggle is available.
 * @param novelTitle the current book's title (shown in the app bar / result metadata).
 * @param onOpenHit called with the clicked hit. **The screen never navigates**: the caller wires
 *   the jump (chapter + paragraph landing) itself.
 * @param onBack called by the top-bar back button.
 */
class NovelSearchScreen(
    private val novelId: Long?,
    private val novelTitle: String?,
    private val onOpenHit: (NovelSearchHit) -> Unit,
    private val onBack: () -> Unit,
) : Screen() {

    @Composable
    override fun Content() {
        val viewModel = viewModel<NovelSearchViewModel>(
            factory = NovelSearchViewModel.Factory,
            extras = CreationExtras {
                set(NovelSearchViewModel.NOVEL_ID_KEY, novelId)
            },
        )
        val state by viewModel.state.collectAsStateWithLifecycle()
        val query by viewModel.query.collectAsStateWithLifecycle()

        NovelSearchContent(
            title = novelTitle,
            query = query,
            state = state,
            scopeToggleAvailable = novelId != null,
            onQueryChange = viewModel::setQuery,
            onSubmit = viewModel::submit,
            onClear = viewModel::clear,
            onScopeChange = viewModel::setScope,
            onOpenHit = onOpenHit,
            onBack = onBack,
        )
    }
}

/** Immutable snapshot rendered by [NovelSearchContent]; every UI state is derivable from it. */
data class NovelSearchUiState(
    val scope: NovelSearchScope = NovelSearchScope.CURRENT,
    val hits: List<NovelSearchHit> = emptyList(),
    val running: Boolean = false,
    val capped: Boolean = false,
    val submittedQuery: String = "",
    val error: String? = null,
    val scannedNovels: Int = 0,
    val totalNovels: Int = 0,
) {
    /** No results yet, but a query is running. */
    val showLoading: Boolean get() = running && hits.isEmpty()

    /** A query ran to completion and found nothing. */
    val showNoResults: Boolean get() = !running && error == null && hits.isEmpty() && submittedQuery.isNotBlank()

    /** Nothing has been searched yet (the reference "type a keyword" state). */
    val showIdle: Boolean get() = !running && error == null && hits.isEmpty() && submittedQuery.isBlank()
}

/** Search scope: the book the reader is showing, or the whole novel library. */
enum class NovelSearchScope { CURRENT, LIBRARY }

/**
 * Holds the query, the scope and the result snapshot.
 *
 * The screen survives rotation because everything lives here: the ViewModel re-collects nothing
 * (results are a plain [StateFlow] value) and keeps the query as submitted text.
 */
class NovelSearchViewModel(
    private val initialNovelId: Long?,
    private val engine: NovelSearchEngine = NovelSearchEngine(),
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _state = MutableStateFlow(
        NovelSearchUiState(
            // Opened from the reader -> search the current book first; from the library -> all books.
            scope = if (initialNovelId != null) NovelSearchScope.CURRENT else NovelSearchScope.LIBRARY,
        ),
    )
    val state: StateFlow<NovelSearchUiState> = _state.asStateFlow()

    /** The newest search job; a new query cancels it so a stale scan never overwrites fresh hits. */
    private var searchJob: kotlinx.coroutines.Job? = null

    fun setQuery(value: String) {
        _query.value = value
        if (value.isBlank()) {
            // Clearing the field empties the results without re-running a search.
            cancelSearch()
            _state.value = _state.value.copy(
                hits = emptyList(),
                running = false,
                capped = false,
                submittedQuery = "",
                error = null,
            )
        }
    }

    fun setScope(scope: NovelSearchScope) {
        if (initialNovelId == null) return // library-only opening has no toggle
        if (_state.value.scope == scope) return
        _state.value = _state.value.copy(scope = scope)
        // Re-run immediately so switching the scope always shows that scope's results.
        if (_query.value.isNotBlank()) submit()
    }

    fun submit() {
        val q = _query.value.trim()
        if (q.isEmpty()) {
            cancelSearch()
            _state.value = _state.value.copy(
                hits = emptyList(),
                running = false,
                submittedQuery = "",
                error = null,
                capped = false,
            )
            return
        }
        val scopeNovelId = if (_state.value.scope == NovelSearchScope.CURRENT) initialNovelId else null
        cancelSearch()
        _state.value = _state.value.copy(
            hits = emptyList(),
            running = true,
            capped = false,
            submittedQuery = q,
            error = null,
            scannedNovels = 0,
            totalNovels = 0,
        )
        searchJob = viewModelScope.launch {
            engine.search(q, scopeNovelId)
                .catch { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _state.value = _state.value.copy(
                        running = false,
                        error = e.message ?: e.javaClass.simpleName,
                    )
                }
                // The engine's last emission always has `running = false`, so a completed search
                // settles without a separate completion hook. A cancelled search is replaced by the
                // newer one's state and must not touch it.
                .collect { progress ->
                    _state.value = _state.value.copy(
                        hits = progress.hits,
                        running = progress.running,
                        capped = progress.capped,
                        scannedNovels = progress.scannedNovels,
                        totalNovels = progress.totalNovels,
                        error = null,
                    )
                }
        }
    }

    fun clear() {
        cancelSearch()
        _query.value = ""
        _state.value = _state.value.copy(
            hits = emptyList(),
            running = false,
            capped = false,
            submittedQuery = "",
            error = null,
        )
    }

    private fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
    }

    override fun onCleared() {
        cancelSearch()
        super.onCleared()
    }

    companion object {
        val NOVEL_ID_KEY = CreationExtras.Key<Long?>()

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                NovelSearchViewModel(get(NOVEL_ID_KEY))
            }
        }
    }
}

@Composable
private fun NovelSearchContent(
    title: String?,
    query: String,
    state: NovelSearchUiState,
    scopeToggleAvailable: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onScopeChange: (NovelSearchScope) -> Unit,
    onOpenHit: (NovelSearchHit) -> Unit,
    onBack: () -> Unit,
) {
    val onBackground = MaterialTheme.colorScheme.onBackground
    val searchLabel = stringResource(MR.strings.novel_search)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NovelSearchTopBar(
                title = if (state.hits.isNotEmpty()) {
                    stringResource(MR.strings.novel_search_result_count, state.hits.size)
                } else {
                    searchLabel
                },
                subtitle = title?.takeIf { state.scope == NovelSearchScope.CURRENT },
                onBack = onBack,
            )

            if (scopeToggleAvailable) {
                NovelSearchScopeToggle(
                    scope = state.scope,
                    onScopeChange = onScopeChange,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }

            if (state.capped) {
                Text(
                    text = stringResource(MR.strings.novel_search_capped, state.hits.size),
                    color = metadataColor(),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                when {
                    state.error != null -> NovelSearchStatus(
                        text = stringResource(MR.strings.novel_search_failed),
                        detail = state.error,
                        onBackground = onBackground,
                    )
                    state.showLoading -> NovelSearchStatus(
                        text = stringResource(MR.strings.novel_search_loading),
                        detail = null,
                        onBackground = onBackground,
                        loading = true,
                    )
                    state.showNoResults -> NovelSearchStatus(
                        text = stringResource(MR.strings.novel_search_no_results),
                        detail = null,
                        onBackground = onBackground,
                    )
                    state.showIdle -> NovelSearchStatus(
                        text = stringResource(MR.strings.novel_search_query_empty),
                        detail = null,
                        onBackground = onBackground,
                    )
                    else -> NovelSearchResultList(
                        hits = state.hits,
                        // In library scope every hit belongs to some book, so the title is needed to
                        // tell them apart; in current-book scope it is redundant.
                        showNovelTitle = state.scope == NovelSearchScope.LIBRARY,
                        onOpenHit = onOpenHit,
                    )
                }
            }

            NovelSearchDividerLike(lineColor = onBackground.copy(alpha = 0.10f))
            NovelSearchInputBar(
                query = query,
                onQueryChange = onQueryChange,
                onSubmit = onSubmit,
                onClear = onClear,
                label = stringResource(MR.strings.novel_search_hint),
                onBackground = onBackground,
            )
        }
    }
}

@Composable
private fun NovelSearchTopBar(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(MR.strings.action_back),
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = metadataColor(),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Symmetric spacer keeps the title optically centred like the reference top bar.
        Box(modifier = Modifier.size(48.dp))
    }
}

@Composable
private fun NovelSearchScopeToggle(
    scope: NovelSearchScope,
    onScopeChange: (NovelSearchScope) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = scope == NovelSearchScope.CURRENT,
            onClick = { onScopeChange(NovelSearchScope.CURRENT) },
            label = { Text(stringResource(MR.strings.novel_search_scope_current), fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
                labelColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                selectedLabelColor = MaterialTheme.colorScheme.onBackground,
            ),
        )
        FilterChip(
            selected = scope == NovelSearchScope.LIBRARY,
            onClick = { onScopeChange(NovelSearchScope.LIBRARY) },
            label = { Text(stringResource(MR.strings.novel_search_scope_library), fontSize = 12.sp) },
            colors = FilterChipDefaults.filterChipColors(
                labelColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                selectedLabelColor = MaterialTheme.colorScheme.onBackground,
            ),
        )
    }
}

@Composable
private fun NovelSearchStatus(
    text: String,
    detail: String?,
    onBackground: Color,
    loading: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text = text,
            color = onBackground.copy(alpha = 0.8f),
            fontSize = 14.sp,
            modifier = Modifier.padding(top = if (loading) 12.dp else 0.dp),
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                color = onBackground.copy(alpha = 0.55f),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** Thin rule above the search field (the reference separates it from the list with a hairline). */
@Composable
private fun NovelSearchDividerLike(lineColor: Color) {
    HorizontalDivider(thickness = 0.5.dp, color = lineColor)
}

/**
 * Bottom search field: magnifier on the left, the query in the middle, a clear button on the right.
 * IME search submits; the field auto-focuses on first composition like the reference.
 */
@Composable
private fun NovelSearchInputBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    label: String,
    onBackground: Color,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!focusedOnce) {
            focusedOnce = true
            runCatching { focusRequester.requestFocus() }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = onBackground.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
        ) {
            if (query.isEmpty()) {
                Text(
                    text = label,
                    color = onBackground.copy(alpha = 0.45f),
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                singleLine = true,
                textStyle = TextStyle(
                    color = onBackground,
                    fontSize = 15.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        onSubmit()
                        keyboard?.hide()
                    },
                ),
            )
        }
        IconButton(
            onClick = {
                onClear()
                keyboard?.hide()
            },
            enabled = query.isNotEmpty(),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                // The button is only enabled while there is text, so its meaning is unambiguous;
                // the shared string set has no dedicated "clear" key.
                contentDescription = null,
                tint = onBackground.copy(alpha = if (query.isNotEmpty()) 0.7f else 0.25f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
