package eu.kanade.tachiyomi.core.security

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 用户对**数据收集**类行为的授权开关（P2-29）。
 *
 * ## 逐项含义（两个开关都属于"需要用户主动授权"，不是普通功能设置）
 *
 * - [crashlytics]：把崩溃/异常报告上报到 Crashlytics。
 *   这会把设备型号、系统版本、堆栈（可能含用户本地路径、服务器地址）发出去，
 *   属于**向外发送数据**，必须 opt-in。
 * - [analytics]：把匿名使用统计上报到 Firebase Analytics。
 *   同属向外发送数据。
 *
 * 两者都不是"本地功能开关"（例如主题、翻页方向、图片解码策略等默认值应保持原样，
 * 本类也不包含这类设置，因此本文件只对这两个数据收集项做 opt-in 处理）。
 *
 * ## 为什么默认值必须是 `false`
 *
 * 旧实现两者都是 `true`，即"默认收集，用户自己去关"（opt-out）。
 * 但同一份代码在别处已经明确表达了 opt-in 的意图：
 * `telemetry/src/main/AndroidManifest.xml` 里把
 * `firebase_analytics_collection_enabled` 与 `firebase_crashlytics_collection_enabled`
 * 都写死为 `false`，并注明 "Disable for manual opt-in"。
 * `App.kt` 又用 `PrivacyPreferences.*.changes()` 去驱动 `TelemetryConfig.setXxxEnabled()`。
 * 也就是说：清单层是 opt-in，偏好层却是 opt-out，两者互相矛盾 —— 偏好层的 `true`
 * 会在 App 启动时立刻把收集打开。
 *
 * 现在把偏好层对齐到清单层的 opt-in 语义。
 *
 * ## 对旧用户设置的影响（重要）
 *
 * `PreferenceStore.getBoolean(key, default)` 走的是
 * `SharedPreferences.getBoolean(key, defaultValue)`：**只要键存在就返回已存的值**。
 * 因此：
 *
 * - 旧用户**明确打开过**（写过 `true`）→ 升级后仍是 `true`，选择被保留；
 * - 旧用户**明确关闭过**（写过 `false`）→ 升级后仍是 `false`，选择被保留；
 * - 旧用户**从未碰过**该开关 → 之前实际是"被默认开启"，升级后变为关闭。
 *   这不是"覆盖用户的选择"：这些用户从未作出选择，只是在默认值下被动收集，
 *   opt-in 的语义就应当把这种情况视为未授权。
 *
 * 也就是说本改动**不会覆盖任何显式值**，只改变"从未设置"这一情形的行为。
 * 见 `PrivacyPreferencesDefaultTest` 对上述四类情形的断言。
 */
class PrivacyPreferences(
    preferenceStore: PreferenceStore,
) {
    val crashlytics: Preference<Boolean> = preferenceStore.getBoolean("crashlytics", false)

    val analytics: Preference<Boolean> = preferenceStore.getBoolean("analytics", false)
}
