package eu.kanade.tachiyomi.ui.dashboard

import androidx.compose.runtime.Immutable
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.stats.model.ReadingStats

/**
 * 仪表盘整体状态。
 *
 * 设计要点（spec §4）：**每一块数据独立可空**，任何一块查询抛异常只让该块降级成空态，
 * 绝不导致整页崩溃 —— 因此 [Success] 里的字段全部是可空的块，而不是一个必须齐全的大对象。
 */
sealed interface DashboardState {

    data object Loading : DashboardState

    @Immutable
    data class Success(
        /** 阅读统计（今日/本周/本月/累计 + 章节 + 连续天数 + 7/30 天图表）。null = 该块不可用。 */
        val readingStats: ReadingStats? = null,
        /** 本地漫画书库汇总。 */
        val comicLibrary: ComicLibrarySummary? = null,
        /** 小说书库汇总。 */
        val novelLibrary: NovelLibrarySummary? = null,
        /** 继续阅读（漫画）。null = 该块不可用（查询失败），empty = 确实没有记录。 */
        val continueComics: List<ContinueComic>? = null,
        /** 继续阅读（小说）。 */
        val continueNovels: List<ContinueNovel>? = null,
        /** 漫画扫描状态。 */
        val comicScan: ScanStatus? = null,
        /** 小说扫描状态。 */
        val novelScan: ScanStatus? = null,
        /** 小说封面解析所需的本地阅读库 root（空串表示未设置）。 */
        val novelRootUri: String = "",
        /** 是否正在手动刷新（下拉指示器）。 */
        val refreshing: Boolean = false,
    ) : DashboardState
}

@Immutable
data class ComicLibrarySummary(
    val totalEntries: Int,
    val totalChapters: Long,
    val readChapters: Long,
    val inProgress: Int,
    val completed: Int,
    /** 书库里没有章节行的条目数（文件异常/尚未扫描到章节），作为「异常/缺失项」提示。 */
    val missingChapters: Int,
) {
    val isEmpty: Boolean get() = totalEntries == 0
    val progressFraction: Float
        get() = if (totalChapters > 0L) (readChapters.toFloat() / totalChapters).coerceIn(0f, 1f) else 0f
}

@Immutable
data class NovelLibrarySummary(
    val totalNovels: Int,
    val totalChapters: Long,
    val inProgress: Int,
    val completed: Int,
    val favorites: Int,
    /** 没有章节的条目数（异常/缺失项）。 */
    val missingChapters: Int,
) {
    val isEmpty: Boolean get() = totalNovels == 0
}

@Immutable
data class ContinueComic(
    val mangaId: Long,
    val chapterId: Long,
    val title: String,
    val chapterNumber: Double,
    /** 上次阅读时间（epoch ms），未知为 null。 */
    val readAt: Long?,
    val cover: MangaCover,
)

/** 继续阅读（小说）：直接用真实领域对象 —— 封面解析（NovelCover）与阅读器入口都需要真实字段。 */
@Immutable
data class ContinueNovel(
    val novel: Novel,
)

/** 扫描器对外可见的阶段（扫描器自身的 lastScanAt 是 private，这里只用真实状态枚举 + 本进程观测到的时间）。 */
enum class ScanPhase { IDLE, SCANNING, NO_ROOT, NO_NOVEL_DIR, ERROR }

@Immutable
data class ScanStatus(
    val phase: ScanPhase,
    /**
     * 本进程内观测到的「扫描完成」时间（epoch ms）。
     * 扫描器不对外暴露 lastScanAt，所以这里只标注**本次进程**观测到的完成时间；
     * 为 null 时 UI 显示「未知」，绝不编造一个时间。
     */
    val lastScanAt: Long?,
)
