package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * probeFailureReason 纯函数测试：把 OkHttp 探测异常归类为稳定的原因标记，
 * 供 UI 离线诊断（区分"端口不对/服务器未启动"与"网络不通/防火墙/协议异常"）。
 */
class ProbeFailureReasonTest {

    @Test
    fun `connect refused maps to refused`() {
        probeFailureReason(ConnectException("Connection refused")) shouldBe "refused"
    }

    @Test
    fun `network unreachable maps to unreachable not refused`() {
        // Android 对"跨网段/被防火墙丢弃"报 Network is unreachable / No route to host：
        // 必须与"端口无监听被拒绝"区分，否则离线诊断会误导成端口问题。
        probeFailureReason(ConnectException("Network is unreachable")) shouldBe "unreachable"
        probeFailureReason(ConnectException("No route to host")) shouldBe "unreachable"
    }

    @Test
    fun `malformed url host maps to invalid not io`() {
        // 输入法转全角/格式错误的 host 在 URL 构造阶段抛 IllegalArgumentException：
        // 归类 invalid，测试连接/离线诊断应显示"地址格式不正确"而非笼统网络错误。
        probeFailureReason(IllegalArgumentException("Invalid URL host")) shouldBe "invalid"
    }

    @Test
    fun `wrapped connect refused maps to refused not io`() {
        // OkHttp 把 ConnectException 包装成 IOException("Failed to connect to ...")：
        // 必须解开 cause，否则"端口错/服务未启动"会被误报成"网络错误"。
        val wrapped = IOException("Failed to connect to /127.0.0.1:3558", ConnectException("Connection refused"))
        probeFailureReason(wrapped) shouldBe "refused"
    }

    @Test
    fun `wrapped network unreachable maps to unreachable`() {
        val wrapped = IOException("Failed to connect to /10.0.0.5:8080", ConnectException("Network is unreachable"))
        probeFailureReason(wrapped) shouldBe "unreachable"
    }

    @Test
    fun `timeout maps to timeout`() {
        probeFailureReason(SocketTimeoutException()) shouldBe "timeout"
    }

    @Test
    fun `unknown host maps to dns`() {
        probeFailureReason(UnknownHostException("host")) shouldBe "dns"
    }

    @Test
    fun `other io failure maps to general io`() {
        probeFailureReason(IOException("network broke")) shouldBe "io"
    }
}
