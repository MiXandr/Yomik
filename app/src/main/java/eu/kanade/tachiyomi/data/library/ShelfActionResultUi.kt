package eu.kanade.tachiyomi.data.library

import android.content.Context
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.MR

/**
 * 统一翻译 [ShelfActionResult] 给用户（小说详情 / 漫画详情 / 两个书库页共用同一套判定）。
 *
 * 与小说详情页原有实现逐条一致：
 *  - busy：已有批次在跑，本次什么都不做，不当作失败上报；
 *  - succeeded > 0：记录已清理（或本来就不存在），执行 [onSuccess]；
 *  - sharedReference / refused / failed：分别用已有文案提示。
 */
fun handleShelfActionResult(
    context: Context,
    result: ShelfActionResult,
    onSuccess: () -> Unit,
) {
    when {
        result.busy -> Unit
        result.succeeded > 0 -> onSuccess()
        result.sharedReference > 0 -> context.toast(MR.strings.delete_files_shared_reference)
        result.refused > 0 -> context.toast(MR.strings.delete_files_refused)
        else -> context.toast(MR.strings.delete_files_failed)
    }
}
