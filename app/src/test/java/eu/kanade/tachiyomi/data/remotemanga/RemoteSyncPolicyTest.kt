package eu.kanade.tachiyomi.data.remotemanga

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * 自动重试间隔策略与删除状态码映射（纯函数，无 Android 依赖）。
 */
class RemoteSyncPolicyTest {

    private fun failure(reason: String) = ProbeFailure("192.168.2.16:13002", reason)

    @Test
    fun `network failures back off exponentially from 1s`() {
        val failures = listOf(failure("refused"))
        retryIntervalMs(0, failures) shouldBe 1_000L
        retryIntervalMs(1, failures) shouldBe 2_000L
        retryIntervalMs(2, failures) shouldBe 4_000L
    }

    @Test
    fun `network backoff caps at 20s`() {
        val failures = listOf(failure("timeout"))
        retryIntervalMs(4, failures) shouldBe 16_000L
        retryIntervalMs(5, failures) shouldBe 20_000L
        retryIntervalMs(99, failures) shouldBe 20_000L
    }

    @Test
    fun `config-like failures use slow base and 60s cap`() {
        val invalid = listOf(failure("invalid"))
        retryIntervalMs(0, invalid) shouldBe 15_000L
        retryIntervalMs(2, invalid) shouldBe 60_000L
        retryIntervalMs(10, invalid) shouldBe 60_000L

        val http = listOf(failure("http:500"))
        retryIntervalMs(0, http) shouldBe 15_000L
        retryIntervalMs(3, http) shouldBe 60_000L
    }

    @Test
    fun `any config-like failure slows the whole schedule`() {
        // 混入一个协议/配置类失败（服务端明确拒绝）→ 整体放慢高频重试，不无限轰炸同一无效请求。
        val mixed = listOf(failure("refused"), failure("invalid"))
        retryIntervalMs(0, mixed) shouldBe 15_000L
    }

    @Test
    fun `empty failures list is treated as network schedule`() {
        retryIntervalMs(0, emptyList()) shouldBe 1_000L
        retryIntervalMs(4, emptyList()) shouldBe 16_000L
    }

    @Test
    fun `delete status code mapping`() {
        mapDeleteStatusCode(200) shouldBe RemoteDeleteResult.Success
        mapDeleteStatusCode(404) shouldBe RemoteDeleteResult.NotFound
        mapDeleteStatusCode(400) shouldBe RemoteDeleteResult.Rejected
        mapDeleteStatusCode(412) shouldBe RemoteDeleteResult.Failed
        mapDeleteStatusCode(500) shouldBe RemoteDeleteResult.Failed
        mapDeleteStatusCode(199) shouldBe RemoteDeleteResult.Failed
    }
}
