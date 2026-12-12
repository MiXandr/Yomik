package eu.kanade.tachiyomi.ui.novels.reader

/**
 * 小说自动翻页间隔的**唯一刻度定义**。
 *
 * ## 为什么需要它
 *
 * 间隔范围此前在两个地方各写了一遍字面量：
 *  - 阅读器内联面板 `NovelReaderSettingsPanel`：`valueRange = 3000f..20000f, steps = 16`；
 *  - 设置页 `SettingsNovelReaderScreen`：`valueRange = 3000..20000, steps = 16`。
 *
 * 两处一致纯属巧合（靠人工同步）。本轮把范围从 3–20 秒扩大到 1–120 秒，如果只改一处，
 * 两个入口会给出不同范围 —— 用户在阅读器里能调到 120 秒，进设置页却又被夹回 20 秒。
 * 把范围集中到这个对象，两个入口都引用同一组常量，就不可能再漂移。
 *
 * ## 单位与换算
 *
 * - 存储：`NovelReaderPreferences.autoPageIntervalMs`，单位**毫秒**（键名
 *   `pref_novel_auto_page_interval` 不变，老设置不丢失）；
 * - 界面：单位**秒**，步进 1 秒；
 * - 换算：`seconds * 1000 == ms`，`NovelPagedView.startAutoPage(intervalMs)` 直接使用，
 *   因此"设置值"与"实际翻页间隔"严格 1:1，不存在隐藏倍率。
 *
 * ## 范围依据
 *
 * - 下限 1 秒：比任何人的阅读速度都快，用作"快速预览/翻页测试"；
 * - 上限 120 秒：长时间挂着慢慢翻（如听书式浏览、对照纸书）时的合理上限；
 * - 默认 8 秒（见偏好定义）落在跟读区间的中段。
 */
object NovelAutoPage {

    /** 间隔下限（秒）。 */
    const val MIN_SECONDS: Int = 1

    /** 间隔上限（秒）。 */
    const val MAX_SECONDS: Int = 120

    /** 默认间隔（秒）：与 `NovelReaderPreferences.autoPageIntervalMs` 的 8000ms 一致。 */
    const val DEFAULT_SECONDS: Int = 8

    /** 毫秒 → 秒（向下取整，并夹到合法范围）。 */
    fun secondsOf(intervalMs: Int): Int =
        (intervalMs / 1000).coerceIn(MIN_SECONDS, MAX_SECONDS)

    /** 秒 → 毫秒（夹到合法范围后换算）。 */
    fun millisOf(seconds: Int): Int =
        seconds.coerceIn(MIN_SECONDS, MAX_SECONDS) * 1000
}
