package mihon.core.archive

import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

/** 从归档文件的指定绝对偏移读取字节的接口（Android 端由 `Os.pread` 实现，纯 JVM 单测可直接实现）。 */
fun interface ZipBlockReader {
    /** 返回实际读到的字节数，EOF 返回负数；允许短读，由上层循环补足。 */
    fun read(position: Long, dest: ByteArray, offset: Int, count: Int): Int
}

/** 文件版本指纹：同一 inode 被外部替换/写入后 size 或 mtime 变化即产生新指纹，缓存不会读到旧内容。 */
data class ZipFileStamp(
    val dev: Long,
    val ino: Long,
    val size: Long,
    val mtimeSec: Long,
    val mtimeNsec: Long,
)

/**
 * ZIP 中央目录索引。
 *
 * 只解析文件尾部的 EOCD（含 ZIP64 回退）和连续存放的中央目录记录，不解压任何图片内容，
 * 一次解析后在 [ArchiveReader] 之间通过 [ZipDirectoryCache] 复用。读取任意条目时直接按
 * local header offset 计算数据起点并通过 [ZipBlockReader] 定位读取，复杂度 O(1)，
 * 不再像顺序 libarchive 那样每次从第 0 个条目扫到目标条目。
 *
 * 非 ZIP、多卷 ZIP、损坏或不满足边界校验的 ZIP 一律返回 null，由调用方回退 libarchive。
 */
