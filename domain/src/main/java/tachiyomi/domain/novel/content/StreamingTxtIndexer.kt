package tachiyomi.domain.novel.content

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/**
 * Builds a [LargeTxtIndex] by streaming the file in fixed-size blocks instead of decoding it whole.
 *
 * ## Why this exists
 *
 * `parseLarge(ByteArray)` used to decode the entire file into one `String`, run the recognizer over
 * it, and then re-encode every inter-heading segment back to bytes to recover byte offsets. For a
 * 96 MB TXT that peaked at several hundred MB (raw bytes + full UTF-16 text + per-chapter
 * re-encoding): an OOM in the indexing stage, before the reader could even show the TOC.
 *
 * ## How offsets stay exact
 *
 * The whole-file implementation gives chapter N the byte offset `encode(text[0 .. start)).size`
 * where `start` is `ChapterHeading.start`. Re-deriving that from the start of the file would need
 * the whole prefix, so this indexer keeps a **running byte counter**: decoded characters are
 * appended to a small pending buffer and their encoded length is added to the counter exactly once.
 * The counter therefore always equals `encode(text[0 .. n)).size` for the character the scanner is
 * at — the same quantity the old implementation computed in bulk — while encoding work stays
 * bounded by one block of text.
 *
 * `ChapterHeading.start` also carries the `(?m)^\s*` nuance of [ChapterRecognizer]: because `\s`
 * includes `\n`, a heading match begins at the start of the **blank-line run preceding it**, not on
 * the heading's own line. [Scanner.blankRunStart] reproduces that so the resulting byte offsets are
 * identical to the reference.
 *
 * Multi-byte characters split across a block boundary are carried in byte form and decoded on the
 * next round, so each character is counted exactly once.
 *
 * ## Memory
 *
 * Block buffer (64 KB) + carry (a few bytes) + one decoded block + the pending line + the TOC.
 * Independent of file size.
 */
object StreamingTxtIndexer {

    /** Default read granularity. */
    const val DEFAULT_BLOCK_SIZE: Int = 64 * 1024

    /** Bytes inspected for charset detection when the caller does not supply the charset. */
    private const val HEAD_DETECT_BYTES = 64 * 1024

    private val SECTION_PREFIXES: List<String> = listOf(
        "序章", "楔子", "前言", "引子", "尾声", "后记", "番外", "终章", "大结局",
    )

    /**
     * Indexes [source] without ever holding the whole file.
     *
     * @param charset encoding to decode with; detected from the file head when `null`.
     * @param blockSize read granularity (tests lower it to force many block boundaries).
     */
    fun index(
        source: SeekableByteSource,
        charset: Charset? = null,
        blockSize: Int = DEFAULT_BLOCK_SIZE,
    ): LargeTxtIndex {
        val size = source.size
        require(size <= Int.MAX_VALUE) { "TXT too large to index: $size bytes" }
        val totalBytes = size.toInt()
        if (totalBytes == 0) {
            return LargeTxtIndex(
                listOf(ByteChapter("正文", 0, 0)),
                charset ?: TextEncodingDetector.UTF8,
                0,
            )
        }
        val resolvedCharset = charset ?: detectCharset(source, size)
        val bom = bomLength(source.readRange(0, minOf(size, 4L)))
        val headings = Scanner(source, resolvedCharset, blockSize, totalBytes, bom).scan()
        // `totalBytes` is the raw file size (the reference reports it unchanged, BOM included); the
        // scanner's own offsets are BOM-relative, exactly like `TextEncodingDetector.decode`, which
        // strips the BOM before decoding.
        return buildIndex(headings, resolvedCharset, totalBytes, bom)
    }

    private fun buildIndex(
        headings: List<ChapterHeading>,
        charset: Charset,
        totalBytes: Int,
        bom: Int,
    ): LargeTxtIndex {
        val sorted = headings.distinctBy { it.start }.sortedBy { it.start }
        if (sorted.isEmpty()) {
            return LargeTxtIndex(listOf(ByteChapter("正文", 0, totalBytes)), charset, totalBytes)
        }
        val chapters = ArrayList<ByteChapter>(sorted.size + 1)
        val first = sorted.first()
        if (first.start > bom) {
            chapters += ByteChapter("前言", bom, first.start)
        }
        sorted.forEachIndexed { i, h ->
            val end = if (i + 1 < sorted.size) sorted[i + 1].start else totalBytes
            chapters += ByteChapter(h.title, h.start, end)
        }
        return LargeTxtIndex(chapters, charset, totalBytes)
    }

