package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import java.io.IOException

/**
 * 逐条写出与整份 [Backup] 编码后**完全相同的字节**，但不需要一次性把全部条目放进内存。
 *
 * 背景：原实现先把全部 [BackupManga] 构建成 List、再 `parser.encodeToByteArray(Backup)` 一次性
 * 序列化成 ByteArray，最后整体写入。大书库（数千条目 × 每条的章节/历史）会同时驻留
 * 「List + 整个 ByteArray」两份数据，恢复侧还要再 `readByteArray()` 复制一遍。
 * 这里改为流式：每条序列化后立刻写进 gzip 流，内存峰值从「全库」降到「单条」。
 *
 * 格式兼容性：`Backup.backupManga` 是 protobuf 的 field 1、length-delimited。写出顺序为
 * 「先逐条写 entries，再把其余字段作为一份不含 entries 的 [Backup] 写出」，解析结果与
 * 一次性编码完全等价（protobuf 不要求字段有序），因此**旧版本仍能读取新备份**，
 * 新版本也能读取旧备份。
 */
class BackupWriter(
    private val sink: BufferedSink,
    private val parser: ProtoBuf,
) {
    var isEmpty = true
        private set

    fun writeEntry(entry: BackupManga) {
        val bytes = parser.encodeToByteArray(BackupManga.serializer(), entry)
        sink.writeVarint(ENTRY_TAG)
        sink.writeVarint(bytes.size.toLong())
        sink.write(bytes)
        isEmpty = false
    }

    /**
     * 写入除条目以外的其它字段（[metadata] 需为不含条目的 [Backup]）。
     */
    fun writeMetadata(metadata: Backup) {
        val bytes = parser.encodeToByteArray(Backup.serializer(), metadata)
        sink.write(bytes)
        if (bytes.isNotEmpty()) isEmpty = false
    }
}

/**
 * 逐条读取 [Backup]：条目流式解码，其它字段暂存起来供 [readMetadata] 统一解码。
 *
 * 恶意/损坏输入统一抛 [IOException]（不抛 [SerializationException] 裸奔），
 * 由调用方转换成用户可见的"备份文件无效"提示。
 */
class BackupReader(
    private val source: BufferedSource,
    private val parser: ProtoBuf,
) {
    private val metadata = Buffer()
    private var entryLength = NO_ENTRY

    /**
     * 前进到下一条条目；[readEntry] 或 [skipEntry] 负责消费它。
     *
     * @return 输入耗尽时返回 false。
     */
    fun nextEntry(): Boolean {
        check(entryLength == NO_ENTRY)
        while (!source.exhausted()) {
            val tag = source.readVarint()
            val fieldNumber = tag ushr 3
            val wireType = (tag and 0x7).toInt()
            if (fieldNumber == 0L) throw IOException("Invalid field number 0")

            if (tag == ENTRY_TAG) {
                entryLength = source.readLength()
                return true
            }

            metadata.writeVarint(tag)
            when (wireType) {
                WIRE_TYPE_VARINT -> metadata.writeVarint(source.readVarint())
                WIRE_TYPE_FIXED64 -> metadata.write(source, 8)
                WIRE_TYPE_LENGTH_DELIMITED -> {
                    val length = source.readLength()
                    metadata.writeVarint(length)
                    metadata.write(source, length)
                }
                WIRE_TYPE_FIXED32 -> metadata.write(source, 4)
                else -> throw IOException("Unsupported wire type $wireType")
            }
        }
        return false
    }

    fun readEntry(): BackupManga = readEntry(BackupManga.serializer())

    /**
     * 按 [deserializer] 解码当前条目；该类型可以只声明需要的字段，其余字段会被跳过。
     */
    fun <T> readEntry(deserializer: DeserializationStrategy<T>): T {
        val bytes = source.readByteArray(takeEntryLength())
        return decode(deserializer, bytes)
    }

    fun skipEntry() {
        source.skip(takeEntryLength())
    }

    /**
     * 跳过剩余条目，并把其它字段解码成不含条目的 [Backup]。
     */
    fun readMetadata(): Backup {
        if (entryLength != NO_ENTRY) skipEntry()
        while (nextEntry()) skipEntry()
        return decode(Backup.serializer(), metadata.readByteArray())
    }

    private fun takeEntryLength(): Long {
        check(entryLength != NO_ENTRY)
        return entryLength.also { entryLength = NO_ENTRY }
    }

    private fun <T> decode(deserializer: DeserializationStrategy<T>, bytes: ByteArray): T {
        return try {
            parser.decodeFromByteArray(deserializer, bytes)
        } catch (e: SerializationException) {
            throw IOException(e)
        }
    }
}

private fun BufferedSource.readVarint(): Long {
    var result = 0L
    for (shift in 0 until Long.SIZE_BITS step 7) {
        val byte = readByte().toInt()
        result = result or ((byte and 0x7F).toLong() shl shift)
        if ((byte and 0x80) == 0) return result
    }
    throw IOException("Malformed varint")
}

private fun BufferedSource.readLength(): Long {
    val length = readVarint()
    if (length !in 0..Int.MAX_VALUE) throw IOException("Invalid length $length")
    return length
}

private fun BufferedSink.writeVarint(value: Long) {
    var remaining = value
    while ((remaining and 0x7FL.inv()) != 0L) {
        writeByte((remaining and 0x7F).toInt() or 0x80)
        remaining = remaining ushr 7
    }
    writeByte(remaining.toInt())
}

private const val WIRE_TYPE_VARINT = 0
private const val WIRE_TYPE_FIXED64 = 1
private const val WIRE_TYPE_LENGTH_DELIMITED = 2
private const val WIRE_TYPE_FIXED32 = 5

// Backup.backupManga 是 field 1，每个条目 length-delimited
private const val ENTRY_TAG = 1L shl 3 or WIRE_TYPE_LENGTH_DELIMITED.toLong()

private const val NO_ENTRY = -1L
