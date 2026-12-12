package eu.kanade.tachiyomi.data.library

import com.hippo.unifile.UniFile
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.LocalLibraryRoot

/**
 * 删除目标在操作前后的存在性快照（P1-4 纯决策函数的输入）。
 *
 * 刻意做成**文件级 public 类型**而不是 companion 内的 internal：
 * Android 的 `testDebugUnitTest` 是独立编译单元，看不到主源码里的 `internal` 成员，
 * 而这三态判定是"文件还在、书却被删"那次数据丢失的唯一防线，必须能直接被单测覆盖。
 */
enum class Presence {
    /** 确认存在（`findFile` 命中 / 目录枚举到同名项）。 */
    PRESENT,

    /** 确认不存在（父目录可正常枚举，且其中没有这一项）。 */
    ABSENT,

    /** 无法确认（父目录不可枚举 / IO 错误 / SAF 授权失效）。 */
    UNREADABLE,
}

/**
 * 「删除文件」的**唯一执行入口**（选项 B）。所有删除实际本地资源的路径都必须先经过本类，
 * 目的是让「删除范围」成为一处可审计的硬约束，而不是散落在各个 UI/VM 里各自 `delete()`。
 *
 * ## 安全约束（与需求第二部分逐条对应）
 *
 * 1. **只删该条目自身的文件/目录**：目标必须严格解析到 `root/novel/...` 或 `root/comic/...`
 *    下、由该书自己的 `relativePath` / `url` 指向的那个条目；
 * 2. **绝不删库根/父目录**：目标不得是 `novel/`、`comic/` 本身，也不得是 root；
 * 3. **不扩大范围**：解析失败、路径越界（含 `..`）、目标不是库内条目 → 一律 [Result.Refused]，
 *    什么都不删；
 * 4. **不误删无关文件**：目录型条目才做递归删除（那是这本书自己的内容），
 *    同级其它文件/目录一律不碰。
 *
 * 本类只做**文件系统**操作；数据库行的清理由调用方在成功后执行（或交给扫描器自然回收）。
 */