class ZipDirectory private constructor(
    val fileSize: Long,
    val entries: List<Entry>,
    val publicEntries: List<ArchiveEntry>,
    private val byName: Map<String, Entry>,
    val fileStamp: ZipFileStamp?,
) {
    class Entry internal constructor(
        val name: String,
        val isFile: Boolean,
        val flags: Int,
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
        val crc32: Long,
    ) {
        @Volatile
        internal var cachedDataOffset: Long = -1L
    }

    fun findEntry(name: String): Entry? = byName[name]

    /** 仅支持常见且可精确直读的存储/Deflate 条目；加密、其它压缩算法或超大条目回退 libarchive。 */
    fun canReadDirectly(entry: Entry): Boolean {
        if ((entry.flags and ENCRYPTED_FLAGS_MASK) != 0) return false
        if (entry.method != METHOD_STORED && entry.method != METHOD_DEFLATED) return false
        if (entry.compressedSize < 0 || entry.compressedSize > MAX_DIRECT_ENTRY_BYTES) return false
        if (entry.uncompressedSize <= 0L || entry.uncompressedSize > MAX_DIRECT_ENTRY_BYTES) return false
        return true
    }

    /**
     * 打开一个**按需流式解压**的条目输入流：每次 `read` 才读取一段压缩数据并 Inflate，
     * 支持部分读取后立即 `close`（立即释放原生 Inflater 并触发 [onClose] 释放底层句柄计数），
     * 用于阅读器快速滚动时取消已经滚出屏幕的旧页请求。只有完整读完且尺寸/CRC 全部匹配
     * 才通过 [onCompleteBytes] 交付可缓存的完整字节；提前关闭绝不写缓存。
     */
    @Throws(IOException::class)
    fun openDirectStream(
        entry: Entry,
        reader: ZipBlockReader,
        onClose: () -> Unit,
        onCompleteBytes: (ByteArray) -> Unit,
    ): InputStream {
        if (!canReadDirectly(entry)) throw IOException("Entry requires streaming reader: ${entry.method}")
        val dataOffset = resolveDataOffset(entry, reader)
        return DirectZipEntryInputStream(entry, dataOffset, reader, onClose, onCompleteBytes)
    }

    /**
     * 读取并解压条目字节。若本地头/解压结果/CRC 与中央目录不一致则抛 [IOException]，
     * 调用方据此回退到 libarchive 顺序读取路径。
     */
    @Throws(IOException::class)
    fun readEntryBytes(entry: Entry, reader: ZipBlockReader): ByteArray {
        if (!canReadDirectly(entry)) throw IOException("Entry requires streaming reader: ${entry.method}")

        val dataOffset = resolveDataOffset(entry, reader)
        val compressed = ByteArray(entry.compressedSize.toInt())
        if (!readFully(reader, dataOffset, compressed, 0, compressed.size)) {
            throw IOException("Unexpected EOF reading compressed zip entry")
        }

        if (entry.method == METHOD_STORED) {
            if (compressed.size.toLong() != entry.uncompressedSize) {
                throw IOException("Stored entry size mismatch")
            }
            verifyCrc(entry, compressed)
            return compressed
        }

        val out = ByteArray(entry.uncompressedSize.toInt())
        val crc = CRC32()
        val inflater = Inflater(true)
        try {
            inflater.setInput(compressed)
            var written = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(out, written, out.size - written)
                when {
                    n > 0 -> {
                        crc.update(out, written, n)
                        written += n
                    }
                    inflater.needsDictionary() -> throw IOException("Deflate dictionary required")
                    inflater.needsInput() -> break
                    else -> throw IOException("Inflater made no progress")
                }
            }
            if (!inflater.finished()) throw IOException("Incomplete deflate stream")
            if (written.toLong() != entry.uncompressedSize) {
                throw IOException("Inflated size mismatch: $written != ${entry.uncompressedSize}")
            }
        } catch (e: java.util.zip.DataFormatException) {
            throw IOException("Deflate data format error", e)
        } finally {
            inflater.end()
        }
        if (crc.value != entry.crc32) throw IOException("Zip entry CRC mismatch")
        return out
    }

    private fun verifyCrc(entry: Entry, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes, 0, bytes.size) }.value
        if (crc != entry.crc32) throw IOException("Zip entry CRC mismatch")
    }

    private fun resolveDataOffset(entry: Entry, reader: ZipBlockReader): Long {
        entry.cachedDataOffset.takeIf { it >= 0L }?.let { return it }
        val localHeader = ByteArray(30)
        if (!readFully(reader, entry.localHeaderOffset, localHeader, 0, localHeader.size)) {
            throw IOException("Cannot read zip local header")
        }
        if (u32(localHeader, 0) != LOCAL_FILE_HEADER_SIG) throw IOException("Bad local header signature")
        val nameLen = u16(localHeader, 26)
        val extraLen = u16(localHeader, 28)
        val dataOffset = entry.localHeaderOffset + 30L + nameLen.toLong() + extraLen.toLong()
        if (dataOffset < 0 || dataOffset + entry.compressedSize > fileSize) {
            throw IOException("Zip entry data out of bounds")
        }
        entry.cachedDataOffset = dataOffset
        return dataOffset
    }

    companion object {
        private const val LOCAL_FILE_HEADER_SIG = 0x04034b50L
        private const val CENTRAL_FILE_HEADER_SIG = 0x02014b50L
        private const val EOCD_SIG = 0x06054b50L
        private const val ZIP64_EOCD_SIG = 0x06064b50L
        private const val ZIP64_LOCATOR_SIG = 0x07064b50L
        private const val ZIP64_EXTRA_ID = 0x0001
        private const val UNICODE_PATH_EXTRA_ID = 0x7075

        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private const val FLAG_UTF8 = 1 shl 11
        private const val ENCRYPTED_FLAGS_MASK = 1 or (1 shl 6) // encrypted or strong-encrypted

        private const val MAX_CENTRAL_DIRECTORY_BYTES = 512L * 1024L * 1024L
        private const val MAX_CENTRAL_ENTRIES = 10_000_000L
        // 直读流会为单条目预分配一块解压缓冲；限制在 4 MiB 以内，超大非常规条目回退 libarchive 流式读取。
        private const val MAX_DIRECT_ENTRY_BYTES = 4L * 1024L * 1024L
        private const val EOCD_SEARCH_WINDOW = 65_557L + 1_048_576L

        /**
         * 解析 ZIP 中央目录；非 ZIP 或结构异常返回 null（绝不把异常抛给调用方影响原回退路径）。
         */
        fun parse(
            fileSize: Long,
            reader: ZipBlockReader,
            fileStamp: ZipFileStamp? = null,
        ): ZipDirectory? {
            if (fileSize < 22L) return null
            return try {
                parseInternal(fileSize, reader, fileStamp)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        private fun parseInternal(
            fileSize: Long,
            reader: ZipBlockReader,
            fileStamp: ZipFileStamp?,
        ): ZipDirectory? {
            val tailSize = minOf(fileSize, EOCD_SEARCH_WINDOW).toInt()
            val tailStart = fileSize - tailSize
            val tail = ByteArray(tailSize)
            if (!readFully(reader, tailStart, tail, 0, tailSize)) return null

            // 优先找紧贴文件尾的标准 EOCD，再兼容 EOCD 后带少量附加数据的归档。
            val eocdIndex = findEocd(tail, requireEnd = true) ?: findEocd(tail, requireEnd = false) ?: return null
            val eocdAbs = tailStart + eocdIndex

            val diskNum = u16(tail, eocdIndex + 4)
            val cdDisk = u16(tail, eocdIndex + 6)
            val entriesOnDisk16 = u16(tail, eocdIndex + 8)
            val entries16 = u16(tail, eocdIndex + 10)
            val cdSize32 = u32(tail, eocdIndex + 12)
            val cdOffset32 = u32(tail, eocdIndex + 16)
            if (diskNum != 0 || cdDisk != 0) return null

            var totalEntries = entries16.toLong()
            var cdSize = cdSize32
            var cdOffset = cdOffset32

            val needsZip64 = entries16 == 0xFFFF || cdSize32 == 0xFFFFFFFFL || cdOffset32 == 0xFFFFFFFFL
            if (needsZip64) {
                if (eocdAbs < 20L) return null
                val locator = ByteArray(20)
                if (!readFully(reader, eocdAbs - 20L, locator, 0, 20)) return null
                if (u32(locator, 0) != ZIP64_LOCATOR_SIG) return null
                if (u32(locator, 4) != 0L || u32(locator, 16) != 1L) return null
                val zip64Pos = u64(locator, 8)
                if (zip64Pos < 0L || zip64Pos + 56L > fileSize) return null
                val z64 = ByteArray(56)
                if (!readFully(reader, zip64Pos, z64, 0, 56)) return null
                if (u32(z64, 0) != ZIP64_EOCD_SIG) return null
                if (u32(z64, 16) != 0L || u32(z64, 20) != 0L) return null // diskNum / cdStartDisk 32-bit low fields
                val entriesOnDisk64 = u64(z64, 24)
                totalEntries = u64(z64, 32)
                cdSize = u64(z64, 40)
                cdOffset = u64(z64, 48)
                if (zip64Pos < 0 || entriesOnDisk64 < 0 || totalEntries < 0 || cdSize < 0 || cdOffset < 0) return null
                if (entriesOnDisk64 != totalEntries) return null
            } else {
                if (entriesOnDisk16 != entries16) return null
            }

            if (totalEntries < 0 || totalEntries > MAX_CENTRAL_ENTRIES) return null
            if (cdSize < 0 || cdSize > MAX_CENTRAL_DIRECTORY_BYTES || cdSize > Int.MAX_VALUE) return null
            if (cdOffset < 0 || cdOffset + cdSize > fileSize) return null
            if (cdOffset + cdSize > eocdAbs && !needsZip64) return null

            val cdBytes = ByteArray(cdSize.toInt())
            if (cdBytes.isNotEmpty() && !readFully(reader, cdOffset, cdBytes, 0, cdBytes.size)) return null

            val count = totalEntries.toInt()
            val entries = ArrayList<Entry>(count)
            val byName = HashMap<String, Entry>(capacityFor(count))
            val publicEntries = ArrayList<ArchiveEntry>(count)

            var pos = 0
            val limit = cdBytes.size
            repeat(count) {
                if (pos + 46 > limit) return null
                if (u32(cdBytes, pos) != CENTRAL_FILE_HEADER_SIG) return null

                val flags = u16(cdBytes, pos + 8)
                val method = u16(cdBytes, pos + 10)
                val crc = u32(cdBytes, pos + 16)
                val cSize32 = u32(cdBytes, pos + 20)
                val uSize32 = u32(cdBytes, pos + 24)
                val nameLen = u16(cdBytes, pos + 28)
                val extraLen = u16(cdBytes, pos + 30)
                val commentLen = u16(cdBytes, pos + 32)
                val diskStart16 = u16(cdBytes, pos + 34)
                val extAttr = u32(cdBytes, pos + 38)
                val lho32 = u32(cdBytes, pos + 42)

                val recordEnd = pos + 46L + nameLen.toLong() + extraLen.toLong() + commentLen.toLong()
                if (recordEnd > limit.toLong()) return null

                val rawName = ByteArray(nameLen)
                System.arraycopy(cdBytes, pos + 46, rawName, 0, nameLen)
                val extraStart = pos + 46 + nameLen
                val extra = ByteArray(extraLen)
                System.arraycopy(cdBytes, extraStart, extra, 0, extraLen)

                var uSize = uSize32
                var cSize = cSize32
                var lho = lho32
                var diskStart = diskStart16.toLong()

                if (uSize32 == 0xFFFFFFFFL || cSize32 == 0xFFFFFFFFL || lho32 == 0xFFFFFFFFL || diskStart16 == 0xFFFF) {
                    if (!applyZip64Extra(
                            extra,
                            needU = uSize32 == 0xFFFFFFFFL,
                            needC = cSize32 == 0xFFFFFFFFL,
                            needL = lho32 == 0xFFFFFFFFL,
                            needD = diskStart16 == 0xFFFF,
                            onValues = { u, c, l, d ->
                                uSize = u; cSize = c; lho = l; diskStart = d
                            },
                        )
                    ) {
                        return null
                    }
                }
                if (diskStart != 0L || uSize < 0 || cSize < 0 || lho < 0) return null

                val name = decodeEntryName(rawName, flags, extra)

                val unixType = ((extAttr ushr 16).toInt()) and 0xF000
                val isDir = name.endsWith('/') || (extAttr and 0x10L) != 0L || unixType == 0x4000
                val isFile = !isDir && (unixType == 0 || unixType == 0x8000)

                val entry = Entry(name, isFile, flags, method, cSize, uSize, lho, crc)
                entries.add(entry)
                publicEntries.add(ArchiveEntry(name, isFile))
                if (byName.putIfAbsent(name, entry) == null) {
                    // first occurrence wins — matches sequential getInputStream behavior on duplicates
                }
                pos = recordEnd.toInt()
            }

            return ZipDirectory(fileSize, entries, publicEntries, byName, fileStamp)
        }

        /**
         * 与 libarchive 的条目名解码对齐：UTF-8 标志优先 UTF-8；无 UTF-8 标志时先尝试严格 UTF-8，
         * 非法 UTF-8 的中文压缩包（常见于国内工具打包，如 GBK 编码的 `Part 001 我死了？`）回退 GBK；
         * 若存在 CRC 匹配的 Info-ZIP Unicode Path extra（0x7075）则优先使用其 Unicode 路径。
         */
        private val gbkCharset: java.nio.charset.Charset by lazy { java.nio.charset.Charset.forName("GBK") }

        private fun decodeEntryName(rawName: ByteArray, flags: Int, extra: ByteArray): String {
            if ((flags and FLAG_UTF8) == 0) {
                findUnicodePathName(extra, rawName)?.let { return it }
            }
            if (isValidUtf8(rawName)) return String(rawName, Charsets.UTF_8)
            return try {
                gbkCharset.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(rawName))
                    .toString()
            } catch (_: Exception) {
                String(rawName, Charsets.UTF_8)
            }
        }

        /** 零分配 UTF-8 合法性检查（避免每个非 ASCII 文件名都抛一次解码异常）。 */
        private fun isValidUtf8(bytes: ByteArray): Boolean {
            var i = 0
            val n = bytes.size
            while (i < n) {
                val b0 = bytes[i].toInt() and 0xFF
                when {
                    b0 < 0x80 -> i++
                    b0 in 0xC2..0xDF -> {
                        if (i + 1 >= n) return false
                        val b1 = bytes[i + 1].toInt() and 0xFF
                        if (b1 and 0xC0 != 0x80) return false
                        i += 2
                    }
                    b0 in 0xE0..0xEF -> {
                        if (i + 2 >= n) return false
                        val b1 = bytes[i + 1].toInt() and 0xFF
                        val b2 = bytes[i + 2].toInt() and 0xFF
                        if (b1 and 0xC0 != 0x80 || b2 and 0xC0 != 0x80) return false
                        if (b0 == 0xE0 && b1 < 0xA0) return false
                        if (b0 == 0xED && b1 >= 0xA0) return false // surrogate
                        i += 3
                    }
                    b0 in 0xF0..0xF4 -> {
                        if (i + 3 >= n) return false
                        val b1 = bytes[i + 1].toInt() and 0xFF
                        val b2 = bytes[i + 2].toInt() and 0xFF
                        val b3 = bytes[i + 3].toInt() and 0xFF
                        if (b1 and 0xC0 != 0x80 || b2 and 0xC0 != 0x80 || b3 and 0xC0 != 0x80) return false
                        if (b0 == 0xF0 && b1 < 0x90) return false
                        if (b0 == 0xF4 && b1 >= 0x90) return false
                        i += 4
                    }
                    else -> return false
                }
            }
            return true
        }

        private fun findEocd(tail: ByteArray, requireEnd: Boolean): Int? {
            var i = tail.size - 22
            while (i >= 0) {
                if (u32(tail, i) == EOCD_SIG) {
                    val commentLen = u16(tail, i + 20)
                    if (requireEnd) {
                        if (i + 22 + commentLen == tail.size) return i
                    } else if (i + 22 + commentLen <= tail.size) {
                        return i
                    }
                }
                i--
            }
            return null
        }

        private fun applyZip64Extra(
            extra: ByteArray,
            needU: Boolean,
            needC: Boolean,
            needL: Boolean,
            needD: Boolean,
            onValues: (u: Long, c: Long, l: Long, d: Long) -> Unit,
        ): Boolean {
            var pos = 0
            while (pos + 4 <= extra.size) {
                val tag = u16(extra, pos)
                val size = u16(extra, pos + 2)
                if (pos + 4 + size > extra.size) return false
                if (tag == ZIP64_EXTRA_ID) {
                    var p = pos + 4
                    val end = p + size
                    var u = 0L
                    var c = 0L
                    var l = 0L
                    var d = 0L
                    if (needU) {
                        if (p + 8 > end) return false
                        u = u64(extra, p); p += 8
                    }
                    if (needC) {
                        if (p + 8 > end) return false
                        c = u64(extra, p); p += 8
                    }
                    if (needL) {
                        if (p + 8 > end) return false
                        l = u64(extra, p); p += 8
                    }
                    if (needD) {
                        if (p + 4 > end) return false
                        d = u32(extra, p); p += 4
                    }
                    onValues(u, c, l, d)
                    return true
                }
                pos += 4 + size
            }
            return false
        }

        private fun findUnicodePathName(extra: ByteArray, rawName: ByteArray): String? {
            var pos = 0
            while (pos + 4 <= extra.size) {
                val tag = u16(extra, pos)
                val size = u16(extra, pos + 2)
                if (pos + 4 + size > extra.size) return null
                if (tag == UNICODE_PATH_EXTRA_ID && size >= 5) {
                    val dataStart = pos + 4
                    if (extra[dataStart].toInt() and 0xFF == 1) {
                        val nameCrc = u32(extra, dataStart + 1)
                        val actualCrc = CRC32().apply { update(rawName, 0, rawName.size) }.value
                        if (nameCrc == actualCrc) {
                            return String(extra, dataStart + 5, size - 5, Charsets.UTF_8)
                        }
                    }
                }
                pos += 4 + size
            }
            return null
        }

        private fun capacityFor(count: Int): Int = minOf(1_000_000, maxOf(32, (count * 4 / 3) + 16))

        private fun u16(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

        private fun u32(b: ByteArray, o: Int): Long =
            (u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)) and 0xFFFFFFFFL

        private fun u64(b: ByteArray, o: Int): Long =
            u32(b, o) or (u32(b, o + 4) shl 32)
    }
}

