package eu.kanade.tachiyomi.ui.setting.track

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * P2-27：[OAuthStateStorage] 的生产实现。
 *
 * ## 为什么用 `Preference.appStateKey`
 *
 * `Preference.appStateKey(key)` 会加上 `__APP_STATE_` 前缀，而
 * `Preference.isAppState(key)` 为真的键在备份/恢复时会被**跳过**
 * （见 `PreferenceRestorer` 与备份创建逻辑对 app-state 前缀的处理）。
 * 这正是我们要的语义：
 *
 * - `state` 是**一次性的临时握手值**，不是用户设置；
 * - 它绝不能随备份迁移到另一台设备（迁移过去的 `state` 既已过期，
 *   又会在新设备上形成一个"可被重放"的残留）。
 *
 * ## 为什么不是内存
 *
 * 见 [OAuthStateGuard] 的类注释：跳浏览器期间进程可能被杀，
 * 只在内存里保存会让合法登录必然失败。
 */
class PreferenceOAuthStateStorage(
    private val preferenceStore: PreferenceStore,
) : OAuthStateStorage {

    // 每个 tracker 一个键；内部按需创建（不预先枚举 tracker 列表，
    // 避免新增 tracker 时忘了在这里登记）。
    private fun preference(key: String): Preference<String> =
        preferenceStore.getString(Preference.appStateKey(key), "")

    override fun read(key: String): String? {
        val pref = preference(key)
        // isSet() 为假表示"没有待处理登录"，与"值为空串"区分开
        return if (pref.isSet()) pref.get() else null
    }

    override fun write(key: String, value: String) {
        preference(key).set(value)
    }

    override fun remove(key: String) {
        preference(key).delete()
    }
}
