package eu.kanade.tachiyomi.ui.setting.track

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

/**
 * P2-27：OAuth `state` 状态机的完整契约。
 *
 * 覆盖任务要求的四类回调：**成功 / 错误 / 缺失 / 重复**，外加过期与并发登录。
 * 全部是纯 JVM 用例（[OAuthStateGuard] 不依赖 Android）。
 */
class OAuthStateGuardTest {

    private class MemoryStorage : OAuthStateStorage {
        val map = mutableMapOf<String, String>()
        override fun read(key: String): String? = map[key]
        override fun write(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private var now = 1_000_000L

    private fun guard(storage: OAuthStateStorage = MemoryStorage()) = OAuthStateGuard(
        storage = storage,
        clock = { now },
    )

    // ---------------- 成功 ----------------

    @Test
    fun `a freshly issued state is accepted once`() {
        val g = guard()
        val state = g.issue("anilist")
        g.consume("anilist", state) shouldBe true
    }

    @Test
    fun `issued state is url safe and long enough`() {
        val state = guard().issue("anilist")
        // 32 字节 base64url 无填充 = 43 字符
        state.length shouldBe 43
        state.all { it.isLetterOrDigit() || it == '-' || it == '_' } shouldBe true
    }

    @Test
    fun `two issues produce different values`() {
        val g = guard()
        val a = g.issue("anilist")
        val b = g.issue("anilist")
        a shouldNotBe b
    }

    @Test
    fun `different trackers do not share state`() {
        val g = guard()
        val anilist = g.issue("anilist")
        val bangumi = g.issue("bangumi")

        // 拿 A 的 state 去解 B 必须失败
        g.consume("bangumi", anilist) shouldBe false
        // 且 B 的合法 state 仍然可用（失败不应误伤另一位 tracker）… 
        // 注意：consume 是无条件删除，所以上一步已经把 bangumi 的记录删了。
        // 这是刻意的安全取舍：宁可让用户重新登录，也不留下可重放的记录。
        g.consume("bangumi", bangumi) shouldBe false
    }

    // ---------------- 缺失 ----------------

    @Test
    fun `missing state is rejected`() {
        val g = guard()
        g.issue("anilist")
        g.consume("anilist", null) shouldBe false
    }

    @Test
    fun `empty state is rejected`() {
        val g = guard()
        g.issue("anilist")
        g.consume("anilist", "") shouldBe false
    }

    @Test
    fun `a callback with no pending login is rejected`() {
        guard().consume("anilist", "anything") shouldBe false
    }

    // ---------------- 错误 ----------------

    @Test
    fun `wrong state is rejected`() {
        val g = guard()
        g.issue("anilist")
        g.consume("anilist", "not-the-issued-value") shouldBe false
    }

    @Test
    fun `a state that is a prefix of the real one is rejected`() {
        val g = guard()
        val state = g.issue("anilist")
        g.consume("anilist", state.dropLast(1)) shouldBe false
    }

    // ---------------- 重复 / 重放 ----------------

    @Test
    fun `replaying the same state is rejected`() {
        val g = guard()
        val state = g.issue("anilist")

        g.consume("anilist", state) shouldBe true
        // 重放：第二次必须失败
        g.consume("anilist", state) shouldBe false
        g.consume("anilist", state) shouldBe false
    }

    @Test
    fun `a failed attempt also burns the state`() {
        // 失败一次之后，正确值也不能再用 —— 否则攻击者可以试错后再让合法回调成功。
        val g = guard()
        val state = g.issue("anilist")

        g.consume("anilist", "bogus") shouldBe false
        g.consume("anilist", state) shouldBe false
    }

    // ---------------- 过期 ----------------

    @Test
    fun `a state older than the max age is rejected`() {
        val g = guard()
        val state = g.issue("anilist")

        now += OAuthStateGuard.DEFAULT_MAX_AGE_MILLIS + 1
        g.consume("anilist", state) shouldBe false
    }

    @Test
    fun `a state right at the max age is still accepted`() {
        val g = guard()
        val state = g.issue("anilist")

        now += OAuthStateGuard.DEFAULT_MAX_AGE_MILLIS
        g.consume("anilist", state) shouldBe true
    }

    @Test
    fun `a clock that goes backwards invalidates the state instead of guessing`() {
        val g = guard()
        val state = g.issue("anilist")

        now -= 5_000
        g.consume("anilist", state) shouldBe false
    }

    // ---------------- 并发登录 ----------------

    @Test
    fun `re-issuing invalidates the previous pending state`() {
        // 用户连点两次"登录"：只有最后打开的那个浏览器流程能成功。
        val g = guard()
        val first = g.issue("anilist")
        val second = g.issue("anilist")

        g.consume("anilist", first) shouldBe false
        // 第二个已经被上一次 consume 删掉，需要重新发起
        g.hasPending("anilist") shouldBe false
        val third = g.issue("anilist")
        g.consume("anilist", third) shouldBe true
        second shouldNotBe third
    }

    // ---------------- 存储与清理 ----------------

    @Test
    fun `state survives a new guard instance backed by the same storage`() {
        // 等价于"跳浏览器期间进程被杀、回来后进程重建"
        val storage = MemoryStorage()
        val state = guard(storage).issue("anilist")

        guard(storage).consume("anilist", state) shouldBe true
    }

    @Test
    fun `discard clears a pending state`() {
        val storage = MemoryStorage()
        val g = guard(storage)
        val state = g.issue("anilist")
        g.hasPending("anilist") shouldBe true

        g.discard("anilist")
        g.hasPending("anilist") shouldBe false
        g.consume("anilist", state) shouldBe false
    }

    @Test
    fun `consume always leaves no pending state`() {
        val storage = MemoryStorage()
        val g = guard(storage)
        g.issue("anilist")
        g.consume("anilist", "whatever")
        storage.map.keys.none { it.contains("anilist") } shouldBe true
    }

    // ---------------- 损坏数据 ----------------

    @Test
    fun `a corrupted stored value is rejected rather than accepted`() {
        val storage = MemoryStorage()
        // 缺少时间戳分隔符
        storage.write("oauth_state_anilist", "abc")
        val g = guard(storage)
        g.consume("anilist", "abc") shouldBe false
    }

    @Test
    fun `a non numeric timestamp is rejected`() {
        val storage = MemoryStorage()
        storage.write("oauth_state_anilist", "abc|notanumber")
        guard(storage).consume("anilist", "abc") shouldBe false
    }
}
