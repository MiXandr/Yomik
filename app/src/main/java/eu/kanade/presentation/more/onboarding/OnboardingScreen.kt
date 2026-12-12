package eu.kanade.presentation.more.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.InfoScreen

/**
 * 迎新流程（**两屏**）。
 *
 * ## 相对旧实现的变化（需求 10）
 *
 * 旧流程是三屏：主题 → 文件夹 → 通知权限。现在只保留前两屏：
 *
 * ```
 * ThemeStep → StorageStep → onComplete() → 仪表盘
 * ```
 *
 * 用户完成文件夹选择后**直接进入仪表盘**（`OnboardingScreen` 宿主 `navigator.pop()`，
 * 而 `HomeScreen` 的默认 Tab 就是仪表盘），不再有第三个界面需要点「完成」。
 *
 * ## 为什么通知权限不再占用一屏
 *
 * 通知权限（`POST_NOTIFICATIONS`）本身是**必要能力**：Android 13+ 未授权时，
 * 书架更新、备份结果、前台服务进度等通知会被系统静默丢弃。删掉第三屏不应该等于
 * 删掉这个能力，因此把「请求」从"一屏 UI"降级为"完成迎新后的一次系统弹窗"：
 * 由宿主 `eu.kanade.tachiyomi.ui.more.OnboardingScreen` 在流程结束后调用
 * `requestNotificationPermissionIfNeeded()`。这样：
 *  - 界面上仍然只有两屏（符合需求）；
 *  - 权限仍会**问一次**，且不会重复打扰（`askedPref` 记录）；
 *  - 拒绝也不阻塞任何功能（与旧 `NotificationStep` 的语义完全一致）。
 *
 * ## 状态保存
 *
 * `currentStep` 用 `rememberSaveable`，配置变更（旋转）不会退回第一屏；
 * 已完成的步骤由各步骤自身写入偏好（主题、存储目录），因此进程被杀后重新进入
 * 不会丢失已选内容 —— 宿主只在 `shownOnboardingFlow == false` 时才展示本流程。
 */
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
) {
    val slideDistance = rememberSlideDistance()

    var currentStep by rememberSaveable { mutableIntStateOf(0) }
    // 两屏：主题、文件夹。通知权限不再是独立界面（见本文件 KDoc）。
    val steps = remember {
        listOf(
            ThemeStep(),
            StorageStep(),
        )
    }
    val isLastStep = currentStep == steps.lastIndex

    // 当前步骤是否准备好进入下一步（步骤可异步准备，如创建目录、申请权限）。
    var advanceReady by remember { mutableStateOf(true) }

    BackHandler(enabled = currentStep != 0 && advanceReady) {
        currentStep--
    }

    InfoScreen(
        icon = Icons.Outlined.RocketLaunch,
        headingText = stringResource(MR.strings.onboarding_heading),
        subtitleText = stringResource(MR.strings.onboarding_description),
        acceptText = if (isLastStep) {
            // 最后一屏（文件夹）显示「完成」：点击时先执行创建目录等准备逻辑，成功后结束迎新。
            stringResource(MR.strings.onboarding_action_finish)
        } else {
            steps[currentStep].acceptText?.let { stringResource(it) }
                ?: stringResource(MR.strings.onboarding_action_next)
        },
        canAccept = steps[currentStep].isComplete && advanceReady,
        onAcceptClick = {
            if (advanceReady) {
                // 步骤可异步准备（如创建目录、申请权限）：准备期间禁用按钮，完成后由步骤回调。
                advanceReady = false
                steps[currentStep].onAcceptClick { result ->
                    advanceReady = true
                    if (result) {
                        if (isLastStep) {
                            onComplete()
                        } else {
                            currentStep++
                        }
                    }
                }
            }
        },
    ) {
        Box(
            modifier = Modifier
                .padding(vertical = MaterialTheme.padding.small)
                .clip(MaterialTheme.shapes.small)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    materialSharedAxisX(
                        forward = targetState > initialState,
                        slideDistance = slideDistance,
                    )
                },
                label = "stepContent",
            ) {
                steps[it].Content()
            }
        }
    }
}
