package tachiyomi.domain.storage.service

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import kotlinx.coroutines.yield
import logcat.LogPriority
import tachiyomi.core.common.preference.commitAtomically
import tachiyomi.core.common.storage.LegacyStorageRoots
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.novel.service.NovelLibraryPreferences

/**
 * 统一「本地阅读库」根目录管理 —— 小说与本地漫画共享同一个根目录。
 *
 * 用户无需选择：默认使用 默认存储位置（通常 `/storage/emulated/0/Yomik`）作为 root；
 * 用户也可在 UI 里更换（保存在 novelLibraryRoot 偏好）。本类负责：
 *  - 提供 `root/novel`（小说）与 `root/comic`（本地漫画）两个 App 管理目录（自动创建）；
 *  - 首次使用时自动创建缺失的目录，失败必须明确上报，绝不静默；
 *  - 旧数据兼容：检测 旧版 `baseDir/local`（旧漫画）与旧 `novel/` 位置，
 *    供「导入旧书库」迁移使用（迁移只复制、绝不移动/删除/覆盖源文件）。
 */
class LocalLibraryRoot(
    private val context: Context,
    private val novelPreferences: NovelLibraryPreferences,
    private val storagePreferences: StoragePreferences,
) {

    /**
     * 当前「本地阅读库」根目录 URI。
     * 优先使用用户显式选择的 root（novelLibraryRoot）；未选择时回退到 默认存储位置
     * （storagePreferences.baseStorageDirectory，通常是 `/storage/emulated/0/Yomik`），
     * 使「正常情况下无需选择」——打开即可用默认目录。
     */
    fun getRootUri(): String {
        return novelPreferences.novelLibraryRoot.get().takeIf { it.isNotBlank() }
            ?: storagePreferences.baseStorageDirectory.get()
    }

    /** root 是否可用（默认存储位置存在即视为已设置）。 */
    fun isRootSet(): Boolean = getRoot() != null

    /** 用户是否显式自定义过 root（区别于默认位置）。 */
    fun isCustomRoot(): Boolean = novelPreferences.novelLibraryRoot.get().isNotBlank()

    /** 解析当前 root；URI 为空或已失效（被删除/权限丢失）返回 null。 */
    fun getRoot(): UniFile? {
        val uri = getRootUri()
        if (uri.isBlank()) return null
        return try {
            UniFile.fromUri(context, uri.toUri())?.takeIf { it.exists() }
        } catch (_: Exception) {
            null
        }
    }

    /** 小说目录 `root/novel`；不存在返回 null。 */
    fun getNovelDirectory(): UniFile? = getRoot()?.findFile(NOVEL_DIR)

    /** 本地漫画目录 `root/comic`；不存在返回 null。 */
    fun getComicDirectory(): UniFile? = getRoot()?.findFile(COMIC_DIR)

    /**
     * 确保 `.novel` / `.comic` 存在（不存在则创建）。已存在直接使用、绝不改动内容。
     * 创建结果显式返回：任一步失败都会带错误原因，调用方必须向用户展示。
     */
    fun ensureDirectories(): EnsureResult {
        val root = getRoot()
        if (root == null) {
            return EnsureResult(
                null,
                null,
                novelCreated = false,
                comicCreated = false,
                rootError = "no root selected or root is invalid",
            )
        }

        var novelDir = root.findFile(NOVEL_DIR)
        var novCreated = false
        var novelError: String? = null
        if (novelDir == null) {
            novelDir = try {
                root.createDirectory(NOVEL_DIR)?.also { novCreated = true }
            } catch (e: Exception) {
                novelError = e.message ?: e.javaClass.simpleName
                null
            }
        }

        var comicDir = root.findFile(COMIC_DIR)
        var comCreated = false
        var comicError: String? = null
        if (comicDir == null) {
            comicDir = try {
                root.createDirectory(COMIC_DIR)?.also { comCreated = true }
            } catch (e: Exception) {
                comicError = e.message ?: e.javaClass.simpleName
                null
            }
        }

        // P0-1（第三级，最小可行部分）：写入 `.nomedia`。
        //
        // 这一步**不移动任何用户文件**，只是让系统媒体扫描器不再索引这两个目录。此前隐藏空间
        // 只是逻辑隐藏：相册/文件管理器的媒体库里仍能看到封面与书籍文件，等于从应用外泄露。
        // `.nomedia` 是 Android 官方的"不要索引此处"约定，覆盖整个子树，且完全可逆
        // （删掉该文件即可恢复索引）。
        //
        // 真正的**文件级**隐私（私有目录 / 文件名混淆 / 内容加密）是更大的一次改造：
        // 见 agent/P0-1-FILE-PRIVACY-ASSESSMENT.md 的评估与拒绝理由 —— 在没有迁移验证与回滚
        // 机制的前提下批量移动用户文件，风险高于收益。
        writeNoMediaMarker(novelDir)
        writeNoMediaMarker(comicDir)

        return EnsureResult(
            novelDir = novelDir,
            comicDir = comicDir,
            novelCreated = novCreated,
            comicCreated = comCreated,
            novelError = novelError,
            comicError = comicError,
        )
    }

    /**
     * Creates `<dir>/.nomedia` if absent.
     *
     * Deliberately best-effort: on a SAF root the dot-file may be rejected, and failing to write it
     * must never block using the library. Failure is silent here because callers treat directory
     * setup as the success criterion; the file is a hardening measure, not a functional dependency.
     */
    private fun writeNoMediaMarker(dir: UniFile?) {
        if (dir == null) return
        runCatching {
            if (dir.findFile(NO_MEDIA_FILE) == null) {
                dir.createFile(NO_MEDIA_FILE)
            }
        }.onFailure { e ->
            // SAF 根（`content://...`）不保证允许创建以 `.` 开头的文件：某些 DocumentsProvider
            // 会拒绝。这里必须**降级但不失败**——媒体索引是加固项，不是书库可用性的前提。
            // 但也不能完全静默：日志里要能看出"这个 root 上 .nomedia 没写成"，
            // 否则用户以为已经隔离、实际相册仍能看到封面。
            logcat(LogPriority.WARN, e) {
                "LocalLibraryRoot: could not write .nomedia under ${runCatching { dir.uri }.getOrNull()} " +
                    "(SAF providers may reject dot-files; library remains usable)"
            }
        }
    }

    // ---- 旧数据兼容（迁移源） -------------------------------------------

    /** 切换 root 前保存的旧小说根（`旧root/novel`），用于迁移提示。 */
    fun getLegacyNovelRootUri(): String = novelPreferences.legacyLibraryRoot.get()

    /** 上次实际扫描的 root（持久化，跨进程重启保留，用于精确判定 root 是否真正切换）。 */
    fun getLastScannedRootUri(): String = novelPreferences.lastScannedRootUri.get()

    /** 记录本轮实际扫描的 root。 */
    fun setLastScannedRootUri(uri: String) {
        novelPreferences.lastScannedRootUri.set(uri)
    }

    /**
     * 删除是否处于暂停状态（持久化，跨进程重启保留；D-02 / C-02）。
     *
     * @return true 表示"旧库可能尚未迁移，禁止任何自动删除"。
     */
    fun isDeletionPaused(): Boolean = novelPreferences.deletionPausedForRoot.get().isNotEmpty()

    /** 触发暂停时的 root（未暂停时为空串），仅用于日志/排查。 */
    fun deletionPausedRoot(): String = novelPreferences.deletionPausedForRoot.get()

    /**
     * 原子记录"本轮扫描的结果"，把暂停状态与 [lastScannedRootUri] 绑成一次写。
     *
     * ## 为什么必须原子（D-02 / C-02）
     *
     * 这两个值共同决定下一轮是否允许删除：
     *  - [lastScannedRootUri] 说明"上次可信的库根是哪个"；
     *  - 暂停位说明"旧库还没清理，别删"。
     *
     * 旧实现只写 [lastScannedRootUri]、暂停位只在内存里，于是两者会在进程重启后
     * **互相矛盾**（root 已是新值 + 暂停位丢失 = 旧库记录被当作已删除清空）。
     *
     * 现在两者在同一调用里更新，且顺序保证"先落暂停、后推进 root"，任何时刻被杀进程
     * 都不会留下"root 已推进但暂停位没落盘"的组合。SharedPreferences 的 `commit()`
     * 把同一批修改作为一次事务提交，因此两个键要么都生效、要么都不生效。
     *
     * @param scannedRoot 本轮**成功**扫描的 root（调用方保证 root 可访问、扫描未中断）。
     * @param pauseDeletion true = 进入删除暂停（并记录 [scannedRoot] 为触发根）。
     */
    fun recordScanOutcome(scannedRoot: String, pauseDeletion: Boolean) {
        with(novelPreferences.preferenceStore) {
            commitAtomically { batch ->
                // 先写暂停位：即使进程在后续步骤被杀，暂停也已经在盘上，
                // 下一轮扫描只会"多保护一次"，绝不误删。
                if (pauseDeletion) {
                    batch.put(novelPreferences.deletionPausedForRoot, scannedRoot)
                } else {
                    batch.remove(novelPreferences.deletionPausedForRoot)
                }
                // 只有不暂停时才推进"上次扫描的 root"。暂停期间保持旧值，
                // 使下一轮扫描仍然看到 rootChanged = true，继续保护旧库。
                if (!pauseDeletion) {
                    batch.put(novelPreferences.lastScannedRootUri, scannedRoot)
                }
            }
        }
    }

    /**
     * 解除删除暂停（用户明确执行「导入旧书库」或显式「清空索引」后调用）。
     *
     * ## 为什么要把 lastScannedRootUri 也一起改写
     *
     * 暂停期间我们故意**不**推进 `lastScannedRootUri`，所以它仍是旧 root。
     * 若只清暂停位而不同步推进 root，下一次扫描又会判定 `rootChanged = true`
     * → 再次暂停 → 用户永远清不掉（"暂停状态永久残留，正常扫描无法执行"）。
     *
     * 因此解除暂停时把当前 root 一并记为"已扫描"，让增量语义立即恢复。
     * 这两个写同样在 [recordScanOutcome] 的同一次原子提交里完成。
     */
    fun clearDeletionPause() {
        recordScanOutcome(scannedRoot = getRootUri(), pauseDeletion = false)
    }

    /**
     * 旧小说目录候选（去重、按存在性过滤、排除当前 root 下的目录）：
     *  1. 切换前的旧小说根下的 `novel/`;
     *  2. 默认存储位置（autobackup/downloads 所在处）下的 `novel/`。
     * 当前 root 下的 `novel` 是正在使用的目录，不算旧位置（默认 root 场景不误报迁移）。
     */
    fun getLegacyNovelDirectories(): List<UniFile> {
        val currentRootUri = runCatching { getRoot()?.uri.toString() }.getOrNull()
        val bases = mutableListOf<UniFile>()
        getLegacyNovelRootUri().takeIf { it.isNotBlank() }?.let { uri ->
            runCatching { UniFile.fromUri(context, uri.toUri()) }.getOrNull()
                ?.takeIf { it.exists() }
                ?.let { bases.add(it) }
        }
        getBaseStorageDirectory()?.let { bases.add(it) }
        bases.addAll(getRebrandLegacyRoots())

        return bases
            .filterNot { base -> base.uri.toString() == currentRootUri }
            .mapNotNull { base -> runCatching { base.findFile(LEGACY_NOVEL_DIR) }.getOrNull() }
            .filter { runCatching { it.exists() }.getOrElse { false } }
            .distinctBy { runCatching { it.uri.toString() }.getOrNull() }
    }

    /**
     * 旧本地漫画目录：优先取原版 `baseDir/local`，否则回退到旧品牌根目录下的 `comic/`
     * （重建品牌前的 `<外部存储>/Hihon/comic`）。两处都只读，仅作为导入来源。
     */
    fun getLegacyComicDirectory(): UniFile? {
        getBaseStorageDirectory()
            ?.let { base -> runCatching { base.findFile(LEGACY_COMIC_DIR) }.getOrNull() }
            ?.takeIf { runCatching { it.exists() }.getOrElse { false } }
            ?.let { return it }

        return getRebrandLegacyRoots()
            .asSequence()
            .mapNotNull { root -> runCatching { root.findFile(COMIC_DIR) }.getOrNull() }
            .firstOrNull { runCatching { it.exists() }.getOrElse { false } }
    }

    /**
     * Roots that older builds of this app used for the library, i.e. sibling directories of the
     * current default root that carry the pre-rebrand brand name (`<external storage>/Hihon`).
     *
     * These are only ever *read*, so an existing library can be imported into `Yomik/`:
     * - the directory itself is never renamed, moved or deleted;
     * - a source equal to the current root is filtered out;
     * - missing or unreadable directories are skipped silently.
     */
    fun getRebrandLegacyRoots(): List<UniFile> {
        val current = runCatching { getRoot()?.uri.toString() }.getOrNull()
        return LegacyStorageRoots.directories(context)
            .mapNotNull { file -> runCatching { UniFile.fromFile(file) }.getOrNull() }
            .filter { runCatching { it.exists() }.getOrElse { false } }
            .filterNot { runCatching { it.uri.toString() }.getOrNull() == current }
    }

    /** 一级条目数（忽略隐藏条目）——用于迁移提示的粗略计数。 */
    fun countTopLevelEntries(dir: UniFile?): Int {
        if (dir == null) return 0
        val entries = runCatching { dir.listFiles() }.getOrNull() ?: return 0
        return countVisibleEntries(entries.mapNotNull { it.name })
    }

    /** 旧版存储位置（管 autobackup / downloads / 旧 local）。 */
    private fun getBaseStorageDirectory(): UniFile? {
        val uri = storagePreferences.baseStorageDirectory.get()
        if (uri.isBlank()) return null
        return runCatching { UniFile.fromUri(context, uri.toUri())?.takeIf { it.exists() } }.getOrNull()
    }

    /**
     * 把 [source] 下的一级内容复制到 [targetDir]（新建的子目录），递归复制子目录。
     * 绝不移动/删除源；目标已存在同名条目则跳过（绝不覆盖）。返回复制的条目数。
     * 每处理一个条目让出一次，避免独占 IO 线程。
     */
    suspend fun copyInto(source: UniFile, targetDir: UniFile): CopiedSummary {
        var copied = 0
        var skipped = 0
        val sourceEntries = runCatching { source.listFiles().orEmpty().toList() }.getOrElse { emptyList() }
        for (entry in sourceEntries) {
            val name = entry.name ?: continue
            if (name.startsWith('.')) continue
            val target = runCatching { targetDir.findFile(name) }.getOrNull()
            if (target != null) {
                skipped++
                yield()
                continue
            }
            if (entry.isDirectory) {
                val createdDir = runCatching { targetDir.createDirectory(name) }.getOrNull()
                if (createdDir != null) {
                    copyTree(entry, createdDir)
                    copied++
                }
            } else {
                copyStream(entry, runCatching { targetDir.createFile(name) }.getOrNull())
                copied++
            }
            yield()
        }
        return CopiedSummary(copied, skipped)
    }

    private suspend fun copyTree(source: UniFile, target: UniFile) {
        for (entry in source.listFiles().orEmpty()) {
            val name = entry.name ?: continue
            if (name.startsWith('.')) continue
            if (entry.isDirectory) {
                val child = target.createDirectory(name) ?: continue
                copyTree(entry, child)
            } else {
                copyStream(entry, target.createFile(name))
            }
            yield()
        }
    }

    private fun copyStream(source: UniFile, target: UniFile?) {
        if (target == null) return
        try {
            val input = source.openInputStream() ?: return
            input.use { ins ->
                val output = target.openOutputStream() ?: return
                output.use { outs -> ins.copyTo(outs) }
            }
        } catch (_: Exception) {
            // 复制失败保留源文件与已复制部分；单个条目失败不影响整体。
        }
    }

    data class EnsureResult(
        val novelDir: UniFile?,
        val comicDir: UniFile?,
        val novelCreated: Boolean,
        val comicCreated: Boolean,
        val novelError: String? = null,
        val comicError: String? = null,
        val rootError: String? = null,
    ) {
        val succeeded: Boolean get() = novelDir != null && comicDir != null
    }

    data class CopiedSummary(val copied: Int, val skipped: Int)

    companion object {
        /**
         * 一轮扫描**开始时**的删除保护决策（纯函数，可直接单测）。
         *
         * 小说与漫画两个扫描器都用它，保证"根目录切换保护策略一致"（D-02 要求）。
         *
         * @param previousRoot 持久化的"上次成功扫描的 root"。
         * @param currentRoot 本轮要扫描的 root。
         * @param paused 持久化的暂停标记。
         * @param hasExistingRecords 索引里是否已有记录（空库不需要保护，也不该被暂停卡住）。
         * @return 本轮是否应处于暂停状态。
         */
        fun shouldPauseDeletion(
            previousRoot: String,
            currentRoot: String,
            paused: Boolean,
            hasExistingRecords: Boolean,
        ): Boolean {
            // 已暂停：保持暂停，直到用户显式解除（导入旧库/清空索引）。
            if (paused) return true
            // 从未扫描过（首次使用/升级过渡）：没有"旧库"需要保护，不暂停。
            if (previousRoot.isBlank()) return false
            // root 没变：正常增量语义。
            if (previousRoot == currentRoot) return false
            // root 真的换了：只有存在旧记录时才需要保护（空库没有可丢的东西）。
            return hasExistingRecords
        }

        /** 仅供迁移复制/统计使用的可见条目判定（忽略隐藏文件）。 */
        fun countVisibleEntries(names: List<String>): Int = names.count { !it.startsWith('.') }

        /** 小说模块读取目录（App 自动创建，用户无需手动建）。 */
        const val NO_MEDIA_FILE = ".nomedia"

        const val NOVEL_DIR = "novel"

        /** 本地漫画模块读取目录（App 自动创建，用户无需手动建）。 */
        const val COMIC_DIR = "comic"

        /** 历史小说目录名（迁移源，与当前目录同名；通过排除当前 root 判定是否旧位置）。 */
        const val LEGACY_NOVEL_DIR = "novel"

        /** 旧版本地漫画目录名（迁移源）。 */
        const val LEGACY_COMIC_DIR = "local"
    }
}
