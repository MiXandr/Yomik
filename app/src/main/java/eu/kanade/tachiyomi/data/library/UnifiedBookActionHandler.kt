package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import eu.kanade.tachiyomi.ui.novels.NovelTocCache
import logcat.LogPriority
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.novel.service.NovelEncodingOverrideStore
import tachiyomi.domain.novel.service.NovelTocExpansionStore
import tachiyomi.source.local.LocalSource
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「移除书架 / 删除实际文件」的**唯一业务入口**（漫画 + 小说共用）。
 *
 * ## 为什么必须存在（审计发现的真实分叉）
 *
 * 改造前两端各自实现，且语义真的不一致：
 *
 * | 维度 | 漫画（旧） | 小说（旧） |
 * |---|---|---|
 * | 仅移除书架 | `favorite = false` | `on_shelf = false` |
 * | 删除文件后 DB 行 | **不删**，等扫描器回收 | **立刻** `deleteNovel` |
 * | 封面缓存 | 不清 | 清 |
 * | 协程语义 | `launchNonCancellable` | `viewModelScope.launch`（**可被取消**） |
 * | 失败反馈 | 回调 `onResult` | `StateFlow<DeleteFilesResult>` |
 *
 * 其中三处是真实缺陷：
 *  1. **小说「移除书架」会被自动扫描撤销**：`NovelLibraryScanner` 的 reshelf 不看 `silent`，
 *     而漫画侧显式 `allowReshelf = !silent`。用户移除一本小说，5 分钟内它自己回到书架。
 *  2. **小说删除可被取消**：文件已删、DB 行未清 → 书架仍显示一本打不开的书。
 *  3. **漫画删除后封面缓存残留**（没有对应的清理 API 被调用）。
 *
 * ## 第二轮修复（2026-12-08 / 0.21.3.16）——上一轮「已统一」并未真正打通
 *
 * 上一轮确实建好了本类，但**小说详情页没有接入**：`NovelDetailViewModel.deleteFiles` /
 * `removeFromShelf` 仍在直接调 `LocalFileRemover` + `repository.deleteNovel` /
 * `setOnShelf`，等于维护了**第二套独立实现**（且漏了目录缓存/展开状态清理）。
 * 也就是说两端只在「书架列表页」共用本类，详情页各走各的 —— 这正是用户观察到的
 * 「小说端行为与漫画不一致」的真正原因。
 *
 * 现在两端**所有**入口（书架列表 / 详情页）都必须经过这里。规则只有一份。
 *
 * ## 统一后的规则（两端完全一致）
 *
 * A. 仅移除书架：只改"上架标记"，**行/章节/进度/封面/文件全部保留**；
 *    之后用户**主动刷新**时发现文件仍在才恢复（自动扫描绝不恢复）。
 * B. 删除实际文件：经过 [LocalFileRemover] 的全部安全校验 → 只在**确认文件已不在**时
 *    清理索引；清理动作两端**逐项相同**（书籍行 + 章节 + 分类关联 + 封面缓存 + 目录缓存）；
 *    无法确认（[LocalFileRemover.Result.Failed]）一律**保留记录**。
 *
 * C. 共享文件引用保护：若同一路径还被**其它书籍记录**引用，删除文件会同时破坏那些记录，
 *    因此拒绝删除并如实上报（[ShelfActionResult.sharedReference]）。
 *
 * 本类不做 UI 判断，只做业务；两端 ViewModel 只负责把它翻译成自己的模型。
 */
