package eu.kanade.tachiyomi.ui.search

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.more.settings.screen.SettingsSearchEntry
import eu.kanade.presentation.more.settings.screen.rememberSettingsSearchEntries
import eu.kanade.presentation.search.GlobalSearchContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.LibraryLocate
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderEntry
import eu.kanade.tachiyomi.ui.novels.reader.NovelReaderScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.search.core.SearchHit
import eu.kanade.tachiyomi.ui.search.core.SearchKind
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Global smart search (dashboard search entry).
 *
 * Covers local novels, local comics, their chapter names and app settings in one ranked list.
 * Single tap opens the item (file -> reader resuming progress, chapter -> that exact chapter,
 * setting -> the exact settings screen + item), long press locates the owning file on its shelf
 * with the accent highlight. All index building / matching lives in [GlobalSearchViewModel] and
 * the pure `core` matcher; this screen only wires navigation.
 */
class GlobalSearchScreen(
    private val initialQuery: String = "",
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<GlobalSearchViewModel>()

        // Settings titles are Compose resources; the index is derived from the live preference
        // definitions and handed to the ViewModel whenever the composition produces new entries.
        // 注意：这一段必须留在**不读取 state** 的父作用域。旧实现把 rememberSettingsSearchEntries()
        // 与 `val state by viewModel.state.collectAsStateWithLifecycle()` 放在同一个 Content 里，
        // 每键入一个字符 state 都发射 → 整段重组 → 重新遍历 7 个设置页执行 getPreferences()、
        // 构造 ~160 个 entries 和大 signature（甚至触发主线程磁盘扫描）。拆出 GlobalSearchRoute
        // 后，输入状态只失效子作用域，设置索引只在语言/配置变化时才重建。
        val settingsEntries = rememberSettingsSearchEntries()
        LaunchedEffect(settingsEntries) { viewModel.setSettingsEntries(settingsEntries) }
        // System search / legacy search intents arrive with a query already chosen. Feed it into
        // the same local-first matcher instead of the removed online catalogue search.
        LaunchedEffect(Unit) {
            if (initialQuery.isNotBlank()) viewModel.onQueryChanged(initialQuery)
        }

        GlobalSearchRoute(
            viewModel = viewModel,
            navigator = navigator,
        )
    }
}

/** 只在这里读取搜索 state：键入/结果更新仅重组这一段，不再连带重建设置搜索索引。 */
@Composable
private fun GlobalSearchRoute(
    viewModel: GlobalSearchViewModel,
    navigator: Navigator,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val rootUri = remember { Injekt.get<LocalLibraryRoot>().getRootUri() }
    val locate = remember { Injekt.get<LibraryLocate>() }
    val openFailedMessage = stringResource(MR.strings.global_search_open_failed)

    GlobalSearchContent(
        state = state,
        rootUri = rootUri,
        onQueryChange = viewModel::onQueryChanged,
        onSubmit = viewModel::submitSearch,
        onClearQuery = viewModel::clearQuery,
        onClearHistory = viewModel::clearHistory,
        onSelectHistory = viewModel::selectHistory,
        onOpenResult = { hit ->
            viewModel.onResultOpened()
            scope.launch {
                openResult(hit, state.settings, context, navigator, openFailedMessage)
            }
        },
        onLocateResult = { hit -> locateResult(hit, navigator, locate) },
        onRetry = viewModel::retry,
        onBack = { navigator.pop() },
    )
}

/**
 * Single tap.
 *
 *  - novel file: the novel reader, resuming the saved chapter/position (existing resume path);
 *  - novel chapter: the novel reader pinned to that chapter (index for TXT/directory, href for
 *    EPUB — the same contract the novel detail TOC uses);
 *  - comic file: the next unread chapter (or the single chapter) through the local comic guard;
 *  - comic chapter: exactly that chapter, after the same guard self-heal;
 *  - setting: push the owning settings screen after setting the existing `highlightKey`, which
 *    scrolls to and flashes that exact preference (works for the second-level settings screens
 *    and any deeper screen reachable from them).
 */
private suspend fun openResult(
    hit: SearchHit,
    settings: Map<String, SettingsSearchEntry>,
    context: Context,
    navigator: Navigator,
    openFailedMessage: String,
) {
    val doc = hit.doc
    when (doc.kind) {
        SearchKind.NOVEL -> {
            val novelId = doc.parentId ?: return
            navigator.push(NovelReaderScreen(novelId = novelId))
        }
        SearchKind.NOVEL_CHAPTER -> {
            val novelId = doc.parentId ?: return
            navigator.push(
                NovelReaderScreen(
                    novelId = novelId,
                    initialChapterHref = doc.chapterHref,
                    initialChapterIndex = doc.chapterIndex,
                    entry = NovelReaderEntry.TOC_CHAPTER,
                ),
            )
        }
        SearchKind.MANGA -> {
            val mangaId = doc.parentId ?: return
            when (val target = GlobalSearchOpenResolver.resolveComicFile(mangaId)) {
                is GlobalSearchOpenResolver.ComicTarget.Read -> context.startActivity(
                    ReaderActivity.newIntent(context, target.mangaId, target.chapterId),
                )
                is GlobalSearchOpenResolver.ComicTarget.OpenDetail ->
                    navigator.push(MangaScreen(target.mangaId))
                null -> context.toast(openFailedMessage)
            }
        }
        SearchKind.MANGA_CHAPTER -> {
            val mangaId = doc.parentId ?: return
            val chapterId = doc.chapterId ?: return
            when (val target = GlobalSearchOpenResolver.resolveComicChapter(mangaId, chapterId)) {
                is GlobalSearchOpenResolver.ComicTarget.Read -> context.startActivity(
                    ReaderActivity.newIntent(context, target.mangaId, target.chapterId),
                )
                is GlobalSearchOpenResolver.ComicTarget.OpenDetail ->
                    navigator.push(MangaScreen(target.mangaId))
                null -> context.toast(openFailedMessage)
            }
        }
        SearchKind.SETTING -> {
            val entry = settings[doc.settingId] ?: return
            // Reuse the existing settings highlight mechanism: the target PreferenceScreen reads
            // highlightKey on composition, scrolls to that item and flashes its accent background.
            SearchableSettings.highlightKey = entry.highlightKey
            SearchableSettings.highlightGroup = entry.groupTitle
            navigator.push(entry.route)
        }
    }
}

/**
 * Long press: collapse the search results, switch to the owning shelf and ask that shelf to
 * scroll to + highlight the owning FILE. A chapter result locates its owning file, never a
 * "chapter file". Settings have nothing to locate on a shelf, so long press is a no-op (the row
 * still gives the standard long-press haptic feedback).
 */
private fun locateResult(
    hit: SearchHit,
    navigator: Navigator,
    locate: LibraryLocate,
) {
    val doc = hit.doc
    when (doc.kind) {
        SearchKind.NOVEL, SearchKind.NOVEL_CHAPTER -> {
            val novelId = doc.parentId ?: return
            locate.requestNovel(novelId)
            HomeScreen.openTabNow(HomeScreen.Tab.NovelShelf)
            navigator.pop()
        }
        SearchKind.MANGA, SearchKind.MANGA_CHAPTER -> {
            val mangaId = doc.parentId ?: return
            locate.requestComic(mangaId)
            HomeScreen.openTabNow(HomeScreen.Tab.ComicShelf)
            navigator.pop()
        }
        SearchKind.SETTING -> Unit
    }
}
