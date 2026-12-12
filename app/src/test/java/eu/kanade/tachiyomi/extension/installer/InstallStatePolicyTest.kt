package eu.kanade.tachiyomi.extension.installer

import eu.kanade.tachiyomi.extension.model.InstallStep
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P1-11 回归测试：安装任务在服务销毁/超时/取消时必须收敛到明确终态。
 *
 * ## 缺陷复现
 *
 * 旧 `Installer.onDestroy()`：
 * ```kotlin
 * queue.forEach { extensionManager.updateInstallStep(it.downloadId, InstallStep.Error) }
 * queue.clear()
 * waitingInstall.store(null)          // ← 正在处理的那一条直接丢了
 * ```
 * `waitingInstall` 代表的正是"已经交给系统安装器、正在等用户点确认"的那一条。服务被销毁
 * （前台服务超时、用户划掉任务、系统回收）后它没有任何终态：
 *  - `InstallStep.Installing` 的 `isCompleted()` 恒为 false → UI 永远转圈；
 *  - 没有 Error → 没有重试按钮；
 *  - 没有 Idle → 看起来像用户从未操作过。
 *
 * 本测试锁定 [InstallStatePolicy] 的三条规则（实现即依据这些规则执行）。
 */
class InstallStatePolicyTest {

    @Test
    fun `service destroy converges queued entries to error`() {
        val result = InstallStatePolicy.stepsOnServiceDestroy(
            queued = listOf(1L, 2L),
            active = null,
        )

        result shouldContainExactlyInAnyOrder listOf(
            1L to InstallStep.Error,
            2L to InstallStep.Error,
        )
    }

    @Test
    fun `service destroy converges the active entry too`() {
        // 这是修复的核心：active（等待用户确认）必须与排队项一样收敛为 Error，
        // 否则它会永久停在 Installing。
        val result = InstallStatePolicy.stepsOnServiceDestroy(
            queued = emptyList(),
            active = 7L,
        )

        result shouldBe listOf(7L to InstallStep.Error)
        InstallStep.Error.isCompleted() shouldBe true
        InstallStep.Installing.isCompleted() shouldBe false
    }

    @Test
    fun `service destroy does not duplicate an entry present in both lists`() {
        // 队列与 active 指向同一 id 时（理论上不该出现，但状态机必须可容错），
        // 只产出一次更新。
        val result = InstallStatePolicy.stepsOnServiceDestroy(
            queued = listOf(3L, 3L),
            active = 3L,
        )

        result shouldBe listOf(3L to InstallStep.Error)
    }

    @Test
    fun `timeout behaves like service destroy`() {
        InstallStatePolicy.stepsOnTimeout(listOf(1L), active = 2L) shouldBe
            InstallStatePolicy.stepsOnServiceDestroy(listOf(1L), active = 2L)
    }

    @Test
    fun `timeout marks active install as error even when queue is empty`() {
        InstallStatePolicy.stepsOnTimeout(queued = emptyList(), active = 9L) shouldBe
            listOf(9L to InstallStep.Error)
    }

    @Test
    fun `cancel returns to idle not error`() {
        // 用户主动取消 = 明确表达"不要装了"，UI 应恢复成可安装（Idle），
        // 而不是显示成系统错误（Error）。
        InstallStatePolicy.stepsOnCancel(42L) shouldBe listOf(42L to InstallStep.Idle)
        InstallStep.Idle.isCompleted() shouldBe true
    }

    @Test
    fun `nothing to converge returns empty`() {
        InstallStatePolicy.stepsOnServiceDestroy(queued = emptyList(), active = null) shouldBe emptyList()
        InstallStatePolicy.stepsOnTimeout(queued = emptyList(), active = null) shouldBe emptyList()
    }

    @Test
    fun `every converged step is a completed step the UI can recover from`() {
        // 回归闸门：收敛结果绝不能是"仍在进行中"的步骤，否则 UI 还是转圈。
        val all = InstallStatePolicy.stepsOnServiceDestroy(listOf(1L, 2L), active = 3L) +
            InstallStatePolicy.stepsOnTimeout(listOf(4L), active = 5L) +
            InstallStatePolicy.stepsOnCancel(6L)

        all.forEach { (id, step) ->
            // 失败信息里带上 id，便于定位是哪一条残留。
            require(step.isCompleted()) { "install $id converged to non-terminal $step" }
        }
    }
}
