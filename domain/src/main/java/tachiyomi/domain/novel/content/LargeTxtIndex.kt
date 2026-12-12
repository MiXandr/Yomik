package tachiyomi.domain.novel.content

import java.nio.charset.Charset

/**
 * A single chapter of a large TXT, indexed by absolute byte offsets into the raw file.
 *
 * Both [startByte] and [endByte] fall on character boundaries: chapter headings are recognized at
 * the start of a line, immediately after a newline byte, which is never a continuation byte in any
 * supported encoding. A byte range can therefore be decoded independently without corrupting
 * multi-byte characters.
 */
data class ByteChapter(
    val title: String,
    val startByte: Int,
    val endByte: Int,
)

/**
 * Byte-offset table of contents for a large TXT.
 *
 * The fully decoded text is deliberately NOT kept here: the reader decodes each chapter on demand
 * from the byte ranges in [chapters], keeping steady-state memory bounded regardless of file size.
 * [charset] is the encoding detected from the whole file and must be reused when decoding ranges
 * (a partial range is too short for reliable standalone detection).
 */
data class LargeTxtIndex(
    val chapters: List<ByteChapter>,
    val charset: Charset,
    val totalBytes: Int,
)
