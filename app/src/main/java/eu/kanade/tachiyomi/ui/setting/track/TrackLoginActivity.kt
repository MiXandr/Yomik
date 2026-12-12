package eu.kanade.tachiyomi.ui.setting.track

import android.net.Uri
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy

/**
 * OAuth 回调入口（`mihon://<tracker>-auth`）。
 *
 * ## P2-27：为什么每个 tracker 都必须校验 `state`
 *
 * 这个 Activity 在清单里是 `exported="true"` 并且带 `mihon://` scheme 的 intent-filter，
 * 也就是说**任何第三方应用都能直接 startActivity 把这些 URL 打进来**。
 * 如果不校验 `state`，攻击者可以：
 *
 * 1. 在自己的浏览器里完成授权，拿到属于自己的 `code`；
 * 2. 构造 `mihon://anilist-auth#access_token=<攻击者的 token>` 或
 *    `mihon://bangumi-auth?code=<攻击者的 code>` 发给受害者；
 * 3. 受害者的 App 调 `tracker.login(...)` → **书架就绑定到攻击者账号**
 *    （受害者此后所有阅读进度写入攻击者的列表）。
 *
 * `state` 是唯一能区分"这个回调确实是我刚才发起的那次登录"的依据。
 * 校验逻辑在 [OAuthStateGuard]：随机、一次性、跨进程存活、10 分钟过期。
 *
 * ## 各 provider 的差异（不是偷懒的一刀切）
 *
 * | Tracker | 协议 | 校验方式 |
 * |---|---|---|
 * | AniList | implicit（token 在 fragment） | fragment **或** query 的 `state` |
 * | Bangumi / MyAnimeList / Shikimori | code grant | query/fragment 的 `state` |
 * | MangaBaka | code grant + PKCE | 保留其原有的 `verifyOAuthState`（本轮不改其协议） |
 * | Hikka | 非标准：只有 `reference` | **不校验**，见 [HikkaApi.authUrl] 的说明 |
 * | Kitsu / MangaUpdates / Komga / Kavita / Suwayomi | 用户名密码，无 OAuth 回调 | 不涉及 |
 *
 * `state` 缺失、错误、重复使用 **一律拒绝**，并给出用户可见的失败反馈
 * （不能静默 return —— 用户会以为登录成功但书架没变）。
 */
class TrackLoginActivity : BaseOAuthLoginActivity() {

    private val stateGuard: OAuthStateGuard by injectLazy()

    override fun handleResult(uri: Uri) {
        val data = parseParams(uri)

        lifecycleScope.launch {
            when (uri.host) {
                // AniList 是 implicit grant：token 与 state 都在 fragment 里。
                // 但不同实现/中间层可能把参数放在 query，因此两处都读。
                "anilist-auth" -> handleWithState(
                    trackerId = TRACKER_ANILIST,
                    state = data["state"],
                ) {
                    handleAniList(data["access_token"])
                }

                "bangumi-auth" -> handleWithState(
                    trackerId = TRACKER_BANGUMI,
                    state = data["state"],
                ) {
                    handleBangumi(data["code"])
                }

                // MangaBaka 自己实现了一份等价校验（PKCE + 静态 state），
                // 本轮**不替换**它的协议，避免影响已验证可用的登录路径。
                "mangabaka-auth" -> handleMangaBaka(data["code"], data["state"])

                "myanimelist-auth" -> handleWithState(
                    trackerId = TRACKER_MYANIMELIST,
                    state = data["state"],
                ) {
                    handleMyAnimeList(data["code"])
                }

                "shikimori-auth" -> handleWithState(
                    trackerId = TRACKER_SHIKIMORI,
                    state = data["state"],
                ) {
                    handleShikimori(data["code"])
                }

                // Hikka 只有 reference，没有 state 可校验（协议限制，见 HikkaApi）。
                "hikka-auth" -> handleHikka(data["reference"])
            }
            returnToSettings()
        }
    }

