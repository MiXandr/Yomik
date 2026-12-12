package eu.kanade.tachiyomi.data.comic

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.core.archive.archiveReader
import mihon.core.common.extensions.EMPTY
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.source.local.LocalChaptersUnavailableException
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.isDirectoryComicPageName
import eu.kanade.tachiyomi.source.remote.RemoteMangaSource
import eu.kanade.tachiyomi.data.library.ScanDiscoveredItem
import eu.kanade.tachiyomi.data.library.ScanNotificationCenter
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.InputStream
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder

/**
 * 本地漫画自动扫描器（与小说相同的逻辑）：扫描「本地阅读库」根的 `comic/` 目录，
 * 把其中一级目录（目录漫画）与受支持的漫画文件（单文件漫画，含根目录直接放的 zip/cbz）
 * 自动加入 本地书架（source = LocalSource.ID、favorite = true），无需用户手动添加；
 * 目录中已不存在的漫画自动从书架移除（文件删除后刷新即消失）。
 *
 * **封面预提取**：扫描新增/补封面对目录或文件提取第一张图片写入本地封面
 * （目录条目 → `<comic/条目>/cover.jpg`，旧版路径；根目录单文件条目 →
 * app 私有 `cacheDir/local_covers/`，URI 以 file:// 供 Coil 加载），使书架网格
 * 打开即有图片封面，无需先进详情页。
 *
 * 与小说一致：打开本地漫画 tab 后台静默扫描、增量更新；已存在非书架记录自动置书架；
 * 删除保护（comic 为空或 root 刚切换不清理）。
 */
