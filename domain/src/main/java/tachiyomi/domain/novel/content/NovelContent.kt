package tachiyomi.domain.novel.content

import java.nio.charset.Charset

/**
 * Parsed content of a novel source (currently TXT; EPUB in the future).
 *
 * [text] is the fully decoded text, [chapters] is the chapter table of contents with absolute
 * character offsets into [text], and [encoding] is the name of the charset that was used.
 */
data class ParsedNovel(
    val text: String,
    val chapters: List<ParsedChapter>,
    val encoding: String,
)

/**
 * A single chapter. [startOffset] is inclusive and [endOffset] is exclusive, both character
 * indices into [ParsedNovel.text].
 */
data class ParsedChapter(
    val title: String,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * Reusable content parser contract. TXT is implemented now; EPUB can implement the same
 * interface later without changing the reader/TOC layer.
 */
interface NovelContentParser {
    fun parse(bytes: ByteArray, encodingHint: Charset? = null): ParsedNovel
}
