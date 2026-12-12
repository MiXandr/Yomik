package tachiyomi.domain.release.service

import tachiyomi.domain.release.model.AppRelease

/**
 * 拉取应用发布记录的服务（实现放在 app 层，负责真正的 HTTP 调用）。
 *
 * 返回类型刻意把"没有发布记录"和"请求失败"分成不同的分支：
 * 调用方必须能区分"仓库还没发过版本"与"网络/限流出错"，否则前者会被误报成
 * "已经是最新版本"。
 */
interface AppUpdateService {

    suspend fun getReleases(): Result

    sealed interface Result {
        /** 成功拿到发布列表（可能非空）。 */
        data class Success(val releases: List<AppRelease>) : Result

        /** 仓库确实没有任何已发布的 release（HTTP 404 或空数组）。 */
        data object NoReleases : Result

        /** 请求失败。[httpCode] 在拿到 HTTP 响应时为该状态码。 */
        data class Failure(val failure: AppUpdateFailure, val httpCode: Int? = null) : Result
    }
}

/**
 * 更新检查失败的分类，用于给用户显示**具体**的错误（而不是笼统的"失败"）。
 *
 * [priority] 用于在两个端点都失败时挑出**最该告诉用户**的那个原因：
 * 数字越小越具体/越需要用户处理。
 */
enum class AppUpdateFailure(val priority: Int) {
    /** 连不上 GitHub（DNS / 超时 / 断网）。 */
    NETWORK(1),

    /** 触发 GitHub API 限流（403/429 + `X-RateLimit-Remaining: 0`）。 */
    RATE_LIMITED(0),

    /** 其它非 2xx 响应。 */
    HTTP(2),

    /** 端点返回 404：仓库没有该资源（对 `/releases/latest` 意味着还没有正式版）。 */
    NOT_FOUND(4),

    /** 响应体不是预期的 JSON 结构。 */
    PARSE(3),

    /** 其它未分类错误。 */
    UNKNOWN(5),
}
