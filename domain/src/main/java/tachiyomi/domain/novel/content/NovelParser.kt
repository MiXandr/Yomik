package tachiyomi.domain.novel.content

import tachiyomi.domain.novel.model.NovelFormat

/**
 * A seekable read-only byte source. This is the base for the "large file" guarantee: a
 * multi-megabyte TXT is indexed by byte offsets and each chapter is decoded on demand via
 * [readRange] instead of holding the whole file in memory.
 */
interface SeekableByteSource {
    val size: Long
    fun readRange(start: Long, length: Long): ByteArray
}

/** Parsed book metadata. Formats without embedded metadata (e.g. TXT) return `null` fields. */
data class NovelMetadata(
    val title: String?,
    val author: String?,
    val language: String?,
    val publisher: String?,
)

/**
 * One entry of the table of contents.
 *
 * How the chapter's content is located depends on the format:
 *  - TXT:  [startByte]/[endByte] absolute byte offsets into the raw file (decoded with [encoding])
 *  - EPUB: [contentRef] = zip entry path (href)
 *  - future formats: their own locating fields via format-specific parsers
 */
data class NovelChapterIndex(
    val title: String,
    val order: Int,
    val contentRef: String? = null,
    val startByte: Long = -1L,
    val endByte: Long = -1L,
    val encoding: String? = null,
)

/** A rendered piece of chapter content: a text block or an inline image. */
sealed interface NovelContent {
    data class Text(val text: String) : NovelContent
    data class Image(val bytes: ByteArray, val mimeType: String?) : NovelContent
}

/** Cover bytes extracted from the source file, or `null` when the format has no embedded cover. */
data class NovelCover(val bytes: ByteArray, val mimeType: String?)

/**
 * Unified novel parser contract. `T` is the source shape chosen by each format:
 *  - TXT:  [SeekableByteSource] — byte-range reads, so large files are never fully resident
 *  - EPUB: the app-side source (UniFile) — zip entries are accessed through the parser
 *  - PDF/MOBI/AZW3/UMD: their own sources, added by future implementations
 *
 * The contract deliberately separates discoverable capabilities (metadata, TOC, cover) from the
 * on-demand chapter-content read, so a parser never has to decode more than what a screen needs.
 */
interface NovelParser<T> {
    val format: NovelFormat
    fun parseMetadata(source: T): NovelMetadata
    fun parseChapterIndex(source: T): List<NovelChapterIndex>
    fun readChapterContent(source: T, chapter: NovelChapterIndex): List<NovelContent>
    fun readCover(source: T): NovelCover?
}
