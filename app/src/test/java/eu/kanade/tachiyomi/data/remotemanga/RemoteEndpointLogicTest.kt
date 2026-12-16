package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 连接管理纯函数测试：候选端点排序（lastGood → LAN → Tailscale → 默认端口兜底）、
 * host/port 解析、配置端口自动替换（端口变化后自动跟随的核心逻辑）。
 */
class RemoteEndpointLogicTest {

    private fun config(
        lan: String = "",
        tailscale: String = "",
        lastGood: String = "",
    ) = RemoteServerConfig(id = "srv", name = "PC", lan = lan, tailscale = tailscale, lastGoodEndpoint = lastGood)

    @Test
    fun `last good endpoint is tried first`() {
        val c = config(lan = "192.168.2.16:13002", tailscale = "100.95.123.55:13002", lastGood = "100.95.123.55:13002")
        // 兜底候选按"主机首次出现序"追加（lastGood 主机 → lan 主机 → ts 主机）；仅在已配置端点
        // 全部失败时才会被探测，其相对顺序无功能影响。
        orderedEndpoints(c, defaultPort = 8080) shouldBe listOf(
            "100.95.123.55:13002",
            "192.168.2.16:13002",
            "100.95.123.55:8080",
            "192.168.2.16:8080",
        )
    }

    @Test
    fun `lan is preferred over tailscale without last good`() {
        val c = config(lan = "192.168.2.16:13002", tailscale = "100.95.123.55:13002")
        orderedEndpoints(c, defaultPort = 8080).take(2) shouldBe listOf("192.168.2.16:13002", "100.95.123.55:13002")
    }

    @Test
    fun `duplicates are removed and default port candidates appended once per host`() {
        val c = config(lan = "192.168.2.16:8080", tailscale = "192.168.2.16:8080")
        orderedEndpoints(c, defaultPort = 8080) shouldBe listOf("192.168.2.16:8080")
    }

    @Test
    fun `host and port parsing`() {
        hostOf("192.168.2.16:13002") shouldBe "192.168.2.16"
        portOf("192.168.2.16:13002") shouldBe "13002"
        hostOf("100.95.123.55") shouldBe "100.95.123.55"
    }

    @Test
    fun `replacePort keeps host and swaps port`() {
        replacePort("192.168.2.16:3558", "13002") shouldBe "192.168.2.16:13002"
        replacePort("100.95.123.55", "8080") shouldBe "100.95.123.55:8080"
        replacePort("", "13002") shouldBe ""
        replacePort("192.168.2.16:13002", "") shouldBe "192.168.2.16:13002"
    }

    @Test
    fun `probe failure classification`() {
        probeFailureReason(java.net.ConnectException("refused")) shouldBe "refused"
        probeFailureReason(java.net.SocketTimeoutException()) shouldBe "timeout"
        probeFailureReason(java.net.UnknownHostException("x")) shouldBe "dns"
        probeFailureReason(java.io.IOException("boom")) shouldBe "io"
    }
}
