package tachiyomi.domain.novel.content

import java.io.Closeable
import java.nio.charset.Charset

/**
 * Builds a [LargeTxtIndex] by streaming the file in fixed-size blocks instead of decoding it whole.
 *
 * ## How byte offsets stay exact
 *
 * Offsets are absolute positions in the **raw file bytes** (byte 0 is the first byte of the file,
 * including any BOM). Instead of decoding characters and re-encoding them to estimate offsets —
 * which drifts permanently once malformed bytes are replaced with U+FFFD — this scanner locates
 * line boundaries directly in the raw byte stream and accumulates real byte positions:
 *
 * - UTF-8, GB18030 and Big5 never use `0x0A` inside a multi-byte sequence, so `\n` is located
 *   directly in the byte stream; malformed bytes decoded with replacement never shift offsets.
 * - UTF-16LE / UTF-16BE scan aligned 2-byte code units (aligned relative to the BOM end) for the
 *   `\n` code unit so a `0x0A` byte inside another character is never mistaken for a newline.
 * - Only the current physical line's raw bytes are buffered when a line spans blocks, in a
 *   reusable grow-only buffer; steady-state memory stays O(block + longest line), never O(n²).
 *
 * ## Heading and preamble parity
 *
 * Each physical line (bytes before `\n`, keeping a trailing `\r` just like `ChapterRecognizer`
 * slices up to `\n`) is decoded with the charset and matched via
 * [ChapterRecognizer.matchHeadingSlice], sharing the exact patterns and `isPlausibleHeading` rules
 * (2..80 chars, no sentence-final punctuation). Like `ChapterRecognizer`, `(?m)^\s*` anchors a
 * heading at the start of the immediately preceding run of regex-whitespace-only lines — lines
 * containing only spaces, tabs, form-feed, vertical tab or CR count as blank, not as text.
 *
 * Preamble (`前言`) is emitted only when non-`Char.isWhitespace` text precedes the first heading
 * (same as `trim().isNotEmpty()` in `TxtNovelParser`), with `startByte = 0` so chapter byte ranges
 * are contiguous from raw file byte 0 including the BOM (`TextEncodingDetector.decode` strips a
 * leading BOM when decoding each range).
 *
 * Charset detection inspects a bounded head sample (up to 64 KB) trimmed to a character boundary;
 * a manual [Charset] override bypasses detection. If [source] implements [Closeable] (e.g.
 * `UniFileByteSource`), [index] closes it in `finally` once indexing completes or throws; callers
 * pass a fresh source per indexing call, and non-`Closeable` sources are never closed.
 */
object StreamingTxtIndexer {

    const val DEFAULT_BLOCK_SIZE: Int = 64 * 1024
    private const val HEAD_DETECT_BYTES = 64 * 1024

    fun index(
        source: SeekableByteSource,
        charset: Charset? = null,
        blockSize: Int = DEFAULT_BLOCK_SIZE,
    ): LargeTxtIndex {
        require(blockSize > 0) { "blockSize must be positive: $blockSize" }
        try {
            val size = source.size
            require(size in 0L..Int.MAX_VALUE.toLong()) {
                "Cannot index TXT source of size $size bytes (supported range: 0..${Int.MAX_VALUE})"
            }
            val totalBytes = size.toInt()
            val head = source.readRange(0L, minOf(size, HEAD_DETECT_BYTES.toLong()))
            val bom = bomLength(head)
            val resolvedCharset = charset ?: detectCharset(head)
            if (totalBytes == 0) {
                return LargeTxtIndex(listOf(ByteChapter("正文", 0, 0)), resolvedCharset, 0)
            }
            val scanResult = Scanner(source, resolvedCharset, blockSize, size, bom).scan()
            return buildIndex(scanResult, resolvedCharset, totalBytes, bom)
        } finally {
            (source as? Closeable)?.close()
        }
    }

    private class ScanResult(
        val headings: List<ByteChapter>,
        val preambleNonBlank: Boolean,
    )

    private fun buildIndex(
        result: ScanResult,
        charset: Charset,
        totalBytes: Int,
        bom: Int,
    ): LargeTxtIndex {
        val sorted = result.headings.distinctBy { it.startByte }.sortedBy { it.startByte }
        if (sorted.isEmpty()) {
            return LargeTxtIndex(listOf(ByteChapter("正文", 0, totalBytes)), charset, totalBytes)
        }
        val chapters = ArrayList<ByteChapter>(sorted.size + 1)
        val first = sorted.first()
        if (first.startByte > bom && result.preambleNonBlank) {
            chapters += ByteChapter("前言", 0, first.startByte)
        }
        sorted.forEachIndexed { i, h ->
            val end = if (i + 1 < sorted.size) sorted[i + 1].startByte else totalBytes
            chapters += ByteChapter(h.title, h.startByte, end)
        }
        return LargeTxtIndex(chapters, charset, totalBytes)
    }

