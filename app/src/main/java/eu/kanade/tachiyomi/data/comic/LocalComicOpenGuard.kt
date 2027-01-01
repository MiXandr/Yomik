package eu.kanade.tachiyomi.data.comic

import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.toSManga
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal

/**
 * 本地漫画章节点击前的「文件新鲜度」守卫（点击时自愈，无需用户手动刷新）。
 *
 * 背景：书架的漫画/章节行是扫描时的 DB 快照。用户在删除旧文件后拖入同名/异名新文件、
 * 或文件被移动/改名时，若尚未触发任何扫描（自动扫描有 5 分钟限频、手动刷新需用户操作），
 * DB 章节行仍指向旧路径。此时点击 Part 章节，`LocalSource.getFormat` 解析不到文件 →
 * 抛 "未找到章节"（chapter_not_found），Reader 打开即失败。
 *
 * 守卫逻辑（仅在失效时产生开销；健康路径零成本）：
 * 1) 章节当前仍可解析到文件 → 原样返回（不做任何事）；
 * 2) 解析失败 → 立即跑一次 [ComicLibraryScanner] 增量扫描（幂等、并发守卫、已含
 *    章节重同步 + 删除清理 + 移动/改名匹配 + 新文件入库），再按章节特征匹配新行：
 *    - 同名（url 未变）→ 精确匹配；
 *    - 移动/改名（扫描器移动匹配保留 _id、仅更新 url 前缀）→ 按 url 末段
 *      （Part 名 / 文件名）匹配；
 *    - 其余按 sourceOrder → 章节名兜底。
 * 3) 匹配不到（漫画文件确实已不存在）→ 返回 null，由调用方提示用户并退出页面
 *    （书库已被扫描修正，无需手动刷新）。
 */
class LocalComicOpenGuard(
    private val comicScanner: ComicLibraryScanner,
    private val sourceManager: SourceManager,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    /**
     * 本地漫画「打开方式」统一判定（书架点击入口）：扫描并确定有效章节 → 按数量分流。
     * 0 章：返回 [LocalComicOpenTarget.OpenChapterSelector]（详情页按空内容状态展示）；
     * 1 章：返回 [LocalComicOpenTarget.ReadChapter]（唯一有效章节，身份/进度保留）；
     * >=2 章：返回 [LocalComicOpenTarget.OpenChapterSelector]（章节选择页）。
     *
     * 有效章节枚举走 [LocalSource.listValidChapterUrls]（与扫描/详情/阅读器同一套规则），
     * 不用 DB 章节快照的 `singleOrNull()` 直接判定 —— 修复「同类型单章节漫画有时直达、
     * 有时进选择页」：旧实现依赖 DB 快照（扫描限频/扫描竞态下可陈旧或为空），且文件夹
     * 只有一个有效章节时永远进选择页。
     */
    suspend fun resolveEntry(manga: Manga): LocalComicOpenTarget {
        if (!manga.isLocal()) return LocalComicOpenTarget.OpenChapterSelector
        val source = sourceManager.getOrStubSuspend(manga.source) as? LocalSource
            ?: return LocalComicOpenTarget.OpenChapterSelector
        val validUrls = source.listValidChapterUrls(manga.toSManga())
        android.util.Log.i("ZipPerfTrace", "open_guard_valid_urls count=${validUrls.size}")
        when (val decision = decideOpenTarget(validUrls, getChaptersByMangaId.await(manga.id))) {
            is OpenDecision.ReadChapter -> {
                // 保持原有自愈语义：打开前校验章节文件能否解析（健康路径零开销）；
                // 失效（枚举后文件被删/换名）时先扫描修正并按章节特征匹配新行。
                val resolved = resolveChapter(manga, decision.chapter)
                if (resolved != null) return LocalComicOpenTarget.ReadChapter(resolved)
                // 文件确实已不存在：退回详情页（自动扫描已修正书库）按空内容展示。
                return LocalComicOpenTarget.OpenChapterSelector
            }
            OpenDecision.SelectChapter -> return LocalComicOpenTarget.OpenChapterSelector
            is OpenDecision.SyncThenRead -> {
                // 有效章节存在但 DB 行缺失（新文件未扫描/扫描竞态）：只同步这一本漫画的章节行。
                if (comicScanner.syncChapters(manga)) {
                    val fresh = getChaptersByMangaId.await(manga.id)
                    fresh.firstOrNull { it.url == decision.singleUrl }?.let {
                        return LocalComicOpenTarget.ReadChapter(it)
                    }
                }
                // 同步失败或仍匹配不到（文件实际已不存在）：退回详情页按空内容展示。
                return LocalComicOpenTarget.OpenChapterSelector
            }
        }
    }

    suspend fun resolveChapter(manga: Manga, chapter: Chapter): Chapter? {
        if (!manga.isLocal()) return chapter
        val source = sourceManager.getOrStubSuspend(manga.source) as? LocalSource ?: return chapter

        // 1) 健康路径：章节文件仍可解析 → 原样返回（零开销）。
        if (canResolve(source, chapter)) return chapter

        // 2) 失效路径：DB 章节指向的文件已不存在/已更换 → 先自愈扫描。
        logcat(LogPriority.INFO) {
            "LocalComicOpenGuard: '${SensitiveLog.path(
                manga.url,
            )}' / '${SensitiveLog.path(chapter.url)}' not resolvable, running self-heal scan"
        }
        comicScanner.scan(silent = true)

        // 3) 用扫描后的最新章节列表匹配被点击的章节。
        return matchChapter(getChaptersByMangaId.await(manga.id), chapter)
    }

    /** 章节能否被 [LocalSource.getFormat] 解析到实际文件（与 Reader 打开路径同一判定）。 */
    private suspend fun canResolve(source: LocalSource, chapter: Chapter): Boolean = withIOContext {
        try {
            source.getFormat(chapter.toSChapter())
            true
        } catch (e: Throwable) {
            false
        }
    }
}

