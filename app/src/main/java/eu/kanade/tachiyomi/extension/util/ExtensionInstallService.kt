package eu.kanade.tachiyomi.extension.util

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.installer.InstallStatePolicy
import eu.kanade.tachiyomi.extension.installer.Installer
import eu.kanade.tachiyomi.extension.installer.PackageInstallerInstaller
import eu.kanade.tachiyomi.extension.installer.ShizukuInstaller
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller.Companion.EXTRA_DOWNLOAD_ID
import eu.kanade.tachiyomi.util.system.getSerializableExtraCompat
import eu.kanade.tachiyomi.util.system.notificationBuilder
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Foreground service that hands a downloaded extension APK to the system installer.
 *
 * ## P1-11：为什么前台服务类型是 `specialUse` 而不是 `shortService`
 *
 * 这个 Service 的存活时间**由系统安装器决定**，不由本应用决定：
 * `PackageInstallerInstaller` 把 APK 写入 session 后 commit，Android 会弹出
 * 「是否安装此应用」的确认对话框，用户可能几秒后点、也可能几分钟后才点，甚至切到后台再回来点。
 *
 * 旧声明是 `shortService`（Android 14 起上限约 3 分钟，超时由系统停止服务并回调
 * `onTimeout`）。用它承载"等用户"的流程有两个问题：
 *  1. 时间上限与"用户何时点确认"无关，属于**语义不匹配**；
 *  2. 超时/service 被销毁会打断结果回传链路 —— 修复前那一条安装记录会永久停在
 *     `InstallStep.Installing`（无结果、无错误、无重试）。
 *
 * 为什么不是 `dataSync`：本服务不传输数据、不做网络同步（下载在 `ExtensionInstaller` 里已完成）。
 * 仅为规避超时而声明 `dataSync` 属于错误声明，Google Play 会以
 * "declared FGS type does not match actual use" 驳回，且 `dataSync` 自身在 Android 15 起也有
 * 6 小时/24h 上限，同样不是"无限期"的保证。
 *
 * 因此选择 `specialUse`：它正是为"用户主动发起、应用必须存活、但没有专门类型"的任务准备的，
 * 并需要 `FOREGROUND_SERVICE_SPECIAL_USE` 权限与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 子类型声明
 * （见 AndroidManifest）。`specialUse` **没有时间上限**，与"等用户确认"的语义一致。
 *
 * ## 仍然保证的收敛
 *
 * 即使服务因任何原因被销毁（用户划掉应用、系统回收、权限被撤销、低内存），
 * [onDestroy] 都会通过 [Installer] 把所有未完成条目收敛成明确终态，
 * 不会让任何一条停在 `Installing`。见 [InstallStatePolicy]。
 */
class ExtensionInstallService : Service() {

    private var installer: Installer? = null

    override fun onCreate() {
        val notification = notificationBuilder(Notifications.CHANNEL_EXTENSIONS_UPDATE) {
            setSmallIcon(R.drawable.ic_yomik_glyph)
            setAutoCancel(false)
            setOngoing(true)
            setShowWhen(false)
            setContentTitle(stringResource(MR.strings.ext_install_service_notif))
            setProgress(100, 100, true)
        }.build()

        // P1-11：必须显式声明与 manifest 匹配的前台服务类型。
        // Android 14+ 在 manifest 声明了类型、而 startForeground 时未指定类型的场景下会抛
        // MissingForegroundServiceTypeException（也有机型直接按 manifest 取默认值，
        // 行为不一致），显式传入是唯一稳定的写法。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                Notifications.ID_EXTENSION_INSTALLER,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            // 显式记录实际使用的类型：若 manifest 缺少该声明，Android 会在上面这一行抛
            // SecurityException，日志里就能直接看到，而不是表现为"安装卡住"。
            logcat { "ExtensionInstallService started foreground with type specialUse" }
        } else {
            startForeground(Notifications.ID_EXTENSION_INSTALLER, notification)
            logcat { "ExtensionInstallService started foreground (pre-API34, type from manifest)" }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uri = intent?.data
        val id = intent?.getLongExtra(EXTRA_DOWNLOAD_ID, -1)?.takeIf { it != -1L }
        val installerUsed = intent?.getSerializableExtraCompat<BasePreferences.ExtensionInstaller>(EXTRA_INSTALLER)
        if (uri == null || id == null || installerUsed == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (installer == null) {
            installer = when (installerUsed) {
                BasePreferences.ExtensionInstaller.PACKAGEINSTALLER -> PackageInstallerInstaller(this)
                BasePreferences.ExtensionInstaller.SHIZUKU -> ShizukuInstaller(this)
                else -> {
                    logcat(LogPriority.ERROR) { "Not implemented for installer $installerUsed" }
                    // P1-11：进入服务但安装器不可用时，这条下载也必须收敛成错误态，
                    // 否则它会在 UI 上永远停在 Installing。
                    markFailed(id)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        installer!!.addToQueue(id, uri)
        return START_NOT_STICKY
    }

    /**
     * P1-11：前台服务超时回调（`shortService` 等类型时限到达时由系统调用）。
     *
     * 改用 `specialUse` 后不再受 3 分钟限制，但系统仍可能因其他原因触发超时。
     * 这里显式收敛：所有未完成条目 → Error，然后关闭自己。
     * 不依赖 `onDestroy`，因为超时回调的语义是"系统已经不允许你继续了"。
     */
    override fun onTimeout(startId: Int) {
        handleTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout()
    }

    private fun handleTimeout() {
        logcat(LogPriority.WARN) { "ExtensionInstallService timed out; converging pending installs" }
        // 让 Installer 走它自己的收敛逻辑（包含正在处理的那一条），
        // 再由 stopSelf 触发 onDestroy；即使 onDestroy 因进程结束没跑到，状态已经落定。
        installer?.onDestroy()
        installer = null
        stopSelf()
    }

    /**
     * 安装器构造失败/类型不受支持时，把该下载收敛成错误态（而不是让它停在半途）。
     */
    private fun markFailed(downloadId: Long) {
        runCatching {
            InstallStatePolicy.stepsOnServiceDestroy(emptyList(), downloadId).forEach { (id, step) ->
                Injekt.get<eu.kanade.tachiyomi.extension.ExtensionManager>().updateInstallStep(id, step)
            }
        }.onFailure { logcat(LogPriority.ERROR, it) { "Could not mark install $downloadId as failed" } }
    }

    override fun onDestroy() {
        installer?.onDestroy()
        installer = null
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    companion object {
        private const val EXTRA_INSTALLER = "EXTRA_INSTALLER"

        fun getIntent(
            context: Context,
            downloadId: Long,
            uri: Uri,
            installer: BasePreferences.ExtensionInstaller,
        ): Intent {
            return Intent(context, ExtensionInstallService::class.java)
                .setDataAndType(uri, ExtensionInstaller.APK_MIME)
                .putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                .putExtra(EXTRA_INSTALLER, installer)
        }
    }
}
