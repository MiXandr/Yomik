package eu.kanade.tachiyomi

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import mihon.core.archive.ArchiveReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * F10: reproduces the native SIGSEGV scenario (archive closed while page streams are open or being
 * opened) and proves `munmap` never runs while any stream is still live.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveReaderLifetimeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun makeZip(name: String): File {
        val file = File(context.cacheDir, name)
        val payload = "0123456789abcdefghijklmnopqrstuvwxyz".repeat(4096).toByteArray()
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            repeat(20) { i ->
                zip.putNextEntry(ZipEntry("0$i.txt"))
                zip.write(payload)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun openStreamSurvivesCloseUntilClosedAndNewStreamsAreRefused() {
        val zip = makeZip("zz_mmap_lifetime.zip")
        val reader = ArchiveReader(ParcelFileDescriptor.open(zip, ParcelFileDescriptor.MODE_READ_ONLY))
        try {
            val openStream = reader.getInputStream("03.txt")
            assertNotNull(openStream)

            reader.close()
            assertTrue(reader.isClosed)
            assertNull("New getInputStream after close must be refused", reader.getInputStream("04.txt"))

            // Already-open stream must still read every byte: mmap was not unmapped underneath it.
            val bytes = openStream!!.readBytes()
            assertEquals(36 * 4096, bytes.size)
            openStream.close()
            openStream.close() // idempotent close must not double-release

            // Reader.close() repeated after all streams closed is also idempotent (single munmap).
            reader.close()
        } finally {
            zip.delete()
        }
    }

    @Test
    fun concurrentStreamOpensReadsAndCloseDoNotUseAfterFree() {
        repeat(5) { round ->
            val zip = makeZip("zz_mmap_concurrent_$round.zip")
            val reader = ArchiveReader(ParcelFileDescriptor.open(zip, ParcelFileDescriptor.MODE_READ_ONLY))
            val start = CountDownLatch(1)
            val threads = (0 until 6).map { t ->
                thread(start = true) {
                    start.await()
                    var i = 0
                    while (i < 40) {
                        try {
                            val s = reader.getInputStream("0${(t + i) % 20}.txt")
                            if (s != null) s.use { it.readBytes() }
                        } catch (_: Exception) {
                            // Allowed to fail once closed; must never segfault or crash process.
                        }
                        i++
                    }
                }
            }
            val closer = thread(start = true) {
                start.await()
                Thread.sleep(2)
                reader.close()
            }
            start.countDown()
            threads.forEach { it.join(5000) }
            closer.join(5000)
            reader.close()
            zip.delete()
        }
    }
}
