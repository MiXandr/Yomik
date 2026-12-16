package eu.kanade.tachiyomi.data.remotemanga

import tachiyomi.core.common.util.system.SensitiveLog

/**
 * 远程（YACReader /v2）图片加载链路的**诊断基础设施** —— 纯 Kotlin，无 Android 依赖，可 JVM 单测。
 *
 * 目标：当"某些特定文件夹内的图片无法加载"时，能在日志里**定位失败发生在哪个阶段**，
 * 而不是只看到笼统的"加载失败"：
 *
 * ```
 * remote-page stage=FETCH_PAGE host=192.168.2.16:13002 lib=2 comic=1837 page=12/67
 *   status=404 bytes=0 fmt=UNKNOWN elapsed=41ms detail=server-not-found
 * ```
 *
 * 安全约束（与项目规则一致，务必遵守）：
 *  - **只记录 host:port**，绝不记录协议、完整路径、查询串；
 *  - 不记录 Cookie / Authorization / x-request-id 等任何凭据；
 *  - 不记录服务器账户名、共享目录名、完整本地路径；
 *  - 不关闭 TLS 校验、不为排查放宽任何安全策略。
 */
enum class RemoteImageFormat {
    JPEG,
    PNG,
    GIF,
    WEBP,
    AVIF,
    BMP,
    HEIC,

    /** 认不出是什么（通常是错误页文本、认证页 HTML 或空响应）。 */
    UNKNOWN,
}

/**
 * 按魔数识别图片格式（只看前 32 字节，不解码）。
 *
 * 之所以需要它：服务端/中间层可能返回 **HTTP 200 但内容不是图片**（认证页 HTML、
 * 错误页文本、代理拦截页）。仅凭状态码 200 判定成功会让解码阶段失败且无法归因。
 */
fun sniffImageFormat(bytes: ByteArray): RemoteImageFormat {
    if (bytes.size < 4) return RemoteImageFormat.UNKNOWN
    fun b(i: Int): Int = bytes[i].toInt() and 0xFF

    // JPEG: FF D8 FF
    if (b(0) == 0xFF && b(1) == 0xD8 && b(2) == 0xFF) return RemoteImageFormat.JPEG
    // PNG: 89 50 4E 47 0D 0A 1A 0A
    if (bytes.size >= 8 && b(0) == 0x89 && b(1) == 0x50 && b(2) == 0x4E && b(3) == 0x47 &&
        b(4) == 0x0D && b(5) == 0x0A && b(6) == 0x1A && b(7) == 0x0A
    ) {
        return RemoteImageFormat.PNG
    }
    // GIF: "GIF8"
    if (b(0) == 0x47 && b(1) == 0x49 && b(2) == 0x46 && b(3) == 0x38) return RemoteImageFormat.GIF
    // WEBP: "RIFF" .... "WEBP"
    if (bytes.size >= 12 &&
        b(0) == 0x52 && b(1) == 0x49 && b(2) == 0x46 && b(3) == 0x46 &&
        b(8) == 0x57 && b(9) == 0x45 && b(10) == 0x42 && b(11) == 0x50
    ) {
        return RemoteImageFormat.WEBP
    }
    // BMP: "BM"
    if (b(0) == 0x42 && b(1) == 0x4D) return RemoteImageFormat.BMP
    // AVIF / HEIC: ISO-BMFF, 4 字节 box size 之后是 "ftyp"
    if (bytes.size >= 12 && b(4) == 0x66 && b(5) == 0x74 && b(6) == 0x79 && b(7) == 0x70) {
        val brand = String(bytes, 8, 4, Charsets.US_ASCII)
        return when {
            brand == "avif" || brand == "avis" -> RemoteImageFormat.AVIF
            brand == "heic" || brand == "heix" || brand == "mif1" || brand == "msf1" -> RemoteImageFormat.HEIC
            else -> RemoteImageFormat.UNKNOWN
        }
    }
    return RemoteImageFormat.UNKNOWN
}

/**
 * 二进制内容是否"看起来像文本/HTML"（认证页、错误页、目录列表）。
 * 用于把"200 但不是图片"精确归类，而不是在解码阶段抛无信息异常。
 */
fun looksLikeTextPayload(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val probe = bytes.take(256)
    var printable = 0
    for (raw in probe) {
        val c = raw.toInt() and 0xFF
        if (c == 0x09 || c == 0x0A || c == 0x0D || (c in 0x20..0x7E)) printable++
    }
    return printable * 100 / probe.size >= 90
}

/** 失败所处的处理阶段（与 §5.1 的数据链路一一对应）。 */
enum class RemoteLoadStage {
    /** 端点探测 / 连接建立。 */
    CONNECT,