/** 书架点击本地漫画后的打开目标（统一判定结果）。 */
sealed interface LocalComicOpenTarget {
    /** 直接进入阅读器，携带唯一有效章节（DB 行，身份/进度保留）。 */
    data class ReadChapter(val chapter: Chapter) : LocalComicOpenTarget

    /** 打开章节选择页面（0 章空内容 / >=2 章多章节）。 */
    data object OpenChapterSelector : LocalComicOpenTarget
}

/** 打开方式纯决策（便于 JVM 单测）：给定权威有效章节 url 列表与当前 DB 章节行。 */
internal sealed interface OpenDecision {
    data class ReadChapter(val chapter: Chapter) : OpenDecision
    data class SyncThenRead(val singleUrl: String) : OpenDecision
    data object SelectChapter : OpenDecision
}

internal fun decideOpenTarget(validChapterUrls: List<String>, dbChapters: List<Chapter>): OpenDecision {
    if (validChapterUrls.size != 1) return OpenDecision.SelectChapter
    val singleUrl = validChapterUrls.single()
    dbChapters.firstOrNull { it.url == singleUrl }?.let { return OpenDecision.ReadChapter(it) }
    return OpenDecision.SyncThenRead(singleUrl)
}

/** 在扫描后的最新章节列表中匹配被点击的章节（顶层函数便于 JVM 单测）。 */
internal fun matchChapter(fresh: List<Chapter>, clicked: Chapter): Chapter? {
    // 同名/同路径：url 完全一致（文件未换名，仅内容变化的场景）。
    fresh.firstOrNull { it.url == clicked.url }?.let { return it }
    // 移动/改名：扫描器移动匹配更新 url 前缀、保留 _id，末段（Part 名/文件名）不变。
    val suffix = clicked.url.substringAfterLast('/')
    fresh.filter { it.url.substringAfterLast('/') == suffix }.let {
        if (it.size == 1) return it.single()
    }
    // 按顺序兜底。
    fresh.firstOrNull { it.sourceOrder == clicked.sourceOrder }?.let { return it }
    // 按章节名兜底。
    return fresh.firstOrNull { it.name == clicked.name }
}
