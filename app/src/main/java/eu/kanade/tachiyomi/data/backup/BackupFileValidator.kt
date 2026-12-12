package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BackupFileValidator(
    private val context: Context,

    private val sourceManager: SourceManager = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
) {

    /**
     * Checks for critical backup file data.
     *
     * A-03: `suspend` because resolving a missing source's display name can hit the stub table and
     * the extension metadata cache. Callers already run inside IO coroutines, so this only removes
     * the blocking read from whichever thread happens to call it.
     *
     * @return List of missing sources or missing trackers.
     */
    suspend fun validate(uri: Uri): Results {
        // 只解码校验真正需要的字段（tracking），其余条目内容被跳过。
        // 原实现 decode(uri) 会把整份备份（含全部章节/历史）读进内存只为取 tracking，
        // 大库上这是纯浪费（上游 0.21.3 同类优化）。
        val trackerIds = mutableSetOf<Int>()
        val backup = try {
            BackupDecoder(context).decodeMetadata(uri, TrackedManga.serializer()) { manga ->
                manga.tracking.mapTo(trackerIds) { it.syncId }
            }.backup
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }

        val sources = backup.backupSources.associate { it.sourceId to it.name }
        val missingSources = sources
            .filter { sourceManager.get(it.key) == null }
            .values.map {
                val id = it.toLongOrNull()
                if (id == null) {
                    it
                } else {
                    sourceManager.getOrStubSuspend(id).toString()
                }
            }
            .distinct()
            .sorted()

        val missingTrackers = trackerIds
            .mapNotNull { trackerManager.get(it.toLong()) }
            .filter { !it.isLoggedIn }
            .map { it.name }
            .sorted()

        return Results(missingSources, missingTrackers)
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
    )

    /** 只声明校验用得到的字段，其余字段在流式解码时被跳过。 */
    @Serializable
    private class TrackedManga(
        @ProtoNumber(18) val tracking: List<BackupTracking> = emptyList(),
    )
}
