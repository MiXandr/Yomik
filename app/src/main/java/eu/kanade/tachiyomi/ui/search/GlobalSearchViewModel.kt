package eu.kanade.tachiyomi.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.presentation.more.settings.screen.SettingsSearchEntry
import eu.kanade.tachiyomi.ui.search.core.PreparedDoc
import eu.kanade.tachiyomi.ui.search.core.PreparedText
import eu.kanade.tachiyomi.ui.search.core.SearchDoc
import eu.kanade.tachiyomi.ui.search.core.SearchHit
import eu.kanade.tachiyomi.ui.search.core.SearchIndex
import eu.kanade.tachiyomi.ui.search.core.SearchKind
import eu.kanade.tachiyomi.ui.search.core.SearchMatcher
import eu.kanade.tachiyomi.ui.search.core.SearchText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * State of the global smart search screen.
 *
 * The query is kept exactly as typed (for the text field); matching always uses a normalised
 * copy. [results] is the complete ranked snapshot for the current query.
 */
data class GlobalSearchUiState(
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    /** A debounced query evaluation is pending or running. */
    val searching: Boolean = false,
    /** The chapter-name layer is still being assembled (file/settings results are already live). */
    val indexing: Boolean = false,
    /** At least one non-blank query was evaluated. */
    val searched: Boolean = false,
    val error: Boolean = false,
    val history: List<String> = emptyList(),
    /** Cover data for result rows: novels by id. */
    val novels: Map<Long, Novel> = emptyMap(),
    /** Cover data for result rows: local comics by id. */
    val mangas: Map<Long, Manga> = emptyMap(),
    /** Settings routes by [SearchHit.doc.settingId]. */
    val settings: Map<String, SettingsSearchEntry> = emptyMap(),
)

/**
 * Owns the search index snapshot, the debounced query pipeline and the history.
 *
 * Concurrency contract:
 *  - every user query change bumps [searchEpoch] and cancels the previous debounce job; a result
 *    is only written when its epoch is still current, so a slow old query can never overwrite a
 *    newer one (and cancelling is not relied upon for correctness);
 *  - the index is assembled on IO in two layers; the chapter layer is assembled once per data
 *    version and reused for every subsequent keystroke;
 *  - a rebuild (library data changed while the screen is open) re-evaluates the current query,
 *    but only if the query is unchanged when the new results are ready.
 */