    /**
     * Detects the charset from a bounded head of the source.
     *
     * A plain `detect(head)` is unreliable for streaming: a multi-byte character straddling the end
     * of the sampled head makes strict UTF-8 validation fail, and the detector then falls back to
     * GB18030 — which turns the whole book into mojibake. [TextEncodingDetector] validates the
     * *whole* array it is given, so the sample is trimmed back to a character boundary before
     * detection, and a larger sample is used than the 4 KB the detector itself samples for its
     * UTF-16 heuristics.
     */
    private fun detectCharset(source: SeekableByteSource, size: Long): Charset {
        val head = source.readRange(0, minOf(size, HEAD_DETECT_BYTES.toLong()))
        if (head.isEmpty()) return TextEncodingDetector.UTF8
        // Trim a trailing partial UTF-8 sequence (up to 3 continuation bytes) so a cut character does
        // not make valid UTF-8 look invalid. Only applied when the tail really looks truncated.
        for (trim in 0..3) {
            val end = head.size - trim
            if (end <= 0) break
            val candidate = if (trim == 0) head else head.copyOfRange(0, end)
            val detected = TextEncodingDetector.detect(candidate)
            // Accept UTF-8 as soon as any trimmed variant validates, because that is the only
            // detection that can be broken by truncation.
            if (detected == TextEncodingDetector.UTF8) return detected
            // P1-3：**Big5 同样可能被截断破坏**。Big5 的严格解码要求尾字节落在 0x40–0x7E/0xA1–0xFE，
            // 头样本若正好在双字节字符中间被切断，最后一个字节就不是合法尾字节 —— 于是 Big5 候选
            // 被"截断"这个假象淘汰，回退到 GB18030，整本繁体书变成乱码（实测：19KB 的 Big5 书在
            // 64KB 头部检测里被判成 GB18030，于是只切出 1 章）。
            // 因此 Big5 与 UTF-8 一样要尝试裁剪后的样本，尽早采用。
            if (detected == TextEncodingDetector.BIG5) return detected
            if (trim == 3) return detected
        }
        return TextEncodingDetector.detect(head)
    }

