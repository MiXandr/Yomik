package eu.kanade.tachiyomi.ui.novels.reader

import com.hippo.unifile.UniFile
import tachiyomi.domain.novel.content.SeekableByteSource
import java.io.Closeable
import java.io.InputStream

/**
 * [SeekableByteSource] over a [UniFile] (local path or an SAF document).
 *
 * Reads are satisfied by opening the document once and seeking with [InputStream.skip] the
 * first time, then sequentially advancing for subsequent ranges. That keeps the read pattern of the
 * streaming indexer and of per-chapter decoding at "open once, move forward", instead of re-opening
 * the document for every chapter (which on SAF is comparatively expensive).
 *
 * Only the requested range is ever allocated, so indexing a 96 MB TXT holds one block at a time.
 * [size] is cached once at construction to avoid a SAF stat on every access. Implements [Closeable]
 * so callers can use `UniFileByteSource(file).use { ... }`; `StreamingTxtIndexer.index` also closes
 * it automatically. `close()` is idempotent.
 */
class UniFileByteSource(
    private val file: UniFile,
    private val blockHint: Int = 64 * 1024,
) : SeekableByteSource, Closeable {

    private val cachedSize: Long = try {
        file.length()
    } catch (_: Exception) {
        0L
    }

    private var stream: InputStream? = null
    private var streamPosition: Long = -1

    override val size: Long get() = cachedSize

    @Synchronized
    override fun readRange(start: Long, length: Long): ByteArray {
        if (length <= 0) return ByteArray(0)
        val total = size
        if (start < 0 || (total > 0 && start >= total)) return ByteArray(0)
        val boundedLength = minOf(length, Int.MAX_VALUE.toLong())
        val wanted = (if (total > 0) minOf(boundedLength, total - start) else boundedLength).toInt()
        if (wanted <= 0) return ByteArray(0)

        val input = ensurePositioned(start) ?: return ByteArray(0)
        val buffer = ByteArray(wanted)
        var read = 0
        while (read < wanted) {
            val n = try {
                input.read(buffer, read, wanted - read)
            } catch (_: Exception) {
                -1
            }
            if (n <= 0) break
            read += n
        }
        streamPosition = start + read
        return if (read == wanted) buffer else buffer.copyOf(read)
    }

    /**
     * Returns a stream positioned at [start], opening it if needed and seeking forward when the
     * requested range is ahead of the current position. Random backwards access reopens the
     * document, which is the only option SAF offers for a stream.
     */
    private fun ensurePositioned(start: Long): InputStream? {
        val existing = stream
        if (existing != null && streamPosition <= start) {
            if (skipFully(existing, start - streamPosition)) {
                streamPosition = start
                return existing
            }
            closeQuietly()
        } else if (stream != null) {
            closeQuietly()
        }
        val opened = try {
            file.openInputStream()
        } catch (_: Exception) {
            null
        } ?: return null
        stream = opened
        streamPosition = 0
        return if (start == 0L || skipFully(opened, start)) {
            streamPosition = start
            opened
        } else {
            closeQuietly()
            null
        }
    }

    private fun skipFully(input: InputStream, count: Long): Boolean {
        var remaining = count
        while (remaining > 0) {
            val skipped = try {
                input.skip(remaining)
            } catch (_: Exception) {
                return false
            }
            if (skipped <= 0L) {
                // skip() may legally return 0 even though data remains; fall back to reading.
                if (try {
                        input.read()
                    } catch (_: Exception) {
                        -1
                    } < 0
                ) {
                    return false
                }
                remaining--
            } else {
                remaining -= skipped
            }
        }
        return true
    }

    @Synchronized
    override fun close() {
        closeQuietly()
    }

    private fun closeQuietly() {
        try {
            stream?.close()
        } catch (_: Exception) {
            // Nothing useful to do: the stream is being discarded.
        }
        stream = null
        streamPosition = -1
    }
}
