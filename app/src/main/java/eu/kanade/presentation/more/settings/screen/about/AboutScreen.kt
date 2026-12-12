package eu.kanade.presentation.more.settings.screen.about

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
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

    /**
     * P2-28：隐私政策的正式地址。
     *
     * **当前为 `null`，是刻意的。** 本仓库内没有任何正式隐私政策文档，
     * 也没有项目方公布的正式 URL，因此这里**不伪造**链接、不猜测地址。
     * 入口照常显示，但副标题与点击反馈都会明确标注"尚未配置"。
     *
     * 项目方给出正式地址后，只需把这里改成该 URL 字符串（例如
     * `"https://example.org/privacy"`），AboutScreen 的入口会自动变为可点击外链，
     * 副标题的"未配置"提示也会自动消失。**不要**为了让页面看起来完整而填入占位网址。
     */
    private val PRIVACY_POLICY_URL: String? = null

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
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

                // P2-28：隐私政策入口。
                //
                // 当前**没有**正式隐私政策地址（仓库内既无文档也无已发布 URL），
                // 因此这里不伪造链接：入口可见但明确标注"未配置"，
                // 点击给出同样的提示，而不是打开一个猜测出来的网址。
                //
                // 项目方确定地址后，把 PRIVACY_POLICY_URL 改成正式 URL 即可；
                // 届时下方分支会自动变成可点击的外链，无需其它改动。
                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.privacy_policy),
                        subtitle = if (PRIVACY_POLICY_URL == null) {
                            stringResource(MR.strings.about_privacy_policy_pending)
                        } else {
                            null
                        },
                        onPreferenceClick = {
                            val url = PRIVACY_POLICY_URL
                            if (url == null) {
                                context.toast(MR.strings.about_privacy_policy_pending)
                            } else {
                                uriHandler.openUri(url)
                            }
                        },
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
