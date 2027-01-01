package tachiyomi.domain.novel.content

import tachiyomi.domain.novel.model.NovelFormat
import java.nio.charset.Charset

/**
 * Parses a TXT novel into decoded text + chapter table of contents.
 *
 * Pipeline: [TextEncodingDetector] -> [ChapterRecognizer] -> chapter boundaries. If no heading is
 * recognized, the whole text is treated as a single undivided chapter; content before the first
 * heading is kept as a `前言` preamble.
 */
object TxtNovelParser : NovelContentParser, NovelParser<SeekableByteSource> {

    /**
     * Bump when the recognition/decoding logic changes, so cached results are invalidated.
     *
     * v2: Big5 candidate scoring in charset detection.
     * v3: streaming byte offsets and heading rules aligned with ChapterRecognizer.
     */
    const val PARSE_VERSION = 3

    /**
     * Files at or above this size (in bytes) are indexed by byte offsets and decoded per chapter
     * instead of being fully decoded and held in memory. See [parseLarge].
     */
    const val LARGE_FILE_THRESHOLD_BYTES: Long = 4L * 1024 * 1024

    /**
     * F09 safety ceiling for materialising one logical chapter as a String. This protects the app
     * from OOM on a huge untitled TXT (whose logical chapter is the whole file), but it is not a
     * chunked reader: an oversized chapter is refused with a clear error instead of truncating text.
     */
    const val MAX_CHAPTER_TEXT_BYTES: Long = 16L * 1024 * 1024

    /** Throws when a chapter exceeds the safe materialisation ceiling. */
    fun requireMaterializableChapterSize(bytes: Long) {
        if (bytes > MAX_CHAPTER_TEXT_BYTES) {
            throw ChapterTooLargeException(bytes, MAX_CHAPTER_TEXT_BYTES)
        }
    }

    // --- NovelParser (unified interface) -----------------------------------

    override val format: NovelFormat = NovelFormat.TXT

    /** TXT carries no embedded metadata; the title is derived from the file name by the caller. */
    override fun parseMetadata(source: SeekableByteSource): NovelMetadata =
        NovelMetadata(null, null, null, null)

    /**
     * Builds the byte-offset table of contents by **streaming** the source.
     *
     * This used to read the whole file into a `ByteArray` and decode it into one `String`, which is
     * the OOM path the audit flagged for large TXT. [StreamingTxtIndexer] produces a byte-identical
     * table (locked by `StreamingTxtIndexerEquivalenceTest`) with constant memory.
     */
    override fun parseChapterIndex(source: SeekableByteSource): List<NovelChapterIndex> {
        val index = StreamingTxtIndexer.index(source)
        return index.chapters.mapIndexed { order, ch ->
            NovelChapterIndex(
                title = ch.title,
                order = order,
                startByte = ch.startByte.toLong(),
                endByte = ch.endByte.toLong(),
                encoding = index.charset.name(),
            )
        }
    }

    /** Decodes exactly the chapter's byte range on demand (never the whole file per chapter). */
    override fun readChapterContent(source: SeekableByteSource, chapter: NovelChapterIndex): List<NovelContent> {
        if (chapter.startByte < 0 || chapter.endByte <= chapter.startByte) return emptyList()
        val length = chapter.endByte - chapter.startByte
        if (length > Int.MAX_VALUE) return emptyList()
        requireMaterializableChapterSize(length)
        val bytes = source.readRange(chapter.startByte, length)
        val charset = chapter.encoding?.let { enc -> runCatching { Charset.forName(enc) }.getOrNull() }
            ?: TextEncodingDetector.detect(bytes)
        return listOf(NovelContent.Text(TextEncodingDetector.decode(bytes, charset)))
    }

    /** TXT has no embedded cover (directory novels may have a sidecar `cover.*` handled elsewhere). */
    override fun readCover(source: SeekableByteSource): NovelCover? = null

    override fun parse(bytes: ByteArray, encodingHint: Charset?): ParsedNovel {
        val charset = encodingHint ?: TextEncodingDetector.detect(bytes)
        val text = TextEncodingDetector.decode(bytes, charset)
        val headings = ChapterRecognizer.recognize(text)
        return ParsedNovel(text, buildChapters(text, headings), charset.name())
    }