class GlobalSearchViewModel(
    private val indexer: GlobalSearchIndexer = Injekt.get(),
    private val preferences: GlobalSearchPreferences = Injekt.get(),
    private val novelRepository: NovelRepository = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
) : ViewModel() {

    private val _state = MutableStateFlow(GlobalSearchUiState(history = preferences.history()))
    val state: StateFlow<GlobalSearchUiState> = _state.asStateFlow()

    private var currentIndex: SearchIndex? = null
    private var chaptersReady: Boolean = false
    private var fileSignature: String? = null
    private var settingsDocs: List<PreparedDoc> = emptyList()
    private var settingsEntries: Map<String, SettingsSearchEntry> = emptyMap()

    private var searchJob: Job? = null
    private var indexJob: Job? = null
    private var searchEpoch: Long = 0L

    init {
        rebuildIndex()
        observeLibraryChanges()
    }

    // --- query pipeline ----------------------------------------------------------------------

    fun onQueryChanged(raw: String) {
        if (raw == _state.value.query) return
        searchEpoch++
        searchJob?.cancel()
        if (raw.isBlank()) {
            _state.update { it.copy(query = raw, results = emptyList(), searching = false, searched = false) }
            return
        }
        _state.update { it.copy(query = raw, searching = true, searched = true) }
        val epoch = searchEpoch
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            val index = currentIndex ?: return@launch
            val hits = withContext(Dispatchers.Default) { SearchMatcher.search(index, raw) }
            if (epoch != searchEpoch) return@launch
            _state.update { it.copy(results = hits, searching = false) }
        }
    }

    /** IME search action: evaluate immediately and record the query if it produced results. */
    fun submitSearch() {
        val raw = _state.value.query
        if (SearchText.normalizeQuery(raw).isEmpty()) return
        searchEpoch++
        searchJob?.cancel()
        _state.update { it.copy(searching = true, searched = true) }
        val epoch = searchEpoch
        searchJob = viewModelScope.launch {
            val index = currentIndex ?: return@launch
            val hits = withContext(Dispatchers.Default) { SearchMatcher.search(index, raw) }
            if (epoch != searchEpoch) return@launch
            _state.update { it.copy(results = hits, searching = false) }
            recordHistoryIfVisible(raw, hits)
        }
    }

    /** Tapping a history entry: fill the query and evaluate it immediately. */
    fun selectHistory(query: String) {
        if (SearchText.normalizeQuery(query).isEmpty()) return
        searchEpoch++
        searchJob?.cancel()
        _state.update { it.copy(query = query, searching = true, searched = true) }
        val epoch = searchEpoch
        searchJob = viewModelScope.launch {
            val index = currentIndex ?: return@launch
            val hits = withContext(Dispatchers.Default) { SearchMatcher.search(index, query) }
            if (epoch != searchEpoch) return@launch
            _state.update { it.copy(results = hits, searching = false) }
            recordHistoryIfVisible(query, hits)
        }
    }

    /** Clearing is immediate: no debounce, no pending result may arrive afterwards. */
    fun clearQuery() {
        searchEpoch++
        searchJob?.cancel()
        _state.update { it.copy(query = "", results = emptyList(), searching = false, searched = false) }
    }

    fun clearHistory() {
        preferences.clear()
        _state.update { it.copy(history = emptyList()) }
    }

    /** A result was opened: that query was demonstrably useful, so keep it in the history. */
    fun onResultOpened() {
        val s = _state.value
        recordHistoryIfVisible(s.query, s.results)
    }

    private fun recordHistoryIfVisible(raw: String, hits: List<SearchHit>) {
        // Never record a query that produced no visible result: such a query may have been an
        // attempt to probe hidden-space content and must not end up in a plain preference.
        if (hits.isEmpty()) return
        val q = SearchText.normalizeQuery(raw)
        if (q.isEmpty()) return
        preferences.add(q)
        _state.update { it.copy(history = preferences.history()) }
    }

    // --- settings (Compose-derived) ----------------------------------------------------------

    /**
     * Receives the settings index built from the live Preference definitions. Called from the
     * screen whenever the localised settings titles change. The pinyin preparation runs off the
     * main thread; the current results are refreshed afterwards.
     */
    fun setSettingsEntries(entries: List<SettingsSearchEntry>) {
        val newMap = entries.associateBy { it.id }
        if (sameSettings(settingsEntries, newMap)) return
        settingsEntries = newMap
        viewModelScope.launch {
            val docs = withContext(Dispatchers.Default) { buildSettingsDocs(entries) }
            settingsDocs = docs
            currentIndex = currentIndex?.copy(settings = docs)
            _state.update { it.copy(settings = settingsEntries) }
            refreshResultsForCurrentQuery()
        }
    }

    private fun sameSettings(
        old: Map<String, SettingsSearchEntry>,
        new: Map<String, SettingsSearchEntry>,
    ): Boolean {
        if (old.size != new.size || old.keys != new.keys) return false
        for ((id, entry) in new) {
            val prev = old[id] ?: return false
            if (prev.title != entry.title ||
                prev.screenTitle != entry.screenTitle ||
                prev.groupTitle != entry.groupTitle ||
                prev.subtitle != entry.subtitle ||
                prev.aliases != entry.aliases ||
                prev.highlightKey != entry.highlightKey
            ) {
                return false
            }
        }
        return true
    }

    private fun buildSettingsDocs(entries: List<SettingsSearchEntry>): List<PreparedDoc> = entries.map { e ->
        val keywords = buildList {
            addAll(e.aliases)
            if (e.screenTitle.isNotBlank()) add(e.screenTitle)
            if (!e.groupTitle.isNullOrBlank()) add(e.groupTitle)
            if (!e.subtitle.isNullOrBlank()) add(e.subtitle)
        }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != e.title }
            .distinct()
        PreparedDoc(
            doc = SearchDoc(
                kind = SearchKind.SETTING,
                id = e.id,
                title = e.title,
                keywords = keywords,
                subtitle = e.subtitle,
                breadcrumb = buildString {
                    append(e.screenTitle)
                    if (!e.groupTitle.isNullOrBlank()) append(" › ").append(e.groupTitle)
                },
                settingId = e.id,
            ),
            title = PreparedText(e.title),
            keywords = keywords.map { PreparedText(it) },
        )
    }

    // --- index lifecycle ---------------------------------------------------------------------

    fun retry() {
        rebuildIndex()
    }

    private fun rebuildIndex() {
        indexJob?.cancel()
        indexJob = viewModelScope.launch {
            _state.update { it.copy(indexing = true, error = false) }
            try {
                // Fast layer: file names + settings. Results for the current query are refreshed
                // before the (potentially slower) chapter layer is assembled.
                val layer = indexer.loadFileLayer(settingsDocs)
                fileSignature = layer.signature
                // The settings docs are produced by the Compose side and may have landed while
                // the file layer was being read: always apply the latest list.
                currentIndex = layer.index.copy(settings = settingsDocs)
                chaptersReady = false
                _state.update {
                    it.copy(
                        novels = layer.novels.associateBy { n -> n.id },
                        mangas = layer.mangas.associateBy { m -> m.id },
                        error = false,
                    )
                }
                refreshResultsForCurrentQuery()

                val chapters = indexer.loadChapterLayer(layer)
                currentIndex = layer.index.copy(
                    novelChapters = chapters.novelChapters,
                    mangaChapters = chapters.mangaChapters,
                    settings = settingsDocs,
                )
                chaptersReady = true
                _state.update { it.copy(indexing = false) }
                refreshResultsForCurrentQuery()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "GlobalSearch: index build failed" }
                currentIndex = null
                chaptersReady = false
                _state.update {
                    it.copy(indexing = false, searching = false, error = true, results = emptyList())
                }
            }
        }
    }

    private suspend fun refreshResultsForCurrentQuery() {
        val query = _state.value.query
        if (query.isBlank()) return
        val index = currentIndex ?: return
        val hits = withContext(Dispatchers.Default) { SearchMatcher.search(index, query) }
        // Only apply if the user has not changed the query in the meantime.
        if (_state.value.query == query) {
            _state.update { it.copy(results = hits, searching = false, searched = true) }
        }
    }

    /**
     * Keeps the snapshot in sync with the shelf while the screen is open. The signature covers
     * visible novels (title, chapter count) and local comics (title, chapter count); a change
     * schedules one debounced rebuild. Hidden-space membership changes alter the visible set,
     * so they trigger a rebuild as well (the hidden items themselves never enter the index).
     */
    private fun observeLibraryChanges() {
        viewModelScope.launch {
            combine(
                novelRepository.getShelfNovelsAsFlow(),
                getLibraryManga.subscribe(),
            ) { novels, library ->
                buildString {
                    for (n in novels) {
                        if (n.hidden || !n.onShelf) continue
                        append(n.id).append(':').append(n.title).append(':').append(n.chapterCount).append(';')
                    }
                    append('|')
                    for (lm in library) {
                        val m = lm.manga
                        if (m.hidden || !m.isLocal()) continue
                        append(m.id).append(':').append(m.title).append(':').append(lm.totalChapters).append(';')
                    }
                }
            }
                .distinctUntilChanged()
                // The first emission is the state the initial build is already reading from the
                // database; reacting to it could cancel a slow first build over and over.
                .drop(1)
                .collect { sig ->
                    delay(REINDEX_DEBOUNCE_MS)
                    if (sig == fileSignature) return@collect
                    // Let an in-flight build finish instead of cancelling it in a loop; after it
                    // completes, rebuild only if its data version is still behind.
                    indexJob?.join()
                    if (sig != fileSignature) rebuildIndex()
                }
        }
    }

    companion object {
        /** Input debounce before a query is evaluated. */
        const val DEBOUNCE_MS: Long = 140

        /** Debounce before rebuilding after a library data change. */
        const val REINDEX_DEBOUNCE_MS: Long = 350
    }
}
