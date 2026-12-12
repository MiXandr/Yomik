package eu.kanade.presentation.dashboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.util.toDurationString
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/**
 * 阅读时长格式化。复用既有 [toDurationString]（与「更多 → 统计」页面同一套本地化文案），
 * 保证同一份秒数在应用内各处显示一致；0 值显示 [MR.strings.none] 而不是编造内容。
 */
@Composable
fun rememberDurationText(ms: Long): String {
    val context = LocalContext.current
    val none = stringResource(MR.strings.none)
    return remember(ms, none) {
        if (ms <= 0L) {
            none
        } else {
            ms.toDuration(DurationUnit.MILLISECONDS).toDurationString(context, fallback = none)
        }
    }
}

/**
 * 把统计契约里的本地日 key（`yyyyMMdd`，如 20261102）格式化成 `yyyy-MM-dd`。
 * 契约规定该 key 是**本地日**，所以这里只做纯数字解析，不做时区换算。
 */
fun formatReadingDayKey(day: Long): String {
    val text = day.toString()
    if (text.length != 8) return text
    return "${text.substring(0, 4)}-${text.substring(4, 6)}-${text.substring(6, 8)}"
}

/** 图表用的一周单日标签：从 `yyyyMMdd` 取 "MM/dd"，避免额外依赖格式化 API。 */
fun formatReadingDayShort(day: Long): String {
    val text = day.toString()
    if (text.length != 8) return ""
    return "${text.substring(4, 6)}/${text.substring(6, 8)}"
}

/** 0f..1f → 百分比整数。用于书库进度展示。 */
@Composable
fun percentText(fraction: Float): String {
    val percent = (fraction.coerceIn(0f, 1f) * 100f).toInt()
    return stringResource(MR.strings.dashboard_percent, percent)
}
