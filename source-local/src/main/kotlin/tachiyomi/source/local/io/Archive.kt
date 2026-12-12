package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension

object Archive {

    private val SUPPORTED_ARCHIVE_TYPES = listOf("zip", "cbz", "rar", "cbr", "7z", "cb7", "tar", "cbt")

    fun isSupported(file: UniFile): Boolean {
        return file.extension?.lowercase() in SUPPORTED_ARCHIVE_TYPES
    }

    /** Name-based variant: checks whether a plain file name (e.g. the url/relative path of a
     *  local manga entry) is a supported archive, without touching the filesystem. */
    fun isSupportedName(name: String): Boolean {
        return name.substringAfterLast('.', "").lowercase() in SUPPORTED_ARCHIVE_TYPES
    }
}