    /**
     * Indexes a large TXT **by streaming [source]**, with constant memory.
     *
     * This is the entry point production code should use for large files: unlike [parseLarge] it
     * never holds the raw bytes or the decoded text. [expectedSize] is only used to pin
     * [LargeTxtIndex.totalBytes] when the source reports its size reliably (SAF documents may not).
     *
     * @param charset 用户手动指定的编码（P1-3）；`null` = 从文件头自动检测。
     *   **手动覆盖必须显式传入**，不能靠"检测得准"来猜：一本 Big5 书被检测成 GB18030 时
     *   章节边界也会跟着错，所以覆盖必须同时作用于"切章"与"解码"两条路径。
     */
    fun indexStreaming(
        source: SeekableByteSource,
        expectedSize: Long = source.size,
        charset: Charset? = null,
    ): LargeTxtIndex {
        val index = StreamingTxtIndexer.index(source, charset)
        // Some providers report -1 for a document's size; keep the caller's value when it is known
        // so resume-position arithmetic (which divides by totalBytes) stays correct.
        return if (expectedSize > 0 && index.totalBytes != expectedSize.toInt()) {
            index.copy(totalBytes = expectedSize.toInt())
        } else {
            index
        }
    }

    /**
     * Indexes an already-loaded byte array by byte offsets without retaining the decoded text.
     *
     * Kept for callers that genuinely hold the bytes (tests, and small-file paths). New code that
     * can stream should call [indexStreaming] instead: this variant is the OOM-prone shape because
     * the caller has already materialised the file.
     */
    fun parseLarge(bytes: ByteArray, encodingHint: Charset? = null): LargeTxtIndex {
        val charset = encodingHint ?: TextEncodingDetector.detect(bytes)
        val text = TextEncodingDetector.decode(bytes, charset)
        val headings = ChapterRecognizer.recognize(text)
        val chapters = buildByteChapters(text, headings, charset, bytes.size, bomLength(bytes))
        return LargeTxtIndex(chapters, charset, bytes.size)
    }

    private fun buildChapters(text: String, headings: List<ChapterHeading>): List<ParsedChapter> {
        if (headings.isEmpty()) {
            return listOf(ParsedChapter("正文", 0, text.length))
        }

        val chapters = mutableListOf<ParsedChapter>()
        val first = headings.first()
        if (first.start > 0) {
            val preamble = text.substring(0, first.start).trim()
            if (preamble.isNotEmpty()) {
                chapters += ParsedChapter("前言", 0, first.start)
            }
        }
        for (i in headings.indices) {
            val start = headings[i].start
            val end = if (i + 1 < headings.size) headings[i + 1].start else text.length
            chapters += ParsedChapter(headings[i].title, start, end)
        }
        return chapters
    }

    /**
     * Mirrors [buildChapters] but in byte space. Character heading offsets are mapped to byte
     * offsets by re-encoding the decoded text segment between consecutive headings with [charset];
     * because headings sit at line starts this yields exact byte offsets for well-formed input.
     * [bom] is the leading BOM length so offsets stay aligned with the raw file bytes.
     */
    private fun buildByteChapters(
        text: String,
        headings: List<ChapterHeading>,
        charset: Charset,
        totalBytes: Int,
        bom: Int,
    ): List<ByteChapter> {
        if (headings.isEmpty()) {
            return listOf(ByteChapter("正文", 0, totalBytes))
        }

        val headingBytes = IntArray(headings.size)
        var charCursor = 0
        var byteCursor = bom
        for (i in headings.indices) {
            byteCursor += text.substring(charCursor, headings[i].start).toByteArray(charset).size
            headingBytes[i] = byteCursor
            charCursor = headings[i].start
        }

        val chapters = mutableListOf<ByteChapter>()
        val first = headings.first()
        if (first.start > 0) {
            val preamble = text.substring(0, first.start).trim()
            if (preamble.isNotEmpty()) {
                chapters += ByteChapter("前言", 0, headingBytes[0])
            }
        }
        for (i in headings.indices) {
            val start = headingBytes[i]
            val end = if (i + 1 < headings.size) headingBytes[i + 1] else totalBytes
            chapters += ByteChapter(headings[i].title, start, end)
        }
        return chapters
    }

    private fun bomLength(bytes: ByteArray): Int = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> 3
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> 2
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> 2
        else -> 0
    }
}

class ChapterTooLargeException(
    val chapterBytes: Long,
    val limitBytes: Long,
) : Exception(
    "Chapter is $chapterBytes bytes, above the $limitBytes-byte safe display limit; no text was truncated",
)
