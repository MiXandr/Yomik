package eu.kanade.tachiyomi.ui.dashboard

import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.data.comic.ComicLibraryScanner
import eu.kanade.tachiyomi.data.comic.LocalComicOpenGuard
import eu.kanade.tachiyomi.data.comic.LocalComicOpenTarget
import eu.kanade.tachiyomi.data.library.HiddenSpaceFilter
import eu.kanade.tachiyomi.data.novel.NovelLibraryScanner
import eu.kanade.tachiyomi.data.novel.NovelLibraryState
import eu.kanade.tachiyomi.data.novel.NovelLibraryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.stats.interactor.GetReadingStats
import tachiyomi.domain.stats.model.ReadingStats
import tachiyomi.domain.stats.repository.ReadingSessionRepository
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 仪表盘 ViewModel。
 *
 * 硬性约束（spec §4）：
 *  - **所有查询都在 [Dispatchers.IO] 上跑**，主线程只做赋值；
 *  - **分块容错**：每个数据块各自 try/catch，某一块失败只把该块置为 null（UI 显示空态），
 *    绝不让整页崩溃；
 *  - **不写死任何数字**：所有值都来自真实数据源，无数据显示空态；
 *  - 阅读统计**只**依赖 [GetReadingStats] / [ReadingStats]（禁止自己算日统计）。
 *
 * 扫描器状态只被读取；唯一的自动扫描是**仪表盘首次构建时按扫描器限流补扫一次**
 * （见 [autoScanComicsIfNeeded] / [autoScanNovelsIfNeeded]），保证启动页不会在书架已有
 * 文件时长期显示空块。用户显式点「重新扫描」仍走 [rescan]。
 */
