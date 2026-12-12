package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.system.SensitiveLog

/**
 * 远程图片诊断基础设施的纯 JVM 测试（无 Android 依赖）。
 *
 * 覆盖三件事：
 * 1. **格式嗅探**：JPEG/PNG/GIF/WEBP/BMP/AVIF/HEIC 识别，以及错误页文本/HTML 不被误判成图片；
 * 2. **"200 但不是图片"归类**：这是"部分目录图片打不开"最典型的伪装形态（状态码正常但内容是错误页）；
 * 3. **日志脱敏**：端点只保留 host:port，绝不泄漏 scheme/userinfo/路径/查询串、凭据。
 */
class RemoteImageDiagnosticsTest {

    // ---- 1. 格式嗅探 ----

    @Test
    fun `sniffs jpeg from magic bytes`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
        sniffImageFormat(jpeg) shouldBe RemoteImageFormat.JPEG
    }

    @Test
    fun `sniffs png from full signature`() {
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0,
        )
        sniffImageFormat(png) shouldBe RemoteImageFormat.PNG
    }

    @Test
    fun `sniffs gif webp bmp`() {
        sniffImageFormat("GIF89a".toByteArray(Charsets.US_ASCII)) shouldBe RemoteImageFormat.GIF
        sniffImageFormat(
            byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50),
        ) shouldBe RemoteImageFormat.WEBP
        sniffImageFormat(byteArrayOf(0x42, 0x4D, 0, 0)) shouldBe RemoteImageFormat.BMP
    }

    @Test
    fun `sniffs avif and heic from iso bmff brands`() {
        fun bmff(brand: String): ByteArray {
            val head = byteArrayOf(0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70) // size + "ftyp"
            return head + brand.toByteArray(Charsets.US_ASCII)
        }
        sniffImageFormat(bmff("avif")) shouldBe RemoteImageFormat.AVIF
        sniffImageFormat(bmff("heic")) shouldBe RemoteImageFormat.HEIC
        sniffImageFormat(bmff("mif1")) shouldBe RemoteImageFormat.HEIC
    }

    @Test
    fun `treats short and empty payloads as unknown`() {
        sniffImageFormat(ByteArray(0)) shouldBe RemoteImageFormat.UNKNOWN
        sniffImageFormat(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) shouldBe RemoteImageFormat.UNKNOWN
    }

    // ---- 2. "200 但不是图片" 归类 ----

    @Test
    fun `html error page is classified as non image`() {
        val html = "<!DOCTYPE html><html><body>401 Unauthorized</body></html>".toByteArray()
        classifyNonImagePayload(html) shouldBe "html-or-text-payload"
    }

    @Test
    fun `plain text 404 body is classified as non image`() {
        // 与 YACReader 服务端 404 响应体同形：纯文本 "404 not found"
        classifyNonImagePayload("404 not found".toByteArray()) shouldBe "html-or-text-payload"
    }

    @Test
    fun `empty body is classified separately from wrong content`() {
        classifyNonImagePayload(ByteArray(0)) shouldBe "empty-body"
    }

    @Test
    fun `real image payload is not classified as a failure`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            ByteArray(64) { 0x11 }
        classifyNonImagePayload(jpeg) shouldBe null
    }

    @Test
    fun `binary but unrecognised payload is distinct from text`() {
        // 非文本、也非已知图片魔数：可能是加密内容/未知容器，必须与"认证页"区分开
        val weird = ByteArray(64) { 0x00 }
        classifyNonImagePayload(weird) shouldBe "unknown-binary-payload"
    }

    // ---- 3. 端点脱敏 ----

    @Test
    fun `redacts scheme userinfo path and query`() {
        redactEndpoint("http://user:secret@192.168.2.16:13002/v2/library/2/comic/9/page/3/remote?sr=1") shouldBe
            "192.168.2.16:13002"
    }

    @Test
    fun `keeps bare host port as is`() {
        redactEndpoint("192.168.2.16:13002") shouldBe "192.168.2.16:13002"
    }

    @Test
    fun `redacts userinfo containing at sign without leaking secret fragment`() {
        // 密码里含 '@' 时，最后一个 '@' 之后才是主机；此前的内容必须全部丢弃
        redactEndpoint("http://admin:p@ss@10.0.0.5:8080/v2") shouldBe "10.0.0.5:8080"
    }

    @Test
    fun `blank endpoint becomes placeholder`() {
        redactEndpoint("") shouldBe "-"
    }

    @Test
    fun `diagnostic log line never contains credentials or path`() {
        // P2-30 之后的语义：Debug 保留 host:port（排障需要），Release 掩码。
        // 本用例在默认（Release 语义）下断言，另有一条 Debug 用例覆盖保留行为。
        SensitiveLog.debugBuild = false
        try {
            val diagnostic = RemoteLoadDiagnostic(
                stage = RemoteLoadStage.FETCH_PAGE,
                endpoint = "http://user:tok3n@192.168.2.16:13002/v2/library/2/comic/9/page/3/remote",
                libraryId = 2,
                comicId = 9,
                page = 2,
                pageCount = 67,
                httpStatus = 404,
                byteCount = 0,
                format = RemoteImageFormat.UNKNOWN,
                elapsedMs = 41,
                detail = classifyHttpStatus(404),
            )
            val line = diagnostic.toLogLine()

            line shouldContain "stage=FETCH_PAGE"
            // Release：host 必须被掩码，但端口保留（排障需要仍然能看出连的是哪个端口）
            line shouldContain "host=192.168.*.*:13002"
            line shouldNotContain "192.168.2.16"
            line shouldContain "lib=2"
            line shouldContain "comic=9"
            line shouldContain "page=3/67" // 1-based，便于与服务端契约对照
            line shouldContain "status=404"
            line shouldContain "detail=not-found"

            line shouldNotContain "tok3n"
            line shouldNotContain "user"
            line shouldNotContain "/v2/library"
            line shouldNotContain "http://"
        } finally {
            SensitiveLog.debugBuild = false
        }
    }

    @Test
    fun `debug builds keep the full host in the diagnostic line`() {
        SensitiveLog.debugBuild = true
        try {
            val diagnostic = RemoteLoadDiagnostic(
                stage = RemoteLoadStage.FETCH_PAGE,
                endpoint = "http://user:tok3n@192.168.2.16:13002/v2/library/2/comic/9/page/3/remote",
                libraryId = 2,
                comicId = 9,
            )
            val line = diagnostic.toLogLine()
            line shouldContain "host=192.168.2.16:13002"
            // 凭据与路径在 Debug 下也**不**能出现
            line shouldNotContain "tok3n"
            line shouldNotContain "/v2/library"
        } finally {
            SensitiveLog.debugBuild = false
        }
    }

    // ---- 4. 状态码归类 ----

    @Test
    fun `classifies http statuses into stable markers`() {
        classifyHttpStatus(200) shouldBe "ok"
        classifyHttpStatus(401) shouldBe "unauthorized"
        classifyHttpStatus(403) shouldBe "forbidden"
        classifyHttpStatus(404) shouldBe "not-found"
        classifyHttpStatus(412) shouldBe "opening-or-loading"
        classifyHttpStatus(416) shouldBe "range-not-satisfiable"
        classifyHttpStatus(424) shouldBe "no-session"
        classifyHttpStatus(302) shouldBe "redirect"
        classifyHttpStatus(503) shouldBe "server-error"
        classifyHttpStatus(418) shouldBe "http-418"
    }
}
