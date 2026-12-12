package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = ArchiveInputStream(address, size).use {
        block(generateSequence { it.getNextEntry() })
    }

    /**
     * 在一次顺序遍历里，把 [wanted] 中列出的条目内容逐个交给 [sink]。
     *
     * ## 为什么需要（P0：EPUB 扫描 O(N²) 的根源）
     *
     * [getInputStream] 每次都新建一个 [ArchiveInputStream] 并从归档头**线性扫描**到目标条目：
     * 读第 N 个条目要扫过前面 N-1 个。于是"逐章读取标题"这类 N 次调用变成 O(N²)，
     * 且每次重扫都带解压开销。实测（模拟器、800 章 343KB 的普通 EPUB）单这一环 4.1 秒，
     * 章节数越多退化越严重 —— 这就是「一个不大的 EPUB 要扫描一分多钟」的主要来源。
     *
     * 本方法把 N 次全归档扫描降为**一次**顺序遍历：命中 [wanted] 的条目立即读给 [sink]，
     * 其余条目由 libarchive 在 `readNextHeader` 时自动跳过（不解压）。
     *
     * [sink] 拿到的字节只在该次回调内有效（内部复用缓冲区），必须当场消费。
     */
    fun <T> readEntriesOnce(wanted: Set<String>, sink: (name: String, bytes: ByteArray) -> T): List<T> {
        val results = mutableListOf<T>()
        ArchiveInputStream(address, size).use { archive ->
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (!entry.isFile || entry.name !in wanted) continue
                results += sink(entry.name, archive.drainCurrentEntry())
            }
        }
        return results
    }

    fun getInputStream(entryName: String): InputStream? {
        val archive = ArchiveInputStream(address, size)
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return archive
                }
            }
        } catch (e: ArchiveException) {
            archive.close()
            throw e
        }
        archive.close()
        return null
    }

    override fun close() {
        Os.munmap(address, size)
    }
}