private class DirectZipEntryInputStream(
    private val entry: ZipDirectory.Entry,
    private val dataOffset: Long,
    private val reader: ZipBlockReader,
    private val onClose: () -> Unit,
    private val onCompleteBytes: (ByteArray) -> Unit,
) : InputStream() {
    private val lock = Any()
    private val released = java.util.concurrent.atomic.AtomicBoolean(false)
    private var closed = false
    private var eof = false

    /** 唯一一块精确大小缓冲：解压直接写入这里，调用方按游标拷贝；完整读完时直接交给 LRU 零额外复制。 */
    private val buffer = ByteArray(entry.uncompressedSize.toInt())
    private var decodedEnd = 0
    private var delivered = 0

    private val inflater: java.util.zip.Inflater? =
        if (entry.method == METHOD_DEFLATE) java.util.zip.Inflater(true) else null
    private val compBuf = ByteArray(64 * 1024)
    private var compNextPos = dataOffset
    private var compRemaining = entry.compressedSize
    private val crc = CRC32()

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n == 1) one[0].toInt() and 0xFF else -1
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
        if (closed) return -1
        if (len == 0) return 0
        try {
            while (delivered >= decodedEnd) {
                if (eof) return -1
                produceChunk()
            }
            val n = minOf(len, decodedEnd - delivered)
            System.arraycopy(buffer, delivered, b, off, n)
            delivered += n
            return n
        } catch (e: IOException) {
            endAndRelease()
            throw e
        } catch (e: RuntimeException) {
            endAndRelease()
            throw e
        }
    }

    private fun produceChunk() {
        if (entry.method == METHOD_STORE) {
            produceStored()
        } else {
            produceDeflate()
        }
    }

    private fun produceStored() {
        val remaining = buffer.size - decodedEnd
        if (remaining <= 0) {
            complete()
            return
        }
        val want = minOf(remaining, 64 * 1024)
        var got = 0
        while (got < want) {
            val r = reader.read(dataOffset + decodedEnd + got, buffer, decodedEnd + got, want - got)
            if (r <= 0) throw IOException("Unexpected EOF reading stored zip entry")
            got += r
        }
        crc.update(buffer, decodedEnd, got)
        decodedEnd += got
        if (decodedEnd == buffer.size) complete()
    }

    private fun produceDeflate() {
        val inf = inflater ?: throw IOException("Inflater unavailable")
        val start = decodedEnd
        var spins = 0
        while (!inf.finished() && decodedEnd - start < 32 * 1024) {
            val n = try {
                inf.inflate(buffer, decodedEnd, minOf(32 * 1024, buffer.size - decodedEnd))
            } catch (e: java.util.zip.DataFormatException) {
                throw IOException("Deflate data format error", e)
            }
            if (n > 0) {
                crc.update(buffer, decodedEnd, n)
                decodedEnd += n
                continue
            }
            if (inf.finished()) break
            if (inf.needsDictionary()) throw IOException("Deflate dictionary required")
            if (inf.needsInput()) {
                if (compRemaining <= 0L) throw IOException("Unexpected end of deflate stream")
                feedCompressed()
                continue
            }
            if (++spins > 8) throw IOException("Inflater made no progress")
        }
        if (inf.finished()) complete()
    }

    private fun feedCompressed() {
        val toRead = minOf(compBuf.size.toLong(), compRemaining).toInt()
        var got = 0
        while (got < toRead) {
            val r = reader.read(compNextPos + got, compBuf, got, toRead - got)
            if (r <= 0) throw IOException("Unexpected EOF reading compressed data")
            got += r
        }
        compNextPos += toRead
        compRemaining -= toRead
        inflater?.setInput(compBuf, 0, toRead)
    }

    private fun complete() {
        val valid = decodedEnd.toLong() == entry.uncompressedSize && crc.value == entry.crc32
        eof = true
        endAndRelease()
        if (!valid) throw IOException("Zip entry size/CRC mismatch at end of stream")
        onCompleteBytes(buffer)
    }

    private fun endAndRelease() {
        if (released.compareAndSet(false, true)) {
            try {
                inflater?.end()
            } catch (_: Throwable) {
            }
            try {
                onClose()
            } catch (_: Throwable) {
            }
        }
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            endAndRelease()
        }
    }

    private companion object {
        const val METHOD_STORE = 0
        const val METHOD_DEFLATE = 8
    }
}

