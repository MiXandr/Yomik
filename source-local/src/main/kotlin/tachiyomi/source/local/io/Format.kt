package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension
import tachiyomi.source.local.io.Archive.isSupported as isArchiveSupported

sealed interface Format {
    data class Directory(val file: UniFile) : Format
    data class Archive(val file: UniFile) : Format

    /** 单 ZIP 内的一个顶层阅读单元：`file` 为 archive，`subdir` 为空串表示 ZIP 根图片单元，否则为顶层目录名。 */
    data class ArchiveSubdir(val file: UniFile, val subdir: String) : Format

    data class Epub(val file: UniFile) : Format

    class UnknownFormatException : Exception()

    companion object {

        fun valueOf(file: UniFile) = when {
            file.isDirectory -> Directory(file)
            file.extension.equals("epub", true) -> Epub(file)
            isArchiveSupported(file) -> Archive(file)
            else -> throw UnknownFormatException()
        }
    }
}

/**
 * ZIP 内部条目是否属于某阅读单元（多目录 ZIP 过滤规则）：
 * - `subdir == null`：普通 Archive，不过滤；
 * - `subdir == ""`：ZIP 根图片单元 → 只保留顶层文件（名字不含 '/'）；
 * - 其余：顶层目录单元 → 只保留以 `$subdir/` 开头的条目。
 */
fun archiveContainsSubdir(subdir: String?, name: String): Boolean = when {
    subdir == null -> true
    subdir.isEmpty() -> '/' !in name
    else -> name.length > subdir.length && name.startsWith(subdir) && name[subdir.length] == '/'
}
