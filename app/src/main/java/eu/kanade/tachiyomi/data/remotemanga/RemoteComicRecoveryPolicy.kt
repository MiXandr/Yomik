package eu.kanade.tachiyomi.data.remotemanga

/**
 * 取页 404 的**受控恢复策略**（P1/P2/P3 的纯逻辑核心，无 Android 依赖、可 JVM 单测）。
 *
 * 为什么需要一套状态机：修复前客户端把 404 直接判定为"漫画/页在服务器已失效"，
 * 只做 2 次同会话重试就报错。但按服务端源码与实测（见专项报告 §0），404 至少有 4 种成因：
 *
 *  1. **会话槽空**（最常见）：`pagecontroller_v2.cpp:46-50` —— 客户端带了 `x-request-id`，
 *     `requestmapper.cpp:71-79` 于是建了一个**空会话**，取页时 `comicFile == nullptr` → 404。
 *     这就是"退出重进就好了"的真身。恢复动作 = `openComic` 重开会话。
 *  2. **旧 libraryId**：库被重建后 id 变化（uuid 不变，实测 3→2）→ 404。
 *     恢复动作 = 重新 `GET /v2/libraries`，按 **UUID** 解析新 id。
 *  3. **页号 ≥ numpages**（客户端 numpages 过期）→ 404。**不能重试**，必须重读 numpages 后停止。
 *  4. 漫画/页确实不存在 → 404。恢复无意义。
 *
 * 因此恢复必须**分级、有界、可终止**：
 *
 * ```
 * 第 1 次 404 → ReopenSession      （重开会话；同时重读 numpages）
 * 第 2 次 404 → RefreshLibrary     （两次连续 404 → 重新拉库列表，按 UUID 重解析 libraryId）
 * 第 3 次 404 → GiveUp             （停止重试，进入错误判定）
 * ```
 *
 * 反向保护：
 *  - 重开会话后若 targetPage >= 最新 numpages → 立即 [RecoveryStep.PageOutOfRange]，
 *    不再重试（避免对着一个永远不存在的页打 3 次）。
 *  - 库恢复时若 UUID 在服务端已不存在 → [RecoveryStep.LibraryGone]，明确报错，
 *    **绝不**退化成"按名称匹配"（多库同名会串库）。
 */
class RemoteComicRecoveryPolicy(
    private val maxNotFoundAttempts: Int = MAX_NOT_FOUND_ATTEMPTS,
    private val maxReopenAttempts: Int = MAX_REOPEN_ATTEMPTS,
    private val maxLibraryRefreshes: Int = MAX_LIBRARY_REFRESHES,
) {

    /** 恢复动作。 */
    sealed interface RecoveryStep {
        /** 无需恢复（或已用尽），按普通结果处理。 */
        data object None : RecoveryStep

        /** 重开会话（resetSession + openComic），并重读最新 numpages。 */
        data object ReopenSession : RecoveryStep

        /** 重新拉取书库列表并按 UUID 重解析 libraryId，随后重开会话。 */
        data object RefreshLibrary : RecoveryStep

        /** 目标页超出最新 numpages：停止重试。 */
        data class PageOutOfRange(val requestedPage: Int, val numPages: Int) : RecoveryStep

        /** 书库 UUID 在服务端已不存在：明确报错，禁止按名称兜底匹配。 */
        data object LibraryGone : RecoveryStep

        /** 恢复预算耗尽：停止重试，进入错误判定流程。 */
        data object GiveUp : RecoveryStep
    }

    private var notFoundCount = 0
    private var reopenCount = 0
    private var libraryRefreshCount = 0

    /** 已观测到的 404 次数（诊断/日志用）。 */
    val notFoundSeen: Int get() = notFoundCount

    /** 最近一次 openComic 返回的最新页数（0 表示未知）。 */
    var latestNumPages: Int = 0
        private set

    /** 记录一次成功的取页（重置 404 计数；恢复预算按"连续 404"语义重置）。 */
    fun onSuccess() {
        notFoundCount = 0
        reopenCount = 0
        libraryRefreshCount = 0
    }

    /**
     * 记录 openComic 返回的最新 numpages。
     *
     * 注意：这里**不能**重置重开/库刷新预算 —— 一次"重开后仍然 404"说明重开并没有解决问题，
     * 预算必须继续消耗，否则会出现"重开→刷新库→又重开→…"的循环（实测曾多打一次请求）。
     * 预算只在真正取页成功（[onSuccess]）时才清零。
     */
    fun onOpened(numPages: Int) {
        if (numPages > 0) latestNumPages = numPages
    }

    /**
     * 收到一次 404 时决定下一步。
     *
     * @param requestedPage 0-based 页号
     */
    fun onNotFound(requestedPage: Int): RecoveryStep {
        notFoundCount++

        // 优先用**最新** numpages 判定越界：页不存在时重试毫无意义（P2）。
        if (latestNumPages > 0 && requestedPage >= latestNumPages) {
            return RecoveryStep.PageOutOfRange(requestedPage, latestNumPages)
        }

        if (notFoundCount > maxNotFoundAttempts) return RecoveryStep.GiveUp

        // 连续两次 404 → 书库索引恢复（P3）。
        if (notFoundCount >= 2 && libraryRefreshCount < maxLibraryRefreshes) {
            libraryRefreshCount++
            return RecoveryStep.RefreshLibrary
        }

        // 首次 404 → 受控重开会话（P1）。
        if (reopenCount < maxReopenAttempts) {
            reopenCount++
            return RecoveryStep.ReopenSession
        }

        return RecoveryStep.GiveUp
    }

    /** 库恢复结果：UUID 已不存在。 */
    fun onLibraryGone(): RecoveryStep = RecoveryStep.LibraryGone

    companion object {
        /** 同一页最多容忍的 404 次数（含首次），超出即停止重试。 */
        const val MAX_NOT_FOUND_ATTEMPTS = 3

        /** 同一页最多重开会话次数。 */
        const val MAX_REOPEN_ATTEMPTS = 1

        /** 同一页最多刷新书库索引次数。 */
        const val MAX_LIBRARY_REFRESHES = 1
    }
}

/**
 * 按 **UUID** 在最新库列表中解析当前有效 libraryId（P3 的权威匹配，纯函数、可单测）。
 *
 * 规则（顺序不可颠倒，否则会串库）：
 *  1. `uuid` 精确匹配 → 用其 id（UUID 不随库重建/id 漂移改变，是唯一权威锚点）；
 *  2. UUID 查不到 → **[LibraryResolution.Gone]**，**绝不**按名称兜底。
 *
 * 为什么禁止按名称匹配：多书库环境下完全可能存在同名书库，按名字匹配会把请求打到
 * 另一个库的**同名漫画**上（串库），破坏数据正确性。
 */
fun resolveLibraryIdByUuid(
    targetUuid: String,
    libraries: List<RemoteLibrary>,
): LibraryResolution {
    if (targetUuid.isBlank()) return LibraryResolution.Gone
    val match = libraries.firstOrNull { it.uuid == targetUuid }
        ?: return LibraryResolution.Gone
    return LibraryResolution.Resolved(match.id.toInt())
}

/** 按 UUID 解析库 id 的结果。 */
sealed interface LibraryResolution {
    /** 解析成功。[libraryId] 为当前服务端有效 id。 */
    data class Resolved(val libraryId: Int) : LibraryResolution

    /** UUID 在服务端已不存在（库被删除/重建为不同身份）。禁止按名称兜底。 */
    data object Gone : LibraryResolution
}