private fun readFully(reader: ZipBlockReader, position: Long, dest: ByteArray, offset: Int, count: Int): Boolean {
    var total = 0
    while (total < count) {
        val n = reader.read(position + total, dest, offset + total, count - total)
        if (n <= 0) return false
        total += n
    }
    return true
}

/**
 * 有界中央目录索引缓存（按文件 dev/inode/size/mtime 失效）。
 * 只缓存纯内存目录元数据，不持有文件描述符或 mmap；总条目数与归档个数双重封顶，避免无限增长。
 */
internal object ZipDirectoryCache {
    private const val MAX_CACHED_ARCHIVES = 4
    private const val MAX_CACHED_INDEX_ENTRIES = 160_000L
    private const val MAX_SINGLE_CACHED_INDEX = 120_000

    private val lock = Any()
    private val lru = LinkedHashMap<ZipFileStamp, ZipDirectory>(8, 0.75f, true)
    private var cachedEntrySum = 0L

    fun get(stamp: ZipFileStamp): ZipDirectory? = synchronized(lock) { lru[stamp] }

    fun put(dir: ZipDirectory) {
        val stamp = dir.fileStamp ?: return
        if (dir.entries.size > MAX_SINGLE_CACHED_INDEX) return
        synchronized(lock) {
            lru[stamp]?.let { existing ->
                cachedEntrySum -= existing.entries.size
            }
            lru[stamp] = dir
            cachedEntrySum += dir.entries.size
            val iterator = lru.entries.iterator()
            while (iterator.hasNext() && (lru.size > MAX_CACHED_ARCHIVES || cachedEntrySum > MAX_CACHED_INDEX_ENTRIES)) {
                val eldest = iterator.next()
                cachedEntrySum -= eldest.value.entries.size
                iterator.remove()
            }
        }
    }

