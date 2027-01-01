package eu.kanade.tachiyomi

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import mihon.core.archive.ArchiveEntry
import mihon.core.archive.ArchiveReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.storage.service.LocalLibraryRoot
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.zip.CRC32

/**
 * 索引条目名/顺序/文件标志与 libarchive 原生 getNextEntry() 逐条目真值比对，
 * 以及大跨度样本页直读解压与 libarchive 顺序读取的 CRC/字节一致性验证。
 */
@RunWith(AndroidJUnit4::class)
class ArchiveIndexParityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class LibarchiveSession(pfd: ParcelFileDescriptor) {
        private val size = pfd.statSize
        private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)
        private val streamObj: Any
        private val nextMethod: java.lang.reflect.Method

        init {
            val ctor = Class.forName("mihon.core.archive.ArchiveInputStream").getDeclaredConstructor(Long::class.javaPrimitiveType, Long::class.javaPrimitiveType)
            ctor.isAccessible = true
            streamObj = ctor.newInstance(address, size)!!
            nextMethod = streamObj.javaClass.getDeclaredMethod("getNextEntry")
            nextMethod.isAccessible = true
        }

        fun next(): ArchiveEntry? = nextMethod.invoke(streamObj) as ArchiveEntry?

        fun readCurrentBytes(): ByteArray {
            val m = streamObj.javaClass.getMethod("read", ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = m.invoke(streamObj, buf, 0, buf.size) as Int
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        fun close() {
            try {
                streamObj.javaClass.getMethod("close").invoke(streamObj)
            } finally {
                Os.munmap(address, size)
            }
        }
    }

    @Test
    fun zipIndexMatchesLibarchiveEntriesAndSampleBytes() {
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("fixture") ?: "大王饶命.zip"
        val root = UniFile.fromUri(context, android.net.Uri.parse(Injekt.get<LocalLibraryRoot>().getRootUri()))
        val comicDir = root?.findFile("comic")
        val zipUni = comicDir?.findFile(fixture)
        assumeTrue("$fixture not present on this device — parity test skipped", zipUni != null)
        zipUni!!

        val pfd1 = context.contentResolver.openFileDescriptor(zipUni.uri, "r")!!
        val libSession = LibarchiveSession(pfd1)
        val libEntries = ArrayList<Pair<String, Boolean>>()
        try {
            while (true) {
                val e = libSession.next() ?: break
                libEntries.add(Pair(e.name, e.isFile))
            }
        } finally {
            libSession.close()
            pfd1.close()
        }

        val pfd2 = context.contentResolver.openFileDescriptor(zipUni.uri, "r")!!
        val reader = ArchiveReader(pfd2)
        try {
            assertTrue("expected direct ZIP index for $fixture", reader.hasZipDirectoryIndex())
            val idxEntries = reader.useEntries { seq -> seq.map { Pair(it.name, it.isFile) }.toList() }
            assertEquals(libEntries.size, idxEntries.size)
            for (i in libEntries.indices) {
                assertEquals("entry mismatch at $i", libEntries[i], idxEntries[i])
            }

            val imageNames = idxEntries.filter { it.second && (it.first.endsWith(".jpg", true) || it.first.endsWith(".png", true)) }.map { it.first }
            val sampleNames = if (imageNames.size <= 6) {
                imageNames
            } else {
                listOf(0, 5, imageNames.size / 4, imageNames.size / 2, imageNames.size * 3 / 4, imageNames.lastIndex).map { imageNames[it] }.distinct()
            }
            assertTrue("expected sample image entries", sampleNames.isNotEmpty())
            for (name in sampleNames) {
                val directBytes = reader.getInputStream(name)!!.use { it.readBytes() }
                val pfdL = context.contentResolver.openFileDescriptor(zipUni.uri, "r")!!
                val s2 = LibarchiveSession(pfdL)
                var libBytes: ByteArray? = null
                try {
                    while (true) {
                        val e = s2.next() ?: break
                        if (e.name == name) {
                            libBytes = s2.readCurrentBytes()
                            break
                        }
                    }
                } finally {
                    s2.close()
                    pfdL.close()
                }
                val crcDirect = CRC32().apply { update(directBytes) }.value
                val crcLib = CRC32().apply { update(libBytes!!) }.value
                assertEquals("CRC mismatch for $name", crcLib, crcDirect)
                assertEquals("size mismatch for $name", libBytes!!.size.toLong(), directBytes.size.toLong())
            }
        } finally {
            reader.close()
        }
    }

    @Test
    fun normalZipDirectReadReturnsExpectedEntries() {
        val normal = java.io.File(context.cacheDir, "zz_normal_test.zip")
        java.util.zip.ZipOutputStream(normal.outputStream()).use { z ->
            repeat(30) { i ->
                z.putNextEntry(java.util.zip.ZipEntry("Part ${i % 3}/p${i}.jpg"))
                z.write(ByteArray(1000) { i.toByte() })
                z.closeEntry()
            }
        }
        val reader = ArchiveReader(ParcelFileDescriptor.open(normal, ParcelFileDescriptor.MODE_READ_ONLY))
        reader.use { r ->
            assertEquals(30, r.useEntries { it.count() })
            assertEquals(1000, r.getInputStream("Part 2/p26.jpg")!!.use { s -> s.readBytes() }.size)
        }
        normal.delete()
    }
}