    private fun bomLength(bytes: ByteArray): Int = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> 3
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> 2
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> 2
        else -> 0
    }

    /**
     * Streams the file, maintaining `settledBytes` + `pending` = encoded length of everything
     * consumed so far.
     */
    private class Scanner(
        private val source: SeekableByteSource,
        private val charset: Charset,
        private val blockSize: Int,
        private val totalBytes: Int,
        private val bom: Int,
    ) {
        private val headings = ArrayList<ChapterHeading>()

        /** The line currently being accumulated (may span blocks). */
        private val line = StringBuilder(1024)

        /**
         * Absolute byte offset of the first character of [line].
         *
         * Starts at the BOM length: the reference maps a heading's character offset to
         * `bomLength + encode(text[0 .. start)).size`, so the BOM bytes are part of the numbering
         * even though the BOM itself is not decoded into a character.
         */
        private var lineByteStart = bom

        /** Encoded length of all settled characters, offset by the BOM (see [lineByteStart]). */
        private var settledBytes = bom

        /** Characters consumed but not yet added to [settledBytes]. */
        private val pending = StringBuilder(256)

        /**
         * Byte offset where the current run of blank lines started, or -1 when the previous
         * completed line was not blank. This reproduces `(?m)^\s*` consuming preceding newlines.
         */
        private var blankRunStart = -1

        /** Set after a `\r` so the `\n` of a `\r\n` pair does not create a phantom blank line. */
        private var pendingCr = false

        fun scan(): List<ChapterHeading> {
            val decoder: CharsetDecoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)

            var carry = ByteArray(0)
            var readFrom = 0
            var bomRemaining = bom

            while (true) {
                // `readFrom` is the next *unread* byte offset. The final round has nothing left to
                // read, so `last` must be evaluated before reading, not after advancing `readFrom`.
                val remainingToRead = totalBytes - readFrom
                val last = remainingToRead <= 0
                if (!last) {
                    val len = minOf(blockSize, remainingToRead)
                    val block = source.readRange(readFrom.toLong(), len.toLong())
                    carry = if (carry.isEmpty()) {
                        block
                    } else {
                        ByteArray(carry.size + block.size).also { merged ->
                            carry.copyInto(merged)
                            block.copyInto(merged, carry.size)
                        }
                    }
                    readFrom += block.size
                    // A short read (provider returned less than asked) must not end the loop early:
                    // keep reading until the source is exhausted or it stops producing bytes.
                    if (block.isEmpty() && carry.isEmpty()) break
                } else if (carry.isEmpty()) {
                    break
                }

                // Skip a leading BOM so the decoded character stream matches
                // `TextEncodingDetector.decode`, which strips it before decoding.
                if (bomRemaining > 0 && carry.isNotEmpty()) {
                    val skip = minOf(bomRemaining, carry.size)
                    carry = carry.copyOfRange(skip, carry.size)
                    bomRemaining -= skip
                }

                val input = ByteBuffer.wrap(carry)
                val chars = CharBuffer.allocate(carry.size + 1)
                val result = decoder.decode(input, chars, last)
                chars.flip()

                while (chars.hasRemaining()) {
                    val c = chars.get()
                    when {
                        c == '\r' -> {
                            endLine()
                            pendingCr = true
                        }
                        c == '\n' -> {
                            if (pendingCr) {
                                // Second half of "\r\n": the line already ended; only advance
                                // past the newline byte without producing a blank line.
                                settlePending()
                                settledBytes += encodedLength("\n")
                                lineByteStart = settledBytes
                                pendingCr = false
                            } else {
                                endLine()
                            }
                        }
                        else -> {
                            if (pendingCr) {
                                // Lone '\r' followed by ordinary text: the line already ended.
                                lineByteStart = settledBytes
                                pendingCr = false
                            }
                            if (line.isEmpty()) {
                                lineByteStart = settledBytes + encodedLength(pending)
                            }
                            line.append(c)
                            pending.append(c)
                        }
                    }
                }

                carry = carry.copyOfRange(input.position(), carry.size)

                if (last) break
                if (result.isError) {
                    // REPLACE policy should prevent this; drop one byte so progress is guaranteed.
                    if (carry.isNotEmpty()) carry = carry.copyOfRange(1, carry.size)
                }
            }

            settlePending()
            if (line.isNotEmpty()) finalizeLine()
            return headings
        }

        /** Ends the current line at a line terminator and accounts for the terminator's bytes. */
        private fun endLine() {
            finalizeLine()
            // The terminator belongs to the line that just ended, so it is counted after the line
            // is recorded; the next line starts at the resulting position.
            settlePending()
            settledBytes += encodedLength("\n")
            lineByteStart = settledBytes
            pendingCr = false
        }

        private fun finalizeLine() {
            if (line.isEmpty()) {
                // Whitespace-only or empty line: remember where the blank run began.
                if (blankRunStart < 0) blankRunStart = lineByteStart
                return
            }
            val anchor = if (blankRunStart >= 0) blankRunStart else lineByteStart
            recognizeHeading(line)?.let { headings += ChapterHeading(it, anchor) }
            blankRunStart = -1
            line.setLength(0)
        }

        private fun settlePending() {
            if (pending.isNotEmpty()) {
                settledBytes += encodedLength(pending)
                pending.setLength(0)
            }
        }

        private fun encodedLength(text: CharSequence): Int =
            if (text.isEmpty()) 0 else text.toString().toByteArray(charset).size

        /** Mirrors `ChapterRecognizer.recognizeLineAnchored`'s candidate + match steps. */
        private fun recognizeHeading(line: StringBuilder): String? {
            var i = 0
            while (i < line.length && isRegexWhitespace(line[i])) i++
            if (i >= line.length) return null
            val patternIndex = candidatePatternIndex(line, i)
            if (patternIndex < 0) return null
            val slice = line.substring(i)
            val matcher = ChapterRecognizer.DEFAULT_PATTERNS[patternIndex].toPattern().matcher(slice)
            if (!matcher.find()) return null
            return matcher.group().trim().takeIf { it.length >= 2 }
        }

        private fun isRegexWhitespace(c: Char): Boolean =
            c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

        private fun candidatePatternIndex(line: StringBuilder, at: Int): Int {
            when (line[at]) {
                '第' -> return 0
                'c', 'C' -> return if (startsWithIgnoreCase(line, at, "chapter")) 1 else -1
            }
            for (prefix in SECTION_PREFIXES) {
                if (startsWith(line, at, prefix)) return 2
            }
            return -1
        }

        private fun startsWith(line: StringBuilder, at: Int, literal: String): Boolean {
            if (at + literal.length > line.length) return false
            for (i in literal.indices) {
                if (line[at + i] != literal[i]) return false
            }
            return true
        }

        private fun startsWithIgnoreCase(line: StringBuilder, at: Int, literal: String): Boolean {
            if (at + literal.length > line.length) return false
            for (i in literal.indices) {
                val c = line[at + i]
                val expected = literal[i]
                if (c != expected && c.lowercaseChar() != expected) return false
            }
            return true
        }
    }
}
