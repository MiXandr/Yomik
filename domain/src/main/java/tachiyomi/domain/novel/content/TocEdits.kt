package tachiyomi.domain.novel.content

/**
 * 应用层的手动目录编辑 —— 作用于「识别出的目录」，**绝不修改原始 TXT/EPUB 文件**。
 *
 * 编辑按 [order]（识别 TOC 中的 0-based 位置）定位，支持：
 *  - 改名：[newTitle]
 *  - 删除：[deleted]
 *  - 调整顺序：[newOrder]（未指定的章节保持相对顺序）
 *  - 合并：[mergeIntoOrder]（把本章节并入指定章节；目标章节通过 [TocEditResult.merged] 标记，
 *    渲染层据此拼接多章内容）
 *  - 拆分标记：[splitAfter]（渲染层按内容字节在该章之后二次切割，本层只标记）
 *
 * 编辑的持久化（应用自己的 sidecar metadata）由上层负责，本类只做纯函数合并。
 */
data class ChapterEdit(
    val order: Int,
    val newTitle: String? = null,
    val deleted: Boolean = false,
    val newOrder: Int? = null,
    val mergeIntoOrder: Int? = null,
    val splitAfter: Boolean = false,
)

/** 目录合并结果：编辑后的章节列表 + 被合并的章节 + 拆分标记。 */
data class TocEditResult(
    val chapters: List<NovelChapterIndex>,
    /** 目标 order -> 被并入该章的源 order 列表（渲染层据此取源章节内容拼接到目标章）。 */
    val merged: Map<Int, List<Int>>,
    /** 被标记为「在此后拆分」的 order 列表（渲染层按内容字节二次分割）。 */
    val splitAfter: List<Int>,
)

object TocEdits {

    fun apply(chapters: List<NovelChapterIndex>, edits: List<ChapterEdit>): TocEditResult {
        if (edits.isEmpty()) return TocEditResult(chapters, emptyMap(), emptyList())
        val byOrder = edits.associateBy { it.order }
        val mergedTargets = edits
            .filter { it.mergeIntoOrder != null && it.mergeIntoOrder != it.order }
            .groupBy({ it.mergeIntoOrder!! }, { it.order })
        val splitAfter = edits.filter { it.splitAfter }.map { it.order }

        // 按原顺序应用改名/删除/合并；保留原 index 供重排查找（标题可能重复，不能反查）。
        val indexed = chapters.mapIndexedNotNull { index, ch ->
            val edit = byOrder[index]
            if (edit == null) {
                index to ch
            } else if (edit.deleted || (edit.mergeIntoOrder != null && edit.mergeIntoOrder != index)) {
                null // 删除或并入其他章节：从列表移除
            } else {
                index to ch.copy(title = edit.newTitle ?: ch.title)
            }
        }

        // 重排：指定了 newOrder 的章节移动到目标位置；未指定的保持相对顺序。
        val hasReorder = indexed.any { byOrder[it.first]?.newOrder != null }
        val chaptersOut = if (hasReorder) {
            indexed.sortedWith(compareBy { byOrder[it.first]?.newOrder ?: it.first })
                .map { it.second }
        } else {
            indexed.map { it.second }
        }

        return TocEditResult(chaptersOut, mergedTargets, splitAfter)
    }
}
