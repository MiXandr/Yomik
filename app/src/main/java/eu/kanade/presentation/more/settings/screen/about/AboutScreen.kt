package eu.kanade.presentation.more.settings.screen.about

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.LogoHeader
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.lang.toDateTimestampString
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Instant

object AboutScreen : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val handleBack = LocalBackPress.current
        val navigator = LocalNavigator.currentOrThrow

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.pref_category_about),
                    navigateUp = if (handleBack != null) handleBack::invoke else null,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            ScrollbarLazyColumn(
                contentPadding = contentPadding,
            ) {
                item {
                    LogoHeader(
                        iconPadding = PaddingValues(vertical = 56.dp),
                    )
                }

                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.version),
                        subtitle = getVersionName(withBuildDate = true),
                        // 用户要求：**撤回更新相关的处理**，版本行只显示版本号本身。
                        // 点击行为回到最简单的一步 —— 复制设备与应用信息，
                        // 不再跳转任何「版本更新 / 发布历史 / 检查更新」页面。
                        // 因此本页与更新相关的网络请求、下载、安装链路都不再可达。
                        onPreferenceClick = {
                            // 与撤回更新功能之前的行为一致：复制设备与应用信息。
                            // runCatching 只是防御 CrashLogUtil 解析失败时崩掉「关于」页。
                            runCatching { CrashLogUtil(context).getDebugInfo() }
                                .onSuccess { context.copyToClipboard("Debug information", it) }
                        },
                    )
                }

                // P2-28：开源许可证页入口。清单来自 aboutLibraries 的构建期产物，
                // 不是手写列表，依赖变化会自动跟随。
                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.licenses),
                        onPreferenceClick = { navigator.push(LicensesScreen()) },
                    )
                }

                // F07: the policy is bundled in the app, so the entry works offline and cannot
                // silently rot into a dead external URL.
                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.privacy_policy),
                        subtitle = stringResource(MR.strings.about_privacy_policy_summary),
                        onPreferenceClick = { navigator.push(PrivacyPolicyScreen) },
                    )
                }
            }
        }
    }

    /**
     * Version line shown in About.
     *
     * This is the app's only version surface and is deliberately kept: it reports the real
     * `versionName` (1.0.0) plus build metadata. It is *not* an update check.
     */
    fun getVersionName(withBuildDate: Boolean): String {
        return when {
            BuildConfig.DEBUG -> {
                // Debug 构建也显示真实版本号，附 commit SHA 与构建时间。
                "${BuildConfig.VERSION_NAME} (Debug ${BuildConfig.COMMIT_SHA})".let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
            isPreviewBuildType -> {
                "Beta r${BuildConfig.COMMIT_COUNT}".let {
                    if (withBuildDate) {
                        "$it (${BuildConfig.COMMIT_SHA}, ${getFormattedBuildTime()})"
                    } else {
                        "$it (${BuildConfig.COMMIT_SHA})"
                    }
                }
            }
            else -> {
                "Stable ${BuildConfig.VERSION_NAME}".let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
        }
    }

    internal fun getFormattedBuildTime(): String {
        return try {
            Instant.parse(BuildConfig.BUILD_TIME)
                .toLocalDateTime(TimeZone.currentSystemDefault())
                .toDateTimestampString(
                    UiPreferences.dateFormat(
                        Injekt.get<UiPreferences>().dateFormat.get(),
                    ),
                )
        } catch (_: Exception) {
            BuildConfig.BUILD_TIME
        }
    }
}
