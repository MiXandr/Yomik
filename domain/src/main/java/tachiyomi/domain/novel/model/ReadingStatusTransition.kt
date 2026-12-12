package tachiyomi.domain.novel.model

/**
 * 阅读状态的**单调推进**规则（P1-2）。
 *
 * ## 为什么需要它
 *
 * 恢复阅读位置时，阅读器会根据"当前停在哪一章、章内进度多少"**推导**一个状态传下来
 * （见 `NovelReaderScreen.readerSave()`：末章且进度 ≥ 0.99 → COMPLETED，否则 READING）。
 * 旧实现把这个推导值**无条件写回** `novels.reading_status`，并在同一处把
 * `completed_at` 写成 `if (COMPLETED) now else null`。后果是数据被静默破坏：
 *
 *  - 一本已经读完的书，用户重新打开、往下翻几页再退出 → 推导出 READING → 状态回退，
 *    同时 `completed_at` 被清成 NULL，完成时间**永久丢失**（无法反推）；
 *  - 每保存一次阅读位置都会重新推导一次状态，状态机没有唯一事实来源。
 *
 * ## 现在的语义
 *
 * 只有**前进**会被采纳，回退只能由用户显式操作（[NovelRepository.setReadingStatus] /
 * 重置进度）完成：
 *
 * | 当前      | 请求     | 结果      | 说明                          |
 * |-----------|----------|-----------|-------------------------------|
 * | UNREAD    | READING  | READING   | 开始阅读（自动）              |
 * | UNREAD    | COMPLETED| COMPLETED | 一次性读完（自动）            |
 * | READING   | READING  | READING   | 无变化                        |
 * | READING   | COMPLETED| COMPLETED | 读到末尾（自动）              |
 * | COMPLETED | READING  | COMPLETED | **不回退**（旧数据丢失的根因）|
 * | COMPLETED | COMPLETED| COMPLETED | 无变化，不重写完成时间        |
 * | 任意      | UNREAD   | 请求值？  | 见下                          |
 *
 * `UNREAD` 只由显式重置维护（[NovelRepository.resetReadingProgress]），
 * 位置保存路径不会请求它；为了让规则自洽，这里把它当作显式请求原样采纳。
 *
 * 本类保持**纯函数**，不依赖 Android/SQL，可被 JVM 单测完整覆盖；
 * [NovelRepository] 的写库路径必须调用它，不允许在别处重新推导。
 */
object ReadingStatusTransition {

    /**
     * 返回把 [current] 按 [requested] 推进后应写入数据库的状态。
     *
     * [current] 为 null 表示书行不存在（调用方应先处理）；为 null 时原样返回 [requested]。
     */
    fun next(current: ReadingStatus?, requested: ReadingStatus): ReadingStatus {
        if (current == null) return requested
        return when {
            // 显式重置是唯一允许把状态改回 UNREAD 的入口。
            requested == ReadingStatus.UNREAD -> ReadingStatus.UNREAD
            // 完成态一经建立就不再被位置保存降级（P1-2 的核心不变量）。
            current == ReadingStatus.COMPLETED -> ReadingStatus.COMPLETED
            requested == ReadingStatus.COMPLETED -> ReadingStatus.COMPLETED
            current == ReadingStatus.UNREAD -> ReadingStatus.READING
            else -> ReadingStatus.READING
        }
    }

    /**
     * 本次写入是否**新进入**完成态（即需要写 `completed_at`，且只写一次）。
     *
     * 已完成的书写入 `completed_at` 会被忽略：完成时间代表"第一次读完的时间"，
     * 重复进入不应刷新它。
     */
    fun crossesIntoCompleted(current: ReadingStatus?, next: ReadingStatus): Boolean =
        next == ReadingStatus.COMPLETED && current != ReadingStatus.COMPLETED
}
