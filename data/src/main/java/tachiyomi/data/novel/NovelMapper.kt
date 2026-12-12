package tachiyomi.data.novel

import tachiyomi.domain.novel.model.MetadataStatus
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelChapter
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.model.ReadingStatus

object NovelMapper {

    fun mapNovel(
        id: Long,
        title: String,
        type: String,
        format: String,
        relative_path: String,
        chapter_count: Long,
        date_added: Long,
        author: String?,
        cover_path: String?,
        file_size: Long,
        date_modified: Long,
        last_read_at: Long?,
        current_chapter_path: String?,
        current_chapter_position: Double,
        reading_progress: Double,
        favorite: Boolean,
        reading_status: String,
        metadata_status: String,
        last_opened_at: Long?,
        completed_at: Long?,
        total_reading_time: Long,
        on_shelf: Boolean,
        hidden: Boolean,
    ): Novel = Novel(
        id = id,
        title = title,
        author = author,
        type = parseEnum(type, NovelType.SINGLE_FILE),
        format = parseEnum(format, NovelFormat.TXT),
        relativePath = relative_path,
        coverPath = cover_path,
        fileSize = file_size,
        chapterCount = chapter_count,
        dateAdded = date_added,
        dateModified = date_modified,
        lastReadAt = last_read_at,
        currentChapterPath = current_chapter_path,
        currentChapterPosition = current_chapter_position,
        readingProgress = reading_progress,
        favorite = favorite,
        readingStatus = parseEnum(reading_status, ReadingStatus.UNREAD),
        metadataStatus = parseEnum(metadata_status, MetadataStatus.PENDING),
        lastOpenedAt = last_opened_at,
        completedAt = completed_at,
        totalReadingTime = total_reading_time,
        onShelf = on_shelf,
        hidden = hidden,
    )

    fun mapChapter(
        id: Long,
        novel_id: Long,
        title: String,
        relative_path: String,
        sort_index: Long,
        size_bytes: Long,
        last_modified: Long,
        volume: String?,
        volume_index: Long?,
        read: Boolean,
        position: Double,
    ): NovelChapter = NovelChapter(
        id = id,
        novelId = novel_id,
        title = title,
        volume = volume,
        volumeIndex = volume_index,
        relativePath = relative_path,
        sortIndex = sort_index,
        sizeBytes = size_bytes,
        lastModified = last_modified,
        read = read,
        position = position,
    )

    private inline fun <reified T : Enum<T>> parseEnum(name: String, fallback: T): T {
        return enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }
}
