package eu.kanade.presentation.manga

enum class EditCoverAction {
    EDIT,
    DELETE,
}

enum class MangaScreenItem {
    TOOLBAR,
    INFO_BOX,
    ACTION_ROW,
    CHAPTER_HEADER,
    CHAPTER,
}

/** 章节选择页的显示模式（本地漫画）：文字列表 / 图片网格。仅展示形式差异，数据同源。 */
enum class ChapterViewMode {
    LIST,
    GRID,
}