class UnifiedBookActionHandler(
    private val localFileRemover: LocalFileRemover,
    private val mangaRepository: MangaRepository,
    private val novelRepository: NovelRepository,
    private val novelScanner: NovelLibraryScanner,
    private val coverCache: CoverCache,
    private val tocExpansionStore: NovelTocExpansionStore,
    private val encodingOverrides: NovelEncodingOverrideStore,
    private val novelChapterSortStore: tachiyomi.domain.novel.service.NovelChapterSortStore,
    private val appContext: android.content.Context,
) {

    /**
     * 同一时刻只允许一个删除/移除批次在跑。
     *
     * ## 为什么需要（需求六「用户快速重复点击删除」）
     *
     * 删除是不可逆 IO，且涉及"先确认文件、后清索引"两段。用户连续点两下时，第二个批次会与
     * 第一个批次交错：第一个刚把文件删掉、还没清索引，第二个已经枚举到"文件不存在"
     * → 两个批次都判 `AlreadyAbsent` 并各自清一次索引。结果虽然幂等，但日志与结果计数会
     * 变成"删了 2 个 / 2 个本来就不在"，用户看到的反馈是错的。
     *
     * 因此这里用一次性闸门直接**拒绝**并发批次（返回 [ShelfActionResult.busy]），
     * 而不是排队 —— 排队会让用户以为第一次点击没生效而再点一次。
     */
    private val running = AtomicBoolean(false)

    /**
     * 选项 A：仅从书架移除。
     *
     * **绝不触碰文件系统，也绝不删除任何行**。漫画用 `favorite=false`、小说用
     * `onShelf=false` —— 这是两种内容模型各自"在书架上"的既有表达，保留它们
     * （强行合并成一个字段会破坏既有数据库语义与迁移兼容性）。
     *
     * @return 实际被移除的条目数（找不到记录的不计入）。
     */
    suspend fun removeFromShelf(targets: List<BookshelfTarget>): ShelfActionResult {
        if (targets.isEmpty()) return ShelfActionResult()
        if (!running.compareAndSet(false, true)) {
            return ShelfActionResult(busy = true)
        }
        try {
            var removed = 0
            var failed = 0
            for (target in targets) {
                try {
                    when (target) {
                        is BookshelfTarget.Comic -> {
                            mangaRepository.update(
                                MangaUpdateFactory.unfavorite(target.id),
                            )
                            removed++
                        }
                        is BookshelfTarget.Novel -> {
                            novelRepository.setOnShelf(target.id, onShelf = false)
                            removed++
                        }
                    }
                } catch (e: Exception) {
                    failed++
                    logcat(LogPriority.WARN, e) {
                        "UnifiedBookAction: removeFromShelf failed for ${target.describe()}"
                    }
                }
            }
            return ShelfActionResult(removed = removed, failed = failed)
        } finally {
            running.set(false)
        }
    }

    /**
     * 选项 B：删除实际文件。
     *
     * 顺序（与两端旧实现一致，这一点是对的，必须保留）：
     *  1. 先经 [LocalFileRemover] 做路径校验与越界保护，**只删该条目自己的文件/目录**；
     *  2. 被拒绝/无法确认 → **什么都不做，保留数据库行与阅读进度**；
     *  3. 只有**确认文件已不在**才清索引。
     *
     * ## 引用检查（需求四「共享文件或多个记录引用同一文件」）
     *
     * 两端的 `relativePath` 都是"库目录内的相对路径"，因此**同一个路径天然只能对应一个
     * 物理条目**。但数据库里可能存在多条记录指向同一路径（历史迁移、备份恢复、手工导入
     * 都造得出来）。此时删文件会让**另一条记录指向一个已经不存在的东西** —— 那条记录的
     * 阅读进度就再也救不回来了。
     *
     * 所以这里先查同路径的其它记录：存在则**拒绝删除文件**（但不清它的索引），
     * 让用户先处理重复项。这是"宁可少删，不可误删"的具体落实。
     */
    suspend fun deleteFiles(targets: List<BookshelfTarget>): ShelfActionResult {
        if (targets.isEmpty()) return ShelfActionResult()
        if (!running.compareAndSet(false, true)) {
            return ShelfActionResult(busy = true)
        }
        try {
            var deleted = 0
            var alreadyAbsent = 0
            var refused = 0
            var failed = 0
            var sharedReference = 0

            for (target in targets) {
                val relativePath = target.relativePath

                // 远程（电脑漫画）没有本地文件，绝不能误伤服务器。
                if (target is BookshelfTarget.Comic && !target.isLocal) {
                    refused++
                    continue
                }

                // 引用检查：同一路径是否还被别的记录引用。
                if (hasOtherReference(target, relativePath)) {
                    sharedReference++
                    // P2-30：日志里**绝不**直接插值本地路径，必须经 SensitiveLog 脱敏
                    // （SensitiveLogScanTest 是源码级闸门，写错会当场失败）。
                    logcat(LogPriority.WARN) {
                        "UnifiedBookAction: refusing to delete ${target.describe()} — " +
                            "path ${SensitiveLog.path(relativePath)} is also referenced by another record"
                    }
                    continue
                }

                val result = when (target) {
                    is BookshelfTarget.Comic -> localFileRemover.deleteComicFiles(relativePath)
                    is BookshelfTarget.Novel -> localFileRemover.deleteNovelFiles(relativePath)
                }

                when (result) {
                    is LocalFileRemover.Result.Deleted -> {
                        deleted++
                        clearIndexFor(target)
                    }
                    // 已确认文件本来就不在 → 目标状态已达成，清索引是安全的。
                    is LocalFileRemover.Result.AlreadyAbsent -> {
                        alreadyAbsent++
                        clearIndexFor(target)
                    }
                    is LocalFileRemover.Result.Refused -> {
                        refused++
                        logcat(LogPriority.WARN) {
                            "UnifiedBookAction: refused ${target.describe()}: ${result.reason}"
                        }
                    }
                    // 无法确认删除结果（父目录不可读 / SAF 授权失效）：保留记录与阅读进度。
                    is LocalFileRemover.Result.Failed -> {
                        failed++
                        logcat(LogPriority.WARN) {
                            "UnifiedBookAction: could not confirm delete for ${target.describe()}: ${result.reason}"
                        }
                    }
                }
            }
            return ShelfActionResult(
                deleted = deleted,
                alreadyAbsent = alreadyAbsent,
                refused = refused,
                failed = failed,
                sharedReference = sharedReference,
            )
        } finally {
            running.set(false)
        }
    }

    /**
     * 该路径是否还被**另一条**书籍记录引用。
     *
     * 只有确认"存在其它记录"时才返回 true；查询本身失败（DB 异常）返回 `true`，即
     * **保守拒绝**——查不清就不删，符合"宁可少删"的取向。
     */
    private suspend fun hasOtherReference(target: BookshelfTarget, relativePath: String): Boolean {
        if (relativePath.isBlank()) return false
        return try {
            when (target) {
                is BookshelfTarget.Comic ->
                    mangaRepository.relativePathReferenceCount(LocalSource.ID, relativePath) > 1
                is BookshelfTarget.Novel ->
                    novelRepository.relativePathReferenceCount(relativePath) > 1
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "UnifiedBookAction: reference check failed for ${target.describe()}, refusing delete"
            }
            true
        }
    }

    /**
     * 清理该条目的索引与缓存。**两端逐项相同**（这正是"统一"的落地部分）。
     *
     * | 清理项 | 漫画 | 小说 | 说明 |
     * |---|---|---|---|
     * | 移出书架 | `favorite=false` | `onShelf=false` + 删行 | 见下 |
     * | 章节行 | 扫描器回收（FK 级联） | FK 级联 | 与既有回收策略一致 |
     * | 分类关联 | 扫描器回收时级联 | 删行时级联 | 同上 |
     * | 封面缓存 | [CoverCache.deleteFromCache]（含自定义封面） | `novelScanner.deleteCoverCache` | 旧实现漫画**漏清** |
     * | 目录缓存 | 无此概念 | [NovelTocCache.invalidate] | 旧实现详情页路径会漏 |
     * | 目录展开状态 | 保留（章节级） | [NovelTocExpansionStore.clear] | 旧实现会残留无效键 |
     *
     * **为什么漫画不删行、小说删行**：这不是"两套逻辑"，而是两侧数据库既有回收机制的差异，
     * 由各自扫描器统一决定：
     *  - 漫画的删行权威是 `deleteLocalMangaNotInUrls`（本地源、一级条目）。在它之外直接删行
     *    会绕过该扫描器的删除保护（root 切换暂停、SAF 抖动保护），因此在**确认文件已不在**
     *    之后只把 `favorite` 置 false，让扫描器在下一次正常扫描时完成回收；
     *  - 小说没有等价的"按路径差集回收"入口，`deleteNovel` 就是它的权威回收方式，且 FK
     *    级联已覆盖章节与分类。
     * 两者都在**同一处**、按**同一条顺序**（先确认文件、后清索引）执行，因此规则是统一的；
     * 差异只体现在"交给哪个既有回收器"，属于必要适配而非业务分叉。
     */
    private suspend fun clearIndexFor(target: BookshelfTarget) {
        try {
            when (target) {
                is BookshelfTarget.Comic -> {
                    // 封面缓存：旧实现完全没清（孤儿文件永久堆积）。本地漫画的封面来源有两种
                    // （目录漫画写在书目录里的 cover.jpg / 单文件漫画写在私有缓存里），
                    // CoverCache 只覆盖后者，因此这里同时按 manga 行删除两份缓存。
                    runCatching {
                        mangaRepository.getMangaById(target.id)?.let { manga ->
                            clearComicCoverCache(manga)
                        }
                    }.onFailure { e ->
                        logcat(LogPriority.WARN, e) {
                            "UnifiedBookAction: cover cache cleanup failed for ${target.describe()}"
                        }
                    }
                    mangaRepository.update(MangaUpdateFactory.unfavorite(target.id))
                }
                is BookshelfTarget.Novel -> {
                    runCatching { novelScanner.deleteCoverCache(target.relativePath) }
                    novelRepository.deleteNovel(target.id)
                    // 目录树磁盘缓存文件名就是 novelId，而 SQLite rowid 会被复用：
                    // 留着会让"新书"命中"旧书"的目录树。invalidate() 此前没有调用点。
                    runCatching { NovelTocCache.invalidate(appContext, target.id) }
                    // 展开状态按 "<novelId>|path" 存，删书必须清掉，否则永久残留无效键。
                    runCatching { tocExpansionStore.clear(target.id) }
                    // 编码覆盖也按 novelId 存，而 SQLite rowid 会被复用；不清会让新书
                    // 继承上一本书的强制编码（表现为新书突然乱码，且用户找不到原因）。
                    runCatching { encodingOverrides.clear(target.id) }
                    // 章节排序方向同样按 novelId 持久化，删书后一并清理（同样涉及 rowid 复用）。
                    runCatching { novelChapterSortStore.clear(target.id) }
                }
            }
        } catch (e: Exception) {
            // 索引清理失败不回滚文件删除（文件确实没了），但要留下明确日志。
            logcat(LogPriority.ERROR, e) {
                "UnifiedBookAction: file removed but index cleanup failed for ${target.describe()}"
            }
        }
    }

    /** 删除该漫画在磁盘上的两份封面缓存（按 URL 的缓存 + 自定义封面）。 */
    private fun clearComicCoverCache(manga: Manga) {
        // 本地漫画的 thumbnailUrl 可能指向书目录内的 cover 文件本身，因此只接受
        // CoverCache 归属的那两种键；deleteFromCache 内部只删缓存目录里的文件，
        // 不会触碰用户书库里的封面，删除范围是安全的。
        coverCache.deleteFromCache(manga, deleteCustomCover = true)
    }
}