class LocalFileRemover(
    private val localLibraryRoot: LocalLibraryRoot,
) {

    sealed interface Result {
        /** 文件/目录确实被本次调用删除了。 */
        data object Deleted : Result

        /**
         * 目标**确定原本就不存在**（且父层目录都还在、可正常枚举）。
         *
         * 与 [Deleted] 分开是 P1-4 的核心：旧实现把"找不到"也返回 [Deleted]，调用方据此
         * 清掉数据库行与阅读进度。当库根暂时不可读、文件被改名、SAF 授权失效时，
         * `findFile()` 同样返回 null —— 结果是**文件还在、书与进度被删**。
         *
         * 当前语义（安全优先）：
         *  - 只有"父目录能正常枚举，且确实没有这一项"才归类为 AlreadyAbsent，
         *    此时删除目标状态**已达成**，调用方可以按成功清理数据库；
         *  - 枚举本身失败（授权失效/IO 错误）归类为 [Failed]，调用方必须保留记录。
         */
        data object AlreadyAbsent : Result

        /** 拒绝删除：路径不可信/越界/不是库内条目。**没有任何东西被删除**。 */
        data class Refused(val reason: String) : Result

        /** 删除失败（权限、IO 异常、父目录不可读等）。**文件可能仍然存在**。 */
        data class Failed(val reason: String) : Result

        /**
         * 目标状态是否**已达成**（文件确实不在了，可以安全清理数据库记录）。
         *
         * [Deleted] 与 [AlreadyAbsent] 都为 true，但两者语义务必分开记录，便于日志/测试
         * 区分"删掉了"与"本来就没有"。**[Refused] 与 [Failed] 恒为 false** ——
         * 把"无法确认"当成"已删除"正是 P1-4 误删用户数据的来源。
         */
        val isAbsent: Boolean get() = this is Deleted || this is AlreadyAbsent
    }

    /**
     * 删除一本小说的本地资源。
     *
     * @param relativePath 该书相对 `root/novel/` 的路径（`novels.relative_path`）。
     *   单文件小说 = 文件名；目录型小说 = 目录名。
     */
    fun deleteNovelFiles(relativePath: String): Result {
        val novelDir = localLibraryRoot.getNovelDirectory()
            ?: return Result.Refused("novel directory unavailable")
        return deleteEntryWithinLibraryDir(novelDir, relativePath, kind = "novel")
    }

    /**
     * 删除一部本地漫画的本地资源。
     *
     * @param url 该漫画相对 `root/comic/` 的路径（`mangas.url`）。单压缩包 = 文件名；
     *   文件夹漫画 = 目录名。可含 `/`（如 `作者/卷1`），此时只删最末一级条目。
     */
    fun deleteComicFiles(url: String): Result {
        val comicDir = localLibraryRoot.getComicDirectory()
            ?: return Result.Refused("comic directory unavailable")
        return deleteEntryWithinLibraryDir(comicDir, url, kind = "comic")
    }

    /**
     * 在 [libraryDir]（= `root/novel` 或 `root/comic`）下，删除 [relativePath] 指向的那一个条目。
     *
     * [relativePath] 支持嵌套（`a/b/c`）：逐段下钻，只删除**最末一级**，父目录保持存在。
     *
     * ## P1-4：区分"删掉了""本来就没有""查不了"
     *
     * 下钻时必须区分三种情况，绝不能把 [UniFile.findFile] 返回 null 一律当成删除成功：
     *  - **父目录枚举成功、确实没有这一项** → [Result.AlreadyAbsent]（目标状态已达成）；
     *  - **父目录无法枚举**（SAF 授权失效 / IO 错误 / 根不可读）→ [Result.Failed]，
     *    因为我们**无法确认**目标是否还在，此时绝不能清数据库；
     *  - **目标存在** → 真正 `delete()`，false/异常 → [Result.Failed]。
     *
     * 旧实现两种 null 都返回 Deleted，调用方随即 `deleteNovel`，于是"库根暂时不可读"
     * 或"文件被改名"会把书和阅读进度一起删掉，而文件仍在磁盘上。
     */
    private fun deleteEntryWithinLibraryDir(
        libraryDir: UniFile,
        relativePath: String,
        kind: String,
    ): Result {
        val cleaned = sanitize(relativePath)
            ?: return Result.Refused("unsafe or empty path: '$relativePath'")

        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) {
            return Result.Refused("path resolves to library root itself: '$relativePath'")
        }

        // 逐段下钻；每一段都必须在"能枚举父目录"的前提下判断存在与否。
        var parent: UniFile = libraryDir
        for (index in 0 until segments.size - 1) {
            when (val lookup = findChild(parent, segments[index])) {
                is Lookup.Unreadable ->
                    // 父层查不了：可能整个库根暂时不可读，目标是否存在未知 → 不许动数据库。
                    return Result.Failed("cannot enumerate '$cleaned' at segment $index: ${lookup.reason}")
                is Lookup.Absent ->
                    // 上层目录确实不存在 → 其下的目标必然也不存在（目标状态已达成）。
                    return Result.AlreadyAbsent
                is Lookup.Present -> {
                    val next = lookup.file
                    if (!next.isDirectory) {
                        // 中途遇到文件而非目录：路径与库内结构不符，拒绝删除以免误删该文件。
                        return Result.Refused("path segment '$index' is not a directory")
                    }
                    parent = next
                }
            }
        }

        val targetName = segments.last()
        val before = findChild(parent, targetName)
        if (before !is Lookup.Present) {
            // 不存在 / 查不了：交由纯决策函数给出结论（绝不把"查不了"当成删除成功）。
            return decideOutcome(before.presence, deleteResult = null)
        }
        val target = before.file

        // 最后一道防线：目标必须真的在库目录内部，且不是库目录本身。
        if (!isInsideLibrary(target, libraryDir)) {
            return Result.Refused("target escapes library directory")
        }
        if (runCatching { target.uri == libraryDir.uri }.getOrDefault(false)) {
            return Result.Refused("refusing to delete the $kind library directory itself")
        }

        val deleteResult: Boolean? = try {
            target.delete()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "LocalFileRemover: failed to delete $kind entry '$cleaned'" }
            null
        }

        // delete() 返回 false 时**必须复核**：部分 provider 对"已经不存在"的条目也返回 false。
        // 只有复核确认"确实没了"才算成功，否则一律保留记录。
        val after = if (deleteResult == false) findChild(parent, targetName) else null

        return when (val outcome = decideOutcome(before.presence, deleteResult, after?.presence)) {
            Result.Deleted -> {
                logcat(LogPriority.INFO) { "LocalFileRemover: deleted $kind entry '$cleaned'" }
                outcome
            }
            Result.AlreadyAbsent -> {
                logcat(LogPriority.INFO) {
                    "LocalFileRemover: '$cleaned' is confirmed absent (delete()=$deleteResult)"
                }
                outcome
            }
            else -> {
                logcat(LogPriority.WARN) {
                    "LocalFileRemover: could not confirm deletion of $kind entry '$cleaned' " +
                        "(delete()=$deleteResult, after=${after?.presence})"
                }
                outcome
            }
        }
    }

    /** [findChild] 的三种结果：存在、确定不存在、查不了。 */
    private sealed interface Lookup {
        data class Present(val file: UniFile) : Lookup
        data object Absent : Lookup
        data class Unreadable(val reason: String) : Lookup

        /** 供纯决策函数使用的分类结果。 */
        val presence: Presence
            get() = when (this) {
                is Present -> Presence.PRESENT
                is Absent -> Presence.ABSENT
                is Unreadable -> Presence.UNREADABLE
            }
    }

    /**
     * 在 [parent] 下查一个子项，并**明确区分"不存在"与"查不了"**。
     *
     * `UniFile.findFile()` 自身在不同 provider 上对"不存在"和"读不到"都返回 null，
     * 所以必须再用一次目录枚举交叉验证：能枚举出目录内容、但其中没有同名项 → Absent；
     * 连目录都列不出来（SAF 授权失效、IO 错误、根不可读）→ Unreadable。
     */
    private fun findChild(parent: UniFile, name: String): Lookup {
        val direct = runCatching { parent.findFile(name) }.getOrNull()
        if (direct != null) return Lookup.Present(direct)

        // findFile 返回 null：用"能否枚举该目录"来判定究竟是"不存在"还是"查不了"。
        val entries = runCatching { parent.listFiles() }.getOrNull()
            ?: return Lookup.Unreadable("parent directory cannot be listed")
        val match = entries.firstOrNull { it.name == name }
        if (match != null) return Lookup.Present(match)

        // 目录可枚举且没有同名项 —— 但 listFiles() 在部分 provider 上会静默返回空数组
        // 表示失败。此时要求目录本身仍可 stat，才敢断言"不存在"。
        val stillDirectory = runCatching { parent.isDirectory }.getOrDefault(false)
        return if (stillDirectory) {
            Lookup.Absent
        } else {
            Lookup.Unreadable("parent directory unreadable")
        }
    }

    /**
     * 目标是否位于库目录内部（且不等于库目录自身）。
     *
     * ## 为什么不能用「URI 字符串前缀 + '/'」比对（这是真机删除被拒绝的根因）
     *
     * 库根有两种形态：
     *  - **普通文件路径**（`/storage/emulated/0/Yomik`，模拟器默认走的这条）：
     *    子项 URI 形如 `.../Yomik/comic/x.zip`，父目录 URI 后接字面 `/`，前缀比对成立。
     *  - **SAF tree uri**（`content://com.android.externalstorage.documents/tree/primary%3AYomik`，
     *    用户在「设置里选择过文件夹」后走这条）：
     *    子项 URI 形如 `.../tree/primary%3AYomik/document/primary%3AYomik%2Fcomic%2Fx.zip`，
     *    父目录 URI 形如 `.../document/primary%3AYomik%2Fcomic`。
     *    **目录分隔符在 docId 里已被编码成 `%2F`**，所以
     *    `targetUri.startsWith(libraryUri + "/")` 恒为 false
     *    → 每次删除都被判成"越界" → 用户看到「已拒绝删除，无法确认该文件属于这本书」。
     *
     * 因此这里改为**按路径段比对**：把两侧 URI 都解码后取出"条目路径"，
     * 再判断目标路径是否以库目录路径为前缀。这样两种形态都成立，
     * 且仍然拒绝真正越界的目标（例如同级目录、父目录、库目录自身）。
     */
    private fun isInsideLibrary(target: UniFile, libraryDir: UniFile): Boolean {
        val targetPath = entryPathOf(target) ?: return false
        val libraryPath = entryPathOf(libraryDir) ?: return false
        if (targetPath == libraryPath) return false
        // 必须严格位于库目录之下：以 "库路径/" 开头。
        return targetPath.startsWith(libraryPath.trimEnd('/') + "/")
    }

    /**
     * 取出一个 UniFile 的「条目路径」用于比较。
     *
     * - 文件 URI（`file:///storage/...`）：直接用解码后的 path。
     * - SAF document URI（`content://.../tree/<treeId>/document/<docId>`）：
     *   用 **docId**（已解码）作为比较基准，它天然是 `primary:Yomik/comic/x.zip`
     *   这种层级形式，父子关系可以直接用字符串前缀判断。
     *
     * 返回 null 表示无法解析 —— 调用方必须按"不可信"处理（拒绝删除）。
     */
    private fun entryPathOf(file: UniFile): String? {
        val uri = runCatching { file.uri }.getOrNull() ?: return null
        return try {
            val raw = uri.toString()
            if (raw.startsWith("content://")) {
                // 取最后一个 /document/ 之后的部分作为 docId，并做一次 URL 解码，
                // 得到 "primary:Yomik/comic/x.zip" 这样的真实层级。
                val marker = "/document/"
                val idx = raw.lastIndexOf(marker)
                if (idx < 0) return null
                val docId = raw.substring(idx + marker.length)
                // 去掉可能的 query/fragment（docId 本身不含它们，但防御性处理）
                val clean = docId.substringBefore('?').substringBefore('#')
                java.net.URLDecoder.decode(clean, "UTF-8").trimEnd('/')
            } else {
                // file:// 或其它：直接解出 path 段。
                uri.path?.trimEnd('/')
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 路径合法性校验：拒绝空路径、绝对路径、任何 `..` 段、以及只由分隔符构成的路径。
     * 返回去掉首尾分隔符的规范路径；非法返回 null。
     *
     * 放在 companion 里做成**纯函数**，可用普通 JVM 单测覆盖全部边界，
     * 不需要设备/真实文件系统。
     */
    internal fun sanitize(relativePath: String): String? = sanitizeRelativePath(relativePath)

    companion object {

        /**
         * **删除结果的唯一判定规则**（P1-4 的核心，纯函数，JVM 单测完整覆盖）。
         *
         * @param before 删除前目标的存在性。
         * @param deleteResult `null` 表示"没有执行删除"（目标不存在或查不了）；
         *   `true`/`false` 是 `UniFile.delete()` 的返回值。
         * @param after 删除后的存在性复核，仅在 `deleteResult == false` 时提供。
         *
         * 规则表（**关键：任何"无法确认"都必须落在 [Result.Failed]**）：
         *
         * | before     | deleteResult | after      | 结果               |
         * |------------|--------------|------------|--------------------|
         * | ABSENT     | —            | —          | AlreadyAbsent      |
         * | UNREADABLE | —            | —          | Failed（保留记录） |
         * | PRESENT    | true         | —          | Deleted            |
         * | PRESENT    | false        | ABSENT     | AlreadyAbsent      |
         * | PRESENT    | false        | PRESENT    | Failed（文件还在） |
         * | PRESENT    | false        | UNREADABLE | Failed（无法确认） |
         * | PRESENT    | null(异常)   | —          | Failed             |
         *
         * 旧实现把"before = 查不到"直接当成 Deleted，于是库根暂时不可读或文件被改名时
         * 会把书与阅读进度一起删掉 —— 这条规则表就是那次数据丢失的防线。
         */
        fun decideOutcome(
            before: Presence,
            deleteResult: Boolean?,
            after: Presence? = null,
        ): Result {
            if (deleteResult == null) {
                return when (before) {
                    Presence.ABSENT -> Result.AlreadyAbsent
                    Presence.UNREADABLE -> Result.Failed("cannot confirm the target exists")
                    // 未提供删除结果却声称目标存在：调用方逻辑有误，按失败处理（不可清库）。
                    Presence.PRESENT -> Result.Failed("target present but no delete was attempted")
                }
            }

            if (before != Presence.PRESENT) {
                // 没确认存在就"删"了，无法证明我们删的是这本书自己的文件。
                return Result.Failed("target was not confirmed present before deletion")
            }

            if (deleteResult) return Result.Deleted

            return when (after) {
                Presence.ABSENT -> Result.AlreadyAbsent
                Presence.PRESENT -> Result.Failed("delete() returned false and the target is still present")
                Presence.UNREADABLE -> Result.Failed("delete() returned false and existence cannot be verified")
                null -> Result.Failed("delete() returned false and was not verified")
            }
        }

        /**
         * 路径合法性校验（纯函数）：拒绝空路径、绝对路径、任何 `..` 段、以及只由分隔符构成的路径。
         * 返回去掉首尾分隔符的规范路径；非法返回 null。
         */
        internal fun sanitizeRelativePath(relativePath: String): String? {
            val trimmed = relativePath.trim()
            if (trimmed.isEmpty()) return null
            // 绝对路径 / Scheme（content://、file://）一律拒绝：库内条目只能是相对路径。
            if (trimmed.startsWith('/') || trimmed.startsWith('\\')) return null
            if (trimmed.contains("://")) return null

            val segments = trimmed.split('/', '\\')
            if (segments.any { it == ".." }) return null
            val cleaned = segments.filter { it.isNotEmpty() && it != "." }
            if (cleaned.isEmpty()) return null

            return cleaned.joinToString("/")
        }

        /** 供 UI/VM 复用的拒绝原因（避免把内部字符串直接抛给用户）。 */
        fun Result.userMessage(): String = when (this) {
            Result.Deleted -> "deleted"
            Result.AlreadyAbsent -> "already absent"
            is Result.Refused -> "refused: $reason"
            is Result.Failed -> "failed: $reason"
        }
    }
}
