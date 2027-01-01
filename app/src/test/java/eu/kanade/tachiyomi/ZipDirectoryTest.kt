package eu.kanade.tachiyomi

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import mihon.core.archive.ZipBlockReader
import mihon.core.archive.ZipDirectory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.util.system.isImageExtension
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.source.local.io.archiveContainsSubdir
import tachiyomi.source.local.isComicPageImageName
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ZipDirectoryTest {
    private fun readerFor(file: File): ZipBlockReader = ZipBlockReader { pos, dest, off, count ->
        RandomAccessFile(file, "r").use { raf ->
            if (pos >= raf.length()) return@ZipBlockReader -1
            raf.seek(pos)
            raf.read(dest, off, minOf(count.toLong(), raf.length() - pos).toInt()).let { n ->
                if (n <= 0) -1 else n
            }
        }
    }

    @Test
    fun `deflated zip with data descriptors matches java ZipFile entries and bytes`(@TempDir dir: File) {
        val zipFile = File(dir, "multi.zip")
        val expected = LinkedHashMap<String, ByteArray>()
        ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
            // Chapter 1, 2, 10 intentionally out of natural order; includes unicode, cover, junk, directory entries.
            val names = listOf(
                "Chapter 10/001.jpg", "Chapter 1/001.jpg", "Chapter 2/010.jpg", "Chapter 2/002.jpg",
                "cover.jpg", "第1话/页01.JPG", "__MACOSX/._junk.jpg", "第1话/封面 中文.png",
            )
            zos.putNextEntry(ZipEntry("Chapter 1/"))
            zos.closeEntry()
            names.forEachIndexed { i, n ->
                val payload = ("payload-$i-" + "abcde".repeat(200 + i * 31)).toByteArray()
                zos.putNextEntry(ZipEntry(n)) // Java ZipOutputStream uses DEFLATE + data descriptor by default.
                zos.write(payload)
                zos.closeEntry()
                expected[n] = payload
            }
        }

        val size = zipFile.length()
        val dirIndex = ZipDirectory.parse(size, readerFor(zipFile))!!
        dirIndex shouldNotBe null

        // Entry names and file flags must match java.util.zip in central-directory order.
        ZipFile(zipFile).use { zf ->
            val javaEntries = zf.entries().toList()
            dirIndex.publicEntries.map { it.name } shouldBe javaEntries.map { it.name }
            dirIndex.publicEntries.map { it.isFile } shouldBe javaEntries.map { !it.isDirectory }
        }
        // Every entry is data-descriptor or deflate, all supported directly or readable via readEntryBytes.
        for ((name, bytes) in expected) {
            val e = dirIndex.findEntry(name)!!
            e.flags and 8 shouldBe 8 // verify data descriptor flag actually set
            val direct = dirIndex.readEntryBytes(e, readerFor(zipFile))
            direct shouldBe bytes
        }
        // byName first match works for repeated lookups.
        dirIndex.findEntry("Chapter 1/001.jpg") shouldNotBe null
        dirIndex.findEntry("missing.jpg") shouldBe null
    }

    @Test
    fun `stored and deflated entries both decode to exact bytes`(@TempDir dir: File) {
        val zipFile = File(dir, "stored.zip")
        val payload = ByteArray(100_000) { (it * 31 % 251).toByte() }
        java.util.zip.ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.setMethod(ZipOutputStream.STORED)
            val e1 = ZipEntry("a.bin").apply {
                size = payload.size.toLong()
                crc = CRC32().apply { update(payload) }.value
            }
            zos.putNextEntry(e1); zos.write(payload); zos.closeEntry()
            zos.setMethod(ZipOutputStream.DEFLATED)
            zos.putNextEntry(ZipEntry("b.jpg")); zos.write(payload); zos.closeEntry()
        }
        val zd = ZipDirectory.parse(zipFile.length(), readerFor(zipFile))!!
        zd.canReadDirectly(zd.findEntry("a.bin")!!) shouldBe true
        zd.canReadDirectly(zd.findEntry("b.jpg")!!) shouldBe true
        zd.readEntryBytes(zd.findEntry("a.bin")!!, readerFor(zipFile)) shouldBe payload
        zd.readEntryBytes(zd.findEntry("b.jpg")!!, readerFor(zipFile)) shouldBe payload
    }

    @Test
    fun `direct stream supports partial close without caching and full read caches once`(@TempDir dir: File) {
        val zipFile = File(dir, "stream.zip")
        val payload = ByteArray(300_000) { (it * 17 % 233).toByte() }
        java.util.zip.ZipOutputStream(zipFile.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("p.jpg")); z.write(payload); z.closeEntry()
        }
        val zd = ZipDirectory.parse(zipFile.length(), readerFor(zipFile))!!
        val e = zd.findEntry("p.jpg")!!
        var closeCount = 0
        var cacheCount = 0
        val partial = zd.openDirectStream(e, readerFor(zipFile), onClose = { closeCount++ }, onCompleteBytes = { cacheCount++ })
        val head = ByteArray(32)
        var got = 0
        while (got < 32) got += partial.read(head, got, 32 - got)
        head shouldBe payload.copyOf(32)
        partial.close()
        partial.close()
        closeCount shouldBe 1
        cacheCount shouldBe 0 // 提前关闭不写半截缓存

        val fullStream = zd.openDirectStream(e, readerFor(zipFile), onClose = { closeCount++ }, onCompleteBytes = { bytes ->
            cacheCount++
            bytes shouldBe payload
        })
        val all = fullStream.readBytes()
        fullStream.close()
        all shouldBe payload
        closeCount shouldBe 2
        cacheCount shouldBe 1
    }

    @Test
    fun `zip64 extra fields and end records are parsed`() {
        // Build a minimal valid 1-entry ZIP64 archive in memory (STORED method, no compression).
        val name = "Chapter 1/001.jpg".toByteArray(Charsets.UTF_8)
        val content = ByteArray(300) { (it % 7).toByte() }
        val crc = CRC32().apply { update(content) }.value

        val zip64Extra = ByteArrayOutputStream()
        fun writeShort(v: Int) { zip64Extra.write(v and 0xff); zip64Extra.write((v shr 8) and 0xff) }
        fun writeInt(v: Long) { repeat(4) { zip64Extra.write(((v shr (8 * it)) and 0xff).toInt()) } }
        fun writeLong(v: Long) { repeat(8) { zip64Extra.write(((v shr (8 * it)) and 0xff).toInt()) } }

        // Local header (32-bit sizes are known small values here — test local header offset from ZIP64 extra).
        val localOut = ByteArrayOutputStream()
        fun le32(out: ByteArrayOutputStream, v: Long) = repeat(4) { out.write(((v shr (8 * it)) and 0xff).toInt()) }
        fun le16(out: ByteArrayOutputStream, v: Int) = repeat(2) { out.write((v shr (8 * it)) and 0xff) }
        fun le64(out: ByteArrayOutputStream, v: Long) = repeat(8) { out.write(((v shr (8 * it)) and 0xff).toInt()) }

        le32(localOut, 0x04034b50); le16(localOut, 20); le16(localOut, 0); le16(localOut, 0)
        le16(localOut, 0); le16(localOut, 0); le32(localOut, crc); le32(localOut, content.size.toLong())
        le32(localOut, content.size.toLong()); le16(localOut, name.size); le16(localOut, 0)
        localOut.write(name); localOut.write(content)
        val localBytes = localOut.toByteArray()

        val cdOffset = localBytes.size.toLong()
        le16(zip64Extra, 0x0001); le16(zip64Extra, 24)
        writeLongFrom(zip64Extra, content.size.toLong()); writeLongFrom(zip64Extra, content.size.toLong()); writeLongFrom(zip64Extra, 0L)

        val cdOut = ByteArrayOutputStream()
        le32(cdOut, 0x02014b50); le16(cdOut, 45); le16(cdOut, 45); le16(cdOut, 0); le16(cdOut, 0)
        le16(cdOut, 0); le16(cdOut, 0); le32(cdOut, crc)
        le32(cdOut, 0xFFFFFFFF); le32(cdOut, 0xFFFFFFFF)
        le16(cdOut, name.size); le16(cdOut, zip64Extra.size()); le16(cdOut, 0)
        le16(cdOut, 0); le16(cdOut, 0); le32(cdOut, 0); le32(cdOut, 0xFFFFFFFF)
        cdOut.write(name); cdOut.write(zip64Extra.toByteArray())
        val cdBytes = cdOut.toByteArray()

        val all = ByteArrayOutputStream()
        all.write(localBytes); all.write(cdBytes)
        val z64Offset = all.size().toLong()
        le32(all, 0x06064b50); le64(all, 44); le16(all, 45); le16(all, 45)
        le32(all, 0); le32(all, 0); le64(all, 1); le64(all, 1); le64(all, cdBytes.size.toLong()); le64(all, cdOffset)
        le32(all, 0x07064b50); le32(all, 0); le64(all, z64Offset); le32(all, 1)
        le32(all, 0x06054b50); le16(all, 0); le16(all, 0); le16(all, 1); le16(all, 1)
        le32(all, cdBytes.size.toLong()); le32(all, cdOffset); le16(all, 0)
        val bytes = all.toByteArray()
        // Ensure file offsets in our localHeaderOffset=0 case align with entries[0].localHeaderOffset from extra (0).
        val zd = ZipDirectory.parse(bytes.size.toLong(), { pos, dest, off, cnt ->
            val p = pos.toInt(); val n = minOf(cnt, bytes.size - p); if (n <= 0) -1 else { System.arraycopy(bytes, p, dest, off, n); n }
        })!!
        zd.entries.size shouldBe 1
        zd.readEntryBytes(zd.entries[0], { pos, dest, off, cnt ->
            val p = pos.toInt(); val n = minOf(cnt, bytes.size - p); if (n <= 0) -1 else { System.arraycopy(bytes, p, dest, off, n); n }
        }) shouldBe content
    }

    private fun writeLongFrom(out: ByteArrayOutputStream, v: Long) = repeat(8) { out.write(((v shr (8 * it)) and 0xff).toInt()) }

    @Test
    fun `non zip multi disk and truncated inputs return null instead of throwing`(@TempDir dir: File) {
        val f = File(dir, "bad.bin").apply { writeBytes(ByteArray(200) { 0x41 }) }
        ZipDirectory.parse(f.length(), readerFor(f)) shouldBe null
        ZipDirectory.parse(0, readerFor(f)) shouldBe null

        val good = File(dir, "ok.zip")
        ZipOutputStream(good.outputStream()).use { it.putNextEntry(ZipEntry("a.jpg")); it.write(byteArrayOf(1, 2, 3)); it.closeEntry() }
        val bytes = good.readBytes()
        val truncated = File(dir, "trunc.zip").apply { writeBytes(bytes.copyOf(bytes.size - 30)) }
        ZipDirectory.parse(truncated.length(), readerFor(truncated)) shouldBe null

        // Multi-disk EOCD (diskNum = 1) must be refused so libarchive handles/reports it.
        val md = bytes.copyOf()
        val eocdPos = md.size - 22
        md[eocdPos + 4] = 1
        val multi = File(dir, "multidisk.zip").apply { writeBytes(md) }
        ZipDirectory.parse(multi.length(), readerFor(multi)) shouldBe null
    }

    @Test
    fun `hot path predicates match legacy implementations across edge matrix`() {
        val names = listOf(
            null, "", ".", "..", "a", "png", "JPG", "JPEG", "jpeg", "webp", "avif", "heif", "jxl", "gif",
            "001.jpg", "001.JPG", "001.JpEg", "cover.jpg", "COVER.JPG", "Cover.webp", "cover.", "thumbs.db",
            "Thumbs.DB", ".DS_Store", "Desktop.ini", "desktop.ini", "._001.jpg", "a/._x.png", "a._x.jpg",
            "__MACOSX/001.jpg", "a/__macosx/b.jpg", "__macosx", "__macosx/x", "foo__macosx/001.jpg",
            "a\\__MACOSX\\b.jpg", "a\\._001.jpg", "dir\\file.JPG", "dir.png/file", "dir.ext/file.jpg",
            "第1话/封面 01.png", "Chapter 1/", "sub/", "sub\\", "__MACOSXevil/x.jpg", "notmacosx/__MACOSX/1.png",
        )
        for (n in names) {
            isJunkEntryName(n) shouldBe legacyIsJunkEntryName(n)
            isImageExtension(n) shouldBe legacyIsImageExtension(n)
            if (n != null) isComicPageImageName(n) shouldBe legacyIsComicPageImageName(n)
        }
        val subdirs = listOf<String?>(null, "", "Part 1", "A", "第1话", "a/b")
        val entryNames = listOf("", "a", "A", "A/", "A/1.jpg", "AB/1.jpg", "Part 1/001.jpg", "Part 10/1.jpg", "第1话/1.jpg", "第1话2/x.jpg")
        for (s in subdirs) for (n in entryNames) {
            archiveContainsSubdir(s, n) shouldBe (when {
                s == null -> true
                s.isEmpty() -> '/' !in n
                else -> n.startsWith("$s/")
            })
        }
    }

    private fun legacyIsJunkEntryName(name: String?): Boolean {
        if (name == null) return false
        val normalized = name.replace('\\', '/')
        if (normalized.split('/').any { it.equals("__MACOSX", ignoreCase = true) }) return true
        val base = normalized.substringAfterLast('/').lowercase()
        if (base.isEmpty()) return false
        if (base.startsWith("._")) return true
        return base in setOf("thumbs.db", ".ds_store", "desktop.ini")
    }

    private fun legacyIsImageExtension(name: String?): Boolean {
        if (name == null) return false
        val ext = name.substringAfterLast('.').lowercase()
        return tachiyomi.core.common.util.system.ImageUtil.ImageType.entries.any { it.extension == ext } || ext == "jpeg"
    }

    private fun legacyIsComicPageImageName(name: String): Boolean {
        if (legacyIsJunkEntryName(name)) return false
        val base = name.substringAfterLast('/').lowercase()
        if (base == "thumbs.db") return false
        if (base.startsWith("cover.")) return false
        return legacyIsImageExtension(base)
    }
}
