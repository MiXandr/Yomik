package eu.kanade.tachiyomi.source.remote

import eu.kanade.tachiyomi.data.remotemanga.EndpointResult
import eu.kanade.tachiyomi.data.remotemanga.LibraryResolution
import eu.kanade.tachiyomi.data.remotemanga.RemoteComicRecoveryPolicy
import eu.kanade.tachiyomi.data.remotemanga.RemoteConnectionManager
import eu.kanade.tachiyomi.data.remotemanga.RemoteIndexDb
import eu.kanade.tachiyomi.data.remotemanga.RemoteLoadDiagnostic
import eu.kanade.tachiyomi.data.remotemanga.RemoteLoadStage
import eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGate
import eu.kanade.tachiyomi.data.remotemanga.RemotePageRequestGateHolder
import eu.kanade.tachiyomi.data.remotemanga.RemotePageResult
import eu.kanade.tachiyomi.data.remotemanga.RemoteServerStore
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApi
import eu.kanade.tachiyomi.data.remotemanga.YacReaderApiSession
import eu.kanade.tachiyomi.data.remotemanga.remoteProgressUploadLine
import eu.kanade.tachiyomi.data.remotemanga.resolveLibraryIdByUuid
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * 远程漫画页数据源抽象 —— [eu.kanade.tachiyomi.ui.reader.loader.RemotePageLoader] 的唯一依赖。
 *
 * 拆出接口的目的是让 PageLoader 的加载/重试/进度桥接逻辑可以在 JVM 单测中验证；
 * 生产实现 [YacReaderRemoteComicPageSource] 包装 YACReader /v2 API 与 RemoteIndexDb。
 * 接口本身无 Android 依赖（可 JVM 测）；生产实现保持 internal。
 */
interface RemoteComicPageSource {

    /** 页数（RemoteIndexDb 缓存 + 最近一次 openComic 回写的 numpages；<=0 表示不可用）。 */
    fun pageCount(): Int

    /** 确保 openComic 会话有效；失败返回 false（离线 / openComic 非 200）。 */
    suspend fun ensureSession(): Boolean

    /**
     * 取一页的可区分结果（[RemotePageResult]）。调用方（RemotePageLoader）按语义分流：
     * Loading 退避重试、NoSession 调用 [resetSession] 后重开、NotFound 走受控恢复流程。
     *
     * @param priority 当前可见页用 [RemotePageRequestGate.Priority.VISIBLE]，预取用 `PREFETCH`。
     */
    suspend fun fetchPage(
        index: Int,
        priority: RemotePageRequestGate.Priority = RemotePageRequestGate.Priority.VISIBLE,
    ): RemotePageResult

    /**
     * 会话失效（服务端返回 424，或 404 判定为"会话槽空"）时重置"已打开"标志，
     * 使下一次 [ensureSession] 重新 openComic。
     * 默认空实现（不支持的实现保持原行为）。
     */
    fun resetSession() {}

    /**
     * 重新拉取服务端书库列表并按 **UUID** 重新解析当前有效 libraryId（P3）。
     *
     * 仅在"同一漫画连续两次 404"时由 loader 调用，有次数上限（loader 侧控制）。
     * 返回：
     *  - `true`：libraryId 已确认为有效（可能未变化），可以重新 openComic；
     *  - `false`：本次未能确认（网络失败等），调用方应停止恢复；
     *
     * UUID 在服务端已不存在时，实现必须把后续取页判为"书库已变化"的明确错误，
     * **不得**按书库名称兜底匹配（多库同名会串库）。
     */
    suspend fun refreshLibraryIndex(): Boolean = false

    /**
     * 会话代次：每次 resetSession / 重新 openComic 递增。
     * 调用方用它在异步返回时判断"结果是否属于当前会话"，丢弃过期结果（P7）。
     */
    val sessionGeneration: Long get() = 0L

    /** 当前使用的服务端会话 token（诊断/日志用，不参与业务判断）。 */
    val currentToken: String get() = ""

    /** 上传阅读进度：先写本地镜像（RemoteIndexDb，1-based），再单向写入 YACReader /v2/sync。 */
    suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int)
}

