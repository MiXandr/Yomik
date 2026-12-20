package mihon.core.migration.migrations

import android.app.Application
import eu.kanade.tachiyomi.data.library.RetiredLibraryJobs
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext

class SetupLibraryUpdateMigration : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val context = migrationContext.get<Application>() ?: return false
        // Online catalogue polling is retired. Cancel workers persisted by older builds so they
        // do not keep waking up after the upgrade; local comic scans use ComicLibraryScanner.
        RetiredLibraryJobs.cancel(context)
        return true
    }
}