    private fun detectCharset(head: ByteArray): Charset {
        if (head.isEmpty()) return TextEncodingDetector.UTF8
        for (trim in 0..3) {
            val end = head.size - trim
            if (end <= 0) break
            val candidate = if (trim == 0) head else head.copyOfRange(0, end)
            val detected = TextEncodingDetector.detect(candidate)
            if (detected == TextEncodingDetector.UTF8) return detected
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
     * Streams raw bytes starting after the BOM and splits them into physical lines by `\n`.
     * Offsets advance strictly by raw byte positions, never by re-encoded character lengths.
     */
    private class Scanner(
        private val source: SeekableByteSource,
        private val charset: Charset,
        private val blockSize: Int,
        private val totalSize: Long,
        private val bom: Int,
    ) {
        private val headings = ArrayList<ByteChapter>()
        private var prefixHasNonWhitespace = false
        private var preambleNonBlank = false
        private var blankRunStartByte = -1L

        private var lineBuf = ByteArray(4096)
        private var lineLen = 0
        private var lineByteStart = bom.toLong()

        private val isUtf16Le = charset.name().equals("UTF-16LE", ignoreCase = true)
        private val isUtf16Be = charset.name().equals("UTF-16BE", ignoreCase = true)
        private val charWidth = if (isUtf16Le || isUtf16Be) 2 else 1
        private val lfByte = 0x0A.toByte()

        fun scan(): ScanResult {
            var readOffset = bom.toLong()
            while (readOffset < totalSize) {
                val want = minOf(blockSize.toLong(), totalSize - readOffset).toInt()
                val block = source.readRange(readOffset, want.toLong())
                if (block.isEmpty()) {
                    // Zero-progress / empty block: treat as EOF immediately so we can never spin.
                    break
                }
                val blockStartOffset = readOffset
                readOffset += block.size.toLong()
                processBlock(block, blockStartOffset)
            }
            if (lineLen > 0) {
                val text = String(lineBuf, 0, lineLen, charset)
                lineLen = 0
                processLine(text, lineByteStart)
            }
            return ScanResult(headings.toList(), preambleNonBlank)
        }

        private fun processBlock(block: ByteArray, blockStartOffset: Long) {
            val blockLen = block.size
            var from = 0
            var search = 0

            // A UTF-16 code unit may straddle the block boundary: its first byte is the trailing
            // byte of lineBuf (making lineLen odd) and its second byte is block[0]. Handle that
            // pair first so a straddling newline closes the current line instead of corrupting
            // the next line's alignment.
            if (charWidth == 2 && (lineLen and 1) == 1 && blockLen >= 1) {
                val firstByte = lineBuf[lineLen - 1]
                val secondByte = block[0]
                val isCarryLf = if (isUtf16Le) {
                    firstByte == lfByte && secondByte == 0.toByte()
                } else {
                    firstByte == 0.toByte() && secondByte == lfByte
                }
                lineLen -= 1
                if (isCarryLf) {
                    val text = String(lineBuf, 0, lineLen, charset)
                    lineLen = 0
                    processLine(text, lineByteStart)
                } else {
                    ensureLineCapacity(lineLen + 2)
                    lineBuf[lineLen] = firstByte
                    lineBuf[lineLen + 1] = secondByte
                    lineLen += 2
                }
                from = 1
                search = 1
            }

            while (true) {
                var j = search
                var nlWidth = 0
                val limit = blockLen - charWidth + 1
                while (j < limit) {
                    if (charWidth == 1) {
                        if (block[j] == lfByte) {
                            nlWidth = 1
                            break
                        }
                        j++
                    } else {
                        val b0 = block[j]
                        val b1 = block[j + 1]
                        val isLf = if (isUtf16Le) {
                            b0 == lfByte && b1 == 0.toByte()
                        } else {
                            b0 == 0.toByte() && b1 == lfByte
                        }
                        if (isLf) {
                            nlWidth = 2
                            break
                        }
                        j += 2
                    }
                }

                if (nlWidth == 0) {
                    appendLineBytes(block, from, blockLen - from, blockStartOffset + from)
                    return
                }

                val text: String
                val startByteOfLine: Long
                if (lineLen > 0) {
                    startByteOfLine = lineByteStart
                    appendLineBytes(block, from, j - from, blockStartOffset + from)
                    text = String(lineBuf, 0, lineLen, charset)
                    lineLen = 0
                } else {
                    startByteOfLine = blockStartOffset + from
                    text = String(block, from, j - from, charset)
                }
                processLine(text, startByteOfLine)
                from = j + nlWidth
                search = from
            }
        }

        private fun ensureLineCapacity(needed: Int) {
            if (needed > lineBuf.size) {
                val grown = maxOf(lineBuf.size.toLong() * 2L, needed.toLong())
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                lineBuf = lineBuf.copyOf(grown)
            }
        }

        private fun appendLineBytes(bytes: ByteArray, offset: Int, count: Int, absoluteStart: Long) {
            if (count <= 0) return
            if (lineLen == 0) lineByteStart = absoluteStart
            val needed = lineLen + count
            if (needed > lineBuf.size) {
                val grown = maxOf(lineBuf.size.toLong() * 2L, needed.toLong())
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                lineBuf = lineBuf.copyOf(grown)
            }
            bytes.copyInto(lineBuf, lineLen, offset, offset + count)
            lineLen = needed
        }

        private fun processLine(text: String, lineStartByte: Long) {
            var regexBlank = true
            for (c in text) {
                if (!ChapterRecognizer.isRegexWhitespace(c)) {
                    regexBlank = false
                    break
                }
            }
            if (regexBlank) {
                if (blankRunStartByte < 0L) blankRunStartByte = lineStartByte
                return
            }
            val anchorByte = if (blankRunStartByte >= 0L) blankRunStartByte else lineStartByte
            val match = ChapterRecognizer.matchHeadingSlice(text)
            if (match != null) {
                if (headings.isEmpty()) preambleNonBlank = prefixHasNonWhitespace
                headings += ByteChapter(match.title, anchorByte.toInt(), 0)
            }
            blankRunStartByte = -1L
            if (!prefixHasNonWhitespace && text.any { !it.isWhitespace() }) {
                prefixHasNonWhitespace = true
            }
        }
    }
}