/**
 * 生产实现：YACReader /v2 API + RemoteIndexDb。身份从 manga/chapter url 解析。
 *
 * ## 会话一致性（P7）
 * 同一本漫画的 `openComic` 与**全部**取页请求使用同一个 token，且该 token 在
 * `openComic` 成功那一刻被**绑定**（[boundToken]）。`resetSession()` 会清空绑定，
 * 下一次 `ensureSession()` 重新 openComic 并重新绑定 —— 取页永远不会拿"另一次打开"
 * 的 token，也不会跨漫画复用（token 本身按 comic 派生，见 [YacReaderApiSession.comicToken]）。
 *
 * ## 库 id 漂移（P3）
 * [effectiveLibraryId] 从 `by lazy` 改为可变：默认仍走原有 3 条保守规则（零成本快路径），
 * 但连续两次 404 后可由 [refreshLibraryIndex] 按 **UUID** 重新解析并持久化迁移本地索引。
 */
internal class YacReaderRemoteComicPageSource(
    mangaUrl: String,
    chapterUrl: String,
    private val api: YacReaderApi,
    private val conn: RemoteConnectionManager,
    private val serverStore: RemoteServerStore,
    private val indexDb: RemoteIndexDb,
) : RemoteComicPageSource {

    private val identity: RemoteComicIdentity =
        RemoteComicIdentity.parseMangaUrl(mangaUrl) ?: error("Not a remote manga url: $mangaUrl")

    private val comicId: Int =
        RemoteComicIdentity.parseChapterUrl(chapterUrl) ?: error("Not a remote chapter url: $chapterUrl")

    private val server = serverStore.get(identity.serverId)

    /** 每漫画独立会话 token：openComic/getPageBytes 用，避免邻章 preload 顶掉当前漫画会话。 */
    private val comicToken: String = YacReaderApiSession.comicToken(comicId)

    /**
     * **本次打开实际使用的 token**（P7 的核心）。
     *
     * 取页只允许用这里绑定的值：它由一次**成功的** openComic 写入。
     * 未打开时（null）取页会先 `ensureSession()`，不会凭空发一个无会话请求。
     */
    @Volatile
    private var boundToken: String? = null

    private var opened = false

    /** 会话代次：resetSession / 重新 openComic 时递增，用于丢弃过期异步结果（P7）。 */
    @Volatile
    private var generation: Long = 0L

    /** 最近一次 openComic 回写的服务端 numpages（>0 时优先于本地缓存，避免 0/过期值导致空页列表）。 */
    private var openedNumPages: Int? = null

    /**
     * 运行时解析出的**有效库 id**。
     *
     * 为什么必须解析：[mangaUrl] 里固化的 libraryId 是漫画镜像创建当时的服务端 id。
     * 电脑端书库被重组/重建后，同一个库的 id 会变化（真机实测 3→2，uuid 不变），
     * 浏览页会把本地索引迁移到新 id 并自愈，但 应用数据库 里 `manga.url` 仍是旧 id ——
     * 于是出现"目录能正常列出、点进去正文 404/空页列表"这种极难归因的现象。
     *
     * 规则（与浏览页 Fix E 一致，保守优先）：
     *  1. 旧 id 在缓存库中仍存在 → 直接用（正常路径，零额外查询成本）；
     *  2. 旧 id 不存在且缓存里**只有一个库** → 用该库（唯一可确定，等价于浏览页的安全重关联）；
     *  3. 多库且无法唯一确定 → 保留旧 id（不猜测，避免读到别的库的同名漫画）。
     *  4. 连续两次 404 后由 [refreshLibraryIndex] 按 **UUID** 权威重解析并覆盖（P3）。
     */
    @Volatile
    private var effectiveLibraryId: Int = identity.libraryId

    /** 是否已按 UUID 权威解析过（避免重复拉库列表）。 */
    @Volatile
    private var libraryVerified = false

    /** UUID 在服务端已不存在：后续取页直接报"书库已变化"，不再猜测。 */
    @Volatile
    private var libraryGone = false

    init {
        // 快路径：缓存里这个 id 还在就无需任何网络/额外查询。
        val cached = indexDb.getLibraries(identity.serverId)
        effectiveLibraryId = when {
            cached.any { it.remoteId == identity.libraryId } -> identity.libraryId
            cached.size == 1 -> cached.first().remoteId
            else -> identity.libraryId
        }
    }

    override val sessionGeneration: Long get() = generation

    override val currentToken: String get() = boundToken ?: comicToken

    private fun knownComic() = indexDb.getComic(identity.serverId, effectiveLibraryId, comicId)

    override fun pageCount(): Int {
        // P2：openComic 返回的最新 numpages 是权威；本地缓存只作兜底。
        openedNumPages?.takeIf { it > 0 }?.let { return it }
        return knownComic()?.numPages ?: 0
    }

    override suspend fun ensureSession(): Boolean {
        val server = server ?: return false
        val base = (conn.ensureEndpoint(server) as? EndpointResult.Ok)?.baseUrl ?: return false
        if (opened && boundToken != null) return true
        if (libraryGone) {
            logcat(LogPriority.WARN) { "Remote: skipping openComic, library uuid is gone (comic=$comicId)" }
            return false
        }
        val startedAt = System.currentTimeMillis()
        val libraryId = effectiveLibraryId
        if (libraryId != identity.libraryId) {
            logcat(LogPriority.WARN) {
                "Remote: library id drift in reader ${identity.libraryId} -> $libraryId (comic=$comicId)"
            }
        }
        // P7：openComic 与取页使用同一个 token，且该 token 在成功后被绑定。
        val token = comicToken
        var result = api.openComic(
            base,
            libraryId,
            comicId,
            token = token,
            credential = server.credential,
            allowInsecureCredential = server.allowsPlaintextCredential,
        )
        // 424 = 服务端不认识这个会话 token（请求明确无 header 才会出现）。
        // 这不是"漫画不存在"，重开一次即可自愈；不重试会把可恢复状态显示成打开失败。
        if (!result.ok && result.httpStatus == 424) {
            logcat(LogPriority.WARN) {
                "Remote: open got 424 (session unknown), retrying once (comic=$comicId)"
            }
            result = api.openComic(
                base,
                libraryId,
                comicId,
                token = token,
                credential = server.credential,
                allowInsecureCredential = server.allowsPlaintextCredential,
            )
        }
        opened = result.ok
        if (opened) {
            boundToken = token
            generation++
        } else {
            boundToken = null
        }
        // 诊断：打开失败是"特定文件夹打不开"的第一分叉点——必须能看出是 openComic 失败
        // （404=漫画在电脑端失效/目录打不开、424=会话无法建立）还是连会话都没建立。
        logcat(if (opened) LogPriority.DEBUG else LogPriority.WARN) {
            RemoteLoadDiagnostic(
                stage = RemoteLoadStage.OPEN_COMIC,
                endpoint = base,
                libraryId = libraryId,
                comicId = comicId,
                pageCount = (result.numPages ?: 0L).toInt(),
                httpStatus = result.httpStatus,
                elapsedMs = System.currentTimeMillis() - startedAt,
                detail = if (opened) null else "open-failed",
            ).toLogLine()
        }
        if (opened) {
            // 服务端 numpages 回写本地缓存（>0 才写，0 可能是扫描中间态，不覆盖有效值）。
            result.numPages?.takeIf { it > 0 }?.let { numPages ->
                openedNumPages = numPages.toInt()
                indexDb.updateComicNumPages(identity.serverId, libraryId, comicId, numPages.toInt())
            }
        }
        return opened
    }

    override fun resetSession() {
        opened = false
        boundToken = null
        generation++
        // 同漫画在飞的旧请求属于上一个会话，其结果不得被复用（P7）。
        RemotePageRequestGateHolder.current().invalidateComic("$effectiveLibraryId/$comicId")
    }

    /**
     * 按 UUID 权威重解析 libraryId（P3）。
     *
     * 只在"同一漫画连续两次 404"时调用一次：
     *  - `GET /v2/libraries` 拿最新列表；
     *  - 用**本地记录的 UUID**（不是名称）锚定当前库；
     *  - 解析成功 → `db.upsertLibraries` + `db.migrateLibraryId`（保留阅读进度）→ 可重开漫画；
     *  - UUID 不存在 → [libraryGone]=true，后续明确报错，**绝不按名称兜底**（防串库）。
     */
    override suspend fun refreshLibraryIndex(): Boolean {
        val server = server ?: return false
        val base = (conn.ensureEndpoint(server) as? EndpointResult.Ok)?.baseUrl ?: return false

        // UUID 锚点来源顺序：本地库缓存（按当前有效 id）→ 漫画行跨库反查。
        val cached = indexDb.getLibraries(identity.serverId)
        val uuid = cached.firstOrNull { it.remoteId == effectiveLibraryId }?.uuid
            ?.takeIf { it.isNotBlank() }
            ?: indexDb.findComicLibraryUuid(identity.serverId, comicId)?.uuid
        if (uuid.isNullOrBlank()) {
            // 连库 UUID 都没有（本地索引从未同步过）：无法做权威匹配，保持现状，交给上层报错。
            logcat(LogPriority.WARN) { "Remote: no library uuid known for comic=$comicId, cannot re-resolve" }
            return false
        }

        val serverLibs = api.getLibraries(
            base,
            server.credential,
            allowInsecureCredential = server.allowsPlaintextCredential,
        )
        if (serverLibs == null) {
            // 网络/协议失败：不改动任何本地状态（避免把瞬时失败当成"库没了"）。
            logcat(LogPriority.WARN) { "Remote: library list fetch failed during recovery (comic=$comicId)" }
            return false
        }

        return when (val resolution = resolveLibraryIdByUuid(uuid, serverLibs)) {
            is LibraryResolution.Resolved -> {
                val newId = resolution.libraryId
                indexDb.upsertLibraries(
                    identity.serverId,
                    serverLibs.map { RemoteIndexDb.LibraryRow(it.id.toInt(), it.uuid, it.name) },
                    System.currentTimeMillis(),
                )
                if (newId != effectiveLibraryId) {
                    logcat(LogPriority.WARN) {
                        "Remote: library id re-resolved by uuid $uuid: $effectiveLibraryId -> $newId (comic=$comicId)"
                    }
                    // 迁移本地索引（保留阅读进度），与新 id 对齐。
                    indexDb.migrateLibraryId(identity.serverId, effectiveLibraryId, newId)
                    effectiveLibraryId = newId
                } else {
                    libraryVerified = true
                }
                // 库 id 可能变了：旧会话（旧 libraryId）已无意义，必须重新打开。
                resetSession()
                true
            }

            LibraryResolution.Gone -> {
                // UUID 已不存在：明确标记，禁止按名称匹配到别的库（多库同名会串库）。
                logcat(LogPriority.WARN) {
                    "Remote: library uuid $uuid no longer exists on server (comic=$comicId, ${serverLibs.size} libraries)"
                }
                libraryGone = true
                false
            }
        }
    }

    /** 取页时的库 id 合法性快判（供 loader 区分"库已变化"与"页不存在"）。 */
    internal fun isLibraryGone(): Boolean = libraryGone

    /** 是否已用 UUID 权威确认过当前库 id。 */
    internal fun isLibraryVerified(): Boolean = libraryVerified

    override suspend fun fetchPage(
        index: Int,
        priority: RemotePageRequestGate.Priority,
    ): RemotePageResult {
        if (libraryGone) return RemotePageResult.NotFound
        val server = server ?: return RemotePageResult.Failed
        val base = (conn.ensureEndpoint(server) as? EndpointResult.Ok)?.baseUrl ?: return RemotePageResult.Failed
        // P7：只用本次成功 openComic 绑定的 token；未绑定时不得发取页请求
        // （否则会撞出一个"空会话"404，把可恢复状态误判成页不存在）。
        val token = boundToken ?: return RemotePageResult.NoSession
        // 用运行时解析出的有效库 id：与 ensureSession 保持一致，否则会出现
        // "openComic 用新 id 成功、取页用旧 id 404" 的自相矛盾状态。
        return api.getPageBytes(
            base,
            effectiveLibraryId,
            comicId,
            index,
            token = token,
            priority = priority,
            credential = server.credential,
            allowInsecureCredential = server.allowsPlaintextCredential,
        )
    }

    override suspend fun uploadProgress(remotePage: Int, read: Boolean, numPages: Int) {
        val libraryId = effectiveLibraryId
        // 先保存本机镜像：RemoteIndexDb.comics.current_page / read（1-based，与 server 一致）。
        indexDb.updateComicProgress(identity.serverId, libraryId, comicId, remotePage, read)

        // 单向上传到服务器；上传失败不会回退本机已保存的进度。
        val uuid = indexDb.getLibraries(identity.serverId).firstOrNull { it.remoteId == libraryId }?.uuid
            ?: return
        val hash = knownComic()?.hash
            ?: return
        val server = server ?: return
        val base = (conn.ensureEndpoint(server) as? EndpointResult.Ok)?.baseUrl ?: return
        val line = remoteProgressUploadLine(
            libraryUuid = uuid,
            comicId = comicId,
            hash = hash,
            remotePage = remotePage,
            read = read,
            timestampMs = System.currentTimeMillis(),
        )
        api.postSync(
            base,
            listOf(line),
            server.credential,
            allowInsecureCredential = server.allowsPlaintextCredential,
        )
    }
}