class ComicLibraryScanner(
    private val context: Context,
    private val localLibraryRoot: LocalLibraryRoot,
    private val mangaRepository: MangaRepository,
    private val coverManager: LocalCoverManager,
    private val sourceManager: SourceManager,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val chapterRepository: ChapterRepository,
) {

    /** 是否正在扫描（自动或手动）；同一时刻只允许一个扫描在跑（并发去重守卫）。 */
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    /** 新增内容通知中心（与小说共用，见 [ScanNotificationCenter]）。 */
    private val notificationCenter: ScanNotificationCenter by lazy { Injekt.get() }

    /** 手动刷新专用指示器：仅手动扫描（silent=false）时点亮，供 UI 跟随真实扫描完成复位。 */
    private val _manuallyScanning = MutableStateFlow(false)
    val isManuallyScanning: StateFlow<Boolean> = _manuallyScanning.asStateFlow()

    /** 最近一次扫描完成的时间戳；自动扫描据此限流（与小说一致：冷启动扫一次 + 每 5 分钟）。 */
    @Volatile
    private var lastScanAt = 0L

    /** 自动扫描是否被允许：距上次扫描超过 [AUTO_SCAN_INTERVAL_MS] 才允许（手动刷新不受限）。 */
    fun shouldAutoScan(): Boolean = System.currentTimeMillis() - lastScanAt >= AUTO_SCAN_INTERVAL_MS

    /**
     * 扫描本地漫画目录并同步书架。兼容自动/手动两种入口：
     * - 并发保护：已有一个扫描在跑时直接返回，绝不重复启动多个扫描任务；
     * - 手动刷新（silent=false）：点亮 [isManuallyScanning]，等真实扫描完成后（含成功/失败/取消）
     *   才复位，供 UI 下拉指示器对账实际业务完成，不用 delay/假状态伪造；
     * - 自动扫描（silent=true）建议先经 [shouldAutoScan] 限流。
     *
     * ## 手动刷新必须产生一次新鲜扫描（本轮修复）
     *
     * 旧实现手动刷新在并发时只是"等待在跑扫描结束然后返回"——自己不扫。如果用户的新文件
     * 是在在跑扫描的枚举点**之后**落盘的，这次刷新结束后新书依然不出现，必须再拉一次
     * （此时无扫描在跑才会真的扫）。与小说端同样的"浪费一次刷新"体验。现在手动请求
     * 等待后**重取快照补扫一次**（循环重试 CAS），保证手动刷新结束后书架反映当前磁盘状态。
     *
     * @param forceFull 强制对每个条目做完整校验（忽略 P1-5 的增量跳过）。
     *   默认 false；只有诊断/基准测量需要，用户路径不传。
     */
    suspend fun scan(silent: Boolean = true, forceFull: Boolean = false) {
        // 原子抢占：并发多次调用只有一个能成功置位。
        // 手动（silent=false）抢不到就等在跑的结束，然后循环重试，直到自己拿到扫描权
        // 并跑一次新鲜扫描；自动（silent=true）保持既有语义：与在跑任务合并（跳过）。
        while (!_scanning.compareAndSet(false, true)) {
            if (silent) {
                logcat(LogPriority.INFO) { "ComicScanner: already scanning, skip" }
                return
            }
            logcat(LogPriority.INFO) { "ComicScanner: manual refresh waits for in-flight scan, then rescans" }
            try {
                _manuallyScanning.value = true
                _scanning.first { !it }
            } finally {
                _manuallyScanning.value = false
            }
        }
        if (!silent) _manuallyScanning.value = true
        try {
            val deletionPaused = scanInternal(allowReshelf = !silent, forceFullSync = forceFull)
            // root 指针推进：**未暂停**时才把当前 root 记为"上次扫描的 root"。
            //
            // D-02 / C-02：暂停期间故意不推进 —— 让下一轮扫描仍然看到
            // rootChanged = true，继续保护旧库。暂停状态本身也是持久化的
            // （`LocalLibraryRoot.isDeletionPaused()`），进程被杀/重启后行为一致。
            // 与小说共享同一组 pref：两个键在同一次原子提交里更新。
            if (!deletionPaused) {
                localLibraryRoot.recordScanOutcome(
                    scannedRoot = localLibraryRoot.getRootUri(),
                    pauseDeletion = false,
                )
            } else {
                logcat(LogPriority.INFO) {
                    "ComicScanner: deletion paused; keeping lastScannedRootUri at the previous root"
                }
            }
            // 只记录成功扫描的时间：失败/取消不抑制自动扫描限流（与小说一致）。
            lastScanAt = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "ComicScanner: scan failed" }
        } finally {
            _scanning.value = false
            if (!silent) _manuallyScanning.value = false
        }
    }

    /** 解除删除暂停（用户显式「清空索引」/ 确认导入旧库后）。与小说同一套持久化状态。 */
    fun unpauseDeletion() {
        localLibraryRoot.clearDeletionPause()
        logcat(LogPriority.INFO) { "ComicScanner: deletion pause cleared by explicit user action" }
    }

    fun isDeletionPaused(): Boolean = localLibraryRoot.isDeletionPaused()

    /**
     * @param allowReshelf 是否把「磁盘上仍存在、但已移除书架」的漫画重新置回书架。
     *   只在用户主动刷新（silent=false）时为 true：静默自动扫描若也恢复，
     *   「移除书架」的书会在几分钟后自己回到书架，语义失效。
     * @return 本轮结束时删除是否处于暂停状态（true = 调用方**不得**推进 lastScannedRootUri）。
     */
    private suspend fun scanInternal(allowReshelf: Boolean, forceFullSync: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        // 漫画目录自动创建：与小说一致，先幂等创建 comic/ 目录再扫描。
        // 否则纯漫画用户（从未打开过小说页）comic/ 不存在 → getComicDirectory() 返回 null →
        // 静默 return，书架永远为空（直到误打误撞打开过一次小说页）。
        localLibraryRoot.ensureDirectories()
        // 远程漫画（电脑漫画）不显示在本地书架：历史 favorite=true 的记录统一解除收藏
        // （阅读不依赖 favorite；书架只保留本地漫画）。
            try {
                val remoteFavorites = mangaRepository.getFavoritesBySourceId(RemoteMangaSource.ID).first()
                if (remoteFavorites.isNotEmpty()) {
                    mangaRepository.updateAll(remoteFavorites.map { MangaUpdate(id = it.id, favorite = false) })
                    logcat(LogPriority.INFO) { "ComicScanner: removed ${remoteFavorites.size} remote manga from library shelf" }
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "ComicScanner: remote favorite cleanup failed" }
            }

            val comicDir = localLibraryRoot.getComicDirectory()
                ?: return@withContext localLibraryRoot.isDeletionPaused()
            // P1-5：文件系统调用计数（诊断/基准用）。**每轮都重置** —— 计数器只在
            // 本轮扫描内累计，日志里那一行就是这一轮的绝对开销（不是历史累加）。
            ComicScanMetrics.reset()
            val scanStartedAtNs = System.nanoTime()
            // 先拿全量本地漫画行：一级目录的「是否仍是漫画目录」判定要用上次记录（见下）。
            val allLocalForListing = runCatching { mangaRepository.getAllMangaBySource(LocalSource.ID).first() }
                .getOrElse { emptyList() }
            val statByUrl = allLocalForListing.associateBy { it.url }
            // 本轮"廉价统计量"缓存：每个条目每轮**只探测一次**（isDirectory + mtime 两次调用），
            // 由列表阶段的 type 探测与这里的 mtime 组成；任何写入封面之后再失效重探一次。
            //
            // 为什么必须缓存：不缓存的话，同一条目在同一轮里会被列表判定、快照补封面判定、
            // 深层巡检判定、最终记录各查一遍（本轮实测 stat 反而从 9000 涨到 12000）——
            // 省下昂贵调用却把廉价调用翻倍，等于没优化。
            val statCache = HashMap<String, ComicScanIncremental.EntryStat>()
            // 本轮"封面是否有效"缓存：同一条目每轮只查一次（快照循环先查，深层巡检复用），
            // 否则同一轮会对同一封面查两遍（实测 coverCheck 从 3000 翻到 6000）。
            val coverCache = HashMap<String, Boolean>()
            // C-01：本轮无法确认内容的一级条目（目录读不到）。它们会**留在** snapshot 里
            // （因此不会被删除），同时这里记下来用于日志与"本轮不清理"的判定。
            val unverifiedDirs = mutableSetOf<String>()
            ComicScanMetrics.listFilesCall()
            // C-01：`comic/` 本身枚举失败时，本轮**没有任何删除证据**：
            // `snapshot` 会变成空列表，而下游 `deleteLocalMangaNotInUrls` 会认为
            // 磁盘上所有漫画都没了，把全部本地漫画行（含章节、收藏、进度）删干净。
            // 直接放弃本轮扫描，保持索引原样，等下次再试。
            val dirs = try {
                comicDir.listFiles()?.toList()
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) {
                    "ComicScanner: cannot list the comic directory; skipping this scan to protect existing rows"
                }
                null
            }
            if (dirs == null) return@withContext localLibraryRoot.isDeletionPaused()
            for (entry in dirs) {
                val name = entry.name ?: continue
                ComicScanMetrics.statCall()
                val isDir = entry.isDirectory
                val size = if (isDir) {
                    -1L
                } else {
                    ComicScanMetrics.statCall()
                    runCatching { entry.length() }.getOrDefault(-1L)
                }
                statCache[name] = ComicScanIncremental.EntryStat(
                    isDirectory = isDir,
                    size = size,
                    mtime = cheapMtime(entry),
                )
            }
            val snapshot = dirs
                .filter { !it.name.orEmpty().startsWith('.') }
                // 一级目录只有在确实含可阅读内容时才视为漫画：目录内（递归至多 2 层）存在受支持
                // 的归档/epub 或图片即算；空目录/纯元数据目录（如只有 ComicInfo.xml、readme.txt）
                // 不误入库（Phase 3-C 之后新增的「纯图片目录漫画」需求：目录直接放图片即可阅读）。
                //
                // P1-5：这里原本**每轮对每个目录**都枚举内容（数千次 listFiles）。现在先看上次
                // 记录的条目状态——「上次已确认是漫画目录 且 目录 mtime 没变」就直接信任
                // （子项增删/改名必然改 mtime，所以不会漏掉变成空目录/新增内容的情况）；
                // 否则老实重算。forceFull 时一律重算，供基准对比。
                //
                // C-01（同 D-01）：枚举失败 ≠ 目录里没有漫画。`isComicContentDir` 返回
                // [ContentDirVerdict.UNKNOWN] 的条目必须**继续留在快照里**，否则它会被
                // 下游 `deleteLocalMangaNotInUrls` 当成"已从磁盘删除"，连带删除整本漫画的
                // 章节行、收藏与阅读进度。
                .filter { entry ->
                    val name = entry.name.orEmpty()
                    val stat = statCache[name]
                    if (stat != null && stat.isDirectory) {
                        val recorded = statByUrl[name]?.let { ComicScanIncremental.decode(it.memo) }
                        val trusted = !forceFullSync &&
                            ComicScanIncremental.canTrustContentDirVerdict(recorded, stat.mtime)
                        if (trusted) {
                            true
                        } else {
                            when (contentDirVerdict(entry)) {
                                ContentDirVerdict.CONTENT -> true
                                // 读不到：按"仍然存在"处理（保守原则，见 D-01/C-01）。
                                ContentDirVerdict.UNKNOWN -> {
                                    unverifiedDirs += name
                                    true
                                }
                                ContentDirVerdict.NO_CONTENT -> false
                            }
                        }
                    } else {
                        // 文件条目：Archive.isSupported 是纯名字判定，不碰文件系统；
                        // 但归档本身打不开仍要留在快照里（章节同步会单独处理），
                        // 因此这里只按"是不是受支持的扩展名"决定，语义不变。
                        Archive.isSupported(entry)
                    }
                }
                .mapNotNull { it.name }
                .distinct()
            // 一级条目按名索引：插入循环按名查 entry 从 O(n) 线性搜索降为 O(1)
            // （dirs 为空时构建空 Map 也无害）。
            val dirsByName = dirs.associateBy { it.name }

            // 一轮扫描只查一次全量本地漫画，供移动匹配 / 快照循环 / 深层巡检复用
            // （原实现：快照每条目 1 次存在性查询 + 移动匹配与深层巡检各 1 次全量查询 =
            // 一轮扫描 N+2 次 DB 查询；现收敛为 1 次，新插入行由 insertNetworkManga 的
            // 返回值并入，深层巡检同步可见）。
            val allLocal = allLocalForListing
            val byUrl = allLocal.associateBy { it.url }.toMutableMap()

            // root 是否刚切换（删除保护依据）：与小说共享 lastScannedRootUri，首次/切换后为非当前值。
            // 提前到移动匹配处计算：root 切换时新 root 的条目与旧 root 行必然不是同一文件对象，
            // 不做移动匹配，也不清理（与删除保护一致）。
            val previousRoot = localLibraryRoot.getLastScannedRootUri()
            val rootChanged = previousRoot.isNotBlank() && previousRoot != localLibraryRoot.getRootUri()

            // D-02 / C-02：漫画侧此前**完全没有**删除暂停位，只有一个"快照非空 + root 未变"
            // 的弱保护；用户切 root 后不重启就会在第二轮删除旧库漫画行（收藏/章节/进度）。
            // 现在与小说共用同一套**持久化**暂停状态：
            //  - root 真正切换且有既有本地漫画 → 进入暂停并落盘（cross-process 有效）；
            //  - 暂停期间不清理、也不推进 lastScannedRootUri；
            //  - 只有用户显式「导入旧书库」/「清空索引」才解除。
            var deletionPaused = LocalLibraryRoot.shouldPauseDeletion(
                previousRoot = previousRoot,
                currentRoot = localLibraryRoot.getRootUri(),
                paused = localLibraryRoot.isDeletionPaused(),
                hasExistingRecords = allLocal.isNotEmpty(),
            )
            if (deletionPaused && !localLibraryRoot.isDeletionPaused()) {
                localLibraryRoot.recordScanOutcome(
                    scannedRoot = localLibraryRoot.getRootUri(),
                    pauseDeletion = true,
                )
                logcat(LogPriority.INFO) {
                    "ComicScanner: root changed to a new library; deletion paused (persisted) until " +
                        "the user imports the old library or clears the index"
                }
            }

            // 移动/重命名匹配（Phase 3-C-2，共同根因之一）：快照中「DB 没有的新条目」若与
            // 「DB 有但磁盘一级快照已消失的旧条目」fingerprint 相同（唯一候选），则判定为同一
            // 实际文件被移动/重命名 —— UPDATE 旧行 url 保留 _id（阅读进度/收藏/chapters 随
            // _id 与章节 url 前缀更新而保留），而不是 DELETE+INSERT 新建身份。
            // 复制不误判硬约束：旧 url 仍在快照中则不属于「消失」，不参与匹配（A/B 并存各自独立）。
            // 返回「新出现条目 url → 指纹」映射：插入循环复用，避免重复采样 I/O。
            val appearedFps = if (snapshot.isNotEmpty() && !rootChanged) {
                matchMovedMangas(comicDir, snapshot.toSet(), allLocal, byUrl)
            } else {
                emptyMap()
            }

            var added = 0
            var favored = 0
            var covers = 0
            // 本轮真正新入库的漫画（供「发现新内容」弹窗，与小说共用同一批次）。
            val discovered = mutableListOf<ScanDiscoveredItem>()
            var failed = 0
            // 本轮因「文件系统指纹未变化」跳过章节重枚举的漫画数（增量同步观测）。
            var skippedSync = 0
            // 本轮新入库的一级条目 url：其章节行尚未生成，深层巡检必须全量同步（不得跳过）。
            val addedUrls = mutableSetOf<String>()
            for (name in snapshot) {
                // 逐条目容错：单个条目异常（如归档损坏/权限问题）只跳过该条目，
                // 绝不能中断整个扫描——否则后续条目的封面提取/入库全部漏掉。
                try {
                    val entry = dirsByName[name]
                    val title = entry
                        ?.let { if (it.isDirectory) it.name.orEmpty() else it.nameWithoutExtension.orEmpty() }
                        ?: name
                    val existing = byUrl[name]
                    if (existing != null) {
                        if (!existing.favorite && allowReshelf) {
                            // 磁盘上仍存在、但被「移除书架」的书：**只在用户主动刷新/重新扫描时**
                            // 置回书架（需求：刷新后可重新识别并恢复）。保持 id/进度/章节不变。
                            //
                            // 为什么不在静默自动扫描里也这么做：自动扫描每 5 分钟跑一次，若也恢复，
                            // 用户刚「移除书架」的书会在几分钟内自己跳回书架，「移除」形同虚设。
                            // 显式刷新是用户的明确意图，才把它恢复。
                            mangaRepository.update(MangaUpdate(id = existing.id, favorite = true))
                            favored++
                        }
                        // 补封面：已入库但封面缺失/失效（如旧 root 的历史 URI）时重新提取一次。
                        // P1-5：`isCoverValid` 对 content:// 是一次 ContentResolver 查询，数千本时
                        // 每轮数千次。跳过条件与深层巡检同一口径（`canSkipUnchangedCheck`）：
                        // 增量状态一致 + 上次封面有效 → 不再逐本查询；否则老实校验。
                        if (entry != null && canSkipUnchangedCheck(existing, entry, forceFullSync, statCache[name], coverCache)) {
                            ComicScanMetrics.skippedFullCheck()
                        } else if (entry != null) {
                            ComicScanMetrics.fullCheck()
                            val coverOk = coverCache.getOrPut(existing.id.toString()) {
                                isCoverValid(existing.thumbnailUrl)
                            }
                            if (!coverOk) {
                                val sManga = SManga.create().apply {
                                    this.title = title
                                    url = name
                                    initialized = true
                                }
                                if (extractFirstPageCover(sManga, entry)) {
                                    mangaRepository.update(
                                        MangaUpdate(
                                            id = existing.id,
                                            thumbnailUrl = sManga.thumbnail_url,
                                            // 刷新 coverLastModified：让 Coil 的请求 key 变化、重新加载
                                            // 新封面（否则可能命中旧失败结果/旧占位缓存）。
                                            coverLastModified = System.currentTimeMillis(),
                                        ),
                                    )
                                    covers++
                                }
                            }
                        }
                    } else {
                        // 目录/文件里出现、书架里还没有的漫画：提取封面后直接加入书架显示。
                        val toInsert = SManga.create().apply {
                            this.title = title
                            url = name
                            initialized = true
                        }
                        val coverExtracted = entry != null && extractFirstPageCover(toInsert, entry)
                        if (coverExtracted) covers++
                        // 与“已有条目补封面”路径保持一致：入库时写入本条目当时的封面时戳，
                        // 避免新条目的 cover_last_modified=0（否则 Coil 请求 key 不含时戳，
                        // 同 url 封面后续重新提取时无法让缓存失效）。
                        mangaRepository.insertNetworkManga(
                            listOf(
                                toInsert.toDomainManga(LocalSource.ID).copy(
                                    favorite = true,
                                    coverLastModified = if (coverExtracted) System.currentTimeMillis() else 0L,
                                    // 指纹随新行入库（3-C-2）：本轮移动匹配已对新出现条目采样过
                                    // fingerprint（appearedFps），直接复用；无指纹（采样失败/纯目录空）
                                    // 时保持空 memo，后续移动退化为「删旧建新」的安全现状行为。
                                    memo = appearedFps[name]?.let { ComicFingerprint.withFsId(JsonObject.EMPTY, it) }
                                        ?: JsonObject.EMPTY,
                                ),
                            ),
                        ).forEach { inserted -> byUrl[inserted.url] = inserted }
                        addedUrls.add(name)
                        added++
                        discovered += ScanDiscoveredItem(
                            name = name,
                            isComic = true,
                            relativePath = name,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed++
                    logcat(LogPriority.WARN, e) { "ComicScanner: entry '$name' failed, skipping" }
                }
                // 每处理完一个条目让出 IO 线程，避免长扫描独占线程池（与小说 buildSnapshot 一致）。
                yield()
            }

            // 全量本地漫画巡检（含深层条目与【非收藏记录】——单行本/深层条目历史遗留 favorite=0
            // 会永久藏在家书架外，改名/覆盖安装后重新入库才显示；这里对磁盘上仍存在的记录：
            // 1) 自动置回书架（保持 id/进度不变）；2) 封面缺失/失效时补提。
            // 一级条目已在上方 snapshot 循环处理；此处兜底深层条目与纯容器文件夹递归。
            // 增量状态待写队列：只在「完整校验产生了新的统计量」时入队，批量写回，
            // 避免数千本每轮各写一次 DB（修复前根本没有这类写，不能引入新的写放大）。
            val pendingStatUpdates = mutableListOf<MangaUpdate>()
            try {
                // 复用本轮已加载/更新的 byUrl（含快照循环新插入的行），不再重复全量查询。
                for (manga in byUrl.values) {
                    try {
                        // 一级条目 O(1) 命中（P1-5）：url 不带 '/' 时就是 comic/ 下的一级名字，
                        // 直接查本轮快照索引，不再逐级 findFile（SAF 下每次 findFile 都是一次
                        // ContentResolver 查询，数千本时是数千次多余调用）。
                        val entry = dirsByName[manga.url] ?: resolveEntry(comicDir, manga.url)
                        // 磁盘上仍存在但不在书架（favorite=0）：**仅在用户主动刷新时**置回书架
                        // （与快照循环同一口径，见 allowReshelf 说明）。若记录在磁盘已不存在，
                        // 保持原状（favorite=0 的脏记录由 deleteLocalMangaNotInUrls 处理一级，深层留给
                        // 用户手动操作，避免误删用户历史数据）。
                        if (entry != null && !manga.favorite && allowReshelf) {
                            mangaRepository.update(MangaUpdate(id = manga.id, favorite = true))
                            favored++
                        }
                        if (entry == null) continue

                        // ---- P1-5：先做「廉价增量判定」，再决定要不要做昂贵的完整校验 ----
                        //
                        // 修复前：每一轮都对**每一本**重算指纹（文件要开流读头尾各 1KB；目录要
                        // listFiles + 逐个 length），再对**每一本**校验封面 URI（一次
                        // openFileDescriptor），数千本时每 5 分钟数万次文件系统调用。
                        //
                        // 现在：`entryStat` 只取 2~3 个真正廉价的属性（isDirectory / length /
                        // lastModified），与上次完整校验后写进 memo 的 `fs_stat` 比对：
                        //   一致 → 指纹不变、章节行不变、封面文件也没被删 → 跳过指纹重算、
                        //          封面校验与章节同步；仅 `fs_stat` 缺失时才补写一条（一次性）。
                        //   不一致 / 无记录 / 时间戳不可信（SAF 返回 0）→ 完整校验（原路径不变）。
                        // 新增/删除/重命名一级条目由每轮必做的 listFiles 快照发现，不依赖本判定；
                        // 目录 mtime 会随子项（章节归档/子目录/cover.jpg）增删改名而变化。
                        val recordedStat = ComicScanIncremental.decode(manga.memo)
                        val entryStat = statCache[manga.url] ?: cheapStat(entry)
                        // 本轮已确认封面有效（含快照循环查过的结果）：跳过下面完整校验里
                        // 重复的一次封面查询。用本轮缓存，保证同一条目每轮最多查一次。
                        var coverKnownValid = coverCache[manga.id.toString()] == true
                        val canSkipFullCheck = entryStat != null &&
                            manga.url !in addedUrls &&
                            canSkipUnchangedCheck(
                                manga = manga,
                                entry = entry,
                                forceFull = forceFullSync,
                                statHint = entryStat,
                                coverCache = coverCache,
                            ).also { coverKnownValid = coverKnownValid || coverCache[manga.id.toString()] == true }
                        if (canSkipFullCheck) {
                            skippedSync++
                            ComicScanMetrics.skippedFullCheck()
                            continue
                        }

                        // ---- 完整校验（与修复前等价的安全路径） ----
                        // 指纹回填（3-C-2）：磁盘上仍存在、memo 尚无 fs_id 的记录补写指纹，
                        // 使既有漫画（升级前入库、无指纹）也能参与未来的移动/重命名匹配，
                        // 否则重命名既有漫画会被当作删旧建新、丢失进度。只在缺失或算法版本
                        // 过旧（如目录指纹排除 App 自产 cover 文件后旧指纹需重算）时写一次，
                        // 其余 memo 字段保留。
                        // 章节行与文件系统对齐（共同根因修复）：磁盘上仍存在的漫画，用
                        // LocalSource 的章节生成逻辑拿当前文件系统章节列表，交给
                        // SyncChaptersWithSource 按 url 增删。删除残留的 stale 章节行
                        // （移出/删除/改名后的旧行点击会 "Chapter not found"、重启才恢复），
                        // 并为新出现的条目补齐章节行（否则单ZIP无章节行无法直达 Reader）。
                        // 指纹有效时先比对当前指纹——一致说明文件系统未变化、章节行不可能变，
                        // 跳过整轮章节重枚举（省去每章 ZIP 重开/目录扫描）。
                        // 指纹缺失/版本过旧：照旧回填 + 全量同步；本轮刚入库的条目（addedUrls）
                        // 章节行尚未生成，必须全量同步，不得因指纹一致而跳过。
                        var fsIdValid = false
                        // 本轮结束时 memo 里是否确实带着当前版本的指纹（含本轮刚回填的情况）。
                        // 只有它为 true，下一轮才允许跳过——否则移动/重命名匹配会失去基线。
                        var fingerprintPresent = false
                        // 本轮最终应落库的 memo（fs_id 可能刚写入，fs_stat 必须叠在它之上，
                        // 否则第二次写会用旧 memo 覆盖掉刚写好的 fs_id）。
                        var memoForStat: JsonObject = manga.memo
                        run {
                            val oldFsId = ComicFingerprint.readFsId(manga.memo)
                            fsIdValid = oldFsId != null && ComicFingerprint.isCurrentVersion(oldFsId)
                            fingerprintPresent = fsIdValid
                            if (!fsIdValid || manga.url in addedUrls) {
                                if (!fsIdValid) {
                                    val fp = computeFingerprint(entry)
                                    if (fp != null) {
                                        memoForStat = ComicFingerprint.withFsId(memoForStat, fp)
                                        mangaRepository.update(
                                            MangaUpdate(id = manga.id, memo = memoForStat),
                                        )
                                        // 刚回填成功 = 现在有基线了（下一轮可以跳过）。
                                        fingerprintPresent = true
                                    }
                                }
                                syncChaptersWithFileSystem(manga)
                            } else {
                                val currentFp = computeFingerprint(entry)
                                if (currentFp == null || currentFp.toString() != oldFsId.toString()) {
                                    val synced = syncChaptersWithFileSystem(manga)
                                    if (synced && currentFp != null) {
                                        // 指纹已变化且同步成功：写回新指纹，后续扫描继续走跳过路径
                                        memoForStat = ComicFingerprint.withFsId(memoForStat, currentFp)
                                        mangaRepository.update(
                                            MangaUpdate(id = manga.id, memo = memoForStat),
                                        )
                                        fingerprintPresent = true
                                    }
                                } else {
                                    skippedSync++
                                }
                            }
                        }

                        // 封面：只在「可能无效」时才真的去校验（上面能走到这里的条目本来就少）。
                        // coverKnownValid = 本轮的私有缓存封面刚被确认过，不必第二次查询；
                        // 否则**必须**先查一次真实状态——若封面其实有效却把 coverValid 记成
                        // false，下一轮就会被"上次封面无效"永远拖进完整校验（本轮实测踩到：
                        // fingerprint/coverCheck 在增量轮不降反升）。
                        var coverValid = coverKnownValid ||
                            coverCache.getOrPut(manga.id.toString()) { isCoverValid(manga.thumbnailUrl) }
                        if (!coverValid) {
                            val sManga = SManga.create().apply {
                                this.title = manga.title
                                url = manga.url
                                initialized = true
                            }
                            if (extractFirstPageCover(sManga, entry)) {
                                mangaRepository.update(
                                    MangaUpdate(
                                        id = manga.id,
                                        thumbnailUrl = sManga.thumbnail_url,
                                        coverLastModified = System.currentTimeMillis(),
                                    ),
                                )
                                covers++
                                // 重新提取成功后，封面恢复有效（下次扫描可继续走跳过路径）。
                                coverValid = isCoverValid(sManga.thumbnail_url)
                            }
                        }

                        // 记录本轮统计量：下次扫描据此判断是否可跳过完整校验。
                        //
                        // **必须在所有写入之后重新探测**：封面提取会往漫画目录里写 `cover.jpg`，
                        // 立刻改变该目录的 mtime。若用"检查开始时"的旧 mtime 记录，下一轮必然
                        // 失配 → 每轮都退化成完整校验（本轮实测就踩到了：3000 本仍算 3000 次指纹）。
                        // 记录的是"本轮扫描把磁盘留在什么状态"，不是"进来时是什么状态"。
                        // 只有「指纹存在且为当前版本」才记 fp=true —— 没有基线指纹就不能跳过，
                        // 否则移动/重命名匹配会永远失去基线（数据安全优先于性能）。
                        val finalStat = if (entryStat != null) cheapStat(entry, entryStat.isDirectory) else null
                        if (finalStat != null) {
                            // 写完封面后目录 mtime 已变：更新缓存，后续若还有代码读它拿到的是新值。
                            statCache[manga.url] = finalStat
                            val recorded = ComicScanIncremental.Recorded(
                                isDirectory = finalStat.isDirectory,
                                size = finalStat.size,
                                mtime = finalStat.mtime,
                                fingerprintPresent = fingerprintPresent,
                                coverValid = coverValid,
                                checkedAt = System.currentTimeMillis(),
                            )
                            if (recorded != recordedStat) {
                                pendingStatUpdates += MangaUpdate(
                                    id = manga.id,
                                    memo = ComicScanIncremental.withStat(memoForStat, recorded),
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        failed++
                        logcat(LogPriority.WARN, e) { "ComicScanner: deep backfill failed for ${SensitiveLog.path(manga.url)}" }
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "ComicScanner: deep backfill failed" }
            }
            // 增量状态批量落库（P1-5）：每个条目每轮最多产生一条，且只在统计量真的变化时
            // 才入队 → 稳定库第二轮起几乎不写。失败不影响扫描结果（下一轮重新完整校验）。
            if (pendingStatUpdates.isNotEmpty()) {
                try {
                    mangaRepository.updateAll(pendingStatUpdates)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) {
                        "ComicScanner: failed to persist ${pendingStatUpdates.size} incremental states"
                    }
                }
            }

            // 删除：书架里存在、目录里已没有的漫画（与小说相同：文件删除后刷新即移除）。
            // 保护：目录为空（未迁移/暂时无内容）或 root 刚切换（lastScannedRootUri 与小说共享，
            // 首次/切换后为非当前值）时不清理；previousRoot/rootChanged 已在移动匹配处提前计算。
            //
            // C-01：本轮无法确认内容的条目（`unverifiedDirs`）已被保守地放回快照，
            // 因此天然不会出现在"应删除集合"里。这里再显式断言一次并把数量记进日志，
            // 让"这次扫描有多少条目是缺证据的"在排查时可见。
            if (unverifiedDirs.isNotEmpty()) {
                logcat(LogPriority.INFO) {
                    "ComicScanner: ${unverifiedDirs.size} entries could not be inspected this scan " +
                        "and are being kept: ${unverifiedDirs.take(5).joinToString { SensitiveLog.path(it) }}"
                }
            }
            // D-02：暂停期间禁止任何清理（与小说一致）。
            if (snapshot.isNotEmpty() && !rootChanged && !deletionPaused) {
                // 大书库安全：`NOT IN :urls` 会把整个快照展开成绑定参数，旧设备 SQLite 变量上限
                // （999）以下——一级条目极多时一次语句可能因参数过多失败、已删文件的行残留。
                // 未超限走原语句（语义不变）；超限降级为：取 DB 现存一级 url 与快照的差集
                // （即应删除集合），再按 url IN 分小批删除（分批并集 == 全集，行为一致）。
                if (snapshot.size <= DELETE_NOT_IN_SAFE_LIMIT) {
                    mangaRepository.deleteLocalMangaNotInUrls(LocalSource.ID, snapshot)
                } else {
                    try {
                        val existingTop = mangaRepository.getAllMangaBySource(LocalSource.ID).first()
                            .map { it.url }
                            .filter { '/' !in it }
                        val toDelete = existingTop.toSet() - snapshot.toSet()
                        for (chunk in toDelete.chunked(DELETE_IN_CHUNK_SIZE)) {
                            mangaRepository.deleteLocalMangaByUrls(LocalSource.ID, chunk)
                        }
                    } catch (e: Exception) {
                        logcat(LogPriority.WARN, e) { "ComicScanner: large-library delete fallback failed" }
                    }
                }
            }

            logcat(LogPriority.INFO) {
                "ComicScanner: total=${snapshot.size} added=$added favored=$favored covers=$covers " +
                    "failed=$failed skipped=$skippedSync unverified=${unverifiedDirs.size} " +
                    "rootChanged=$rootChanged deletionPaused=$deletionPaused"
            }
            // P1-5 的可测量证据：本轮文件系统调用次数 + 耗时 + 完整校验/跳过数。
            // 仅在计数开启（诊断/基准）时输出，正常使用不增加日志噪声。
            if (ComicScanMetrics.enabled) {
                val elapsedMs = (System.nanoTime() - scanStartedAtNs) / 1_000_000
                logcat(LogPriority.INFO) {
                    // skipFull/fullChecked 已在 dump() 里；这里只补耗时，避免重复键。
                    ComicScanMetrics.dump("scan") + " elapsedMs=$elapsedMs"                }
            }
            // 新增内容通知：与小说共用同一个通知中心，同一次刷新内会合并成一批。
            if (discovered.isNotEmpty()) {
                runCatching { notificationCenter.report(discovered) }
            }
            // D-02：把"本轮结束时是否暂停"回报给调用方，由它决定是否推进 lastScannedRootUri。
            deletionPaused
    }

    /**
     * 提取条目的第一张图作为封面（写入 [LocalCoverManager]，并把 thumbnail_url 设到 [sManga]）。
     * 目录条目：优先第一个受支持压缩包（内部按自然序第一张图），否则目录内第一张图片；
     * 若目录只是纯容器（只有子目录、无直接可读内容，如 `某作者`），递归一层取其子目录内容首图；
     * 单文件条目：仅压缩包首图。失败返回 false（不影响入库）。
     */
    private fun extractFirstPageCover(sManga: SManga, entry: UniFile): Boolean {
        return extractFirstPageCover(sManga, entry, depth = 0)
    }

    private fun extractFirstPageCover(sManga: SManga, entry: UniFile, depth: Int): Boolean {
        if (depth > MAX_COVER_EXTRACT_DEPTH) return false
        return try {
            when {
                entry.isDirectory -> {
                    // 目录 children 只枚举一次，归档 / 图片 / 子目录三个分支复用
                    // （原实现对同一目录 listFiles 最多 3 次，SAF 下每次是一次 contentResolver 查询）。
                    ComicScanMetrics.listFilesCall()
                    val children = entry.listFiles().orEmpty()
                    val archive = children
                        .filter { !it.isDirectory && Archive.isSupported(it) }
                        .sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                        .firstOrNull()
                    if (archive != null) {
                        extractArchiveCover(sManga, archive)
                    } else {
                        // P2-22：与阅读器同一套目录页规则 —— 只有 cover.jpg 的目录，封面就是它本身
                        // （否则会走下面的"递归子目录"分支，但子目录并不存在 → 永远提取不到封面）。
                        val names = children.mapNotNull { it.name }
                        val image = children
                            .filter { !it.isDirectory && isDirectoryComicPageName(it.name.orEmpty(), names) }
                            .sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                            .firstOrNull()
                        if (image != null) {
                            ComicScanMetrics.openStreamCall()
                            coverManager.update(sManga, image.openInputStream())
                            true
                        } else {
                            // 纯容器目录：递归一层，取第一个子目录的内容首图（如 某作者 → Ri）。
                            val sub = children
                                .filter { it.isDirectory && !it.name.orEmpty().startsWith('.') }
                                .sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                                .firstOrNull()
                            sub != null && extractFirstPageCover(sManga, sub, depth + 1)
                        }
                    }
                }
                Archive.isSupported(entry) -> extractArchiveCover(sManga, entry)
                else -> false
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "ComicScanner: cover extract failed for ${sManga.title}" }
            false
        }
    }

    private fun extractArchiveCover(sManga: SManga, archive: UniFile): Boolean {
        return archive.archiveReader(context).use { reader ->
            val entry = reader.useEntries { entries ->
                entries
                    .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
                    // P1-6：封面提取**不能**排除 cover.*（它正是要取的封面），但必须排除
                    // AppleDouble（._cover.jpg）等垃圾条目，否则会把元数据当图片解码失败。
                    .firstOrNull {
                        it.isFile &&
                            !isJunkEntryName(it.name) &&
                            ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
                    }
            }
            if (entry != null) {
                coverManager.update(sManga, reader.getInputStream(entry.name)!!)
                true
            } else {
                false
            }
        }
    }

    /**
     * 封面 URI 是否仍可用：file://（单文件漫画私有缓存）检查文件存在；
     * content://（目录漫画 cover.jpg）尝试打开验证。空 URI 视为无效。
     */
    private fun isCoverValid(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        ComicScanMetrics.coverCheckCall()
        return try {
            when {
                uri.startsWith("file://") -> File(Uri.parse(uri).path ?: "").exists()
                else -> context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.close() != null
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 快照循环里的"已入库条目未被改动"快速判定（P1-5）。
     *
     * 只用于省掉**封面有效性校验**这一次 ContentResolver 查询；它不承担任何写入/删除语义，
     * 判错的后果最多是"晚一轮发现封面失效"（仍会在下一轮 mtime 变化时复查）。
     * 其余条目的语义（收藏状态、章节同步、指纹回填）完全不受影响。
     */
    private fun canSkipUnchangedCheck(
        manga: Manga,
        entry: UniFile,
        forceFull: Boolean,
        statHint: ComicScanIncremental.EntryStat? = null,
        coverCache: MutableMap<String, Boolean>? = null,
    ): Boolean {
        val recorded = ComicScanIncremental.decode(manga.memo) ?: return false
        val stat = statHint ?: cheapStat(entry) ?: return false
        if (!ComicScanIncremental.canSkipFullCheck(
                recorded = recorded,
                isDirectory = stat.isDirectory,
                size = stat.size,
                mtime = stat.mtime,
                forceFull = forceFull,
            )
        ) {
            return false
        }
        // file:// 封面可能位于 app 私有缓存（单文件漫画），目录 mtime 观察不到；需要额外一次
        // File.exists()。目录漫画的 cover.jpg 在条目内部（哪怕 URI 是 file://），已由 mtime 覆盖。
        if (!ComicScanIncremental.isCoverOutsideEntry(manga.thumbnailUrl, entryPathOf(entry))) return true
        val key = manga.id.toString()
        val valid = coverCache?.getOrPut(key) { isCoverValid(manga.thumbnailUrl) }
            ?: isCoverValid(manga.thumbnailUrl)
        return valid
    }

    /** 条目的文件路径（仅用于判断"封面是否在该条目之外"；拿不到时返回 null）。 */
    private fun entryPathOf(entry: UniFile): String? =
        runCatching { entry.getFilePath() }.getOrNull()
            ?: runCatching { entry.uri.path }.getOrNull()

    /**
     * 只读 `lastModified()`（P1-5 的廉价探测）：不碰 `isDirectory`/`length`，
     * 失败或无提供时返回 0（不可信 → 调用方回退完整判定）。
     */
    private fun cheapMtime(entry: UniFile): Long {
        return try {
            ComicScanMetrics.statCall()
            entry.lastModified()
        } catch (e: Throwable) {
            0L
        }
    }

    /**
     * 条目的**廉价统计量**（P1-5）：只取 file system 必定提供的属性，不枚举目录内容、
     * 不开流读数据。用于与上次完整校验记录的状态比对，判断是否可跳过完整校验。
     *
     * - 文件：`isDirectory()` + `length()` + `lastModified()`；
     * - 目录：`isDirectory()` + `lastModified()`（`length()` 对目录无意义，固定 -1）。
     *
     * `lastModified() <= 0` 表示该文件系统/provider 未提供修改时间（部分 SAF
     * DocumentsProvider 如此）——保留观测值，由 [ComicScanIncremental.canSkipFullCheck]
     * 判定为"不可信"并回退完整校验，绝不猜。
     */
    private fun cheapStat(
        entry: UniFile,
        isDirectoryHint: Boolean? = null,
        mtimeHint: Long? = null,
    ): ComicScanIncremental.EntryStat? {
        return try {
            // isDirectory 已在顶层 listFiles 阶段得知时直接复用，省掉一次元数据查询
            // （SAF 下每次 isDirectory 都是一次 ContentResolver 查询）。
            val isDirectory = isDirectoryHint ?: run {
                ComicScanMetrics.statCall()
                entry.isDirectory
            }
            val size = if (isDirectory) {
                -1L
            } else {
                ComicScanMetrics.statCall()
                entry.length()
            }
            // 目录的 lastModified 在部分 provider 上也返回 0；如实记录，判定时回退。
            val mtime = mtimeHint ?: run {
                try {
                    ComicScanMetrics.statCall()
                    entry.lastModified()
                } catch (e: Exception) {
                    0L
                }
            }
            ComicScanIncremental.EntryStat(isDirectory = isDirectory, size = size, mtime = mtime)
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "ComicScanner: cheap stat failed for ${entry.name}" }
            null
        }
    }

    /** 按相对路径（`/` 分隔）从 [base] 逐段解析条目（支持深层，如 `Ri/Volume1/Volume2`）。 */
    private fun resolveEntry(base: UniFile?, url: String): UniFile? {
        if (base == null || url.isBlank()) return null
        var current: UniFile? = base
        for (segment in url.split('/')) {
            if (segment.isEmpty()) continue
            ComicScanMetrics.findFileCall()
            current = current?.findFile(segment) ?: return null
        }
        return current
    }

    /**
     * 一级目录内容判定结果（C-01，数据丢失）。
     *
     * 旧实现用 `Boolean` 表达，于是"目录里没有漫画"与"目录读不到"不可区分：
     * 一次 SAF 抖动让 [isComicContentDir] 返回 false → 该条目掉出快照 →
     * `deleteLocalMangaNotInUrls` 认为它在磁盘上已被删除 → 整本漫画的章节行、
     * 收藏与阅读进度全部级联删除。
     */
    private enum class ContentDirVerdict {
        /** 目录里确实有可阅读内容。 */
        CONTENT,

        /** 目录可读，但确实没有可阅读内容（空目录 / 只有元数据）。 */
        NO_CONTENT,

        /** 无法判断（枚举失败 / 子目录读不到）。调用方必须按"仍然存在"处理。 */
        UNKNOWN,
    }

    /**
     * 一级目录是否可作为本地漫画：目录内（递归至多 [depth] 层子目录）存在受支持的
     * 归档/epub 或图片文件（沿用 [isImageExtension] 的权威图片扩展名列表）即视为漫画。
     *
     * 空目录、纯元数据目录（只有 ComicInfo.xml / readme.txt / .noxml 等）不视为漫画，
     * 避免「纯图片目录漫画」需求引入后把无内容目录误加入书架。已有行为保持：
     * 含 zip/cbz 等归档的文件夹仍是文件夹漫画（每个归档/子目录一个章节）；无子目录
     * 无归档、仅含图片的目录由 LocalSource.isImageOnlyDirectory 识别为单章节漫画
     * （点击直接进入阅读器）。
     *
     * C-01：**枚举失败必须返回 [ContentDirVerdict.UNKNOWN]，不能返回 NO_CONTENT**。
     * 这是本条与旧实现的唯一语义差异，也是本次修复的关键。
     */
    private fun contentDirVerdict(dir: UniFile, depth: Int = 2): ContentDirVerdict {
        ComicScanMetrics.listFilesCall()
        val children = try {
            dir.listFiles()?.toList()
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) {
                "ComicScanner: cannot list '${SensitiveLog.path(dir.name.orEmpty())}', treating as unverified"
            }
            null
        } ?: return ContentDirVerdict.UNKNOWN

        // P2-22：目录内"是否有可读图片"必须用与阅读器同一套规则（cover.* 在没有其它正文图时算正文），
        // 否则会出现「扫描器判定可入库 → 阅读器 0 页 → 打开即报错退出」的自相矛盾。
        val names = children.mapNotNull { it.name }
        var sawUnreadableChild = false
        for (child in children) {
            val name = child.name.orEmpty()
            // 隐藏项与 macOS AppleDouble（._xxx）/ __MACOSX 不属于漫画内容（P1-6）。
            if (name.startsWith('.')) continue
            if (isJunkEntryName(name)) continue
            if (child.isDirectory) {
                if (depth > 0) {
                    when (contentDirVerdict(child, depth - 1)) {
                        ContentDirVerdict.CONTENT -> return ContentDirVerdict.CONTENT
                        ContentDirVerdict.UNKNOWN -> sawUnreadableChild = true
                        ContentDirVerdict.NO_CONTENT -> Unit
                    }
                }
            } else if (Archive.isSupported(child) || child.extension.equals("epub", true)) {
                return ContentDirVerdict.CONTENT
            } else if (isDirectoryComicPageName(name, names)) {
                return ContentDirVerdict.CONTENT
            }
        }
        // 自己读得到、但某个子目录读不到：无法断言"这里没有漫画"。
        return if (sawUnreadableChild) ContentDirVerdict.UNKNOWN else ContentDirVerdict.NO_CONTENT
    }

    /** 兼容旧调用点：是否确认为"有内容的漫画目录"（UNKNOWN 按 false 处理，仅用于非删除路径）。 */
    private fun isComicContentDir(dir: UniFile, depth: Int = 2): Boolean =
        contentDirVerdict(dir, depth) == ContentDirVerdict.CONTENT

    /**
     * 移动/重命名匹配（Phase 3-C-2）：快照中「DB 没有的新出现条目」若与「DB 有但磁盘一级
     * 快照已消失的旧条目」fingerprint 相同，且旧身份候选唯一，则判定为同一实际文件被移动/
     * 重命名 —— UPDATE 旧行 url 保留 _id（收藏/进度/章节随 _id 与章节 url 前缀更新而保留），
     * 而不是 DELETE+INSERT 新建身份。
     *
     * 安全规则（宁可不匹配，不要误合并）：
     * - 复制不误判：旧 url 仍在快照中则不属于「消失」，不参与匹配（A/B 并存各自独立 _id）；
     * - 多个旧行持有相同指纹时（同内容多份/误算）不合并，维持现状删除/插入；
     * - 旧行无指纹（升级前入库未回填/采样失败）不匹配，退化为「删旧建新」的现状安全行为；
     * - root 刚切换时不执行（调用方已把关）。
     *
     * @param allLocal 本轮已加载的全量本地漫画（含深层条目），避免二次全量查询。
     * @param byUrl 本轮共享的 url → 行索引；匹配成功后同步更新，使后续深层巡检可见新 url。
     * @return 所有「新出现条目 url → 指纹」映射，供插入循环复用（避免对新条目二次采样 I/O）。
     */
    private suspend fun matchMovedMangas(
        comicDir: UniFile,
        snapshot: Set<String>,
        allLocal: List<Manga>,
        byUrl: MutableMap<String, Manga>,
    ): Map<String, JsonObject> {
        // 只考虑一级条目（扫描器只管理 comic/ 一级目录/文件；深层条目不参与）。
        val dbTop = allLocal.filter { '/' !in it.url }
        val dbTopUrls = dbTop.map { it.url }.toSet()
        // 旧身份候选：DB 有、磁盘一级快照没有（原本将走删除）。
        val disappeared = dbTop.filter { it.url !in snapshot }
        // 新身份候选：磁盘快照有、DB 一级没有（原本将走插入）。
        val appeared = (snapshot - dbTopUrls).toList()
        if (disappeared.isEmpty() || appeared.isEmpty()) return emptyMap()

        // 对新出现条目计算指纹（O(2KB) 采样，不解压、不读全量）。
        val fps = appeared.mapNotNull { url ->
            val entry = comicDir.findFile(url) ?: return@mapNotNull null
            val fp = computeFingerprint(entry) ?: return@mapNotNull null
            url to fp
        }.toMap()

        var moved = 0
        val matchedIds = mutableSetOf<Long>()
        // 指纹 → 旧行分组：候选查找从「每个新指纹线性扫全部 disappeared」降为 O(1) 取组。
        val byFp = disappeared.groupBy { ComicFingerprint.readFsId(it.memo) }
        for ((newUrl, newFp) in fps) {
            // 恰好一个旧行持有相同指纹才匹配；已匹配过的旧行不参与后续（防止同轮多个
            // 相同内容的新条目依次抢占同一个旧身份）。
            val candidates = byFp[newFp].orEmpty().filter { it.id !in matchedIds }
            if (candidates.size == 1) {
                val old = candidates.single()
                try {
                    val newMemo = ComicFingerprint.withFsId(old.memo, newFp)
                    // UPDATE 保留 _id，仅更新 url + memo（失败回滚退化为现状删旧建新，不破坏数据）。
                    mangaRepository.update(
                        MangaUpdate(id = old.id, url = newUrl, memo = newMemo),
                    )
                    // 章节 url 前缀同步：单文件章节（url==oldUrl）精确替换；
                    // `oldUrl/子项`（文件夹/Multi-Dir ZIP 章节）保留相对后缀。
                    // read / last_page_read / bookmark 等列不动 → 阅读进度保持。
                    chapterRepository.updateUrlPrefixByMangaId(old.id, old.url, newUrl)
                    // 同步共享索引：后续深层巡检用新 url 解析（否则旧 url 已不在磁盘、被跳过）。
                    byUrl.remove(old.url)
                    byUrl[newUrl] = old.copy(url = newUrl, memo = newMemo)
                    matchedIds.add(old.id)
                    moved++
                    logcat(LogPriority.INFO) { "ComicScanner: moved '${SensitiveLog.path(old.url)}' -> '${SensitiveLog.path(newUrl)}' (id=${old.id}, fp matched)" }
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "ComicScanner: move match update failed for '$newUrl'" }
                }
            }
        }
        if (moved > 0) {
            logcat(LogPriority.INFO) { "ComicScanner: matched $moved moved/renamed manga(s), _id preserved" }
        }
        return fps
    }

    /**
     * 计算条目的文件系统指纹（Phase 3-C-2）：
     * - 文件（含 Multi-Dir ZIP）：size + 头尾各 1KB 采样 hash（O(2KB)），不解压、不读全量；
     * - 文件夹（图片目录 / Multi-ZIP 文件夹）：一级非隐藏、非 App 自产封面子项
     *   （子目录=dir / 文件=size，含图片文件与归档）稳定摘要，整体移动/重命名时摘要不变 ——
     *   纯图片目录也有指纹；**排除 cover.* 封面文件**：封面是 App 提取时写入目录的可重建
     *   缓存，其 size 变化（重写）不应使同一目录的移动/重命名失去匹配；
     *   用户内容文件（图片/zip/子目录）变化会使指纹变化（安全降级不匹配，不误合并）。
     * 失败（IO/权限/空目录）返回 null —— 视为无指纹，安全降级不参与匹配。
     */
    private fun computeFingerprint(entry: UniFile): JsonObject? {
        ComicScanMetrics.fingerprintCall()
        return try {
            if (entry.isDirectory) {
                ComicScanMetrics.listFilesCall()
                val children = entry.listFiles().orEmpty()
                    .filter { !it.name.orEmpty().startsWith('.') }
                    .filter { !ComicFingerprint.isCoverArtName(it.name.orEmpty()) }
                    .mapNotNull { f ->
                        val n = f.name ?: return@mapNotNull null
                        if (f.isDirectory) "$n=dir" else "$n=${f.length()}"
                    }
                    .sorted()
                if (children.isEmpty()) {
                    null
                } else {
                    ComicFingerprint.folderFsId(children)
                }
            } else {
                val size = entry.length()
                if (size < 0) return null
                val (head, tail) = readHeadTail(entry, size)
                ComicFingerprint.fileFsId(size, head, tail)
            }
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "ComicScanner: fingerprint failed for ${entry.name}" }
            null
        }
    }

    /**
     * 流式采样文件头尾各 1KB（不解压、不读全量）：读头 1KB；用 skip 越过中间区段
     * （PFD AutoCloseInputStream 的 skip 是真实 seek），读尾 1KB。
     * 文件不足 2KB 时 tail 为空数组（size 本身已参与指纹，足够区分）。
     */
    private fun readHeadTail(entry: UniFile, size: Long): Pair<ByteArray, ByteArray> {
        val sample = ComicFingerprint.SAMPLE_BYTES
        val head = ByteArray(minOf(sample.toLong(), size).toInt())
        val tail = ByteArray(if (size > sample) sample else 0)
        ComicScanMetrics.openStreamCall()
        val ins = entry.openInputStream()
        try {
            var off = 0
            while (off < head.size) {
                val n = ins.read(head, off, head.size - off)
                if (n <= 0) break
                off += n
            }
            var tailOff = 0
            if (tail.isNotEmpty()) {
                var toSkip = size - off - tail.size
                while (toSkip > 0) {
                    val s = ins.skip(toSkip)
                    if (s <= 0) break
                    toSkip -= s
                }
                while (tailOff < tail.size) {
                    val n = ins.read(tail, tailOff, tail.size - tailOff)
                    if (n <= 0) break
                    tailOff += n
                }
            }
            return Pair(head.copyOf(off), tail.copyOf(tailOff))
        } finally {
            ins.close()
        }
    }

    /**
     * 章节行与文件系统对齐（本轮共同根因修复）。
     *
     * 背景：扫描器此前只同步 manga 行（增删/封面），从不清理/重建 chapters 表；
     * chapters 仅在进入详情页且 `needRefreshChapter = chapters.isEmpty()` 或手动
     * fetch 时经 SyncChaptersWithSource 重建。因此：
     * - 文件移出/删除/改名后，旧的章节行（如 url=MultiZip/A.zip）残留 DB，点击时
     *   Reader 抛 "Chapter not found"，重启才恢复（用户场景 C/E）；
     * - 新出现的条目（如移出后的独立单 ZIP）没有章节行，LibraryTab 直达 Reader
     *   的 `GetChaptersByMangaId().singleOrNull()` 为 null，被迫退回详情页再点一次
     *   （用户场景④单ZIP应直达）；
     * - 详情页 `chapters.isEmpty()` 为 false 时不自动 fetch，打开即显示旧章节清单。
     *
     * 修复：扫描时对磁盘上仍存在的每个本地漫画，复用 LocalSource 的章节生成逻辑
     * （getMangaUpdate(fetchChapters=true) 内部 getChapterList，读文件系统实时状态），
     * 交给 SyncChaptersWithSource 按 url 增删 —— 清残留 stale 行、补新条目章节行。
     * 冷启动/自动/手动扫描统一走此路径，扫描完成即 DB 与文件系统一致，无需重启。
     * 覆盖场景 A-G 中所有"文件变化 → 刷新 → 应立即可用"的诉求。
     *
     * public 版（单本漫画章节对齐）：书架点击自愈路径（LocalComicOpenGuard）在 DB
     * 缺章节行时调用，只同步这一本，不触发全库扫描；扫描内部调用私有版保持原逻辑。
     */
    suspend fun syncChapters(manga: Manga): Boolean = syncChaptersWithFileSystem(manga)

    private suspend fun syncChaptersWithFileSystem(manga: Manga): Boolean {
        return try {
            val source = sourceManager.getOrStubSuspend(LocalSource.ID)
            if (source !is LocalSource) return false
            val sManga = SManga.create().apply {
                this.title = manga.title
                url = manga.url
                initialized = true
                thumbnail_url = manga.thumbnailUrl
            }
            // fetchDetails=false：不触发 getMangaDetails（避免写 .noxml 等副作用）；
            // fetchChapters=true：按文件系统实时生成章节列表（单文件→url=manga.url；
            // 目录→每个受支持归档/子目录一章，url=`manga.url/子项名`）。
            //
            // C-30：`LocalSource.getChapterList()` 在目录/条目读不到时抛
            // [LocalChaptersUnavailableException]，而不是返回空列表。异常会直接跳出本函数
            // （下面 catch 到 Throwable → 返回 false），因此**不会**调用
            // `syncChaptersWithSource`，也就不会删除任何章节行或阅读历史。
            // 只有真正成功读到的快照才进入增删同步。
            val update = source.getMangaUpdate(
                manga = sManga,
                chapters = emptyList(),
                fetchDetails = false,
                fetchChapters = true,
            )
            syncChaptersWithSource.await(update.chapters, manga, source)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: LocalChaptersUnavailableException) {
            // 预期内的"读不到"：保持既有章节行与进度，等下次扫描重试。
            logcat(LogPriority.WARN, e) {
                "ComicScanner: chapters unavailable for ${SensitiveLog.path(manga.url)}, " +
                    "keeping existing rows"
            }
            false
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "ComicScanner: chapter sync failed for ${SensitiveLog.path(manga.url)}" }
            false
        }
    }

    private companion object {
        /** 纯容器目录递归提取封面的最大深度（防止异常深目录开销过大）。 */
        const val MAX_COVER_EXTRACT_DEPTH = 2

        /** 自动扫描限流间隔（与小说一致：冷启动扫一次后每 5 分钟最多一次）。 */
        const val AUTO_SCAN_INTERVAL_MS = 5 * 60 * 1000L

        /** 使用 `NOT IN` 删除的一级条目数量上限，超过则改用反向求差 + 分批 IN。 */
        const val DELETE_NOT_IN_SAFE_LIMIT = 900

        /** 大书库分批删除（IN 子句）的批次大小。 */
        const val DELETE_IN_CHUNK_SIZE = 400
    }
}