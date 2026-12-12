package eu.kanade.presentation.more.settings.screen.about

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import com.mikepenz.aboutlibraries.util.withJson
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * P2-28：开源许可证页（AboutScreen 的入口）。
 *
 * ## 数据来源不是手写的
 *
 * `aboutLibraries` Gradle 插件在**构建期**扫描实际依赖并生成
 * `app/build/generated/aboutLibraries/<variant>/res/raw/aboutlibraries.json`，
 * 运行时读这份资源渲染。实测产物：release 变体 **250** 个库，其中 **247** 个带许可证字段。
 * 因此依赖增删后清单会自动跟随，不会出现"页面写着 Apache-2.0 但实际不是"的漂移。
 *
 * ## 为什么必须显式写 `R.raw.aboutlibraries`
 *
 * 库自带的便捷写法 `Libs.Builder().withContext(context)` 内部是
 * `context.resources.getIdentifier("aboutlibraries", "raw", packageName)` —— **按名字查表**。
 * R8 的资源压缩（本项目 `isShrinkResources = true`）看不到这种字符串引用，
 * 会把 `res/raw/aboutlibraries.json` 判为不可达并整个删掉：
 * 实测 release APK 的 `res/raw/` 条目数是 **0**，`resources.txt` 里写着
 * `raw:aboutlibraries is not reachable`。结果是正式包打开本页永远是空的，
 * 而 debug 包看起来正常 —— 典型的"只在 release 坏"的缺陷。
 *
 * 所以这里传**显式资源 id** `R.raw.aboutlibraries`，让资源压缩器能看到引用并保留它。
 * 这不是绕过压缩，而是正确地声明依赖。
 *
 * ## 三个状态
 *
 * 加载中 / 读取失败或清单为空（可读空态）/ 成功。**不能**只留加载态，
 * 那正是本项目 P1-8 已经修过的"永久转圈"缺陷。
 */
class LicensesScreen : Screen() {

    private sealed interface State {
        data object Loading : State
        data object Failed : State
        data class Ready(val libs: Libs) : State
    }

    // `LocalContextResourcesRead`：这里读的是 **raw 资源**（构建期生成的
    // aboutlibraries.json），它的内容不随 Configuration 变化，所以"配置变更后
    // 读到陈旧值"这一风险在这条路径上不成立。改用 LocalResources 也无法解决
    // 真正的问题（资源压缩），那要靠上面注释里说明的显式 R.raw 引用。
    @Suppress("LocalContextResourcesRead")
    @Composable
    override fun Content() {
        val handleBack = LocalBackPress.current
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current

        val state by produceState<State>(State.Loading) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    // 显式 R.raw 引用：见类注释，缺了它 release 包会被资源压缩删掉清单。
                    val bytes = context.resources.openRawResource(R.raw.aboutlibraries).use { it.readBytes() }
                    Libs.Builder().withJson(bytes).build()
                }.fold(
                    onSuccess = { libs ->
                        if (libs.libraries.isEmpty()) State.Failed else State.Ready(libs)
                    },
                    onFailure = { State.Failed },
                )
            }
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.licenses),
                    navigateUp = if (handleBack != null) handleBack::invoke else null,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            when (val current = state) {
                State.Loading -> LoadingScreen()
                // 读取失败 / 清单为空都走空态并给出明确文案：不能静默转圈，也不伪造清单。
                State.Failed -> EmptyScreen(
                    stringRes = MR.strings.about_licenses_unavailable,
                    modifier = Modifier.padding(contentPadding),
                )
                is State.Ready -> LibrariesContainer(
                    current.libs,
                    Modifier.padding(contentPadding),
                )
            }
        }
    }
}
