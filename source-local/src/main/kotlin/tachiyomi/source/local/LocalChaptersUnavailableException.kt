package tachiyomi.source.local

/**
 * 本地条目（漫画目录 / 单文件归档）的章节列表**读取失败**。
 *
 * ## 为什么必须是一个独立异常（C-30，数据丢失）
 *
 * 章节列表的"空"与"读不到"在语义上完全不同：
 *
 *  - **真实空目录**：用户把章节文件全删了 → 章节行确实应该消失；
 *  - **读取失败**：SAF 抖动、卷卸载、权限被撤销、目录被占用、归档损坏/暂时不可读
 *    → 章节行**必须原样保留**。
 *
 * 旧实现把两者都表达成 `emptyList()`，而 `SyncChaptersWithSource` 又把"源返回空列表"
 * 当成权威事实，删除全部章节行；`chapters` 的删除会级联清掉 `history`（阅读进度/历史），
 * 用户侧表现为"本地漫画的章节、进度、历史一次性消失"，且不可恢复。
 *
 * 因此 `LocalSource.getChapterList()` 在**任何**无法确认目录内容的情况下抛出本异常，
 * 而不是返回空列表：调用方的同步流程整体放弃，一行都不删。
 *
 * 注意：本异常不是 [tachiyomi.domain.chapter.model.NoChaptersException]。后者表示
 * "这次确实拿到了一个空的章节快照"，UI 应提示"没有章节"；前者表示"这次没拿到快照"，
 * UI 应提示"读取失败，请稍后重试"，两者的用户可见语义不同。
 */
class LocalChaptersUnavailableException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
