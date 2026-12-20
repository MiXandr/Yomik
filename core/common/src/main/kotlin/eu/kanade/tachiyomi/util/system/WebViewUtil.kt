package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.webkit.WebView

/**
 * Runtime diagnostics only. The app no longer opens source websites in a WebView; this just
 * reports the system WebView package version in debug/crash information.
 */
object WebViewUtil {
    fun getVersion(context: Context): String {
        val webView = WebView.getCurrentWebViewPackage() ?: return "unavailable"
        val pm = context.packageManager
        val label = webView.applicationInfo?.loadLabel(pm)
        val version = webView.versionName
        return "$label $version"
    }
}
