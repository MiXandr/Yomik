package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

class AndroidCookieJar : CookieJar {

    /**
     * ## Why this is lazy (P0 cold-start ANR, 2026-12-08)
     *
     * `CookieManager.getInstance()` is not a cheap accessor: the first call initialises the whole
     * WebView provider, which means `WebViewFactory.getProviderClass` →
     * `ClassLoaderFactory.createClassLoader` → `nativeloader` namespace creation. On the emulator
     * this alone takes **seconds**, and it is load-bearing work that cannot be made faster.
     *
     * Keeping it as a field meant *constructing* an `AndroidCookieJar` — and therefore
     * *constructing* `NetworkHelper`, which owns it — performed that initialisation. Because
     * `NetworkHelper` is reachable from the first composition (`MainActivity` →
     * `GetIncognitoState` → `ExtensionManager` → … → `NetworkHelper`), the very first frame of the
     * app synchronously dragged WebView startup onto the main thread.
     *
     * The captured ANR trace shows the exact failure this caused: the main thread was
     * `Blocked` in `SynchronizedLazyImpl.getValue` waiting on the Injekt singleton lock, while the
     * background prewarm thread that already held that lock sat inside
     * `AndroidCookieJar.<init>` → `WebViewFactory.getProviderClass`. Two threads, one lock, one
     * multi-second WebView init → the app was declared "not responding" before it ever drew.
     *
     * Deferring the call means:
     *  - building the object graph (including all Injekt singletons touched during composition) is
     *    now pure Kotlin object construction — microseconds, no classloader work;
     *  - WebView initialises only when a cookie is actually read or written, i.e. when a
     *    WebView-backed feature is used, never on the startup path.
     *
     * This is deliberately **not** moved to a background prewarm: `CookieManager.getInstance()`
     * must run somewhere, and forcing it early would only re-introduce the same main-thread wait
     * the moment a cookie is first needed.
     */
    private val manager: CookieManager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val urlString = url.toString()

        cookies.forEach { manager.setCookie(urlString, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    fun get(url: HttpUrl): List<Cookie> {
        val cookies = manager.getCookie(url.toString())

        return if (cookies != null && cookies.isNotEmpty()) {
            cookies.split(";").mapNotNull { Cookie.parse(url, it) }
        } else {
            emptyList()
        }
    }

    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val urlString = url.toString()
        val cookies = manager.getCookie(urlString) ?: return 0

        fun List<String>.filterNames(): List<String> {
            return if (cookieNames != null) {
                this.filter { it in cookieNames }
            } else {
                this
            }
        }

        return cookies.split(";")
            .map { it.substringBefore("=") }
            .filterNames()
            .onEach { manager.setCookie(urlString, "$it=;Max-Age=$maxAge") }
            .count()
    }

    fun removeAll() {
        manager.removeAllCookies {}
    }
}
