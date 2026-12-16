package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.remotemanga.RemoteImageFormat
import eu.kanade.tachiyomi.data.remotemanga.classifyNonImagePayload
import eu.kanade.tachiyomi.data.remotemanga.sniffImageFormat
import java.io.IOException

/**
 * 远程漫画页的**分类错误** —— 让阅读器能把「网络」「权限」「路径」「格式」「解码」分清楚。
 *
 * 为什么需要它：原实现把所有失败都归到 [RemoteSourceException]（"server offline or comic
 * removed"），导致"特定文件夹里的图片打不开"在界面上永远只有一句模糊提示，日志里也没有
 * 足够信息判断是服务端 404、返回了错误页 HTML、还是返回了无法解码的字节。
 *
 * 每一类都对应 §5.4 的一条修复目标，界面文案走 i18n，日志走
 * [eu.kanade.tachiyomi.data.remotemanga.RemoteLoadDiagnostic]。
 */
sealed class RemotePageException(message: String, cause: Throwable? = null) : IOException(message, cause) {

    /** 端点不可达 / 连接被拒 / 超时；值得退避重试。 */
    class Network(message: String, cause: Throwable? = null) : RemotePageException(message, cause)

    /** 服务端明确表示漫画或该页已不存在（404）：不该无限重试。 */
    class NotFound(message: String) : RemotePageException(message)

    /**
     * 目标页超出服务端**最新** numpages（P2）。
     *
     * 与 [NotFound] 的区别：这不是"网络/会话问题"，而是客户端的页号已经比服务端实际页数大
     * （重开漫画后页数变少了，例如文件被替换）。重试永远不会成功，必须立即停止并给出
     * 准确文案，而不是让用户反复点重试。
     */
    class PageOutOfRange(val page: Int, val numPages: Int) :
        RemotePageException("page $page is beyond the server page count ($numPages)")

    /**
     * 书库身份已变化（P3）：本地记录的库 UUID 在服务端已不存在。
     *
     * 恢复流程按 UUID 权威匹配后仍找不到库 → 报此错误。
     * **绝不**退化成按库名称匹配（多库同名会读到别的库的同名漫画，串库）。
     */
    class LibraryChanged(message: String) : RemotePageException(message)

    /** 服务端会话失效（424）且重开会话失败。 */
    class SessionLost(message: String) : RemotePageException(message)

    /** 服务端仍在准备（412）且在给定预算内没有准备好——通常是超大漫画解压慢，而非坏文件。 */
    class StillPreparing(message: String) : RemotePageException(message)

    /**
     * 412 等待**超出总时长预算**（P1-19）。
     *
     * 与 [StillPreparing] 的区别是文案语义：前者说"还在准备，稍等会自动显示"（适合仍在等待中），
     * 后者必须明确告诉用户"已等待 X 秒仍未完成，可以点重试" —— 否则超时后界面还写着
     * "准备好后会自动显示"，而自动等待其实已经停止了，用户会一直干等。
     */
    class PreparingTimedOut(val waitedMs: Long) :
        RemotePageException("server still preparing after ${waitedMs}ms budget")

    /**
     * 服务端返回 HTTP 200，但内容不是可识别的图片（认证页 HTML、错误页文本、代理拦截页）。
     * 这是"部分目录失败"最典型的伪装形态：状态码正常，解码必然失败。
     */
    class NotAnImage(val format: RemoteImageFormat, val byteCount: Int, val hint: String?) :
        RemotePageException("response is not an image (fmt=${format.name}, bytes=$byteCount, hint=$hint)")

    /** 内容是图片但为空字节（0 长度）——服务端解压失败或磁盘缓存损坏。 */
    class EmptyPage : RemotePageException("page returned 0 bytes")
}

/** 与 UI 显示无关的失败种类（供日志与统计，不含任何敏感内容）。 */
enum class RemotePageFailureKind {
    NETWORK,
    NOT_FOUND,
    PAGE_OUT_OF_RANGE,
    LIBRARY_CHANGED,
    SESSION_LOST,
    STILL_PREPARING,

    /** 412 等待超出总时长预算（P1-19）。 */
    PREPARING_TIMED_OUT,
    NOT_AN_IMAGE,
    EMPTY_PAGE,
    UNKNOWN,
}

fun RemotePageException.failureKind(): RemotePageFailureKind = when (this) {
    is RemotePageException.Network -> RemotePageFailureKind.NETWORK
    is RemotePageException.NotFound -> RemotePageFailureKind.NOT_FOUND
    is RemotePageException.PageOutOfRange -> RemotePageFailureKind.PAGE_OUT_OF_RANGE
    is RemotePageException.LibraryChanged -> RemotePageFailureKind.LIBRARY_CHANGED
    is RemotePageException.SessionLost -> RemotePageFailureKind.SESSION_LOST
    is RemotePageException.StillPreparing -> RemotePageFailureKind.STILL_PREPARING
    is RemotePageException.PreparingTimedOut -> RemotePageFailureKind.PREPARING_TIMED_OUT
    is RemotePageException.NotAnImage -> RemotePageFailureKind.NOT_AN_IMAGE
    is RemotePageException.EmptyPage -> RemotePageFailureKind.EMPTY_PAGE
}

/**
 * 校验一次 `200 OK` 的响应体是否真的是图片。
 *
 * **这是修复"200 但不是图片"这一类故障的核心判定**：以前只要 HTTP 200 就直接交给解码器，
 * 于是认证页/错误页/空响应被当成图片，解码失败且无法归因（界面只显示笼统的加载失败）。
 *
 * @return 通过校验时返回原字节；否则抛出分类明确的 [RemotePageException]。
 */
fun requireImagePayload(bytes: ByteArray): ByteArray {
    if (bytes.isEmpty()) throw RemotePageException.EmptyPage()
    val hint = classifyNonImagePayload(bytes)
    if (hint == null) return bytes
    throw RemotePageException.NotAnImage(
        format = sniffImageFormat(bytes),
        byteCount = bytes.size,
        hint = hint,
    )
}

/** 失败种类 → 稳定的 i18n 键名（供调用方映射，避免在 loader 里直接依赖 Compose/Context）。 */
fun RemotePageFailureKind.i18nKey(): String = when (this) {
    RemotePageFailureKind.NETWORK -> "remote_page_error_network"
    RemotePageFailureKind.NOT_FOUND -> "remote_page_error_not_found"
    RemotePageFailureKind.PAGE_OUT_OF_RANGE -> "remote_page_error_out_of_range"
    RemotePageFailureKind.LIBRARY_CHANGED -> "remote_page_error_library_changed"
    RemotePageFailureKind.SESSION_LOST -> "remote_page_error_session"
    RemotePageFailureKind.STILL_PREPARING -> "remote_page_error_preparing"
    RemotePageFailureKind.PREPARING_TIMED_OUT -> "remote_page_error_preparing_timeout"
    RemotePageFailureKind.NOT_AN_IMAGE -> "remote_page_error_not_image"
    RemotePageFailureKind.EMPTY_PAGE -> "remote_page_error_empty"
    RemotePageFailureKind.UNKNOWN -> "remote_page_error_unknown"
}
