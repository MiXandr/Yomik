package eu.kanade.tachiyomi.data.local

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.hippo.unifile.UniFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.i18n.MR
import java.util.UUID

/**
 * F08: imports user-selected local files into the current library root and leaves all parsing and
 * indexing to the existing scanners. Source files are only read; they are never moved or deleted.
 */
class LocalFileImporter(
    private val context: Context,
    private val root: LocalLibraryRoot,
) {
    enum class Target { NOVEL, COMIC }

    data class Summary(
        val imported: Int = 0,
        val duplicates: Int = 0,
        val unsupported: Int = 0,
        val failed: Int = 0,
        val rootUnavailable: Boolean = false,
    ) {
        val hasOutcome: Boolean
            get() = imported + duplicates + unsupported + failed > 0 || rootUnavailable
    }

    suspend fun importDocuments(uris: List<Uri>, target: Target): Summary = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext Summary()
        val dir = when (target) {
            Target.NOVEL -> root.ensureDirectories().novelDir
            Target.COMIC -> root.ensureDirectories().comicDir
        } ?: return@withContext Summary(rootUnavailable = true)

        val allowed = when (target) {
            Target.NOVEL -> LocalImportRules.NOVEL_EXTENSIONS
            Target.COMIC -> LocalImportRules.COMIC_EXTENSIONS
        }
        var imported = 0
        var duplicates = 0
        var unsupported = 0
        var failed = 0
        for (uri in uris) {
            val name = LocalImportRules.sanitizeName(displayName(uri))
            if (name == null || LocalImportRules.extensionOf(name) !in allowed) {
                unsupported++
                continue
            }
            if (dir.findFile(name) != null) {
                duplicates++
                continue
            }
            when (copyDocument(uri, dir, name)) {
                CopyResult.COPIED -> imported++
                CopyResult.DUPLICATE -> duplicates++
                CopyResult.FAILED -> failed++
            }
        }
        Summary(imported = imported, duplicates = duplicates, unsupported = unsupported, failed = failed)
    }

    suspend fun importComicFolder(treeUri: Uri): Summary = withContext(Dispatchers.IO) {
        val treeUriString = treeUri.toString()
        if (treeUriString == root.getRootUri() || treeUriString == root.getComicDirectory()?.uri?.toString()) {
            // Selecting the library root or comic/ itself would copy the library into itself.
            return@withContext Summary(unsupported = 1)
        }
        val dir = root.ensureDirectories().comicDir ?: return@withContext Summary(rootUnavailable = true)
        val source = runCatching { UniFile.fromUri(context, treeUri) }.getOrNull()
            ?.takeIf { it.exists() && it.isDirectory }
            ?: return@withContext Summary(failed = 1)
        val rawName = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri).substringAfterLast(':').substringAfterLast('/')
        }.getOrNull() ?: source.name.orEmpty()
        val name = LocalImportRules.sanitizeName(rawName) ?: return@withContext Summary(failed = 1)
        if (dir.findFile(name) != null) return@withContext Summary(duplicates = 1)
        if (!containsSupportedContent(source, 0)) return@withContext Summary(unsupported = 1)

        val staging = dir.createDirectory(".yomik-import-${UUID.randomUUID()}")
            ?: return@withContext Summary(failed = 1)
        val copied = runCatching { copyTree(source, staging, 0) }.getOrDefault(false)
        if (!copied || dir.findFile(name) != null || !staging.renameTo(name)) {
            deleteRecursively(staging)
            return@withContext Summary(
                duplicates = if (dir.findFile(name) != null) 1 else 0,
                failed = if (dir.findFile(name) == null) 1 else 0,
            )
        }
        Summary(imported = 1)
    }

    private fun copyDocument(uri: Uri, dir: UniFile, name: String): CopyResult {
        val staging = dir.createFile(".yomik-import-${UUID.randomUUID()}.part") ?: return CopyResult.FAILED
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return CopyResult.FAILED
            var bytes = 0L
            input.use { source ->
                val output = staging.openOutputStream() ?: return CopyResult.FAILED
                output.use { destination ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        destination.write(buffer, 0, read)
                        bytes += read
                    }
                }
            }
            if (bytes <= 0L) {
                deleteRecursively(staging)
                return CopyResult.FAILED
            }
            if (dir.findFile(name) != null) {
                deleteRecursively(staging)
                return CopyResult.DUPLICATE
            }
            if (staging.renameTo(name)) {
                CopyResult.COPIED
            } else {
                deleteRecursively(staging)
                CopyResult.FAILED
            }
        } catch (_: Exception) {
            deleteRecursively(staging)
            CopyResult.FAILED
        }
    }

    private fun deleteRecursively(file: UniFile) {
        runCatching {
            if (file.isDirectory) {
                file.listFiles()?.forEach { child -> deleteRecursively(child) }
            }
            file.delete()
        }
    }

    private fun copyTree(source: UniFile, destination: UniFile, depth: Int): Boolean {
        if (depth > MAX_TREE_DEPTH) return false
        val children = source.listFiles()?.toList() ?: return false
        for (child in children) {
            val name = child.name?.takeIf { it.isNotBlank() && !it.startsWith(".yomik-import-") } ?: continue
            if (child.isDirectory) {
                val newDir = destination.createDirectory(name) ?: return false
                if (!copyTree(child, newDir, depth + 1)) return false
            } else {
                val target = destination.createFile(name) ?: return false
                val input = child.openInputStream() ?: return false
                input.use { sourceStream ->
                    val output = target.openOutputStream() ?: return false
                    output.use { sourceStream.copyTo(it, 64 * 1024) }
                }
            }
        }
        return true
    }

    private fun containsSupportedContent(dir: UniFile, depth: Int): Boolean {
        if (depth > MAX_TREE_DEPTH) return false
        val children = runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty()
        return children.any { child ->
            LocalImportRules.isSupportedFolderFileName(child.name) ||
                (child.isDirectory && containsSupportedContent(child, depth + 1))
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    fun summaryMessage(summary: Summary): String = when {
        summary.rootUnavailable -> context.stringResource(MR.strings.import_error_no_library)
        else -> context.stringResource(
            MR.strings.import_result_summary,
            summary.imported,
            summary.duplicates,
            summary.unsupported,
            summary.failed,
        )
    }

    private enum class CopyResult { COPIED, DUPLICATE, FAILED }

    companion object {
        const val MAX_TREE_DEPTH = 32
    }
}
