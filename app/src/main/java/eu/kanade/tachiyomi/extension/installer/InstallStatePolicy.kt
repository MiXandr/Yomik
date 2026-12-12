package eu.kanade.tachiyomi.extension.installer

import eu.kanade.tachiyomi.extension.model.InstallStep

/**
 * 扩展安装任务的**状态收敛规则**（纯逻辑，无 Android 依赖，便于单元测试）。
 *
 * ## P1-11：为什么需要这些规则
 *
 * 安装流程里存在一段"等用户"的窗口：`PackageInstallerInstaller` 把 APK 交给系统安装器后，
 * 会出现系统确认对话框，用户的停留时间不可预测（可能几十秒，也可能几分钟）。
 *
 * 旧代码有两个真实缺陷：
 *
 * 1. **`Installer.onDestroy()` 只把"排队中"的条目置 Error，没有处理"正在处理"的那一条**
 *    （`waitingInstall` 直接 store(null)）。于是那一条永远停在 [InstallStep.Installing]：
 *    UI 的 `isCompleted()` 恒为 false → 一直转圈、没有重试按钮、也没有任何错误提示。
 *    服务因任何原因被销毁（进程回收、系统超时、用户划掉）都会触发这条路径。
 *
 * 2. **没有超时收敛**：前台服务一旦被系统判定超时（`shortService` 上限 3 分钟，
 *    `onTimeout` 回调），队列状态没有任何变化，同上。
 *
 * 这里把"该把谁收敛成什么"抽成纯函数，让规则可以被测试锁定，而不是散落在 Service 回调里。
 */
internal object InstallStatePolicy {

    /**
     * 服务被销毁时，所有**未完成**的安装任务应该收敛到的状态。
     *
     * 语义选择说明：
     *  - 排队中（还没开始的）：[InstallStep.Error] —— 用户点过安装但没装成，必须能看到并重试。
     *  - 正在处理（等待用户确认/系统安装器）：[InstallStep.Error] —— 同样是"没装成"，
     *    而且这是修复"永久卡在 Installing"的关键一条。**不要**改成 Installed（假的成功）
     *    或 Idle（看起来像用户没操作过，掩盖了失败）。
     *
     * 去重：同一条目若既在队列又处于处理中，只产出一次。
     */
    fun stepsOnServiceDestroy(
        queued: List<Long>,
        active: Long?,
    ): List<Pair<Long, InstallStep>> = converge(queued, active, InstallStep.Error)

    /**
     * 前台服务超时（`Service.onTimeout`）时的收敛结果。
     *
     * 与服务销毁同语义：超时 = 这次安装没完成，用户必须看到失败并可重试。
     */
    fun stepsOnTimeout(
        queued: List<Long>,
        active: Long?,
    ): List<Pair<Long, InstallStep>> = converge(queued, active, InstallStep.Error)

    /**
     * 用户主动取消时的收敛结果。
     *
     * 取消与失败语义不同：用户明确表达了"不要装了"，因此回到 [InstallStep.Idle]
     * （UI 恢复成"可安装"），而不是显示错误。处理中的条目则保持"不可取消"的既有语义，
     * 由调用方决定是否把它排除在外（`PackageInstallerInstaller.cancelEntry` 返回 false）。
     */
    fun stepsOnCancel(downloadId: Long): List<Pair<Long, InstallStep>> =
        listOf(downloadId to InstallStep.Idle)

    private fun converge(
        queued: List<Long>,
        active: Long?,
        step: InstallStep,
    ): List<Pair<Long, InstallStep>> {
        val out = LinkedHashMap<Long, InstallStep>()
        queued.forEach { out[it] = step }
        // active 放最后：同一 id 既排队又处理中时只保留一条，且以 active 为准。
        active?.let { out[it] = step }
        return out.map { (id, s) -> id to s }
    }
}
