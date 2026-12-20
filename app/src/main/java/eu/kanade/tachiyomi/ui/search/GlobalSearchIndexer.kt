package eu.kanade.tachiyomi.ui.search

import eu.kanade.tachiyomi.ui.novels.search.NovelSearchEngine
import eu.kanade.tachiyomi.ui.search.core.PreparedDoc
import eu.kanade.tachiyomi.ui.search.core.PreparedText
import eu.kanade.tachiyomi.ui.search.core.SearchDoc
import eu.kanade.tachiyomi.ui.search.core.SearchIndex
import eu.kanade.tachiyomi.ui.search.core.SearchKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Assembles the immutable [SearchIndex] snapshot off the main thread.
 *
 * Layered on purpose:
 *  - [loadFileLayer] is cheap (two DB reads) and yields file names + settings, so the first
 *    results appear immediately;
 *  - [loadChapterLayer] is more expensive (per-novel chapter table, EPUB TOC, single-file TXT
 *    index) and is emitted as a second, complete snapshot.
 *
 * Hidden-space isolation is applied **here, on the candidate set, before any title is prepared**:
 *  - novels: `on_shelf && !hidden && id !in hiddenNovelIds`
 *  - comics: only local shelf comics (`favorite = 1 AND hidden = 0` via `getLibraryManga`) AND
 *    `id !in hiddenComicIds`
 * The hidden id snapshots are deliberately NOT caught: if they cannot be read the whole build
 * fails closed instead of falling back to an unfiltered search.
 *
 * Nothing here caches across screen instances: the ViewModel owns one snapshot per search
 * screen and rebuilds it when the library data changes. The expensive parts that are safe to
 * share (pinyin character readings, large TXT index, EPUB parse caches) are reused from the
 * existing process-level caches instead of being duplicated.
 */
class GlobalSearchIndexer(
    private val getHiddenSpaceIds: GetHiddenSpaceIds = Injekt.get(),
    private val novelRepository: NovelRepository = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val chapterRepository: ChapterRepository = Injekt.get(),
    private val novelSearchEngine: NovelSearchEngine = Injekt.get(),
) {

    /** Result of the fast layer: the candidate files and the prepared file/settings docs. */
    data class FileLayer(
        val novels: List<Novel>,
        val mangas: List<Manga>,
        val index: SearchIndex,
        /** Changes whenever the visible file set or a file title changes. */
        val signature: String,
    )

    /** Chapter documents for the files in a [FileLayer]. */
    data class ChapterLayer(
        val novelChapters: List<PreparedDoc>,
        val mangaChapters: List<PreparedDoc>,
    )

    suspend fun loadFileLayer(settings: List<PreparedDoc>): FileLayer = withContext(Dispatchers.IO) {
        val hiddenNovelIds = getHiddenSpaceIds.novelIdsSnapshot()
        val hiddenComicIds = getHiddenSpaceIds.comicIdsSnapshot()

        val novels = novelRepository.getAllNovels()
            .filter { it.onShelf && !it.hidden && it.id !in hiddenNovelIds }
        val localLibrary = getLibraryManga.await()
            .filter { it.manga.isLocal() && !it.manga.hidden && it.id !in hiddenComicIds }
        val mangas = localLibrary.map { it.manga }

        val novelDocs = novels.map { novel ->
            PreparedDoc(
                doc = SearchDoc(
                    kind = SearchKind.NOVEL,
                    id = "novel:${novel.id}",
                    title = novel.title,
                    parentId = novel.id,
                ),
                title = PreparedText(novel.title),
            )
        }
        val mangaDocs = mangas.map { manga ->
            PreparedDoc(
                doc = SearchDoc(
                    kind = SearchKind.MANGA,
                    id = "manga:${manga.id}",
                    title = manga.title,
                    parentId = manga.id,
                ),
                title = PreparedText(manga.title),
            )
        }

        FileLayer(
            novels = novels,
            mangas = mangas,
            index = SearchIndex(novels = novelDocs, mangas = mangaDocs, settings = settings),
            signature = signatureOf(novels, localLibrary),
        )
    }

    suspend fun loadChapterLayer(layer: FileLayer): ChapterLayer = withContext(Dispatchers.IO) {
        val novelChapters = ArrayList<PreparedDoc>(layer.novels.size * 32)
        for (novel in layer.novels) {
            currentCoroutineContext().ensureActive()
            val refs = try {
                novelSearchEngine.chapterTitles(novel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "GlobalSearch: chapter names failed for novel ${novel.id}" }
                emptyList()
            }
            if (refs.isEmpty()) continue
            val total = refs.size
            for (ref in refs) {
                val title = ref.title.trim()
                if (title.isEmpty()) continue
                novelChapters += PreparedDoc(
                    doc = SearchDoc(
                        kind = SearchKind.NOVEL_CHAPTER,
                        id = "novel-chapter:${novel.id}:${ref.index}",
                        title = ref.title,
                        parentTitle = novel.title,
                        parentId = novel.id,
                        ordinal = ref.index + 1,
                        total = total,
                        // EPUB is opened by href (indices may shift because of cover pages);
                        // TXT / directory novels are opened by their 0-based chapter index.
                        chapterIndex = if (ref.isEpub) null else ref.index,
                        chapterHref = if (ref.isEpub) ref.href else null,
                    ),
                    title = PreparedText(ref.title),
                )
            }
        }

        val mangaChapters = ArrayList<PreparedDoc>(layer.mangas.size * 32)
        for (manga in layer.mangas) {
            currentCoroutineContext().ensureActive()
            val chapters = try {
                chapterRepository.getChapterByMangaId(manga.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "GlobalSearch: chapters failed for manga ${manga.id}" }
                emptyList()
            }
            if (chapters.isEmpty()) continue
            val total = chapters.size
            chapters.forEachIndexed { index, chapter ->
                val title = chapter.name.trim()
                if (title.isEmpty()) return@forEachIndexed
                mangaChapters += PreparedDoc(
                    doc = SearchDoc(
                        kind = SearchKind.MANGA_CHAPTER,
                        id = "manga-chapter:${manga.id}:${chapter.id}",
                        title = chapter.name,
                        parentTitle = manga.title,
                        parentId = manga.id,
                        ordinal = index + 1,
                        total = total,
                        chapterId = chapter.id,
                    ),
                    title = PreparedText(chapter.name),
                )
            }
        }

        ChapterLayer(novelChapters = novelChapters, mangaChapters = mangaChapters)
    }

    private fun signatureOf(
        novels: List<Novel>,
        mangas: List<tachiyomi.domain.library.model.LibraryManga>,
    ): String = buildString {
        for (n in novels) {
            append(n.id).append(':').append(n.title).append(':').append(n.chapterCount).append(';')
        }
        append('|')
        for (m in mangas) {
            append(m.id).append(':').append(m.manga.title).append(':').append(m.totalChapters).append(';')
        }
    }
}