class DashboardViewModel(
    private val getReadingStats: GetReadingStats = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val historyRepository: HistoryRepository = Injekt.get(),
    private val novelLibraryStore: NovelLibraryStore = Injekt.get(),
    private val novelScanner: NovelLibraryScanner = Injekt.get(),
    private val comicScanner: ComicLibraryScanner = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val localComicOpenGuard: LocalComicOpenGuard = Injekt.get(),
    private val getHiddenSpaceIds: GetHiddenSpaceIds = Injekt.get(),
    /** 阅读会话日志：订阅它的变更流，使统计块在阅读后即时刷新（见 observeReadingSessionChanges）。 */
    private val readingSessionRepository: ReadingSessionRepository = Injekt.get(),
) : StateViewModel<DashboardState>(DashboardState.Loading) {

    /**
     * 扫描器没有对外的 lastScanAt（两者都是 private），因此这里只记录**本进程内观测到**
     * 的扫描完成时刻；没观测到就保持 null，UI 显示「未知」而不是编造一个时间。
     */
    private val comicLastScanAt = MutableStateFlow<Long?>(null)
    private val novelLastScanAt = MutableStateFlow<Long?>(null)

    private val comicScanning = MutableStateFlow(false)
    private val novelPhase = MutableStateFlow<ScanPhase>(ScanPhase.IDLE)

    init {
        observeScannerStates()
        refresh()
        observeNovelBlocks()
        observeComicBlocks()
        observeReadingSessionChanges()
        autoScanComicsIfNeeded()
        autoScanNovelsIfNeeded()
    }

    /**
     * 冷启动自动补一次漫画扫描。
     *
     * 旧行为只有打开「本地漫画」Tab 才会触发首次扫描；而 App 的启动页是仪表盘，
     * 首次安装/导入后直接停在仪表盘的用户会看到「My comic library: Your library is empty」，
     * 即使 comic/ 里已经有文件。这里在仪表盘首次构建时按 [ComicLibraryScanner.shouldAutoScan]
     * 限流补扫一次，扫描完成后由 [observeComicBlocks] 的订阅就地刷新。
     */
    private fun autoScanComicsIfNeeded() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!comicScanner.shouldAutoScan()) return@launch
            runCatching { comicScanner.scan(silent = true) }
                .onFailure { logcat(LogPriority.ERROR, it) { "Dashboard: startup comic scan failed" } }
        }
    }

    /** 与漫画同理：启动页是仪表盘，小说书架不能在用户打开「小说」Tab 之前一直显示为空。 */
    private fun autoScanNovelsIfNeeded() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!novelScanner.shouldAutoScan()) return@launch
            runCatching { novelScanner.scan(silent = true) }
                .onFailure { logcat(LogPriority.ERROR, it) { "Dashboard: startup novel scan failed" } }
        }
    }

    /**
     * 漫画块响应式更新（修复"书库已有漫画、仪表盘仍显示 Your library is empty"）。
     *
     * 实测：冷启动时 `refresh()` 常早于 `ComicLibraryScanner` 首次扫描完成，漫画块被快照成
     * 空；小说块有 [observeNovelBlocks] 订阅所以会自愈，漫画块没有订阅、永远不会更新，
     * 直到用户重新进入仪表盘或下拉刷新。这里订阅书架 Flow，扫描新增/删除/读完章节后
     * 就地重算漫画统计与「继续阅读（漫画）」。
     */
    private fun observeComicBlocks() {
        viewModelScope.launch(Dispatchers.IO) {
            getLibraryManga.subscribe().collectLatest { library ->
                val hiddenComicIds = runCatching { getHiddenSpaceIds.comicIdsSnapshot() }
                    .getOrDefault(emptySet())
                val local = library
                    .filter { it.manga.isLocal() }
                    .filterNot { it.manga.id in hiddenComicIds }
                val summary = summarizeComics(local)
                val continueComics = runCatching { loadContinueComics(hiddenComicIds) }.getOrNull()
                mutableState.update { current ->
                    (current as? DashboardState.Success)?.copy(
                        comicLibrary = summary,
                        continueComics = continueComics ?: current.continueComics,
                    ) ?: current
                }
            }
        }
    }

    /**
     * 阅读统计的响应式刷新（修复"今日时长停在旧值 / 今日与累计对不上"）。
     *
     * ## 修复的真实缺陷
     *
     * `ReadingSessionRepository.observeChanges()` 的文档写着
     * 「Emits whenever a new session row is written, **so the dashboard can refresh itself**」，
     * 实现层（`ReadingSessionRepositoryImpl`）也确实在每次 `insertAll` 成功后
     * `tryEmit(Unit)` —— 但**全仓没有任何订阅者**（grep `observeChanges` 只命中定义、实现、
     * 以及测试里的假实现）。也就是说这条刷新通道从头到尾没有接线。
     *
     * 后果正是用户报告的现象：
     *  - 仪表盘的 `refresh()` 只在 ViewModel 构造、下拉刷新、以及"再次点击仪表盘 Tab"时执行；
     *  - 阅读会话是**分段写入**的（心跳 60 秒一段、离屏时结算），读完回到仪表盘时，
     *    如果用户没有下拉，`todayMs` / `totalMs` 仍是**进入阅读器之前**的快照；
     *  - 而 `totalMs` 里还含着历史基线，两者来自同一快照但**不同的数据来源**，
     *    于是"今日很小、累计很大"，看起来像两个数字互相矛盾。
     *
     * 现在订阅这条变更流：每写完一批会话行就重算一次统计块。
     *
     * ## 为什么只重算统计块
     *
     * `loadContent()` 会重查书库、扫描状态、继续阅读等全部数据 —— 一次阅读会话写入就触发
     * 全量重查属于明显的浪费（心跳每 60 秒一次）。这里只调 `getReadingStats.await()`
     * 并就地替换 `readingStats` 一个字段，其余块保持不变。
     *
     * ## 并发与节流
     *
     * `collectLatest`：新的写入事件到来时取消上一次尚未完成的重算，避免积压。
     * 重算本身是两条聚合 SQL（按天分组 + 计数），在 IO 上执行，开销与刷新频率都远低于
     * 一次 UI 重组；`MutableSharedFlow` 的 `replay = 1` 保证订阅后立刻拿到一次，
     * 因此这里不会漏掉"订阅之前刚写过的那一批"。
     */
    private fun observeReadingSessionChanges() {
        viewModelScope.launch(Dispatchers.IO) {
            readingSessionRepository.observeChanges().collectLatest {
                // 取隐藏空间快照，与 loadContent 使用**同一口径**，否则刷新后数字会跳变。
                val hiddenNovelIds = runCatching { getHiddenSpaceIds.novelIdsSnapshot() }.getOrDefault(emptySet())
                val hiddenComicIds = runCatching { getHiddenSpaceIds.comicIdsSnapshot() }.getOrDefault(emptySet())
                val stats = runCatching {
                    getReadingStats.await(
                        excludedNovelIds = hiddenNovelIds,
                        excludedComicIds = hiddenComicIds,
                    )
                }.getOrNull() ?: return@collectLatest
                mutableState.update { current ->
                    (current as? DashboardState.Success)?.copy(readingStats = stats) ?: current
                }
            }
        }
    }

    /**
     * 小说块响应式更新（修复"冷启动首屏书架空块不自愈"）。
     *
     * [loadContent] 是一次性快照：App 启动预热链把 [NovelLibraryStore] 排在最后
     * （NetworkHelper → SourceManager → Database → … → Store），冷启动时仪表盘的
     * `refresh()` 常在 Store 的首次 DB 发射**之前**执行 —— 旧实现读 `.value` 拿到空列表，
     * 首屏「我的小说 / 继续阅读（小说）」渲染成空块，且没有流订阅、永不自愈，用户必须
     * 手动下拉才恢复（"启动后看到空的，刷新一次才有"的典型形态）。
     *
     * 这里订阅 Store 的快照流：每次 DB 快照变化就地重算两个**纯内存**的小说块（无 DB
     * 查询；隐藏空间 id 快照是单条索引查询），竞态自然收敛，扫描新增的书也会即时反映。
     */
    private fun observeNovelBlocks() {
        viewModelScope.launch(Dispatchers.IO) {
            novelLibraryStore.novels.collect { novels ->
                val hiddenNovelIds = runCatching { getHiddenSpaceIds.novelIdsSnapshot() }.getOrDefault(emptySet())
                val visible = HiddenSpaceFilter.excludingHidden(novels, hiddenNovelIds)
                mutableState.update { current ->
                    (current as? DashboardState.Success)?.copy(
                        novelLibrary = summarizeNovels(visible),
                        continueNovels = toContinueNovels(visible),
                    ) ?: current
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            mutableState.update { current ->
                (current as? DashboardState.Success)?.copy(refreshing = true) ?: DashboardState.Loading
            }
            try {
                val content = loadContent()
                mutableState.value = content.copy(refreshing = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Dashboard: refresh failed" }
                mutableState.update { current ->
                    (current as? DashboardState.Success)?.copy(refreshing = false) ?: current
                }
            }
        }
    }

    /** 用户显式触发的重新扫描（漫画 + 小说各自真实扫描一次），完成后刷新数据。 */
    fun rescan() {
        viewModelScope.launch {
            mutableState.update { current ->
                (current as? DashboardState.Success)?.copy(refreshing = true) ?: DashboardState.Loading
            }
            try {
                // 扫描器自身保证并发去重与异常不抛出（失败经 state 暴露）。
                runCatching { comicScanner.scan(silent = false) }
                    .onFailure { logcat(LogPriority.ERROR, it) { "Dashboard: comic rescan failed" } }
                runCatching { novelScanner.scan() }
                    .onFailure { logcat(LogPriority.ERROR, it) { "Dashboard: novel rescan failed" } }
                val content = loadContent()
                mutableState.value = content.copy(refreshing = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Dashboard: rescan failed" }
                mutableState.update { current ->
                    (current as? DashboardState.Success)?.copy(refreshing = false) ?: current
                }
            }
        }
    }

    /**
     * 「继续阅读（漫画）」点击的打开目标判定。
     *
     * 本地漫画必须走 [LocalComicOpenGuard]（与书架点击同一套有效章节自愈规则），否则文件
     * 被删除/改名/移动后直接进 Reader 会报「未找到章节」；解析不到时退回详情页而不是直达。
     */
    suspend fun resolveComicOpen(mangaId: Long, chapterId: Long): ComicOpenTarget =
        withContext(Dispatchers.IO) {
            try {
                val manga = getManga.await(mangaId) ?: return@withContext ComicOpenTarget.Unavailable
                if (!manga.isLocal()) {
                    return@withContext ComicOpenTarget.ReadChapter(mangaId, chapterId)
                }
                // 本地漫画：「继续阅读」记录的章节优先，但必须先过文件新鲜度守卫。
                val chapter = getChapter.await(chapterId)
                if (chapter != null) {
                    val resolved = localComicOpenGuard.resolveChapter(manga, chapter)
                    if (resolved != null) {
                        return@withContext ComicOpenTarget.ReadChapter(mangaId, resolved.id)
                    }
                }
                // 该章确实打不开：让步到「整本打开方式」判定（1 章直达 / 0 或 >=2 章进详情）。
                when (val target = localComicOpenGuard.resolveEntry(manga)) {
                    is LocalComicOpenTarget.ReadChapter ->
                        ComicOpenTarget.ReadChapter(mangaId, target.chapter.id)
                    LocalComicOpenTarget.OpenChapterSelector -> ComicOpenTarget.OpenDetail(mangaId)
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Dashboard: resolve comic open failed (manga=$mangaId)" }
                ComicOpenTarget.Unavailable
            }
        }

    // --- 数据加载 ---------------------------------------------------------

    private suspend fun loadContent(): DashboardState.Success = withContext(Dispatchers.IO) {
        // 隐藏空间成员身份：所有普通展示/统计块的**统一**排除口径。
        // 取一次快照供本轮所有块使用，避免逐块查询导致数值来自不同时刻。
        val hiddenNovelIds = runCatching { getHiddenSpaceIds.novelIdsSnapshot() }.getOrDefault(emptySet())
        val hiddenComicIds = runCatching { getHiddenSpaceIds.comicIdsSnapshot() }.getOrDefault(emptySet())

        val novels = try {
            novelLibraryStore.novels.value
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Dashboard: novel store unavailable" }
            null
        }

        // 普通仪表盘只看「不在隐藏空间里」的书。
        val visibleNovels = novels?.let { HiddenSpaceFilter.excludingHidden(it, hiddenNovelIds) }

        DashboardState.Success(
            readingStats = loadBlock("reading stats") {
                getReadingStats.await(
                    excludedNovelIds = hiddenNovelIds,
                    excludedComicIds = hiddenComicIds,
                )
            },
            comicLibrary = loadBlock("comic library") { loadComicLibrary(hiddenComicIds) },
            novelLibrary = visibleNovels?.let { summarizeNovels(it) },
            continueComics = loadBlock("continue comics") { loadContinueComics(hiddenComicIds) },
            continueNovels = visibleNovels?.let { toContinueNovels(it) },
            comicScan = comicScanStatus(),
            novelScan = novelScanStatus(),
            novelRootUri = try {
                novelScanner.getRootUri()
            } catch (e: Exception) {
                ""
            },
            refreshing = false,
        )
    }

    /** 分块容错：单块异常只降级该块（返回 null → UI 空态），不传播到整页。 */
    private suspend fun <T> loadBlock(name: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e) { "Dashboard: block '$name' failed, degrading to empty state" }
        null
    }

    private suspend fun loadComicLibrary(hiddenComicIds: Set<Long>): ComicLibrarySummary {
        // 只数本地漫画（LocalSource），与「本地漫画」Tab 口径一致；
        // GetLibraryManga 已带 totalChapters/readCount，避免再逐本查章节。
        // 隐藏空间里的漫画同样必须排除（普通统计只看普通书架）。
        val localManga = getLibraryManga.await()
            .filter { it.manga.isLocal() }
            .filterNot { it.manga.id in hiddenComicIds }
        return summarizeComics(localManga)
    }

    private suspend fun loadContinueComics(hiddenComicIds: Set<Long>): List<ContinueComic> {
        // getHistory("") 只返回每本漫画「最近一次」的章节行，且按 readAt 倒序 —— 正是继续阅读需要的。
        // 但它**不过滤来源**，电脑漫画（YACReader 远程）的历史行也会出现在里面，
        // 所以必须先在数据来源层按 mangas.source 剔除，再截断（顺序见 ContinueComicsSourceFilter）。
        // 隐藏空间里的漫画同理：先剔除、后截断（否则它会先占掉展示名额）。
        val history = historyRepository.getHistory("").first()
        val localOnly = ContinueComicsSourceFilter.localOnly(history, Int.MAX_VALUE)
        val visible = if (hiddenComicIds.isEmpty()) {
            localOnly
        } else {
            localOnly.filterNot { it.mangaId in hiddenComicIds }
        }
        return visible.take(CONTINUE_LIMIT)
            .map { item ->
                ContinueComic(
                    mangaId = item.mangaId,
                    chapterId = item.chapterId,
                    title = item.title,
                    chapterNumber = item.chapterNumber,
                    readAt = item.readAt?.time,
                    cover = item.coverData,
                )
            }
    }

    private fun summarizeComics(list: List<LibraryManga>): ComicLibrarySummary {
        var totalChapters = 0L
        var readChapters = 0L
        var inProgress = 0
        var completed = 0
        var missing = 0
        for (item in list) {
            totalChapters += item.totalChapters
            readChapters += item.readCount
            when {
                item.totalChapters <= 0L -> missing++
                item.readCount >= item.totalChapters -> completed++
                item.readCount > 0L -> inProgress++
            }
        }
        return ComicLibrarySummary(
            totalEntries = list.size,
            totalChapters = totalChapters,
            readChapters = readChapters,
            inProgress = inProgress,
            completed = completed,
            missingChapters = missing,
        )
    }

    private fun summarizeNovels(novels: List<Novel>): NovelLibrarySummary {
        var totalChapters = 0L
        var inProgress = 0
        var completed = 0
        var favorites = 0
        var missing = 0
        for (novel in novels) {
            totalChapters += novel.chapterCount
            if (novel.favorite) favorites++
            when {
                novel.chapterCount <= 0L -> missing++
                novel.readingStatus == ReadingStatus.COMPLETED || novel.completedAt != null -> completed++
                novel.lastReadAt != null || novel.readingProgress > 0.0 -> inProgress++
            }
        }
        return NovelLibrarySummary(
            totalNovels = novels.size,
            totalChapters = totalChapters,
            inProgress = inProgress,
            completed = completed,
            favorites = favorites,
            missingChapters = missing,
        )
    }

    private fun toContinueNovels(novels: List<Novel>): List<ContinueNovel> = novels
        .filter { it.lastReadAt != null }
        .sortedByDescending { it.lastReadAt }
        .take(CONTINUE_LIMIT)
        .map { ContinueNovel(novel = it) }

    // --- 扫描状态（只读观测） ---------------------------------------------

    private fun observeScannerStates() {
        viewModelScope.launch {
            comicScanner.scanning.collect { scanning ->
                if (comicScanning.value && !scanning) {
                    // 观测到一轮扫描结束：记录本进程内的完成时刻。
                    comicLastScanAt.value = System.currentTimeMillis()
                }
                comicScanning.value = scanning
                publishScanStatus()
            }
        }
        viewModelScope.launch {
            novelScanner.state.collect { state ->
                if (state is NovelLibraryState.Scanning) {
                    novelPhase.value = ScanPhase.SCANNING
                } else if (state is NovelLibraryState.Idle && state.lastScan != null) {
                    if (novelPhase.value == ScanPhase.SCANNING) {
                        novelLastScanAt.value = System.currentTimeMillis()
                    }
                    novelPhase.value = ScanPhase.IDLE
                } else {
                    novelPhase.value = when (state) {
                        is NovelLibraryState.Idle -> ScanPhase.IDLE
                        NovelLibraryState.Scanning -> ScanPhase.SCANNING
                        NovelLibraryState.NoRootDirectory -> ScanPhase.NO_ROOT
                        NovelLibraryState.NoNovelDirectory -> ScanPhase.NO_NOVEL_DIR
                        NovelLibraryState.Error -> ScanPhase.ERROR
                    }
                }
                publishScanStatus()
            }
        }
    }

    private fun publishScanStatus() {
        mutableState.update { current ->
            val success = current as? DashboardState.Success ?: return@update current
            success.copy(
                comicScan = ScanStatus(
                    phase = if (comicScanning.value) ScanPhase.SCANNING else ScanPhase.IDLE,
                    lastScanAt = comicLastScanAt.value,
                ),
                novelScan = ScanStatus(
                    phase = novelPhase.value,
                    lastScanAt = novelLastScanAt.value,
                ),
            )
        }
    }

    private fun comicScanStatus(): ScanStatus = ScanStatus(
        phase = if (comicScanner.scanning.value) ScanPhase.SCANNING else ScanPhase.IDLE,
        lastScanAt = comicLastScanAt.value,
    )

    private fun novelScanStatus(): ScanStatus = ScanStatus(
        phase = novelPhase.value,
        lastScanAt = novelLastScanAt.value,
    )

    private companion object {
        /** 继续阅读每组最多展示数量（真实数据，仅做展示截断）。 */
        const val CONTINUE_LIMIT = 6
    }
}

/** 「继续阅读（漫画）」点击后的打开目标。 */
sealed interface ComicOpenTarget {
    data class ReadChapter(val mangaId: Long, val chapterId: Long) : ComicOpenTarget
    data class OpenDetail(val mangaId: Long) : ComicOpenTarget
    data object Unavailable : ComicOpenTarget
}
