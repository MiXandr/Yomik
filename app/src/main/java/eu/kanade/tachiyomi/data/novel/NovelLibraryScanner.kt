package eu.kanade.tachiyomi.data.novel

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.novel.epub.EpubNovelParser
import eu.kanade.tachiyomi.ui.novels.reader.UniFileByteSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import logcat.LogPriority
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.novel.content.LargeTxtIndexCache
import tachiyomi.domain.novel.content.NovelNaturalOrder
import tachiyomi.domain.novel.content.TxtNovelParser
import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.storage.service.LocalLibraryRoot
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest

/**
 * Scans the local `novel/` directory (below the library root) and maintains an
 * incremental index of novels and chapters, while preserving all reader-owned state (favorites,
 * progress, reading status, ...) across rescans, renames and moves.
 *
 * This is the single entry point for the novel module's filesystem concerns. The novel module
 * only ever reads `novel/`; the local-comics module reads `comic/` (via Mihon's LocalSource)
 * and is never touched here.
 */
class NovelLibraryScanner(
    private val context: Context,
    private val localLibraryRoot: LocalLibraryRoot,
    private val repository: NovelRepository,
    /**
     * 与阅读器共享的大 TXT 字节索引缓存（P1-12）。
     *
     * 扫描器在这里写入索引，阅读器打开同一本书时直接命中，因此
     * 「详情页章节数」与「阅读器章节数」来自**同一份索引结果**，不会各算一套。
     */
    private val largeTxtIndexCache: LargeTxtIndexCache = Injekt.get(),
) {

    private val _state = MutableStateFlow<NovelLibraryState>(NovelLibraryState.Idle())
    val state: StateFlow<NovelLibraryState> = _state.asStateFlow()

    private val epubParser = EpubNovelParser()

    /**
     * 新增内容通知中心（漫画与小说共用）。
     *
     * 扫描完成后把本轮**成功入库**的条目投递过去，由 [ScanNotificationCenter] 决定
     * 何时合并成一批弹窗（见 [eu.kanade.tachiyomi.data.library.UnifiedRefreshCoordinator]）。
     * 用 lazy 注入避免构造期依赖环。
     */
    private val notificationCenter: eu.kanade.tachiyomi.data.library.ScanNotificationCenter by lazy {
        Injekt.get<eu.kanade.tachiyomi.data.library.ScanNotificationCenter>()
    }

    /**
     * 并发守卫：同一时刻只跑一个全库扫描（与 ComicLibraryScanner 同款 MutableStateFlow）。
     *
     * 用 StateFlow 而不是 AtomicBoolean 的原因：手动刷新在已有扫描运行时需要**挂起等待**
     * （`first { !it }`），等它结束后再跑一次新鲜快照的扫描；AtomicBoolean 只能轮询。
     */
    private val scanning = MutableStateFlow(false)

    fun getRootUri(): String = localLibraryRoot.getRootUri()

    fun getRootDirectory(): UniFile? = localLibraryRoot.getRoot()

    fun getNovelDirectory(): UniFile? = localLibraryRoot.getNovelDirectory()

    fun getComicDirectory(): UniFile? = localLibraryRoot.getComicDirectory()

    fun createNovelDirectory(): UniFile? = localLibraryRoot.ensureDirectories().novelDir

    /**
     * Called right after a library root is picked: creates the `.novel/` and `.comic/` sub-directories
     * under the root when they are missing, so the user doesn't have to pick/create folders again
     * when opening the novel tab. Failures are logged loudly — never silently swallowed.
     */
    fun ensureDirectories() {
        val result = localLibraryRoot.ensureDirectories()
        if (result.novelError != null || result.comicError != null || result.rootError != null) {
            logcat(LogPriority.ERROR) {
                "NovelScanner: ensureDirectories failed " +
                    "rootError=${result.rootError} novelError=${result.novelError} comicError=${result.comicError}"
            }
            _state.value = NovelLibraryState.Error
        } else if (result.novelDir == null || result.comicDir == null) {
            logcat(LogPriority.ERROR) { "NovelScanner: ensureDirectories returned no directories" }
            _state.value = NovelLibraryState.Error
        }
    }

    /**
     * Lightweight open-shelf check: does zero filesystem work. Only surfaces the "select a library
     * root" guidance when no root has been configured yet. Scanning happens exclusively on the
     * pull-to-refresh / refresh action so opening the shelf never competes with the UI.
     */
    fun checkRootOnly() {
        if (!localLibraryRoot.isRootSet()) {
            _state.value = NovelLibraryState.NoRootDirectory
        }
    }

    /**
     * Runs a full scan of the `novel/` directory, diffs it against the existing index and applies
     * only the changes. Never throws: failures are reported through [state].
     *
     * @param silent when true (background auto-scan) the Scanning state is NOT published, so the
     *   shelf shows no refresh spinner — the scan is invisible to the user; manual refresh keeps
     *   the spinner so the user gets feedback.
     */
    suspend fun scan(silent: Boolean = false): ScanSummary = withContext(Dispatchers.IO) {
        // 并发守卫。手动刷新（silent=false）绝不静默丢弃：已有扫描在跑时等它结束，
        // 然后**重新取当前快照**再扫一次。旧实现直接 return 空结果，而静默扫描的快照多半
        // 在用户放入新文件之前已取好，导致"刷新了但没看到新书，要反复刷新"。
        // 静默自动扫描保持既有语义：与在跑任务合并（跳过），避免自动扫描互相叠加。
        while (!scanning.compareAndSet(false, true)) {
            if (silent) {
                logcat(LogPriority.DEBUG) { "NovelScanner: scan already in progress, skipping" }
                return@withContext ScanSummary.empty()
            }
            logcat(LogPriority.INFO) { "NovelScanner: manual refresh waits for in-flight scan, then rescans" }
            scanning.first { !it }
        }
        if (!silent) {
            _state.value = NovelLibraryState.Scanning
        }

        try {
            val root = getRootDirectory()
            if (root == null) {
                // root 解析失败分两种情况：
                //  - 从未配置 root（全新安装）：引导页是正确的，静默/手动都发布；
                //  - 已配置 root 但瞬时解析失败（SAF 授权抖动/卷未挂载）：静默扫描**只记日志、
                //    保持当前状态**。旧实现无条件发布 NoRootDirectory，会把已有几百本书的书架
                //    整屏替换成"选择目录"引导页，且状态不会自愈（要等下次扫描成功）。
                if (silent && localLibraryRoot.isRootSet()) {
                    logcat(LogPriority.WARN) {
                        "NovelScanner: root unavailable during silent scan, keeping current state"
                    }
                    return@withContext ScanSummary.empty()
                }
                _state.value = NovelLibraryState.NoRootDirectory
                return@withContext ScanSummary.empty()
            }

            // App 自动管理目录：每次扫描前确保 novel/comic 存在（存在即用，缺失自动创建），
            // 默认 root（未选择时回退 默认存储位置）同样生效。创建失败才进入 MissingDirectory 提示。
            ensureDirectories()
            val novelDir = getNovelDirectory()
            if (novelDir == null) {
                // 同上：目录创建/读取失败多为瞬时 IO 问题。静默扫描不发布破坏性状态，
                // 只记日志；用户手动刷新时才发布（那是明确的用户反馈路径）。
                if (silent) {
                    logcat(LogPriority.WARN) {
                        "NovelScanner: novel dir unavailable during silent scan, keeping current state"
                    }
                    return@withContext ScanSummary.empty()
                }
                _state.value = NovelLibraryState.NoNovelDirectory
                return@withContext ScanSummary.empty()
            }

            val t0 = System.currentTimeMillis()
            NovelScanMetrics.reset()
            // 复用索引：一次读 DB（扫描器后面本来也要读），让"文件未变化"的书完全跳过解析。
            val reuse = try {
                ScanReuseIndex(repository.getAllNovels(), repository.getAllChapters())
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) {
                    "NovelScanner: could not build reuse index; every file will be re-parsed this round"
                }
                ScanReuseIndex(emptyList(), emptyList())
            }
            val snapshot = buildSnapshot(novelDir, reuse)
            val t1 = System.currentTimeMillis()
            if (!snapshot.complete) {
                // D-01：顶层目录都读不到时，本轮没有任何删除证据。保持现有索引与进度，
                // 不推进 lastScannedRootUri（见下方说明），下次扫描再试。
                logcat(LogPriority.WARN) {
                    "NovelScanner: novel directory could not be listed; skipping sync entirely " +
                        "(existing index and reading progress preserved)"
                }
                lastScanAt = System.currentTimeMillis()
                _state.value = NovelLibraryState.Idle(ScanSummary.empty())
                return@withContext ScanSummary.empty()
            }
            // 数据安全优先的删除保护：
            //  1. root 真正被用户切换（持久化的上次扫描 root 非空且与当前不同）且索引里有旧记录时
            //     暂停删除——旧书与阅读进度必须保留，等待用户导入旧书库（复制文件到新 root/.novel）
            //     配对后才能安全清理；首次使用/升级过渡（上次 root 为空）与未切换不暂停，增删语义照常。
            //  2. 本次快照为空时也绝不删除（空目录/未迁移状态可能是暂时的，绝不因"目录暂时没书"清库）；
            //  3. 删除暂停开关（deletionPaused = root 切换过且尚未导入/显式清库）期间同样禁止删除；
            //  4. 本轮存在**未能确认**的书时，这些书一律不参与删除（D-01）。
            val previousRoot = localLibraryRoot.getLastScannedRootUri()
            val rootChanged = previousRoot.isNotBlank() && previousRoot != getRootUri()
            val existingNovels = repository.getAllNovels()
            // D-02 / C-02：删除暂停是**持久化**状态，不是进程内开关。
            // 进程被杀/重启后依然能正确恢复"旧库尚未清理，禁止删除"。
            // 与漫画侧共用同一个决策函数（[LocalLibraryRoot.shouldPauseDeletion]），保证策略一致。
            var paused = LocalLibraryRoot.shouldPauseDeletion(
                previousRoot = previousRoot,
                currentRoot = getRootUri(),
                paused = localLibraryRoot.isDeletionPaused(),
                hasExistingRecords = existingNovels.isNotEmpty(),
            )
            if (paused && !localLibraryRoot.isDeletionPaused()) {
                localLibraryRoot.recordScanOutcome(scannedRoot = getRootUri(), pauseDeletion = true)
                logcat(LogPriority.INFO) {
                    "NovelScanner: root changed to a new library; deletion paused (persisted) until " +
                        "the user imports the old library or clears the index"
                }
            }
            val allowDeletion = deletionAllowed(rootChanged, snapshot.novels.size, paused)
            val summary = synchronize(
                snapshot = snapshot.novels,
                allowDeletion = allowDeletion,
                unverifiedPaths = snapshot.unverifiedPaths,
                // 与漫画侧同一口径（ComicLibraryScanner.scanInternal 的 allowReshelf）：
                // **只有用户主动刷新**才把「已移除书架、但文件仍在」的书恢复回书架。
                // 静默自动扫描绝不恢复，否则用户刚移除的小说会在几分钟内自己跳回书架。
                allowReshelf = !silent,
            )
            val t2 = System.currentTimeMillis()
            lastScanAt = t2
            // D-02 / C-02：成功扫描的收尾。
            //  - 未暂停：推进 lastScannedRootUri（增量语义正常）；
            //  - 暂停中：**不推进**，让下一轮仍然看到 rootChanged = true，继续保护旧库。
            // 两个键在同一次提交里更新（recordScanOutcome），进程重启后状态一致。
            if (!paused) {
                localLibraryRoot.recordScanOutcome(scannedRoot = getRootUri(), pauseDeletion = false)
            } else {
                logcat(LogPriority.INFO) {
                    "NovelScanner: deletion paused; keeping lastScannedRootUri at the previous root"
                }
            }
            logcat(LogPriority.INFO) {
                "NovelScanner: done in ${t2 - t0}ms (discover=${t1 - t0}ms sync=${t2 - t1}ms) " +
                    "total=${snapshot.novels.size} added=${summary.addedNovels} updated=${summary.updatedNovels} " +
                    "moved=${summary.movedNovels} removed=${summary.removedNovels} " +
                    "unverified=${snapshot.unverifiedPaths.size} " +
                    "allowDeletion=$allowDeletion paused=$paused"
            }
            // 逐环节耗时（P0 的可测量证据）：一行稳定格式，便于 adb logcat + 脚本解析。
            if (NovelScanMetrics.enabled) {
                logcat(LogPriority.INFO) { NovelScanMetrics.dump("scan") }
            }
            _state.value = NovelLibraryState.Idle(summary)
            // 新增内容通知：只投递**成功入库**的条目，失败项单独上报（绝不混为"新增成功"）。
            if (summary.discovered.isNotEmpty()) {
                runCatching { notificationCenter.report(summary.discovered) }
            }
            summary
        } catch (e: CancellationException) {
            // 页面退出/协程取消不是扫描失败：绝不能让取消把全局状态污染成 Error
            // （否则下次进书架整屏"扫描失败"，即使 DB 已有数据）。结构化取消必须向上传播。
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Novel library scan failed" }
            _state.value = NovelLibraryState.Error
            ScanSummary.empty()
        } finally {
            scanning.value = false
            // 审计 R2-P1（状态卡死）：取消路径（页面退出、WorkManager 10 分钟上限、
            // 手动刷新的 REPLACE 抢占）从上面直接 rethrow，**不会**把 _state 从 Scanning 复位。
            // 结果：NovelsTab 的刷新指示器与仪表盘的 "scanning" 徽标会一直亮着直到进程重启，
            // 用户以为扫描还在跑。取消 ≠ 失败，所以这里复位成 Idle（不是 Error）。
            if (_state.value is NovelLibraryState.Scanning) {
                _state.value = NovelLibraryState.Idle(null)
            }
        }
    }

    @Volatile
    private var lastScanAt = 0L

    /**
     * 删除暂停开关（数据安全优先，**持久化**）：
     *  - root 真正切换后置真：旧书库可能尚未迁移，禁止自动删除任何记录
     *    （阅读进度/收藏绝不静默丢失）；
     *  - 用户执行「导入旧书库」（migrateLegacy，先复制文件再配对）或显式「清空索引」后
     *    解除，恢复正常增量删除语义。
     * 暂停期间用户仍可用「删除索引/删除记录」手动清理。
     *
     * ## D-02 / C-02：这里**不再**是进程内 `@Volatile var`
     *
     * 旧实现把状态放在内存里，而 `lastScannedRootUri` 却在当轮就被推进成新 root。
     * 进程被杀/重启后内存状态丢失、持久化的 root 又已是新值 → `rootChanged=false`
     * → 旧库记录被当成"已删除"全部级联清除。
     *
     * 现在状态存在 [LocalLibraryRoot]（DataStore/SharedPreferences），与
     * `lastScannedRootUri` 在同一次原子提交里维护，重启后行为一致。
     */
    fun unpauseDeletion() {
        // 解除暂停时同时把当前 root 记为"已扫描"，否则下一轮又会判定 rootChanged
        // 再次进入暂停，暂停状态永久残留（D-02 要求可解除）。
        localLibraryRoot.clearDeletionPause()
        logcat(LogPriority.INFO) { "NovelScanner: deletion pause cleared by explicit user action" }
    }

    fun isDeletionPaused(): Boolean = localLibraryRoot.isDeletionPaused()

    // ---- Legacy 数据兼容（迁移源，只读检测） -----------------------------

    /** 旧小说目录（切换前的旧 root/novel 或 旧版 base/novel），可能多个。 */
    fun getLegacyNovelDirectories(): List<UniFile> = localLibraryRoot.getLegacyNovelDirectories()

    /** 旧本地漫画目录（旧版 base/local）。 */
    fun getLegacyComicDirectory(): UniFile? = localLibraryRoot.getLegacyComicDirectory()

    /**
     * 检测旧书库是否有可导入内容；供 UI 「导入旧书库」提示使用。只统计一级条目数（粗略），
     * 不读取任何文件内容。
     */
    fun detectLegacyData(): LegacyData {
        val novelDirs = getLegacyNovelDirectories()
        val comicDir = getLegacyComicDirectory()
        val novelEntries = novelDirs.sumOf { localLibraryRoot.countTopLevelEntries(it) }
        val comicEntries = comicDir?.let { localLibraryRoot.countTopLevelEntries(it) } ?: 0
        return LegacyData(
            hasNovelData = novelEntries > 0,
            hasComicData = comicEntries > 0,
            legacyNovelEntries = novelEntries,
            legacyComicEntries = comicEntries,
        )
    }

    /**
     * 把旧书库内容复制到新书库（旧 local → root/.comic、旧 novel → root/.novel）。
     * 只复制、绝不移动/删除/覆盖源文件（目标已存在同名条目自动跳过）。完成后立即增量扫描。
     */
    suspend fun migrateLegacyData(): MigrationResult = withContext(Dispatchers.IO) {
        var novelsCopied = 0
        var comicsCopied = 0
        try {
            detectLegacyData().let { legacy ->
                if (legacy.hasNovelData) {
                    val target = localLibraryRoot.ensureDirectories().novelDir
                    if (target != null) {
                        for (src in getLegacyNovelDirectories()) {
                            val summary = localLibraryRoot.copyInto(src, target)
                            novelsCopied += summary.copied
                        }
                    }
                }
                if (legacy.hasComicData) {
                    val target = localLibraryRoot.ensureDirectories().comicDir
                    if (target != null) {
                        getLegacyComicDirectory()?.let { src ->
                            val summary = localLibraryRoot.copyInto(src, target)
                            comicsCopied += summary.copied
                        }
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelScanner: legacy migration failed" }
            return@withContext MigrationResult(novelsCopied, comicsCopied, error = e.message)
        }
        // 导入完成：旧书已复制进新书库，解除删除暂停（下次扫描按增量语义正常清理）。
        // D-02：解除时同时推进 lastScannedRootUri（同一次原子提交），否则下一轮扫描
        // 仍会判定 rootChanged 而再次暂停，暂停状态永久残留。
        localLibraryRoot.clearDeletionPause()
        MigrationResult(novelsCopied, comicsCopied, error = null)
    }

    data class LegacyData(
        val hasNovelData: Boolean,
        val hasComicData: Boolean,
        val legacyNovelEntries: Int,
        val legacyComicEntries: Int,
    )

    data class MigrationResult(
        val novelsCopied: Int,
        val comicsCopied: Int,
        val error: String? = null,
    ) {
        val succeeded: Boolean get() = error == null
    }

    /**
     * Policy for the background auto-scan that runs when the novel tab is opened (and when the
     * user returns to it): never auto-rescan more than once per [AUTO_SCAN_INTERVAL_MS], so
     * opening/returning to the tab is cheap while a brand-new file dropped by the user still
     * appears within one interval. Cold start has lastScanAt == 0, so the first open scans once.
     * Manual refresh (pull-to-refresh / refresh button) ignores this policy.
     */
    fun shouldAutoScan(): Boolean =
        System.currentTimeMillis() - lastScanAt >= AUTO_SCAN_INTERVAL_MS

    // --- Snapshot building -------------------------------------------------

    /**
     * Discovers files and builds a metadata-only snapshot (name/size/last-modified/chapter names).
     * No file content is read for TXT; EPUB covers are extracted lazily with a size+mtime cache.
     * Suspends between entries so the IO thread stays responsive to the UI's own IO needs and a
     * large/EPUB-heavy library never monopolizes the dispatcher.
     *
     * ## D-01 / C-01：每一本书必须带"本轮是否扫描成功"的证据
     *
     * 旧实现把"读不到"与"读到空"合并成同一个返回值：`listFilesSafely` 吞掉异常返回
     * `emptyList()`，于是单本书目录的一次 SAF 抖动会让 `collectChapters` 得到空列表 →
     * 该书不进 snapshot → `synchronize` 把它判为"已删除" → 整本书连同章节/已读/进度被删。
     *
     * 现在 [buildSnapshot] 为每本书产出明确的 [`ScannedNovel]` 或失败标记（见
     * [ScanSnapshot]），只有**成功枚举**的书才参与"删除"判定；失败的书按"本轮没有证据"
     * 处理，保留原有记录。
     */
    private suspend fun buildSnapshot(novelDir: UniFile, reuse: ScanReuseIndex): ScanSnapshot {
        val novels = mutableListOf<ScannedNovel>()
        // 本轮**无法确认**的书（顶层相对路径）：根目录读不到、子项枚举失败、内容解析抛异常。
        // 这些书本轮一律不参与删除判定（D-01）。
        val unverified = mutableSetOf<String>()
        // 顶层目录本身能否枚举：不能枚举时整轮扫描都不可信。
        NovelScanMetrics.listFilesCall()
        val rootChildren = listFilesSafely(novelDir)
        if (rootChildren == null) {
            logcat(LogPriority.ERROR) {
                "NovelScanner: cannot list the novel directory; this scan produces no evidence"
            }
            return ScanSnapshot(novels = emptyList(), unverifiedPaths = emptySet(), complete = false)
        }
        NovelScanMetrics.entries.set(rootChildren.count { !it.name.orEmpty().startsWith('.') }.toLong())

        for (entry in rootChildren) {
            try {
                val name = entry.name ?: continue
                if (name.startsWith('.')) continue

                when {
                    entry.isDirectory -> {
                        // 顶层 children 只枚举一次：章节收集与封面查找共用（原实现 collectChapters
                        // 之后 findCover 又对同一目录 listFiles 一次）。
                        val topChildren = listFilesSafely(entry)
                        if (topChildren == null) {
                            // D-01：目录读不到 ≠ 目录是空的。这本书本轮没有证据，保留原记录。
                            unverified += name
                            logcat(LogPriority.WARN) {
                                "NovelScanner: cannot list '${SensitiveLog.path(name)}', " +
                                    "treating as unverified this scan (nothing will be deleted)"
                            }
                            yield()
                            continue
                        }
                        // 子目录枚举失败会被记到这里：只要有任何一层读不到，这本书的章节集合
                        // 就是不完整的，绝不能拿去和 DB 做"缺失即删除"的比对。
                        val failedSubdirectories = mutableSetOf<String>()
                        val chapters = collectChapters(entry, name, topChildren, failedSubdirectories)
                        if (failedSubdirectories.isNotEmpty()) {
                            unverified += name
                            logcat(LogPriority.WARN) {
                                "NovelScanner: '${SensitiveLog.path(name)}' has unreadable sub-directories " +
                                    "(${failedSubdirectories.size}); treating as unverified this scan"
                            }
                        }
                        // A directory with no recognizable chapters is not a novel.
                        // 只有"成功枚举且确实没有章节"才不进入快照（真正的删除场景）。
                        if (chapters.isNotEmpty()) {
                            novels += ScannedNovel(
                                title = name,
                                type = NovelType.DIRECTORY,
                                format = NovelFormat.TXT,
                                relativePath = name,
                                coverPath = findCover(topChildren)?.let { "$name/$it" },
                                chapters = chapters,
                            )
                        }
                    }
                    isTxt(name) -> {
                        val novel = singleFileNovel(entry, name, NovelFormat.TXT, reuse)
                        if (novel == null) unverified += name else novels += novel
                    }
                    isEpub(name) -> {
                        val novel = singleFileNovel(entry, name, NovelFormat.EPUB, reuse)
                        if (novel == null) unverified += name else novels += novel
                    }
                    else -> Unit // Unrecognized file type: ignored for now, not fatal.
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 解析这本书的过程抛异常：同样属于"本轮没有拿到证据"。
                entry.name?.let { unverified += it }
                logcat(LogPriority.ERROR, e) { "Failed to index novel entry: ${entry.name}" }
            }
            // 让出 IO 线程：大库扫描期间 UI 的封面读取/DB 查询等 IO 不被独占。
            yield()
        }

        val sorted = novels.sortedWith { a, b ->
            NovelNaturalOrder.compare(a.relativePath, b.relativePath)
        }
        return ScanSnapshot(novels = sorted, unverifiedPaths = unverified, complete = true)
    }

    /**
     * 一轮扫描的证据汇总（D-01）。
     *
     * [complete] = 顶层目录本身可枚举。为 false 时整轮扫描不产生任何删除证据。
     * [unverifiedPaths] = 本轮**无法确认状态**的条目（顶层相对路径）；这些书即使不在
     * [novels] 里也绝不能当成"已删除"。
     */
    private data class ScanSnapshot(
        val novels: List<ScannedNovel>,
        val unverifiedPaths: Set<String>,
        val complete: Boolean,
    )

    private fun singleFileNovel(
        file: UniFile,
        name: String,
        format: NovelFormat,
        reuse: ScanReuseIndex,
    ): ScannedNovel? {
        NovelScanMetrics.statCall()
        val size = lengthSafely(file)
        NovelScanMetrics.statCall()
        val mtime = modifiedSafely(file)
        val chapters = scanSingleFileChapters(file, name, format, size, mtime, reuse) ?: return null
        val coverPath = if (format == NovelFormat.EPUB) extractEpubCover(file, name) else null
        return ScannedNovel(
            title = name.substringBeforeLast('.'),
            type = NovelType.SINGLE_FILE,
            format = format,
            relativePath = name,
            coverPath = coverPath,
            chapters = chapters,
        )
    }

    /**
     * Real chapter rows for single-file novels (the detail screen list comes from the DB):
     *  - EPUB: parse the NAV/NCX/spine TOC (OPF-only, cheap) so titles are real chapter titles
     *    in reading order instead of the filename.
     *  - TXT: use the **same** streaming byte-offset index the reader uses
     *    ([TxtNovelParser.indexStreaming]), regardless of file size.
     *
     * ## P1-12：大 TXT 曾经在详情页只显示 1 章
     *
     * 旧实现对 `size >= 4MB` 走 [fallbackSingleChapter]，只写一行"书名"；而阅读器
     * (`NovelReaderScreen.loadChapters`) 无论大小都用同一套章节识别得到 N 章。于是
     * 「详情页 1 章 / 阅读器 277 章」直接矛盾，章名、章数、进度、跳转全部失配。
     *
     * 现在两条路径**共用 [TxtNovelParser.indexStreaming]**：
     *  - 它是流式的（按块读取、只保留字节偏移表），不会把 96MB 文件读进内存；
     *  - 结果与整文件解析逐字节一致（由 `StreamingTxtIndexerEquivalenceTest` 锁定），
     *    因此扫描器与阅读器的章节名/数量必然相同；
     *  - 索引结果同时进入 [LargeTxtIndexCache]，阅读器打开同一本书时直接命中，
     *    不会为了"再确认一次章节"重扫全文件。
     *
     * Results are memoized per (name, size, mtime): rescans of unchanged files reuse the parsed
     * chapter list instead of re-reading the whole TXT / re-parsing the EPUB OPF every time
     * (key includes size+mtime, so an edited file is re-parsed; same assumption as the EPUB
     * cover cache below). Cache is a bounded LRU (access-order): past 256 entries the
     * least-recently-used one is evicted, so libraries larger than the cap keep the hot entries
     * across rescans instead of losing the whole cache in one go.
     */
    private val singleFileChapterCache =
        object : LinkedHashMap<String, List<ScannedChapter>>(0, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ScannedChapter>>?): Boolean =
                size > 256
        }
    private fun scanSingleFileChapters(
        file: UniFile,
        name: String,
        format: NovelFormat,
        size: Long,
        mtime: Long,
        reuse: ScanReuseIndex,
    ): List<ScannedChapter>? {
        // ## P0：**先看 DB**，文件没变就直接复用既有章节行，完全不解析文件
        //
        // 旧实现的进程内 LRU（[singleFileChapterCache]）只在**同一进程**内有效，
        // 而用户的实际用法是"下拉刷新 → 退到后台 → 再刷新"，WorkManager 可能跑在新进程里，
        // 缓存必然失效。更关键的是它的容量只有 256：书库超过 256 本时，
        // 每一轮刷新都**必然全部 miss**，等于每次刷新都把整个书库重新解析一遍。
        // 实测（模拟器，15 本书含 1 个 800 章 EPUB）：无变化刷新仍需 7.3 秒。
        //
        // DB 里的 `novel_chapters` 每行都带 `size_bytes` + `last_modified`，正是判定
        // "文件是否变化"所需的全部信息。只要它们与当前 stat 一致，章节集合就不可能有变化
        // （同名同大小的单文件小说，章节全部由该文件内容决定），复用是安全的。
        //
        // 失效条件（任一成立就重新解析）：
        //  - 该 relativePath 在 DB 中没有记录（新书）；
        //  - 记录的章节 size/mtime 与当前文件不一致（文件被改动）；
        //  - 章节数为 0（异常记录，规则不明，宁可重算）；
        //  - 缓存键命中（进程内 LRU 仍然保留，作为第二层）。
        val cacheKey = "$name:$size:$mtime"
        singleFileChapterCache[cacheKey]?.let {
            NovelScanMetrics.chapterReuse()
            return it
        }
        reuse.chaptersFor(name, size, mtime)?.let { reused ->
            NovelScanMetrics.chapterReuse()
            singleFileChapterCache[cacheKey] = reused
            return reused
        }
        // D-01：单文件解析失败不能回退成"单章"了事 —— 那会让原本 N 章的记录在本轮
        // 塌缩成 1 章（后续章节行被当作"已不存在"删除，进度丢失）。返回 null 表示
        // "本轮没拿到证据"，调用方把这本书标记为未确认、保留原有记录。
        val parsed: List<ScannedChapter>? = try {
            when (format) {
                NovelFormat.EPUB -> {
                    NovelScanMetrics.epubTocParseCall()
                    NovelScanMetrics.openStreamCall()
                    NovelScanMetrics.timed(NovelScanMetrics.tocMs) {
                        epubParser.dropCoverPages(context, file, epubParser.parseChapters(context, file))
                            .map { ch -> ScannedChapter(ch.title, null, null, ch.href, size, mtime) }
                            .ifEmpty { fallbackSingleChapter(name, size, mtime) }
                    }
                }

                NovelFormat.TXT -> {
                    NovelScanMetrics.txtParseCall()
                    NovelScanMetrics.openStreamCall()
                    NovelScanMetrics.timed(NovelScanMetrics.txtIndexMs) {
                        // 解析失败（null）= 本轮没有证据，保留原记录；解析成功但 0 章才是真实情况。
                        txtChaptersFromStreamingIndex(file, name, size, mtime)
                            ?.ifEmpty { fallbackSingleChapter(name, size, mtime) }
                    }
                }

                // 其它格式（PDF/MOBI/AZW3/UMD）尚无解析器：保持单章回退。
                else -> fallbackSingleChapter(name, size, mtime)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "NovelScanner: failed to parse chapters of '${SensitiveLog.path(name)}', keeping existing rows"
            }
            return null
        }
        // TXT 解析返回 null = 本轮拿不到证据（D-01）：保留原有章节行，绝不塌缩成单章。
        val result = parsed ?: return null
        singleFileChapterCache[cacheKey] = result
        return result
    }

    /**
     * 用**阅读器同款**流式索引生成章节列表（P1-12）。
     *
     * 与 `NovelReaderScreen.indexCached` 完全一致的流程：先查 [LargeTxtIndexCache]
     * （key = uri + size + mtime + [TxtNovelParser.PARSE_VERSION]），未命中才流式索引，
     * 且只有**完整读取**（`totalBytes == size`）时才写缓存 —— 与阅读器"绝不清缓存不完整
     * 结果"的规则一致，避免半个文件的索引污染后续打开。
     *
     * 遇到异常（文件不可读、超过 Int.MAX_VALUE 等）返回 `null`，由调用方把这本书
     * 标记为"本轮未确认"并保留原有章节行（D-01）；**不再**回退成单章 ——
     * 回退单章会让 N 章的记录塌缩成 1 章，后续章节行被当作已不存在而删除。
     */
    private fun txtChaptersFromStreamingIndex(
        file: UniFile,
        name: String,
        size: Long,
        mtime: Long,
    ): List<ScannedChapter>? {
        val parsed = runCatching {
            val key = runCatching { file.uri.toString() }.getOrNull()
            if (key != null) {
                largeTxtIndexCache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)?.let { return@runCatching it }
            }
            val index = TxtNovelParser.indexStreaming(UniFileByteSource(file), size)
            // 只缓存完整读取的结果（SAF 短读不应变成长期错误的章节目录）。
            if (key != null && index.totalBytes.toLong() == size) {
                largeTxtIndexCache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, index)
            }
            index
        }.getOrNull() ?: return null

        return parsed.chapters.map { ch ->
            // 单文件 TXT 的所有章节共享同一个 relativePath（文件名），章节身份由 sortIndex 区分，
            // 与 updateChapterReadState 的消歧规则一致。
            ScannedChapter(ch.title, null, null, name, size, mtime)
        }
    }

    private fun fallbackSingleChapter(name: String, size: Long, mtime: Long): List<ScannedChapter> =
        listOf(ScannedChapter(name.substringBeforeLast('.'), null, null, name, size, mtime))

    /**
     * Extracts an EPUB's embedded cover into the app cover cache so the shelf can show it
     * immediately after a scan, without waiting for the reader to open the book. Returns the
     * cached file path, or `null` when the EPUB has no cover.
     *
     * The cache key includes the source file's size + last-modified, so an EPUB that changes on
     * disk is re-extracted and the stale cover file is cleaned up. An existing valid cover is
     * reused without re-opening the EPUB.
     *
     * ## P0：**没有封面**的书也必须记住"已试过"，否则每轮刷新都重试
     *
     * 旧实现只在"成功提取到封面"时落盘。对于**没有封面**的 EPUB（没有 `cover-image` 元数据、
     * 前几页也没有图片），每次扫描都会重新打开 epub → 读 OPF → 扫前几页，全部白做。
     * 实测（模拟器，15 本书）：仅这一项就让无变化刷新多花 ~1.3 秒，且随无封面书数量线性增长。
     *
     * 现在用同目录下的空**哨兵文件** `.nocover_<base>_<size>_<mtime>` 记住"这个 fingerprint
     * 已经确认没有封面"。哨兵同样带 size+mtime，文件一改就自动失效、重新尝试，
     * 因此不会把"后来补了封面"的书永久判死。哨兵为 0 字节，不占空间。
     */
    private fun extractEpubCover(file: UniFile, relativePath: String): String? {
        return try {
            val dir = File(context.cacheDir, "novel_covers").apply { mkdirs() }
            NovelScanMetrics.statCall()
            val size = lengthSafely(file)
            NovelScanMetrics.statCall()
            val mtime = modifiedSafely(file)
            val base = "cover_${relativePath.hashCode()}"
            val coverFile = File(dir, "${base}_${size}_$mtime.jpg")
            if (coverFile.exists() && coverFile.length() > 0) {
                NovelScanMetrics.coverCacheHit()
                return coverFile.absolutePath
            }
            // 已确认"这个 fingerprint 没有封面"：直接返回 null，不再打开 epub。
            val noCover = File(dir, "$NO_COVER_PREFIX${base}_${size}_$mtime")
            if (noCover.exists()) {
                NovelScanMetrics.coverCacheHit()
                return null
            }
            NovelScanMetrics.coverExtractCall()
            NovelScanMetrics.openStreamCall()
            val bytes = NovelScanMetrics.timed(NovelScanMetrics.coverMs) {
                epubParser.readCover(context, file)
            }
            if (bytes == null) {
                logcat(LogPriority.INFO) { "NovelScanner: no EPUB cover for ${SensitiveLog.path(relativePath)}" }
                runCatching {
                    noCover.createNewFile()
                    // 清掉同书旧 fingerprint 的哨兵与封面，避免无限累积。
                    dir.listFiles()
                        ?.filter {
                            (it.name.startsWith("$NO_COVER_PREFIX$base") || it.name.startsWith("${base}_")) &&
                                it.name != noCover.name && it.name != coverFile.name
                        }
                        ?.forEach { runCatching { it.delete() } }
                }
                return null
            }
            logcat(LogPriority.INFO) {
                "NovelScanner: extracted EPUB cover (${bytes.size} bytes) for ${SensitiveLog.path(relativePath)}"
            }
            coverFile.writeBytes(bytes)
            // Clean up stale cover files / sentinels for this novel (old size/mtime).
            dir.listFiles()
                ?.filter {
                    (it.name.startsWith("$NO_COVER_PREFIX$base") || it.name.startsWith("${base}_")) &&
                        it.name != coverFile.name
                }
                ?.forEach { runCatching { it.delete() } }
            coverFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    /** Removes all cached cover files for [relativePath] (called when a novel is deleted). */
    fun deleteCoverCache(relativePath: String) {
        runCatching {
            val dir = File(context.cacheDir, "novel_covers")
            val prefix = "cover_${relativePath.hashCode()}_"
            dir.listFiles()
                ?.filter { it.name.startsWith(prefix) }
                ?.forEach { runCatching { it.delete() } }
        }
    }

    /**
     * 收集一本书目录下的章节（D-01）。
     *
     * @param failedSubdirectories 输出参数：枚举失败的子目录（相对路径）。调用方据此判断
     *   本次结果是不是"完整证据"——只要有任何子目录读不到，这本书的章节集合就不完整，
     *   不能拿去和 DB 做删除比对。
     */
    private fun collectChapters(
        dir: UniFile,
        novelName: String,
        topEntries: List<UniFile>,
        failedSubdirectories: MutableSet<String> = mutableSetOf(),
    ): List<ScannedChapter> {
        val chapters = mutableListOf<ScannedChapter>()

        fun walk(current: UniFile, relativeDir: String, entries: List<UniFile>) {
            val sorted = entries.sortedWith { a, b ->
                NovelNaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty())
            }

            for (entry in sorted) {
                val entryName = entry.name ?: continue
                if (entryName.startsWith('.')) continue
                val relativePath = "$relativeDir/$entryName"

                when {
                    entry.isDirectory -> {
                        // D-01：子目录读不到时，这本书的章节集合不完整 —— 记下失败路径，
                        // 由调用方把整本书标记为"本轮未确认"，绝不按缺失章节删行。
                        val children = listFilesSafely(entry)
                        if (children == null) {
                            failedSubdirectories += relativePath
                        } else {
                            walk(entry, relativePath, children)
                        }
                    }
                    isTxt(entryName) -> {
                        val volume = relativeDir
                            .removePrefix(novelName)
                            .removePrefix("/")
                            .ifBlank { null }
                        chapters += ScannedChapter(
                            title = entryName.substringBeforeLast('.'),
                            volume = volume,
                            volumeIndex = null,
                            relativePath = relativePath,
                            sizeBytes = lengthSafely(entry),
                            lastModified = modifiedSafely(entry),
                        )
                    }
                    // EPUB files inside a directory novel are intentionally not treated as
                    // chapters yet; directory novels are TXT-based for now.
                    else -> Unit
                }
            }
        }

        walk(dir, novelName, topEntries)

        val sorted = chapters.sortedWith { a, b ->
            NovelNaturalOrder.compare(a.relativePath, b.relativePath)
        }

        val volumeOrder = sorted.mapNotNull { it.volume }.distinct()
            .sortedWith { a, b -> NovelNaturalOrder.compare(a, b) }
            .mapIndexed { index, volume -> volume to index.toLong() }
            .toMap()

        return sorted.map { it.copy(volumeIndex = it.volume?.let { volume -> volumeOrder[volume] }) }
    }

    // --- Index synchronization --------------------------------------------

    private suspend fun synchronize(
        snapshot: List<ScannedNovel>,
        allowDeletion: Boolean,
        unverifiedPaths: Set<String> = emptySet(),
        /**
         * 是否把「已移除书架、但磁盘文件仍在」的书恢复回书架。
         *
         * **必须只在用户主动刷新时为 true**。静默自动扫描（每 5 分钟一次）若也恢复，
         * 「移除书架」会在几分钟内自己失效 —— 漫画侧早已显式这么做
         * （`ComicLibraryScanner.scanInternal(allowReshelf = !silent)`），
         * 小说侧此前遗漏，属于两端语义分叉的真实缺陷。
         */
        allowReshelf: Boolean = false,
    ): ScanSummary {
        val existingNovels = repository.getAllNovels()
        val existingChapters = repository.getAllChapters()
        val chaptersByNovelId = existingChapters.groupBy { it.novelId }
        val existingByPath = existingNovels.associateBy { it.relativePath }.toMutableMap()
        val snapshotByPath = snapshot.associateBy { it.relativePath }

        var added = 0
        var updated = 0
        var moved = 0
        var removed = 0
        val now = System.currentTimeMillis()
        // 本轮真正新入库的条目（供「发现新内容」弹窗）。移动/重命名不算新内容。
        val discovered = mutableListOf<eu.kanade.tachiyomi.data.library.ScanDiscoveredItem>()

        // Pass 1: match by relative path (unchanged novels).
        val snapshotUnmatched = mutableListOf<ScannedNovel>()
        // 「移除书架」后又在磁盘上被重新发现的书：本轮置回书架（需求：刷新/重新扫描后原始
        // 文件仍存在就应能恢复）。只改 on_shelf 标记，id/进度/章节/元数据全部原样保留。
        val reshelfIds = mutableListOf<Long>()
        for ((path, scanned) in snapshotByPath) {
            val existing = existingByPath[path]
            if (existing != null) {
                if (!existing.onShelf && allowReshelf) {
                    reshelfIds += existing.id
                }
                if (hasChanged(existing, scanned, chaptersByNovelId[existing.id].orEmpty())) {
                    val (novel, chapters) = toModel(scanned, existing.id, existing.dateAdded)
                    repository.upsertNovel(novel, chapters)
                    updated++
                }
                existingByPath.remove(path)
            } else {
                snapshotUnmatched += scanned
            }
        }

        if (reshelfIds.isNotEmpty()) {
            repository.markOnShelf(reshelfIds)
            logcat(LogPriority.INFO) {
                "NovelScanner: restored ${reshelfIds.size} novel(s) to shelf (files still present)"
            }
        }

        // Pass 2-4: handle unmatched snapshot entries (new or moved) and unmatched existing
        // entries (moved or deleted), matched by content fingerprint where possible.
        val remaining = existingByPath.values.toMutableList()
        val fingerprintOf = mutableMapOf<Long, String>()
        for (existing in remaining) {
            fingerprintOf[existing.id] = fingerprint(existing, chaptersByNovelId[existing.id].orEmpty())
        }
        // 按指纹分组取候选，避免逐候选 indexOfFirst 线性查找（O(n²) → 组内 O(1)~O(组大小)）。
        val byFp = remaining.groupBy { fingerprintOf[it.id] }

        for (scanned in snapshotUnmatched) {
            val fp = fingerprint(scanned)
            val existing = byFp[fp].orEmpty().firstOrNull { it in remaining }
            if (existing != null) {
                val (novel, chapters) = toModel(scanned, existing.id, existing.dateAdded)
                repository.moveNovel(existing.id, novel, chapters)
                moved++
                remaining.remove(existing)
            } else {
                val (novel, chapters) = toModel(scanned, -1, now)
                repository.upsertNovel(novel, chapters)
                added++
                discovered += eu.kanade.tachiyomi.data.library.ScanDiscoveredItem(
                    name = scanned.relativePath,
                    isComic = false,
                    relativePath = scanned.relativePath,
                )
            }
        }

        for (existing in remaining) {
            // D-01：本轮没能确认这本书的真实状态（目录读不到 / 子目录枚举失败 / 解析异常）。
            // 缺证据 ≠ 已删除，保留整本书与它的阅读进度，等下一轮扫描重新取证。
            if (!deletionAllowedForRecord(existing.relativePath, allowDeletion, unverifiedPaths)) {
                logcat(LogPriority.INFO) {
                    "NovelScanner: '${existing.relativePath}' could not be verified this scan, " +
                        "keeping its record"
                }
                continue
            }
            deleteCoverCache(existing.relativePath)
            repository.deleteNovel(existing.id)
            removed++
        }

        return ScanSummary(
            totalNovels = snapshot.size,
            totalChapters = snapshot.sumOf { it.chapters.size },
            addedNovels = added,
            updatedNovels = updated,
            movedNovels = moved,
            removedNovels = removed,
            discovered = discovered,
        )
    }

    /**
     * 单条记录是否允许删除（D-01 的逐书判定）。
     *
     * 拆成独立函数是为了能被单元测试直接覆盖"本轮该书未确认 → 绝不删除"这一契约，
     * 而不需要构造整个扫描器与数据库。
     */
    private fun deletionAllowedForRecord(
        relativePath: String,
        allowDeletion: Boolean,
        unverifiedPaths: Set<String>,
    ): Boolean = mayDeleteRecord(
        pathUnverified = relativePath in unverifiedPaths,
        scanComplete = true,
        allowDeletion = allowDeletion,
    )

    private fun toModel(
        scanned: ScannedNovel,
        existingId: Long,
        dateAdded: Long,
    ): Pair<Novel, List<NovelChapter>> {
        val chapters = scanned.chapters.mapIndexed { index, chapter ->
            NovelChapter(
                id = -1,
                novelId = existingId,
                title = chapter.title,
                volume = chapter.volume,
                volumeIndex = chapter.volumeIndex,
                relativePath = chapter.relativePath,
                sortIndex = index.toLong(),
                sizeBytes = chapter.sizeBytes,
                lastModified = chapter.lastModified,
                read = false,
                position = 0.0,
            )
        }

        val fileSize = if (scanned.type == NovelType.SINGLE_FILE) {
            chapters.firstOrNull()?.sizeBytes ?: 0L
        } else {
            chapters.sumOf { it.sizeBytes }
        }
        val dateModified = if (scanned.type == NovelType.SINGLE_FILE) {
            chapters.firstOrNull()?.lastModified ?: 0L
        } else {
            chapters.maxOfOrNull { it.lastModified } ?: 0L
        }

        val novel = Novel(
            id = existingId,
            title = scanned.title,
            author = null,
            type = scanned.type,
            format = scanned.format,
            relativePath = scanned.relativePath,
            coverPath = scanned.coverPath,
            fileSize = fileSize,
            chapterCount = chapters.size.toLong(),
            dateAdded = dateAdded,
            dateModified = dateModified,
            lastReadAt = null,
            currentChapterPath = null,
            currentChapterPosition = 0.0,
            readingProgress = 0.0,
            favorite = false,
            readingStatus = ReadingStatus.UNREAD,
            metadataStatus = MetadataStatus.PENDING,
            lastOpenedAt = null,
            completedAt = null,
            totalReadingTime = 0,
        )

        return novel to chapters
    }

    /**
     * True if the scanner-owned view of the novel changed: title/type/format or the chapter set
     * (matched by full relative path + size + last-modified, so intra-novel moves and content
     * edits are detected).
     *
     * ## P1-12：必须按 `sortIndex` 比较，不能用 Set
     *
     * 单文件 TXT 的所有章节共享同一个 `relativePath` / `sizeBytes` / `lastModified`，
     * 用 `Set<String>` 比较时 N 章的 key 会折叠成 1 个 —— 于是：
     *  - 旧版本用 [fallbackSingleChapter] 写下的「1 章」记录，在重新扫描时被判定为**未变化**，
     *    永远不会升级成真实的 N 章（详情页一直只显示 1 章）；
     *  - 章节数变化、章节重排也不会被识别。
     *
     * 现在把 `sortIndex` 纳入 key，并用**有序列表**（而非 Set）比较，章节的**数量与顺序**
     * 都会参与判定。这既让旧索引能安全重建，也不会把"只是顺序变了"漏掉。
     */
    private fun hasChanged(
        existing: Novel,
        scanned: ScannedNovel,
        existingChapters: List<NovelChapter>,
    ): Boolean {
        if (existing.title != scanned.title ||
            existing.type != scanned.type ||
            existing.format != scanned.format ||
            existing.coverPath != scanned.coverPath
        ) {
            return true
        }

        // 有序比较：DB 侧按 sort_index 读出，快照侧按 mapIndexed 生成，两者顺序一致。
        val existingKeys = existingChapters
            .sortedBy { it.sortIndex }
            .map { "${it.sortIndex}:${it.relativePath}:${it.sizeBytes}:${it.lastModified}" }
        val scannedKeys = scanned.chapters.mapIndexed { index, chapter ->
            "$index:${chapter.relativePath}:${chapter.sizeBytes}:${chapter.lastModified}"
        }
        return existingKeys != scannedKeys
    }

    /**
     * Content fingerprint used for rename/move detection. For a single file it is based on
     * size + last-modified (unchanged by a rename); for a directory it is based on the set of
     * chapter (basename, size, last-modified) tuples, which is unchanged when the directory is
     * renamed or moved.
     */
    private fun fingerprint(scanned: ScannedNovel): String {
        return when (scanned.type) {
            NovelType.SINGLE_FILE -> {
                val chapter = scanned.chapters.first()
                "f:${chapter.sizeBytes}:${chapter.lastModified}"
            }
            NovelType.DIRECTORY -> "d:" + sha256(
                scanned.chapters
                    .sortedBy { it.relativePath.substringAfterLast('/') }
                    .joinToString("|") {
                        "${it.relativePath.substringAfterLast('/')}:${it.sizeBytes}:${it.lastModified}"
                    },
            )
        }
    }

    private fun fingerprint(novel: Novel, chapters: List<NovelChapter>): String {
        return when (novel.type) {
            NovelType.SINGLE_FILE -> {
                val chapter = chapters.firstOrNull()
                "f:${chapter?.sizeBytes ?: 0}:${chapter?.lastModified ?: 0}"
            }
            NovelType.DIRECTORY -> "d:" + sha256(
                chapters
                    .sortedBy { it.relativePath.substringAfterLast('/') }
                    .joinToString("|") {
                        "${it.relativePath.substringAfterLast('/')}:${it.sizeBytes}:${it.lastModified}"
                    },
            )
        }
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    // --- Safe filesystem access -------------------------------------------

    /**
     * 枚举目录子项，**保留失败语义**（D-01）。
     *
     * 返回 `null` = 无法枚举（SAF 抛异常 / `listFiles()` 返回 null）；
     * 返回空列表 = 目录**确实**是空的。
     *
     * 旧实现把两者都变成 `emptyList()`，于是"读不到"与"空目录"在整条链路上不可区分，
     * 单本书的一次 SAF 抖动就被当成"用户删光了这本书"，整本书记录连同章节/已读/进度被删。
     */
    private fun listFilesSafely(file: UniFile): List<UniFile>? {
        return try {
            file.listFiles()?.toList()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to list directory: ${file.name}" }
            null
        }
    }

    private fun lengthSafely(file: UniFile): Long {
        return try {
            file.length()
        } catch (e: Exception) {
            0L
        }
    }

    private fun modifiedSafely(file: UniFile): Long {
        return try {
            file.lastModified()
        } catch (e: Exception) {
            0L
        }
    }

    private fun isTxt(name: String): Boolean = name.substringAfterLast('.', "").equals("txt", true)

    private fun isEpub(name: String): Boolean = name.substringAfterLast('.', "").equals("epub", true)

    private fun findCover(entries: List<UniFile>): String? {
        return entries.firstOrNull { entry ->
            !entry.isDirectory && entry.name?.let { name ->
                name.substringBeforeLast('.').equals("cover", ignoreCase = true) &&
                    name.substringAfterLast('.', "").lowercase() in COVER_EXTENSIONS
            } == true
        }?.name
    }

    private data class ScannedNovel(
        val title: String,
        val type: NovelType,
        val format: NovelFormat,
        val relativePath: String,
        val coverPath: String?,
        val chapters: List<ScannedChapter>,
    )

    private data class ScannedChapter(
        val title: String,
        val volume: String?,
        val volumeIndex: Long?,
        val relativePath: String,
        val sizeBytes: Long,
        val lastModified: Long,
    )

    /**
     * 上一轮扫描结果（来自 DB）的**增量复用索引**（P0）。
     *
     * 目的：文件没变化时**完全跳过解析**。DB 的 `novel_chapters` 已经保存了每章的
     * `size_bytes` / `last_modified`，与本轮 stat 一致即说明文件内容未变
     * （单文件小说的章节集合完全由该文件决定）。
     *
     * ## 为什么不能只靠内存缓存
     *
     * 旧实现只有一个容量 256 的进程内 LRU。WorkManager 可能在**新进程**里跑扫描
     * （用户下拉刷新后切后台正是这种情况），缓存必然失效；书库超过 256 本时每轮
     * 全部 miss。两者叠加就是"每次刷新都重解析整个书库"。
     *
     * 本索引是**每轮扫描开始时**从 DB 一次性构建的（一次 `getAllNovels` + 一次
     * `getAllChapters`，扫描器本来就要读这两份数据），因此没有额外 DB 开销。
     */
    private class ScanReuseIndex(
        novels: List<Novel>,
        chapters: List<NovelChapter>,
    ) {
        /** relativePath → 该书的章节行（按 sortIndex 升序）。 */
        private val byPath: Map<String, List<NovelChapter>> =
            chapters.groupBy { it.novelId }
                .let { byNovelId ->
                    novels.associate { novel ->
                        novel.relativePath to byNovelId[novel.id].orEmpty().sortedBy { it.sortIndex }
                    }
                }

        /**
         * 若这本书在 DB 中的章节行与本轮 stat 完全对应，就返回可直接复用的
         * [ScannedChapter] 列表；否则返回 null（调用方走真实解析）。
         *
         * 判定条件（全部满足才复用）：
         *  1. 存在该书且章节数 > 0；
         *  2. **所有**章节行的 size 都等于当前文件 size、mtime 都等于当前 mtime
         *     （单文件小说的章节共享同一个文件，所以这是逐行一致的恒等式）；
         *  3. 章节的 relativePath 非空。
         *
         * 不满足任一条件就重算 —— 宁可多解析一次，也不复用可能过期的章节表。
         */
        fun chaptersFor(relativePath: String, size: Long, mtime: Long): List<ScannedChapter>? {
            val rows = byPath[relativePath] ?: return null
            if (rows.isEmpty()) return null
            // 旧版本可能把 0 写进 size/mtime（解析失败过），不能据此认定"未变化"。
            if (size <= 0 || mtime <= 0) return null
            for (row in rows) {
                if (row.sizeBytes != size || row.lastModified != mtime) return null
            }
            return rows.map { row ->
                ScannedChapter(
                    title = row.title,
                    volume = row.volume,
                    volumeIndex = row.volumeIndex,
                    relativePath = row.relativePath,
                    sizeBytes = row.sizeBytes,
                    lastModified = row.lastModified,
                )
            }
        }
    }

    companion object {
        /** Minimum interval between automatic background rescans. */
        const val AUTO_SCAN_INTERVAL_MS = 5 * 60 * 1000L

        /** 「本 fingerprint 已确认无封面」哨兵文件前缀（见 [extractEpubCover]）。 */
        private const val NO_COVER_PREFIX = ".nocover_"

        /**
         * 删除保护判定（数据安全优先）：
         *  - root 刚切换 / 删除暂停期间禁止删除任何旧记录；
         *  - 本次扫描快照为空（0 本）时也禁止删除；
         *  - 仅当 root 稳定、暂停已解除且确实发现新数据时才允许正常增量删除。
         */
        internal fun deletionAllowed(rootChanged: Boolean, snapshotSize: Int, paused: Boolean): Boolean =
            !rootChanged && !paused && snapshotSize > 0

        /**
         * 某本书本轮是否**允许**参与删除判定（D-01）。
         *
         * 全库层面的 [deletionAllowed] 只看"整库有没有数据"，无法表达"这本书本轮没读到"。
         * 每条记录在删除前都必须再过一次这个判定：
         *  - [pathUnverified]：本轮该条目枚举失败/解析异常 → 缺证据，保留；
         *  - [scanComplete]：本轮顶层目录都读不到 → 整轮没有证据，一本都不删。
         *
         * 这几条是**独立**的保护：任意一条不满足就保留记录，只有全部满足才允许删除。
         */
        internal fun mayDeleteRecord(
            pathUnverified: Boolean,
            scanComplete: Boolean,
            allowDeletion: Boolean,
        ): Boolean = allowDeletion && scanComplete && !pathUnverified

        private val COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    }
}

sealed interface NovelLibraryState {
    data class Idle(val lastScan: ScanSummary? = null) : NovelLibraryState
    data object Scanning : NovelLibraryState
    data object NoRootDirectory : NovelLibraryState
    data object NoNovelDirectory : NovelLibraryState
    data object Error : NovelLibraryState
}

data class ScanSummary(
    val totalNovels: Int,
    val totalChapters: Int,
    val addedNovels: Int,
    val updatedNovels: Int,
    val movedNovels: Int,
    val removedNovels: Int,
    /**
     * 本轮**真正新入库**的条目（用于「发现新内容」弹窗）。
     *
     * 只包含 `added`（新增），**不含**移动/重命名匹配（那是同一本书换了位置，不是"新内容"），
     * 也不含"移除后又被发现"的恢复项。失败项走
     * [eu.kanade.tachiyomi.data.library.ScanDiscoveryFailure]，绝不混进本列表。
     */
    val discovered: List<eu.kanade.tachiyomi.data.library.ScanDiscoveredItem> = emptyList(),
) {
    companion object {
        fun empty() = ScanSummary(0, 0, 0, 0, 0, 0)
    }
}
