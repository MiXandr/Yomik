package eu.kanade.tachiyomi.di

import java.io.File

/**
 * P0-3d: records that the database had to be quarantined, so the UI can tell the user what happened
 * and offer the backup-restore route.
 *
 * The audit's complaint was not only the crash loop but its **silence**: after clearing app data the
 * user had no idea their library was gone or why. This holder is deliberately tiny and in-process:
 * it is read once when the library first renders (see `DatabaseRecoveryNotice.isPending`) and cleared
 * after the user has been informed. It is not a preference, because the event must not survive a
 * deliberate reinstall — the quarantined file on disk is the durable record.
 */
object DatabaseRecoveryNotice {

    @Volatile
    private var quarantinedFiles: List<File> = emptyList()

    /** Called by the driver factory when corruption forced a fresh database. */
    fun record(files: List<File>) {
        quarantinedFiles = files
    }

    /** True when a recovery happened that the user has not been told about yet. */
    val isPending: Boolean get() = quarantinedFiles.isNotEmpty()

    /** The quarantined files (empty when nothing happened). */
    fun files(): List<File> = quarantinedFiles

    /** Marks the notice as shown; the quarantined files stay on disk. */
    fun acknowledge() {
        quarantinedFiles = emptyList()
    }
}
