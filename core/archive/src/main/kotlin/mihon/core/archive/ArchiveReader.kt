package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns a read-only mmap of an archive file.
 *
 * Lifetime contract: [close] rejects new streams immediately, but defers `munmap` until every
 * stream/traversal opened before [close] has finished and been closed. Without this, `page.stream`
 * closures from retired page holders could call `getInputStream` after `munmap` and crash native
 * `readOpenMemoryUnsafe` with SIGSEGV.
 */
class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    private val lock = Any()
    private var closed = false
    private var activeUsers = 0
    private var unmapped = false

    val isClosed: Boolean get() = synchronized(lock) { closed }

    private fun acquire(): Boolean = synchronized(lock) {
        if (closed) return false
        activeUsers++
        true
    }

    private fun release() {
        synchronized(lock) {
            activeUsers--
            unmapIfReadyLocked()
        }
    }

    private fun unmapIfReadyLocked() {
        if (closed && activeUsers == 0 && !unmapped) {
            unmapped = true
            Os.munmap(address, size)
        }
    }

    private fun openArchiveOrRelease(): ArchiveInputStream? {
        if (!acquire()) return null
        return try {
            ArchiveInputStream(address, size)
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T {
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

    fun getInputStream(entryName: String): InputStream? {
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
            unmapIfReadyLocked()
        }
    }
}
