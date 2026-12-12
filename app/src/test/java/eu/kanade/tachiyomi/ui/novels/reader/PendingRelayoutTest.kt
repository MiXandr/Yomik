package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P1-1「调整字号或边距后阅读位置跳动」的状态机单测。
 *
 * 被测对象是生产代码里真正决定"能不能换入屏幕外文档、锚点能不能还原"的纯逻辑
 * （[PendingRelayout]）。这些性质无法靠"能编译"证明，也无法在 JVM 上跑 StaticLayout，
 * 因此把判据抽成可测的四条：
 *
 * 1. 同一「章 + 指纹」只消费一次（锚点不会反复还原 → 不会累积漂移）；
 * 2. 排版途中参数又变了（指纹失配）→ 旧结果绝不换入（要求 7）；
 * 3. 换章 / 尺寸变化 → 整对作废（文档不能再换入，锚点也不能再套用）；
 * 4. 消费后状态清零，后续帧不会二次还原（要求 4）。
 */
class PendingRelayoutTest {

    private val chapterToken = "7|12|26.0|...|1.3|15"
    private val changedToken = "7|12|31.0|...|1.3|15"

    @Test
    fun `fresh state is not armed`() {
        val state = PendingRelayout()
        state.isArmed shouldBe false
        state.index shouldBe -1
        state.token shouldBe null
    }

    @Test
    fun `arming records chapter and token so a repeated setContent is idempotent`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)

        state.isArmed shouldBe true
        state.isArmedFor(7, chapterToken) shouldBe true
        // 另一个指纹 = 又改了一次参数 → 不能误判为"已登记"，否则新参数永远不会被排版。
        state.isArmedFor(7, changedToken) shouldBe false
        // 另一章同理。
        state.isArmedFor(8, chapterToken) shouldBe false
        state.supersededCount shouldBe 0
    }

    @Test
    fun `a completed layout is consumed exactly once`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)

        state.tryConsume(7, chapterToken, chapterToken) shouldBe true
        // 第二次：同一份结果不能再还原一次（这就是"锚点只消费一次"）。
        state.tryConsume(7, chapterToken, chapterToken) shouldBe false
        state.isArmed shouldBe false
        state.index shouldBe -1
        state.token shouldBe null
    }

    @Test
    fun `a layout finished with a stale token is never consumed`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)

        // 排版途中用户又拖了一次字号：新文档按旧指纹排完 → 必须作废。
        state.tryConsume(7, chapterToken, changedToken) shouldBe false
        // 换入一份"用新参数排的旧任务"同样不成立。
        state.tryConsume(7, changedToken, changedToken) shouldBe false
        state.isArmed shouldBe true
    }

    @Test
    fun `a layout finished for a different chapter is never consumed`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)

        state.tryConsume(8, chapterToken, chapterToken) shouldBe false
        state.isArmed shouldBe true
    }

    @Test
    fun `discard invalidates the pending layout and counts it as superseded`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)

        state.discard()

        state.isArmed shouldBe false
        state.supersededCount shouldBe 1
        // 作废之后即使拿到"看起来正常"的完成结果也不能换入。
        state.tryConsume(7, chapterToken, chapterToken) shouldBe false
    }

    @Test
    fun `discard on an idle state is a no-op`() {
        val state = PendingRelayout()
        state.discard()
        state.supersededCount shouldBe 0
        state.isArmed shouldBe false
    }

    @Test
    fun `re-arming after a parameter change replaces the previous token`() {
        val state = PendingRelayout()
        state.arm(7, chapterToken)
        state.arm(7, changedToken)

        // 旧指纹排完的结果已经没资格换入，新指纹的才有。
        state.tryConsume(7, chapterToken, changedToken) shouldBe false
        state.tryConsume(7, changedToken, changedToken) shouldBe true
    }

    @Test
    fun `rapid slider drags supersede earlier layouts and only the last one commits`() {
        // 模拟连续拖动字号：每次 setContent 都 discard + 重新 arm，只有最后一次能换入。
        val state = PendingRelayout()
        val tokens = listOf("19.0", "22.0", "25.0", "28.0")
        tokens.forEachIndexed { i, t ->
            if (!state.isArmedFor(7, t)) {
                state.discard()
                state.arm(7, t)
            }
            // 每次都有一份"按上一个指纹排完"的结果回来 —— 全部必须被拒绝。
            if (i > 0) state.tryConsume(7, tokens[i - 1], t) shouldBe false
        }

        state.tryConsume(7, "28.0", "28.0") shouldBe true
        state.supersededCount shouldBe tokens.size - 1
    }
}
