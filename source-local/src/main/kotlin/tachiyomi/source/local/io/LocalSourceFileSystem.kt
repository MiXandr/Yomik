package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.domain.storage.service.StorageManager

/**
 * 一个本地漫画条目（顶层目录 or 单文件归档）的解析结果。
 *
 * ## 为什么不用 `UniFile?`（C-30，数据丢失）
 *
 * `null` 曾经同时表示三件完全不同的事：
 *  1. 用户确实把这个漫画删了（应该删章节行）；
 *  2. 库根/SAF 权限暂时不可用（**绝不能**删任何东西）；
 *  3. 目录暂时打不开（卷卸载、被占用，**绝不能**删任何东西）。
 *
 * 把"读不到"当成"不存在"，就会让一次瞬时 IO 失败升级成"整本书的章节+进度+历史
 * 被级联清除"。所以这里把两者提升为不同的类型，调用方必须显式分支处理。
 */
sealed interface MangaEntryResolution {

    /** 条目确实存在（可能是目录，也可能是单文件归档）。 */
    data class Found(val entry: UniFile) : MangaEntryResolution

    /**
     * 库根可用、且**确实没有**该名字的条目 —— 即"这本书真的不在磁盘上了"。
     *
     * 只有这一种情况允许下游把这本漫画当成已删除。
     */
    data object Missing : MangaEntryResolution

    /**
     * 无法判断：库根解析失败、SAF 权限丢失、findFile 抛异常等。
     *
     * 调用方必须把本轮结果当作"没有快照"，**不得**据此删除任何记录。
     */
    data class Unavailable(
        val reason: String,
        val cause: Throwable? = null,
    ) : MangaEntryResolution
}

class LocalSourceFileSystem(
    private val storageManager: StorageManager,
    /**
     * 库根提供者（默认取 [StorageManager.getLocalSourceDirectory]）。
     * 抽成参数是为了让"库根拿不到/抛异常"这条 C-30 关键分支可以单测。
     */
    private val baseDirectoryProvider: () -> UniFile? = { storageManager.getLocalSourceDirectory() },
    /**
     * 单层子项查找（默认 `UniFile.findFile`）。同上：`findFile` 在 JVM 单测里不可用
     * （内部依赖 `android.text.TextUtils`），而"SAF 抛异常是否被判成 Unavailable"
     * 恰恰是最关键的回归点，必须能测。
     */
    private val childLookup: (UniFile, String) -> UniFile? = { dir, segment -> dir.findFile(segment) },
) {

    fun getBaseDirectory(): UniFile? {
        return try {
            baseDirectoryProvider()
        } catch (e: Exception) {
            null
        }
    }

    fun getFilesInBaseDirectory(): List<UniFile> {
        return runCatching { getBaseDirectory()?.listFiles() }.getOrNull().orEmpty().toList()
    }

    /**
     * 按 `/` 分隔的路径逐段向下查找（支持嵌套目录，如 `某作者/Ri/Volume1`）。
     *
     * 与 [resolveMangaEntry] 的区别：这里只返回条目，不区分"不存在"与"读不到"。
     * **删除/同步路径必须用 [resolveMangaEntry]**，否则会重新引入 C-30。
     */
    fun getMangaDirectory(name: String): UniFile? {
        return when (val resolution = resolveMangaEntry(name)) {
            is MangaEntryResolution.Found -> resolution.entry
            else -> null
        }
    }

    /**
     * 解析条目并**区分**"不存在"与"读不到"（C-30）。
     *
     * 判定规则（顺序有意义）：
     *  1. 库根都拿不到（null 或抛异常） → [MangaEntryResolution.Unavailable]（不是"没有这本书"）；
     *  2. 定位过程中抛异常（SAF provider 抛 SecurityException/IOException 等）
     *     → [MangaEntryResolution.Unavailable]；
     *  3. 定位正常结束但没找到该名字 → [MangaEntryResolution.Missing]；
     *  4. 找到 → [MangaEntryResolution.Found]。
     */
    fun resolveMangaEntry(name: String): MangaEntryResolution {
        if (name.isBlank()) {
            return MangaEntryResolution.Missing
        }
        val base = getBaseDirectory()
            ?: return MangaEntryResolution.Unavailable("local source base directory is unavailable")

        return try {
            var current: UniFile? = base
            for (segment in name.split('/')) {
                if (segment.isEmpty()) continue
                current = current?.let { childLookup(it, segment) } ?: return MangaEntryResolution.Missing
            }
            if (current == null) {
                MangaEntryResolution.Missing
            } else {
                MangaEntryResolution.Found(current)
            }
        } catch (e: Exception) {
            MangaEntryResolution.Unavailable("failed to resolve '$name'", e)
        }
    }

    /**
     * 漫画条目下的“章节文件”：
     *  - 目录型漫画：返回目录内的一级条目（原有语义）；
     *  - 单文件漫画（url 指向一个受支持的漫画文件）：返回该文件本身作为唯一“章节”。
     */
    fun getFilesInMangaDirectory(name: String): List<UniFile> {
        val entry = getMangaDirectory(name) ?: return emptyList()
        return if (entry.isDirectory) {
            entry.listFiles().orEmpty().toList()
        } else {
            listOf(entry)
        }
    }

    /** 从 [parent] 起按 `/` 分段向下查找条目（每段只允许一层 findFile，规避 SAF 不支持多级路径）。 */
    fun findChild(parent: UniFile?, name: String): UniFile? {
        if (parent == null || name.isBlank()) return null
        var current: UniFile? = parent
        for (segment in name.split('/')) {
            if (segment.isEmpty()) continue
            current = current?.let { childLookup(it, segment) } ?: return null
        }
        return current
    }

    companion object {
        /**
         * 枚举目录子项，**保留失败语义**（C-30）。
         *
         * - 返回 `null`：无法枚举（SAF 抛异常 / `listFiles()` 返回 null / 目录已不可访问）；
         * - 返回空列表：目录**确实**是空的。
         *
         * `UniFile.listFiles()` 用 `null` 表达失败、用空数组表达"空目录"，两者必须分开，
         * 否则扫描器会把一次权限抖动当成"用户清空了漫画目录"。
         */
        fun listChildrenOrNull(dir: UniFile): List<UniFile>? {
            return try {
                dir.listFiles()?.toList()
            } catch (e: Exception) {
                null
            }
        }
    }
}