    /** 书库列表与库 id 校验。 */
    LIBRARY_LOOKUP,

    /** 目录列表（folder content）。 */
    FOLDER_CONTENT,

    /** 打开漫画（建立服务端会话）。 */
    OPEN_COMIC,

    /** 取单页字节。 */
    FETCH_PAGE,

    /** 解码（交给阅读器 Viewer 之后）。 */
    DECODE,

    /** 缓存读写（缩略图/封面）。 */
    CACHE,
}

/**
 * 一次远程加载的可诊断快照。
 *
 * [detail] 只允许放**脱敏**的稳定标记（如 `server-not-found` / `no-session` / `html-error-page`），
 * 不允许放原始响应体、URL 路径或任何凭据。
 */
data class RemoteLoadDiagnostic(
    val stage: RemoteLoadStage,
    val endpoint: String,
    val libraryId: Int,
    val comicId: Int,
    val page: Int = -1,
    val pageCount: Int = -1,
    val httpStatus: Int? = null,
    val byteCount: Int = 0,
    val format: RemoteImageFormat = RemoteImageFormat.UNKNOWN,
    val elapsedMs: Long = -1,
    val detail: String? = null,
) {
    /** 单行日志。字段固定、可 grep、无敏感信息。 */
    fun toLogLine(): String {
        val sb = StringBuilder("remote stage=").append(stage.name)
        // 先用 redactEndpoint 去掉 scheme/userinfo/路径/查询，
        // 再按构建类型决定 host 是否进一步掩码（P2-30）：
        //   Debug  → 保留 host:port（排障需要）
        //   Release → 掩码成 192.168.*.*:port（不让正式包打印用户的局域网/Tailscale 地址）
        // 两段分开，是为了不改动 redactEndpoint 既有契约（它只负责"去掉多余的"，不负责"按构建脱敏"）。
        sb.append(" host=").append(
            redactEndpoint(endpoint).let { if (it == "-") it else SensitiveLog.endpoint(it) },
        )
        sb.append(" lib=").append(libraryId)
        sb.append(" comic=").append(comicId)
        if (page >= 0) {
            sb.append(" page=").append(page + 1)
            if (pageCount > 0) sb.append('/').append(pageCount)
        }
        sb.append(" status=").append(httpStatus?.toString() ?: "-")
        sb.append(" bytes=").append(byteCount)
        sb.append(" fmt=").append(format.name)
        if (elapsedMs >= 0) sb.append(" elapsed=").append(elapsedMs).append("ms")
        if (!detail.isNullOrBlank()) sb.append(" detail=").append(detail)
        return sb.toString()
    }
}

/**
 * 端点脱敏：`http://user:pass@192.168.2.16:13002/v2` → `192.168.2.16:13002`。
 *
 * 只保留 host:port 三元组（IPv6 保留方括号），丢弃 scheme、userinfo、路径与查询串。
 */
fun redactEndpoint(endpoint: String): String {
    if (endpoint.isBlank()) return "-"
    var rest = endpoint.trim()
    val schemeIdx = rest.indexOf("://")
    if (schemeIdx >= 0) rest = rest.substring(schemeIdx + 3)
    // 去掉 userinfo（最后一个 '@' 之前全部丢弃，避免密码里含 '@' 时泄漏片段）
    val at = rest.lastIndexOf('@')
    if (at >= 0) rest = rest.substring(at + 1)
    // 去掉路径/查询/片段
    rest = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    return rest.ifBlank { "-" }
}

/**
 * 把"HTTP 200 但内容不是图片"归类成稳定标记，供日志与用户可见提示区分。
 * 返回 null 表示内容看起来就是图片（正常）。
 */
fun classifyNonImagePayload(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return "empty-body"
    if (sniffImageFormat(bytes) != RemoteImageFormat.UNKNOWN) return null
    return if (looksLikeTextPayload(bytes)) "html-or-text-payload" else "unknown-binary-payload"
}

/**
 * 把 HTTP 状态码归类为稳定标记（不含任何响应体内容）。
 * 便于统计"同一台服务器上失败集中在哪类状态码"，是区分网络/权限/路径/失效的关键。
 */
fun classifyHttpStatus(code: Int): String = when (code) {
    200 -> "ok"
    206 -> "partial-content"
    401 -> "unauthorized"
    403 -> "forbidden"
    404 -> "not-found"
    412 -> "opening-or-loading"
    416 -> "range-not-satisfiable"
    424 -> "no-session"
    in 300..399 -> "redirect"
    in 500..599 -> "server-error"
    else -> "http-$code"
}
