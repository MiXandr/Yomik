package eu.kanade.tachiyomi.ui.webview

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * WebView 页面状态持有者。
 *
 * ## 为什么从 `StateViewModel<StatsScreenState>` 改为普通 `ViewModel`
 *
 * 这个类此前继承 `StateViewModel<StatsScreenState>`，纯粹是把统计页的状态类型**借用**
 * 来满足 `StateViewModel` 的泛型参数 —— 它自己从不写 `mutableState`，也没有任何
 * `state` 的消费方（`WebViewScreen` 只用到 `headers` 与几个方法）。
 *
 * 「更多 → 统计」栏目已按要求删除（`StatsScreenState` 随之移除），如果继续借用这个类型，
 * 就会出现"WebView 为了编译而依赖一个已删除功能的模型"这种假依赖。改为直接继承
 * [ViewModel] 后，WebView 与统计彻底解耦，删除统计不再牵连任何无关模块。
 */
class WebViewViewModel(
    val sourceId: Long?,
    private val sourceManager: SourceManager = Injekt.get(),
    private val network: NetworkHelper = Injekt.get(),
) : ViewModel() {

    companion object {
        val SOURCE_ID_KEY = CreationExtras.Key<Long?>()

        val Factory = viewModelFactory {
            initializer {
                WebViewViewModel(
                    sourceId = get(SOURCE_ID_KEY),
                )
            }
        }
    }

    var headers = emptyMap<String, String>()

    init {
        sourceId?.let { sourceManager.get(it) as? HttpSource }?.let { source ->
            try {
                headers = source.headers.toMultimap().mapValues { it.value.getOrNull(0) ?: "" }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to build headers" }
            }
        }
    }

    fun shareWebpage(context: Context, url: String) {
        try {
            context.startActivity(url.toUri().toShareIntent(context, type = "text/plain"))
        } catch (e: Exception) {
            context.toast(e.message)
        }
    }

    fun openInBrowser(context: Context, url: String) {
        context.openInBrowser(url, forceDefaultBrowser = true)
    }

    fun clearCookies(url: String) {
        url.toHttpUrlOrNull()?.let {
            val cleared = network.cookieJar.remove(it)
            logcat { "Cleared $cleared cookies for: ${SensitiveLog.url(url)}" }
        }
    }

    fun defaultUserAgentProvider() = network.defaultUserAgentProvider()
}
