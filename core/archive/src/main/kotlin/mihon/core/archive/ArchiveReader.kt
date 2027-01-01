package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns a read-only archive opened from [pfd] (the reader takes ownership of [pfd]).
 *
 * Lifetime contract: [close] rejects new streams immediately, but defers `munmap` (lazy, only used
 * for libarchive streaming) and closing [pfd] until every stream/traversal/direct read opened before
 * [close] has finished. Without this, `page.stream` closures from retired page holders could call
 * `getInputStream` after `munmap` and crash native `readOpenMemoryUnsafe` with SIGSEGV.
 *
 * Fast path: for standard ZIP files a one-time central directory index is parsed (and shared across
 * readers via a bounded file-version cache). Entry listing and direct reads use `pread` + Inflater
 * in O(1) per entry instead of creating a libarchive handle and scanning from entry 0 every time.
 * Non-ZIP archives and entries not directly supported transparently fall back to libarchive below.
 */
class ArchiveReader(private val pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize

    private val lock = Any()
    private var closed = false
    private var activeUsers = 0
    private var address = 0L
    private var pfdClosed = false

    @Volatile
    private var zipDirectoryLoaded = false

    @Volatile
    private var zipDirectory: ZipDirectory? = null

    val isClosed: Boolean get() = synchronized(lock) { closed }

    private val preadReader = ZipBlockReader { position, dest, offset, count ->
        preadOnce(position, dest, offset, count)
    }

    private fun preadOnce(position: Long, dest: ByteArray, offset: Int, count: Int): Int {
        while (true) {
            try {
                return Os.pread(pfd.fileDescriptor, dest, offset, count, position)
            } catch (_: InterruptedIOException) {
                // Retry interrupted positional read.
            }
        }
    }

    private fun acquire(): Boolean = synchronized(lock) {
        if (closed) return false
        activeUsers++
        true
    }

    private fun release() {
        synchronized(lock) {
            activeUsers--
            cleanupIfReadyLocked()
        }
    }

    private fun cleanupIfReadyLocked() {
        if (!closed || activeUsers != 0) return
        if (address != 0L) {
            runCatching { Os.munmap(address, size) }
            address = 0L
        }
        if (!pfdClosed) {
            pfdClosed = true
            runCatching { pfd.close() }
        }
    }

    private fun computeFileStampLocked(): ZipFileStamp? = try {
        val st = Os.fstat(pfd.fileDescriptor)
        ZipFileStamp(
            dev = st.st_dev,
            ino = st.st_ino,
            size = size,
            mtimeSec = st.st_mtim.tv_sec,
            mtimeNsec = st.st_mtim.tv_nsec,
        )
    } catch (_: ErrnoException) {
        null
    }

    fun hasZipDirectoryIndex(): Boolean = getOrLoadZipDirectory() != null

    private fun getOrLoadZipDirectory(): ZipDirectory? {
        if (zipDirectoryLoaded) return zipDirectory
        if (!acquire()) return null
        try {
            synchronized(lock) {
                if (closed) return null
                if (!zipDirectoryLoaded) {
                    val stamp = computeFileStampLocked()
                    var parsed = stamp?.let { ZipDirectoryCache.get(it) }
                    if (parsed == null) {
                        parsed = ZipDirectory.parse(size, preadReader, stamp)
                        if (parsed != null && stamp != null) ZipDirectoryCache.put(parsed)
                    }
                    zipDirectory = parsed
                    zipDirectoryLoaded = true
                }
                return zipDirectory
            }
        } finally {
            release()
        }
    }

    private fun openArchiveOrRelease(): ArchiveInputStream? {
        if (!acquire()) return null
        return try {
            val addr: Long
            synchronized(lock) {
                if (closed) throw IOException("Archive reader is closed")
                if (address == 0L) {
                    address = Os.mmap(
                        0,
                        size,
                        OsConstants.PROT_READ,
                        OsConstants.MAP_PRIVATE,
                        pfd.fileDescriptor,
                        0,
                    )
                }
                addr = address
            }
            ArchiveInputStream(addr, size)
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T {
        val dir = getOrLoadZipDirectory()
        if (dir != null) {
            if (isClosed) throw IOException("Archive reader is closed")
            return block(dir.publicEntries.asSequence())
        }

        val archive = openArchiveOrRelease()
            ?: throw IOException("Archive reader is closed")
        try {
            return block(generateSequence { archive.getNextEntry() })
        } finally {
            runCatching { archive.close() }
            release()
        }
    }

    fun <T> readEntriesOnce(wanted: Set<String>, sink: (name: String, bytes: ByteArray) -> T): List<T> {
        val dir = getOrLoadZipDirectory()
        if (dir != null) {
            if (isClosed) throw IOException("Archive reader is closed")
            val results = ArrayList<T>()
            for (entry in dir.publicEntries) {
                if (!entry.isFile || entry.name !in wanted) continue
                val stream = getInputStream(entry.name) ?: continue
                val bytes = stream.use { it.readBytes() }
                results += sink(entry.name, bytes)
            }
            return results
        }

        val results = mutableListOf<T>()
        val archive = openArchiveOrRelease()
            ?: throw IOException("Archive reader is closed")
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (!entry.isFile || entry.name !in wanted) continue
                results += sink(entry.name, archive.drainCurrentEntry())
            }
        } finally {
            runCatching { archive.close() }
            release()
        }
        return results
    }

    fun getInputStream(entryName: String): InputStream? = getInputStream(entryName, false)

    /**
     * @param bypassCache `true` 时跳过解压字节缓存、强制从磁盘重新读取（用于用户手动重试），
     * 读取成功后仍把新鲜字节写回缓存供后续页面复用。
     */
    fun getInputStream(entryName: String, bypassCache: Boolean): InputStream? {
        if (isClosed) return null

        val dir = getOrLoadZipDirectory()
        if (dir != null) {
            val entry = dir.findEntry(entryName)
            if (entry != null && dir.canReadDirectly(entry)) {
                val stamp = dir.fileStamp
                if (!bypassCache && stamp != null) {
                    val cached = ZipEntryBytesCache.get(stamp, entryName)
                    if (cached != null) return java.io.ByteArrayInputStream(cached)
                }
                if (bypassCache && stamp != null) {
                    ZipEntryBytesCache.invalidate(stamp, entryName)
                }

                if (!acquire()) return null
                val released = AtomicBoolean(false)
                val releaseOnce: () -> Unit = {
                    if (released.compareAndSet(false, true)) release()
                }
                val stream: InputStream? = try {
                    if (isClosed) {
                        null
                    } else {
                        dir.openDirectStream(
                            entry,
                            preadReader,
                            onClose = releaseOnce,
                            onCompleteBytes = { bytes ->
                                if (stamp != null) ZipEntryBytesCache.put(stamp, entryName, bytes)
                            },
                        )
                    }
                } catch (_: Exception) {
                    // Malformed or unusual entry: fall back to libarchive while reader is open.
                    null
                }
                if (stream != null) return stream
                releaseOnce()
                if (isClosed) return null
            }
        }

        return getInputStreamViaLibarchive(entryName)
    }

    private fun getInputStreamViaLibarchive(entryName: String): InputStream? {
        val archive = openArchiveOrRelease() ?: return null
        val released = AtomicBoolean(false)
        fun releaseOnce() {
            if (released.compareAndSet(false, true)) release()
        }
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return object : FilterInputStream(archive) {
                        private val streamClosed = AtomicBoolean(false)
                        override fun close() {
                            if (streamClosed.compareAndSet(false, true)) {
                                try {
                                    super.close()
                                } finally {
                                    releaseOnce()
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { archive.close() }
            releaseOnce()
            throw t
        }
        runCatching { archive.close() }
        releaseOnce()
        return null
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            cleanupIfReadyLocked()
        }
    }
}