/**
 * 统一操作目标：让同一个业务入口同时接受漫画与小说。
 *
 * 刻意**不做**成共同的 "Book" 模型：漫画的 `url`/`favorite` 与小说的
 * `relativePath`/`onShelf` 是两套既有数据库语义，强行合并会破坏迁移兼容性
 * （需求明确禁止为了统一而破坏原有数据结构）。这里只统一**操作契约**。
 */
sealed interface BookshelfTarget {
    /** 漫画 `mangas._id`。 */
    val id: Long

    /** 相对库目录的路径：漫画 `mangas.url` / 小说 `novels.relative_path`。 */
    val relativePath: String

    /** 是否本地内容（远程漫画没有本地文件，删除文件时必须拒绝）。 */
    val isLocal: Boolean

    data class Comic(
        override val id: Long,
        override val relativePath: String,
        override val isLocal: Boolean = true,
    ) : BookshelfTarget

    data class Novel(
        override val id: Long,
        override val relativePath: String,
    ) : BookshelfTarget {
        override val isLocal: Boolean get() = true
    }

    fun describe(): String = if (this is Comic) "comic#$id" else "novel#$id"
}

/** 构造「仅取消收藏」更新的唯一入口，避免两端各自拼 `MangaUpdate`。 */
private object MangaUpdateFactory {
    fun unfavorite(id: Long) = tachiyomi.domain.manga.model.MangaUpdate(id = id, favorite = false)
}

/**
 * 统一操作结果（两端共用同一个类型，UI 只翻译文案）。
 *
 * [deleted] 与 [alreadyAbsent] 都属于"目标状态已达成"，但分开统计让用户能看出差别；
 * [failed] 意味着**记录与阅读进度已保留**，文件可能仍存在。
 *
 * [sharedReference] / [busy] 是第二轮新增的两个拒绝原因：
 *  - `sharedReference`：同一路径还被别的记录引用，删文件会连带破坏那条记录；
 *  - `busy`：已有批次在跑（用户快速连点），本次**没有执行任何操作**。
 */
data class ShelfActionResult(
    val deleted: Int = 0,
    val alreadyAbsent: Int = 0,
    val refused: Int = 0,
    val failed: Int = 0,
    val sharedReference: Int = 0,
    val busy: Boolean = false,
    val removed: Int = 0,
) {
    /** 真正产生效果的条目数（移除 or 文件确实不在了）。 */
    val succeeded: Int get() = removed + deleted + alreadyAbsent

    val hasFailure: Boolean get() = failed > 0 || refused > 0 || sharedReference > 0
}
