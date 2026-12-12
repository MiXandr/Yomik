package tachiyomi.core.common.util.system

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * P2-30：日志脱敏工具的行为契约。
 *
 * 这些断言是**防止敏感日志重新引入**的第一道闸门：
 * 只要 [SensitiveLog] 的脱敏语义被改坏（例如有人图省事把 endpoint() 改成原样返回），
 * 这里会立刻失败。
 */
class SensitiveLogTest {

    @BeforeEach
    fun releaseMode() {
        SensitiveLog.debugBuild = false
    }

    @AfterEach
    fun restore() {
        SensitiveLog.debugBuild = false
    }

    // ---------------- 端点 ----------------

    @Test
    fun `ipv4 endpoint keeps port but masks the host octets`() {
        assertEquals("192.168.*.*:8080", SensitiveLog.endpoint("192.168.1.50:8080"))
    }

    @Test
    fun `endpoint without port still masks`() {
        assertEquals("192.168.*.*", SensitiveLog.endpoint("192.168.1.50"))
    }

    @Test
    fun `hostname endpoint keeps only first char and tld`() {
        // 只保留首字符 + 顶级域：二级域（tailnet）也不保留，
        // 否则等于公开用户的 Tailscale 网络名 / 内网域名。
        assertEquals("n***.net:8080", SensitiveLog.endpoint("nas.tailnet.ts.net:8080"))
    }

    @Test
    fun `single label host is masked`() {
        assertEquals("m***:8080", SensitiveLog.endpoint("media-server:8080"))
    }

    @Test
    fun `debug build keeps the endpoint readable`() {
        SensitiveLog.debugBuild = true
        assertEquals("192.168.1.50:8080", SensitiveLog.endpoint("192.168.1.50:8080"))
    }

    @Test
    fun `blank endpoint is passed through`() {
        assertEquals("", SensitiveLog.endpoint(""))
    }

    // ---------------- URL ----------------

    @Test
    fun `url drops userinfo query and fragment`() {
        val redacted = SensitiveLog.url("http://user:hunter2@192.168.1.50:8080/v2/library/3?token=abc#frag")
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("token=abc"))
        assertFalse(redacted.contains("frag"))
        assertFalse(redacted.contains("192.168.1.50"))
        assertTrue(redacted.contains("192.168.*.*:8080"))
    }

    @Test
    fun `url keeps scheme so the failure class is still visible`() {
        assertTrue(SensitiveLog.url("https://api.example.com/x").startsWith("https://a***.com"))
    }

    @Test
    fun `debug build keeps the url`() {
        SensitiveLog.debugBuild = true
        val url = "http://192.168.1.50:8080/v2/library/3"
        assertEquals(url, SensitiveLog.url(url))
    }

    // ---------------- 路径 ----------------

    @Test
    fun `absolute path keeps only the file name`() {
        assertEquals("***/书.zip", SensitiveLog.path("/storage/emulated/0/Yomik/comic/书.zip"))
    }

    @Test
    fun `saf tree uri drops the document id`() {
        val redacted = SensitiveLog.path(
            "content://com.android.externalstorage.documents/tree/primary%3AYomik/document/primary%3AYomik%2Fcomic%2Fx.zip",
        )
        assertEquals("***/x.zip", redacted)
        assertFalse(redacted.contains("Yomik"))
    }

    @Test
    fun `saf uri query is dropped`() {
        val redacted = SensitiveLog.path("content://x/tree/primary%3ASecret/document/y.zip?token=abc")
        assertEquals("***/y.zip", redacted)
        assertFalse(redacted.contains("Secret"))
        assertFalse(redacted.contains("token"))
    }

    @Test
    fun `path traversal-ish input does not leak parent segments`() {
        assertEquals("***/passwd", SensitiveLog.path("../../etc/passwd"))
    }

    @Test
    fun `bare relative name is fully masked because it may embed user naming`() {
        assertEquals("***", SensitiveLog.path("作者的书"))
    }

    @Test
    fun `debug build keeps the path`() {
        SensitiveLog.debugBuild = true
        val p = "/storage/emulated/0/Yomik/comic/a.zip"
        assertEquals(p, SensitiveLog.path(p))
    }

    // ---------------- 凭据 ----------------

    @Test
    fun `credentials are redacted even in debug builds`() {
        SensitiveLog.debugBuild = true
        assertEquals("<redacted>", SensitiveLog.credential("ya29.super.secret.token"))
        assertEquals("<redacted>", SensitiveLog.credential(null))
    }

    @Test
    fun `credential detector recognises common field names`() {
        assertTrue(SensitiveLog.looksLikeCredential("accessToken"))
        assertTrue(SensitiveLog.looksLikeCredential("refresh_token"))
        assertTrue(SensitiveLog.looksLikeCredential("client_secret"))
        assertTrue(SensitiveLog.looksLikeCredential("Authorization"))
        assertTrue(SensitiveLog.looksLikeCredential("Cookie"))
        assertTrue(SensitiveLog.looksLikeCredential("password"))
        assertTrue(SensitiveLog.looksLikeCredential("apiKey"))
        assertFalse(SensitiveLog.looksLikeCredential("serverUrl"))
        assertFalse(SensitiveLog.looksLikeCredential("chapterName"))
    }

    // ---------------- 默认安全 ----------------

    @Test
    fun `defaults to release behaviour so an uninitialised caller over-redacts rather than leaks`() {
        // 新建进程（未调用 App.onCreate）时的默认值必须是"按 Release 处理"。
        SensitiveLog.debugBuild = false
        assertFalse(SensitiveLog.endpoint("10.0.0.5:8080").contains("10.0.0.5"))
    }
}
