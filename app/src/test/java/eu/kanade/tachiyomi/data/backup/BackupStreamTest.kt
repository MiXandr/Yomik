package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Test

/**
 * 备份流式读写的**字节级兼容性**测试（纯 JVM，无 Android 依赖）。
 *
 * 这是本次备份改造的安全底线：流式写出必须与一次性编码**完全等价**，
 * 否则用户升级后写出的备份可能无法被旧版本（或本版本）还原。
 *
 * 覆盖：
 *  1. 流式写出的字节 == 一次性 `encodeToByteArray(Backup)` 的字节；
 *  2. 用 BackupReader 读回后，条目与元数据与原始内容一致；
 *  3. gzip 包装后仍可用同样的方式读取（.tachibk 实际是 gzip）；
 *  4. 损坏输入的异常类型是 IOException（而不是 SerializationException 裸奔）。
 */
class BackupStreamTest {

    private val parser = ProtoBuf

    private fun manga(url: String, title: String) = BackupManga(
        source = 1L,
        url = url,
        title = title,
    )

    /** 不含条目的元数据（流式写出时条目单独逐条写）。 */
    private val metadata: Backup get() = Backup(backupManga = emptyList())

    private fun encodeWhole(backup: Backup): ByteArray = parser.encodeToByteArray(Backup.serializer(), backup)

    private fun encodeStreaming(entries: List<BackupManga>, meta: Backup): ByteArray {
        val buffer = Buffer()
        val writer = BackupWriter(buffer, parser)
        entries.forEach { writer.writeEntry(it) }
        writer.writeMetadata(meta)
        return buffer.readByteArray()
    }

    @Test
    fun `streaming output is byte identical to whole encoding`() {
        val entries = listOf(manga("/a/1.cbz", "One"), manga("/a/2.cbz", "Two"))
        val whole = encodeWhole(Backup(backupManga = entries))
        val streamed = encodeStreaming(entries, metadata)

        // 逐字节相同 → 旧版本读新备份、新版本读旧备份都不需要兼容分支。
        streamed.contentEquals(whole) shouldBe true
    }

    @Test
    fun `streaming output is byte identical with empty entries`() {
        val whole = encodeWhole(metadata)
        val streamed = encodeStreaming(emptyList(), metadata)
        streamed.contentEquals(whole) shouldBe true
    }

    @Test
    fun `reader round trips entries and metadata`() {
        val entries = listOf(manga("/a/1.cbz", "One"), manga("/a/2.cbz", "Two"), manga("/b/3.cbz", "Three"))
        val bytes = encodeStreaming(entries, metadata)

        val reader = BackupReader(Buffer().write(bytes), parser)
        val readEntries = mutableListOf<BackupManga>()
        while (reader.nextEntry()) {
            readEntries += reader.readEntry()
        }
        val readMetadata = reader.readMetadata()

        readEntries.map { it.url } shouldBe entries.map { it.url }
        readEntries.map { it.title } shouldBe entries.map { it.title }
        readMetadata.backupManga.size shouldBe 0
    }

    @Test
    fun `skipEntry lets metadata be read without decoding entries`() {
        // 恢复流程先只统计条目数量、跳过内容，再读元数据。
        val entries = List(50) { manga("/a/$it.cbz", "T$it") }
        val bytes = encodeStreaming(entries, metadata)

        val reader = BackupReader(Buffer().write(bytes), parser)
        var count = 0
        while (reader.nextEntry()) {
            reader.skipEntry()
            count++
        }
        val readMetadata = reader.readMetadata()

        count shouldBe 50
        readMetadata shouldNotBe null
    }

    @Test
    fun `gzip wrapped stream is readable the same way`() {
        val entries = listOf(manga("/a/1.cbz", "One"))
        val plain = encodeStreaming(entries, metadata)

        // 用标准 gzip 生成 .tachibk 的实际外层格式（服务端写文件时是 gzip(protobuf)）
        val gzipBytes = java.io.ByteArrayOutputStream().also { bytesOut ->
            java.util.zip.GZIPOutputStream(bytesOut).use { it.write(plain) }
        }.toByteArray()

        // 校验确实带 gzip 魔数（BackupDecoder 靠它判断是否解压）
        (gzipBytes[0].toInt() and 0xFF) shouldBe 0x1f
        (gzipBytes[1].toInt() and 0xFF) shouldBe 0x8b

        val decompressed = java.util.zip.GZIPInputStream(gzipBytes.inputStream()).use { it.readBytes() }
        decompressed.contentEquals(plain) shouldBe true

        // 解压后逐条读，结果与未压缩时一致
        val reader = BackupReader(Buffer().write(decompressed), parser)
        val read = mutableListOf<BackupManga>()
        while (reader.nextEntry()) read += reader.readEntry()

        read.map { it.title } shouldBe listOf("One")
    }

    @Test
    fun `truncated input raises IOException not SerializationException`() {
        val bytes = encodeStreaming(listOf(manga("/a/1.cbz", "One")), metadata)
        val truncated = bytes.copyOfRange(0, bytes.size - 3)

        val error = runCatching {
            val reader = BackupReader(Buffer().write(truncated), parser)
            while (reader.nextEntry()) reader.readEntry()
            reader.readMetadata()
        }.exceptionOrNull()

        // 必须是 IOException 家族：调用方据此显示"备份文件无效"，而不是崩溃。
        (error is java.io.IOException) shouldBe true
    }
}
