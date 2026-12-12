package tachiyomi.core.common.storage

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Resolves the library roots used by builds that predate the Yomik rebrand.
 *
 * The app's default public library folder is now `<shared external storage>/Yomik`
 * (see [AndroidStorageFolderProvider]). Older builds of this app used
 * `<shared external storage>/Hihon`, and users upgrading keep their novels and comics there.
 *
 * This object only **locates** those directories. Callers use the result as a read-only
 * import source: the directories are never renamed, moved, emptied or deleted, so a failed
 * or declined import can never lose data.
 */
object LegacyStorageRoots {

    /** Legacy library directories that currently exist on this device, newest name first. */
    fun directories(context: Context): List<File> {
        val base = Environment.getExternalStorageDirectory() ?: return emptyList()
        return AndroidStorageFolderProvider.LEGACY_DIRECTORY_NAMES
            .map { File(base, it) }
            .filter { it.isDirectory && it.canRead() }
    }

    /** True when at least one legacy root exists and could still be imported. */
    fun anyExists(context: Context): Boolean = directories(context).isNotEmpty()
}
