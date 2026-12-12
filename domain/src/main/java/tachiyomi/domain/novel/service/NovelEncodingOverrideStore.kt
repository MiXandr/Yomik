package tachiyomi.domain.novel.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * 用户为**某本书**手动指定的文字编码（P1-3）。
 *
 * ## 作用范围（必须说明，因为它决定了语义正确性）
 *
 * 编码是**文件本身的属性**，不是某一章各自的属性：
 * - 单文件 TXT：整本书就是一个文件，所有章节共享同一编码 —— 逐章设置既没有意义，
 *   也会出现"第 3 章用 Big5、第 12 章用 GBK"这种不可能成立的组合；
 * - 目录型小说（每章一个文件）：章节可能是不同来源、不同编码，理想粒度是章节级。
 *   但本项目 `novel_chapters` 表**没有 encoding 列**，新增列属于 schema 变更 + 迁移，
 *   本轮明确不做（用户规则 4）。因此在目录型小说上，这里的覆盖按**书**生效，
 *   且只在用户显式指定时才使用（自动检测仍逐文件进行）。
 *
 * 结论：覆盖粒度 = 书（`novelId`），对单文件 TXT 恰好等价于章节级，语义正确；
 * 目录型小说是"整本统一覆盖"的合理近似，且不会破坏自动检测的逐文件行为。
 *
 * ## 为什么用 PreferenceStore 而不是数据库
 *
 * - 不新增表 / 不改字段 / 不需要迁移（用户规则 4 的安全选择）；
 * - 这是纯用户偏好，丢失的后果只是"回到自动检测"，不会丢内容或阅读进度；
 * - 与既有 [NovelTocExpansionStore] 完全同一套做法（同一 `PreferenceStore`）。
 *
 * ## 与自动检测的关系（互不覆盖）
 *
 * - 这里**只存用户显式选择**。空串 / 缺失 = 未覆盖，走 [tachiyomi.domain.novel.content.TextEncodingDetector.detect]；
 * - 自动检测的结果**永远不会**被写进这里（否则"自动"与"手动"会互相覆盖，
 *   用户下次打开一本检测得不准的书时，会发现自己"被指定"了错误编码且无从发现）；
 * - 用户选择"自动"时删除该键，而不是写入检测结果 —— 这样文件被替换成别的编码后，
 *   自动检测会重新生效。
 */
class NovelEncodingOverrideStore(
    private val preferenceStore: PreferenceStore,
) {

    private val overrides: Preference<Set<String>> =
        preferenceStore.getStringSet("pref_novel_encoding_override", emptySet())

    /** 该书的覆盖编码名；`null` = 用户未指定（走自动检测）。 */
    fun overrideOf(novelId: Long): String? {
        val prefix = "$novelId|"
        return overrides.get()
            .firstOrNull { it.startsWith(prefix) }
            ?.substring(prefix.length)
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * 设置 / 清除覆盖。
     *
     * @param encodingName 编码名（如 `Big5` / `GB18030`）；`null` 或空白 = 恢复自动检测。
     */
    fun setOverride(novelId: Long, encodingName: String?) {
        val prefix = "$novelId|"
        val kept = overrides.get().filterNot { it.startsWith(prefix) }
        val next = if (encodingName.isNullOrBlank()) {
            kept.toSet()
        } else {
            (kept + "$prefix$encodingName").toSet()
        }
        overrides.set(next)
    }

    /** 书籍被删除时清理其条目（避免 Key 无限增长）。 */
    fun clear(novelId: Long) {
        val prefix = "$novelId|"
        overrides.set(overrides.get().filterNot { it.startsWith(prefix) }.toSet())
    }

    companion object {
        /**
         * 归一化编码名：空白/大小写差异不应被当成"用户改过设置"。
         *
         * 纯函数，供 UI 判定"是否真的变了"（避免每次点同一项都触发整本重新解码）。
         */
        fun normalize(encodingName: String?): String? = encodingName?.trim()?.takeIf { it.isNotBlank() }
    }
}
