package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 隐藏空间入口（连续点击 6 次）的时序规则测试。
 *
 * 覆盖需求第三部分「入口触发逻辑应当稳定，避免普通点击/滑动/长按被误判」的**时序侧**：
 * 次数、时间窗口、超时重置、触发后清零。
 */
class HiddenSpaceTapDetectorTest {

    private fun detector() = HiddenSpaceTapDetector(requiredTaps = 6, windowMs = 1_500L)

    @Test
    fun `six consecutive taps unlock`() {
        val d = detector()
        var now = 0L
        repeat(5) {
            now += 200
            assertFalse(d.onTap(now), "tap ${it + 1} must not unlock yet")
        }
        now += 200
        assertTrue(d.onTap(now), "the 6th consecutive tap must unlock")
    }

    @Test
    fun `five taps do not unlock`() {
        val d = detector()
        var now = 0L
        repeat(5) {
            now += 200
            assertFalse(d.onTap(now))
        }
    }

    @Test
    fun `a gap longer than the window resets the count`() {
        val d = detector()
        var now = 0L
        repeat(5) {
            now += 200
            assertFalse(d.onTap(now))
        }
        // 超过窗口：前面的 5 次作废，本次是新的第 1 次。
        now += 2_000
        assertFalse(d.onTap(now), "reset must not unlock")
        // 再补 5 次才够 6 次。
        repeat(4) {
            now += 200
            assertFalse(d.onTap(now))
        }
        now += 200
        assertTrue(d.onTap(now))
    }

    @Test
    fun `tap exactly at the window boundary still counts`() {
        val d = detector()
        var now = 0L
        repeat(5) {
            now += 1_500
            assertFalse(d.onTap(now), "gap of exactly windowMs must stay in sequence")
        }
        now += 1_500
        assertTrue(d.onTap(now))
    }

    @Test
    fun `counter resets after unlocking so a 7th tap does not retrigger`() {
        val d = detector()
        var now = 0L
        repeat(6) {
            now += 200
            d.onTap(now)
        }
        now += 200
        assertFalse(d.onTap(now), "counter must be cleared after a successful unlock")
    }

    @Test
    fun `scattered tap sequences never unlock`() {
        val d = detector()
        // 每 2 秒点一次，永远只算 1 次。
        var now = 0L
        repeat(20) {
            now += 2_000
            assertFalse(d.onTap(now))
        }
    }

    @Test
    fun `explicit reset drops the sequence`() {
        val d = detector()
        var now = 0L
        repeat(5) {
            now += 100
            d.onTap(now)
        }
        d.reset()
        now += 100
        assertFalse(d.onTap(now))
        repeat(4) {
            now += 100
            assertFalse(d.onTap(now))
        }
        now += 100
        assertTrue(d.onTap(now))
    }
}
