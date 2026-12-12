package eu.kanade.tachiyomi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.BuildConfig
import logcat.LogPriority
import logcat.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * DEBUG-ONLY 测试钩子（配合桌面脚本 Yomik-ADB-Install-Test.bat，临时机制，易删除）。
 *
 * BAT 执行 `adb install -r` 覆盖安装（不卸载、不清任何数据）成功后，向本 Receiver 发送
 * 显式广播 [ACTION_REPLAY_ONBOARDING]；本 Receiver 只把 `onboarding_complete` 这个
 * app-state 标志临时置为 false，使下一次启动重新进入新机初始化流程，
 * 而数据库 / SharedPreferences / 漫画 / 阅读进度 / 用户设置全部原样保留。
 *
 * 一次性：用户走完流程（OnboardingScreen.finishOnboarding）会把该标志写回 true，
 * 之后普通启动不再进入新机流程；再次运行 BAT 会再次触发。
 *
 * Release 隔离：非 Debug 构建（[BuildConfig.DEBUG] == false）直接返回，不影响正式行为。
 * 移除方式：删除本文件 + 删除 AndroidManifest.xml 中对应的 <receiver> 条目即可。
 */
class DebugOnboardingReplayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 只在 Debug 构建生效，Release 直接忽略。
        if (!BuildConfig.DEBUG) return
        if (intent.action != ACTION_REPLAY_ONBOARDING) return

        Injekt.get<BasePreferences>().shownOnboardingFlow.set(false)
        logcat(LogPriority.INFO) {
            "DebugOnboardingReplay: onboarding_complete -> false (replay armed, user data untouched)"
        }
    }

    companion object {
        /** BAT 通过 `adb shell am broadcast -a ... -p app.mihon.dev` 发送的动作。 */
        const val ACTION_REPLAY_ONBOARDING = "app.mihon.debug.ACTION_REPLAY_ONBOARDING"
    }
}
