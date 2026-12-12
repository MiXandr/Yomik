package eu.kanade.presentation.more.onboarding

import androidx.compose.runtime.Composable
import dev.icerock.moko.resources.StringResource

internal interface OnboardingStep {

    val isComplete: Boolean

    /**
     * 覆盖底部主按钮文案；为 null 时使用通用「下一步 / 完成」。
     */
    val acceptText: StringResource?
        get() = null

    @Composable
    fun Content()

    /**
     * 底部主按钮点击回调。默认立即放行进入下一步。
     *
     * 需要异步准备的步骤（如创建目录、请求存储权限）应覆写此方法，
     * 并在准备完成后通过 [onResult] 通知结果：
     * true = 进入下一步；false = 停留当前步骤并自行展示错误。
     */
    fun onAcceptClick(onResult: (Boolean) -> Unit) {
        onResult(true)
    }
}
