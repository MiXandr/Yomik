package eu.kanade.tachiyomi.ui.more

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.more.onboarding.OnboardingScreen
import eu.kanade.presentation.util.Screen
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 迎新流程的宿主页面。
 *
 * ## 两屏流程（需求 10）
 *
 * 界面流程本身在 `eu.kanade.presentation.more.onboarding.OnboardingScreen` 里，
 * 现在是「主题 → 文件夹」两屏，完成后直接 `pop()` 回到 `HomeScreen`（默认 Tab 为仪表盘）。
 *
 * ## 通知权限为什么在这里请求（而不是第三屏）
 *
 * 第三屏（`NotificationStep`）已按要求删除，但 `POST_NOTIFICATIONS` 仍然需要请求 ——
 * Android 13+ 未授权时所有通知会被系统静默丢弃（书架更新、备份结果、前台服务进度），
 * 而应用自己还以为已经弹过了。把它降级成"完成迎新后的一次系统弹窗"是**保留能力、
 * 删除界面**的做法：
 *
 *  - `rememberLauncherForActivityResult` 必须在**组合期**注册，因此放在宿主页面，
 *    而不是在 `onComplete` 回调里临时构造（那样会漏掉 Activity Result 的注册时机）；
 *  - 只在「完成迎新」这一条路径上触发，不在每次进入页面时触发；
 *  - 已授权、系统版本低于 13、或此前已经问过一次 → 直接跳过，不重复打扰
 *    （`askedPref` 与旧 `NotificationStep` 用同一个 SharedPreferences 键，因此从旧版本
 *    升级上来、已经回答过的用户不会再被问第二遍）；
 *  - 拒绝不阻塞任何功能：通知缺失只影响提示可见性，不影响更新/备份/阅读本身。
 */
class OnboardingScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current

        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val shownOnboardingFlow by basePreferences.shownOnboardingFlow.collectAsState()

        // 与旧 NotificationStep 共用同一个 ask-once 键：升级用户不会被重复询问。
        val askedPrefs = remember {
            context.getSharedPreferences(ONBOARDING_STATE_PREFS, Context.MODE_PRIVATE)
        }
        val markAsked = { askedPrefs.edit().putBoolean(KEY_NOTIFICATION_ASKED, true).apply() }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) {
            // 无论允许还是拒绝都只记录一次，绝不重复弹窗。
            markAsked()
        }

        val finishOnboarding: () -> Unit = {
            basePreferences.shownOnboardingFlow.set(true)
            // 先结束迎新界面，再请求权限：系统弹窗会盖在仪表盘之上，
            // 用户关掉后直接就落在仪表盘，不会看到一个空的第三屏。
            navigator.pop()
            requestNotificationPermissionIfNeeded(
                context = context,
                hasAskedBefore = askedPrefs.getBoolean(KEY_NOTIFICATION_ASKED, false),
                launch = { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                markAsked = markAsked,
            )
        }

        BackHandler(enabled = !shownOnboardingFlow) {
            // Prevent exiting if onboarding hasn't been completed
        }

        OnboardingScreen(
            onComplete = finishOnboarding,
        )
    }

    /**
     * 按需请求通知权限。所有"不需要问"的情形都直接返回（并顺手补记 ask-once 标记）。
     */
    private fun requestNotificationPermissionIfNeeded(
        context: Context,
        hasAskedBefore: Boolean,
        launch: () -> Unit,
        markAsked: () -> Unit,
    ) {
        // Android 13 以下没有该运行时权限：不弹任何东西。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            markAsked()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted || hasAskedBefore) {
            markAsked()
            return
        }
        launch()
    }

    private companion object {
        /** 与旧 `NotificationStep` 相同的 SharedPreferences 文件名与键，保证跨版本一致。 */
        const val ONBOARDING_STATE_PREFS = "onboarding_state"
        const val KEY_NOTIFICATION_ASKED = "notification_asked"
    }
}