    /**
     * 解析回调参数。**先查 query，再查 fragment**，两边都解析。
     *
     * AniList 的 implicit grant 把 `access_token` 和 `state` 放在 fragment
     * （`#access_token=...&state=...`），而 `Uri.getQueryParameter` 在 Android 上
     * 会把 fragment 当成 query 的一部分来解析 —— 这个行为在不同版本上并不总是一致，
     * 所以这里显式地两处都读，避免"某个 Android 版本上 state 读不到 → 合法登录被拒"。
     */
    private fun parseParams(uri: Uri): Map<String, String?> {
        fun parse(raw: String?): Map<String, String?> {
            if (raw.isNullOrBlank()) return emptyMap()
            return raw.split("&")
                .filter { it.isNotBlank() }
                .associate {
                    val parts = it.split("=", limit = 2).map<String, String>(Uri::decode)
                    parts[0] to parts.getOrNull(1)
                }
        }

        // query 优先（正常 code grant），fragment 补充（AniList implicit）
        return parse(uri.encodedQuery) + parse(uri.encodedFragment)
    }

    /**
     * 先校验 `state`，通过后才执行 [block]。
     *
     * 失败路径必须**有用户可见的反馈**：静默 return 会让用户以为登录成功
     * （书架没变，但没有任何提示），这本身就是一条缺陷。
     */
    private suspend fun handleWithState(
        trackerId: String,
        state: String?,
        block: suspend () -> Unit,
    ) {
        if (!stateGuard.consume(trackerId, state)) {
            // 不打印 state 本身（那是本轮要保护的凭据）。只记录"被拒绝"这一事实。
            logcat(LogPriority.WARN) {
                "OAuth callback for $trackerId rejected: ${describeStateFailure(state)}"
            }
            notifyRejected(trackerId)
            return
        }
        block()
    }

    private fun describeStateFailure(state: String?): String = when {
        state.isNullOrEmpty() -> "missing state parameter"
        else -> "state mismatch, expired, or already used"
    }

    private fun notifyRejected(trackerId: String) {
        // 与 BaseOAuthLoginActivity 的既有反馈风格一致：用 toast，不新增页面。
        toast(
            "Login rejected for $trackerId: the authorization response could not be verified. " +
                "Please try again.",
        )
    }

    private suspend fun handleAniList(accessToken: String?) {
        if (accessToken != null) {
            trackerManager.aniList.login(accessToken)
        } else {
            trackerManager.aniList.logout()
        }
    }

    private suspend fun handleBangumi(code: String?) {
        if (code != null) {
            trackerManager.bangumi.login(code)
        } else {
            trackerManager.bangumi.logout()
        }
    }

    private suspend fun handleMangaBaka(code: String?, state: String?) {
        if (state == null) {
            logcat(LogPriority.WARN) { "Did not receive state parameter from MangaBaka OAuth" }
            return
        }
        if (code != null) {
            if (!trackerManager.mangaBaka.verifyOAuthState(state)) {
                logcat(LogPriority.WARN) { "Received wrong OAuth state back from MangaBaka" }
                return
            }
            trackerManager.mangaBaka.login(code)
        } else {
            trackerManager.mangaBaka.logout()
        }
    }

    private suspend fun handleMyAnimeList(code: String?) {
        if (code != null) {
            trackerManager.myAnimeList.login(code)
        } else {
            trackerManager.myAnimeList.logout()
        }
    }

    private suspend fun handleShikimori(code: String?) {
        if (code != null) {
            trackerManager.shikimori.login(code)
        } else {
            trackerManager.shikimori.logout()
        }
    }

    private suspend fun handleHikka(reference: String?) {
        if (reference != null) {
            trackerManager.hikka.login(reference)
        } else {
            trackerManager.hikka.logout()
        }
    }

    companion object {
        // state 的存储键。**不能改名**：改名会让"已经打开授权页的用户"回来时校验失败。
        const val TRACKER_ANILIST = "anilist"
        const val TRACKER_BANGUMI = "bangumi"
        const val TRACKER_MYANIMELIST = "myanimelist"
        const val TRACKER_SHIKIMORI = "shikimori"
    }
}
