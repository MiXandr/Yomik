package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.BufferedSource
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

class BackupDecoder(
    private val context: Context,
    private val parser: ProtoBuf = Injekt.get(),
) {
    /**
     * 一次性解码整份备份（**保留用于旧的调用方/小备份**）。
     *
     * 大备份请用 [decodeMetadata] + [decodeEntries]：本方法会把全部条目读进内存
     * （与流式路径相比多一份全库驻留）。
     */
    fun decode(uri: Uri): Backup {
        return read(uri) { reader ->
            var metadata: Backup? = null
            val entries = mutableListOf<BackupManga>()
            // 条目与元数据可能任意交错：逐条收集，最后把条目塞回 metadata。
            while (orInvalid { reader.nextEntry() }) {
                entries += orInvalid { reader.readEntry() }
            }
            metadata = orInvalid { reader.readMetadata() }
            metadata.copy(backupManga = entries)
        }
    }

    /**
     * 只解码除条目以外的内容，并**统计条目数量**（不把条目留在内存里）。
     *
     * 恢复流程需要先知道总量以便显示进度，然后逐条恢复；原实现为了拿到数量不得不
     * 先完整解码一遍全部条目。
     */
    fun decodeMetadata(uri: Uri): Metadata {
        return read(uri) { reader ->
            var entryCount = 0
            while (orInvalid { reader.nextEntry() }) {
                reader.skipEntry()
                entryCount++
            }
            Metadata(entryCount, orInvalid { reader.readMetadata() })
        }
    }

    /**
     * 与 [decodeMetadata] 相同，但把每条条目按 [entry] 解码后交给 [onEntry]。
     *
     * [entry] 可以只声明需要的字段，其余字段会被跳过——恢复流程因此不必为每条
     * 备份条目都构造完整的 [BackupManga] 对象。
     */
    fun <T> decodeMetadata(uri: Uri, entry: DeserializationStrategy<T>, onEntry: (T) -> Unit): Metadata {
        return read(uri) { reader ->
            var entryCount = 0
            while (orInvalid { reader.nextEntry() }) {
                onEntry(orInvalid { reader.readEntry(entry) })
                entryCount++
            }
            Metadata(entryCount, orInvalid { reader.readMetadata() })
        }
    }

    /**
     * 逐条解码备份条目（大备份恢复用）：任何时刻只持有当前这一条。
     */
    fun decodeEntries(uri: Uri): Flow<BackupManga> = flow {
        read(uri) { reader ->
            while (orInvalid { reader.nextEntry() }) {
                emit(orInvalid { reader.readEntry() })
            }
        }
    }

    private inline fun <T> read(uri: Uri, block: (BackupReader) -> T): T {
        return context.contentResolver.openInputStream(uri)!!.use { inputStream ->
            val source = inputStream.source().buffer()

            val peeked = source.peek().apply {
                require(2)
            }
            val id1id2 = peeked.readShort()
            val backupSource: BufferedSource = when (id1id2.toInt()) {
                0x1f8b -> source.gzip().buffer() // 0x1f8b is gzip magic bytes
                MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 -> {
                    throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                }
                else -> source
            }

            backupSource.use { block(BackupReader(it, parser)) }
        }
    }

    // 只包住"读取"阶段：上面 JSON 的错误信息与 emit 之后抛出的异常必须保留自己的语义，
    // 不能被改写成笼统的"备份文件无效"（上游 0.21.3 同类处理）。
    private inline fun <T> orInvalid(block: () -> T): T {
        return try {
            block()
        } catch (e: IOException) {
            throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown), e)
        }
    }

    data class Metadata(
        val entryCount: Int,
        val backup: Backup,
    )

    companion object {
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
