package eu.kanade.tachiyomi.ui.search

import eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard
import eu.kanade.tachiyomi.data.comic.LocalComicOpenTarget
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Resolves what a click on a local comic search result should open.
 *
 * It deliberately reuses the existing open guards instead of starting a new open path:
 *  - a **file-name** click resumes like the manga screen's "continue reading": the next unread
 *    chapter according to the manga's own sort/filter flags; if the file was replaced, the
 *    existing [LocalComicOpenGuard] heals the chapter list first; a single-chapter book opens
 *    directly, a multi-chapter book whose file is unavailable falls back to the detail screen.
 *  - a **chapter** click opens exactly that chapter after the same guard check; if that chapter's
 *    file is gone it falls back to the guarded whole-book resolution (never opens a wrong chapter).
 */
object GlobalSearchOpenResolver {

    sealed interface ComicTarget {
        data class Read(val mangaId: Long, val chapterId: Long) : ComicTarget
        data class OpenDetail(val mangaId: Long) : ComicTarget
    }

    suspend fun resolveComicFile(mangaId: Long): ComicTarget? = withContext(Dispatchers.IO) {
        try {
            val getManga = Injekt.get<GetManga>()
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val guard = Injekt.get<LocalComicOpenGuard>()
            val manga = getManga.await(mangaId) ?: return@withContext null
            val chapters = getChapters.await(mangaId, applyScanlatorFilter = true)
            val next = chapters.getNextUnread(manga)
            if (next != null) {
                val resolved = guard.resolveChapter(manga, next)
                if (resolved != null) return@withContext ComicTarget.Read(mangaId, resolved.id)
            }
            fallback(mangaId, manga, guard)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "GlobalSearch: cannot open comic $mangaId" }
            null
        }
    }

    suspend fun resolveComicChapter(mangaId: Long, chapterId: Long): ComicTarget? = withContext(Dispatchers.IO) {
        try {
            val getManga = Injekt.get<GetManga>()
            val getChapter = Injekt.get<GetChapter>()
            val guard = Injekt.get<LocalComicOpenGuard>()
            val manga = getManga.await(mangaId) ?: return@withContext null
            val chapter = getChapter.await(chapterId)
            if (chapter != null) {
                val resolved = guard.resolveChapter(manga, chapter)
                if (resolved != null) return@withContext ComicTarget.Read(mangaId, resolved.id)
            }
            fallback(mangaId, manga, guard)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "GlobalSearch: cannot open comic chapter $chapterId" }
            null
        }
    }

    private suspend fun fallback(
        mangaId: Long,
        manga: tachiyomi.domain.manga.model.Manga,
        guard: LocalComicOpenGuard,
    ): ComicTarget = when (val entry = guard.resolveEntry(manga)) {
        is LocalComicOpenTarget.ReadChapter -> ComicTarget.Read(mangaId, entry.chapter.id)
        LocalComicOpenTarget.OpenChapterSelector -> ComicTarget.OpenDetail(mangaId)
    }
}
