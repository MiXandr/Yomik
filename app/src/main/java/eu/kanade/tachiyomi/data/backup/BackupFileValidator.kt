package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BackupFileValidator(
    private val context: Context,

    private val sourceManager: SourceManager = Injekt.get(),
) {

    /**
     * Checks for critical backup file data.
     *
     * A-03: `suspend` because resolving a missing source's display name can hit the stub table and
     * the extension metadata cache. Callers already run inside IO coroutines, so this only removes
     * the blocking read from whichever thread happens to call it.
     *
     * @return List of missing sources.
     */
    suspend fun validate(uri: Uri): Results {
        // Metadata-only decode: entries are skipped, never held in memory just to validate a backup.
        val backup = try {
            BackupDecoder(context).decodeMetadata(uri).backup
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

        return Results(missingSources)
    }

    data class Results(
        val missingSources: List<String>,
    )
}
