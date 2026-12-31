package tachiyomi.domain.chapter.service

/**
 * 统一的章节统计模型：小说与漫画共用同一份计算口径（章节总数 / 已读章节数 / 缺章数）。
 *
 * 章节编号的**来源**因内容类型不同而不同：
 *  - 漫画：`Chapter.chapterNumber`（来源提供，`-1` 表示未知/特别篇）；
 *  - 小说：从章节标题解析（见 `NovelChapterNumbers`，适配「第X章」「Chapter N」「Part N」等）。
 * 两者最终都换算成 `Double` 列表，再共用 [missingChaptersCount] 的缺章算法
 * （未知编号忽略、小数为 0.x 的章节按整数部分归类、重复编号去重）。
 */
data class ChapterStats(
    val totalChapters: Int,
    val readChapters: Int,
    val missingChapters: Int,
) {
    /** 已读章节占总章节的比例（0..1）；没有章节时为 0。 */
    val progress: Float
        get() = if (totalChapters <= 0) {
            0f
        } else {
            readChapters.coerceIn(0, totalChapters).toFloat() / totalChapters.toFloat()
        }
}

/**
 * 由**当前显示的章节列表**计算统计：
 * @param numbers 每章的章节编号（未知用负数），用于缺章检测。
 * @param readFlags 每章是否已读（与 [numbers] 一一对应）。
 */
fun chapterStatsOf(numbers: List<Double>, readFlags: List<Boolean>): ChapterStats {
    return ChapterStats(
        totalChapters = readFlags.size,
        readChapters = readFlags.count { it },
        missingChapters = numbers.missingChaptersCount(),
    )
}