    fun clear() = synchronized(lock) {
        lru.clear()
        cachedEntrySum = 0L
    }
}

/**
 * 有界解压后条目字节 LRU（跨 [ArchiveReader] / 章节共享，减少相邻/回看页重复解压）。
 * 全局硬上限 32 MiB、单条上限 4 MiB、最多 256 条；键含文件版本指纹，文件被外部修改后不会命中旧字节。
 */
internal object ZipEntryBytesCache {
    private const val MAX_TOTAL_BYTES = 32L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
    private const val MAX_ENTRIES = 256

    private data class Key(val stamp: ZipFileStamp, val entryName: String)

    private val lock = Any()
    private val lru = LinkedHashMap<Key, ByteArray>(32, 0.75f, true)
    private var totalBytes = 0L

    fun get(stamp: ZipFileStamp, name: String): ByteArray? = synchronized(lock) {
        lru[Key(stamp, name)]
    }

    fun put(stamp: ZipFileStamp, name: String, bytes: ByteArray) {
        if (bytes.size > MAX_ENTRY_BYTES || bytes.isEmpty()) return
        synchronized(lock) {
            lru[Key(stamp, name)]?.let { old -> totalBytes -= old.size }
            lru[Key(stamp, name)] = bytes
            totalBytes += bytes.size
            val it = lru.entries.iterator()
            while (it.hasNext() && (totalBytes > MAX_TOTAL_BYTES || lru.size > MAX_ENTRIES)) {
                totalBytes -= it.next().value.size
                it.remove()
            }
        }
    }

    fun invalidate(stamp: ZipFileStamp, name: String) = synchronized(lock) {
        lru.remove(Key(stamp, name))?.let { totalBytes -= it.size }
        Unit
    }

    fun clear() = synchronized(lock) {
        lru.clear()
        totalBytes = 0L
    }
}
