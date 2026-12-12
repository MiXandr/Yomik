package eu.kanade.tachiyomi.ui.home

import eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard
import eu.kanade.tachiyomi.data.comic.LocalComicOpenTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 把「继续阅读」记录的 `(mangaId, chapterId)` 解析成"到底该打开什么"。
 *
 * ## 为什么不直接 `ReaderActivity.newIntent(mangaId, chapterId)`
 *
 * 仪表盘的「继续阅读·漫画」早已不是这么做的，原因很具体：**本地漫画的文件会变**。
 * 历史行里的 `chapterId` 指向某一章，但该章对应的 zip/文件夹可能已被删除、改名或移动。
 * 此时直接进阅读器只会得到"未找到章节"这种没有任何出路的错误页。
 *
 * `DashboardViewModel.resolveComicOpen` 已经把正确顺序定死了：
 *  1. 章节仍可解析 → 直接读该章；
 *  2. 该章打不开 → 退到「整本打开方式」判定（1 章直达 / 0 或 ≥2 章进详情页）；
 *  3. 漫画本身都读不到 → 不可用。
 *
 * 这里复用的是**同一个** [LocalComicOpenGuard]（同一套有效章节规则），没有另写一套判定。
 * 之所以不在 `HomeScreen` 里直接调 `DashboardViewModel`，是因为快捷方式可能在应用冷启动、
 * 尚未进入仪表盘时触发，那时更不应该依赖某个页面的 ViewModel 生命周期。
 */
object ContinueReadingComicOpener {

    sealed interface Result {
        /** 可以直达阅读器。 */
        data class Read(val mangaId: Long, val chapterId: Long) : Result

        /** 需要先打开详情页让用户选章节。 */
        data class OpenDetail(val mangaId: Long) : Result

        /** 这本漫画已经不可用（被删除且无有效章节）。 */
        data object Unavailable : Result
    }

    suspend fun resolve(mangaId: Long, chapterId: Long): Result = withContext(Dispatchers.IO) {
        try {
            val getManga = Injekt.get<GetManga>()
            val getChapter = Injekt.get<GetChapter>()
            val guard = Injekt.get<LocalComicOpenGuard>()

            val manga = getManga.await(mangaId) ?: return@withContext Result.Unavailable

            // 网络源没有"文件新鲜度"问题，历史章节直接可用。
            if (!manga.isLocal()) {
                return@withContext Result.Read(mangaId, chapterId)
            }

            // 本地漫画：历史里记录的章节优先，但必须先过文件新鲜度守卫。
            val chapter = getChapter.await(chapterId)
            if (chapter != null) {
                val resolved = guard.resolveChapter(manga, chapter)
                if (resolved != null) {
                    return@withContext Result.Read(mangaId, resolved.id)
                }
            }

            // 该章确实打不开：让步到「整本打开方式」判定。
            when (val target = guard.resolveEntry(manga)) {
                is LocalComicOpenTarget.ReadChapter -> Result.Read(mangaId, target.chapter.id)
                LocalComicOpenTarget.OpenChapterSelector -> Result.OpenDetail(mangaId)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Continue reading shortcut: open failed (manga=$mangaId)" }
            Result.Unavailable
        }
    }
}
