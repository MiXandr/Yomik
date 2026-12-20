package eu.kanade.tachiyomi.data.library

import android.content.Context
import eu.kanade.tachiyomi.util.system.workManager

/**
 * The periodic library/metadata jobs used to poll third-party online catalogue sources. Local
 * comics are refreshed by [ComicLibraryScanner] (files on disk), and the private YACReader
 * library has its own explicit refresh flow. Those old workers are removed, but WorkManager keeps
 * already-scheduled work in its own database across upgrades, so startup cancels them once.
 */
object RetiredLibraryJobs {
    private val LEGACY_WORK_NAMES = listOf(
        "LibraryUpdate-auto",
        "LibraryUpdate-manual",
        "MetadataUpdate",
    )

    fun cancel(context: Context) {
        val workManager = context.workManager
        LEGACY_WORK_NAMES.forEach(workManager::cancelUniqueWork)
    }
}
