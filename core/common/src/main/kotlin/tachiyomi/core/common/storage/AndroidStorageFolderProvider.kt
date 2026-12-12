package tachiyomi.core.common.storage

import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import java.io.File

/**
 * Provides the app's default public storage directory: `<shared external storage>/Yomik`.
 *
 * The full path is resolved at runtime from [Environment.getExternalStorageDirectory]
 * (typically `/storage/emulated/0/Yomik`); no absolute path is hard-coded, only the
 * directory name [DEFAULT_DIRECTORY_NAME].
 *
 * ### Legacy directory handling
 *
 * Before the Yomik rebrand the same folder was called `Hihon`. Users who ran an older build
 * already have their novels/comics there, so [LEGACY_DIRECTORY_NAMES] is used to *find* that
 * data — never to move or delete it automatically. The migration UI (see
 * `LocalLibraryRoot.getLegacyNovelDirectories` / `getLegacyComicDirectory`) copies from it
 * into the new `Yomik` folder and leaves the originals untouched.
 */
class AndroidStorageFolderProvider(
    private val context: Context,
) : FolderProvider {

    override fun directory(): File {
        return File(
            Environment.getExternalStorageDirectory().absolutePath + File.separator +
                DEFAULT_DIRECTORY_NAME,
        )
    }

    override fun path(): String {
        return directory().toUri().toString()
    }

    companion object {
        /** Default public library directory name. Full path = shared external storage / Yomik. */
        const val DEFAULT_DIRECTORY_NAME = "Yomik"

        /**
         * Directory names used by earlier builds of this app, newest first.
         *
         * These are read-only migration sources: they are inspected so existing libraries can be
         * imported, and they are never renamed, moved or deleted by the app.
         */
        val LEGACY_DIRECTORY_NAMES: List<String> = listOf("Hihon")
    }
}
