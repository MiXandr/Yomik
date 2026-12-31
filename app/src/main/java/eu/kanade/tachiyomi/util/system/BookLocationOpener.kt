package eu.kanade.tachiyomi.util.system

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.storage.getUriCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.LocalLibraryRoot
import tachiyomi.i18n.MR
import androidx.compose.material3.SnackbarHostState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * 「打开文件所在位置」的**唯一实现**（小说 / 本地漫画共用，0.0.5-3）。
 *
 * ## 旧实现为什么偶尔打不开
 *
 *  - 默认库根是 `file:///storage/emulated/0/Yomik`（[LocalLibraryRoot] 的回退值），旧代码直接把
 *    `target.uri`（file:// URI）放进发往其它应用的 `ACTION_VIEW` Intent。Android 7+ 的
 *    `Intent.prepareToLeaveProcess()` 会抛 `FileUriExposedException`；它被外层空 catch 吞掉后
 *    只是弹一句泛化的「无法打开所在位置」。SAF 根（content://）时又可能没有应用接收该 MIME。
 *  - 没有检查目标是否仍存在、没有判断是否有应用可接收 Intent，失败原因无法区分。
 *
 * ## 现在的行为
 *
 *  1. 严格解析条目：`root/<novel|comic>/<relativePath>`，拒绝 `..`/越界路径；不存在 → [OpenBookLocationResult.NotFound]。
 *  2. **优先直接定位到系统文件管理器**：把条目所在目录（文件取其父目录、目录漫画取自身）
 *     映射成 ExternalStorageProvider 的 document URI（`primary:Yomik/novel/...`）。DocumentsUI
 *     能识别这种 URI 并直接打开到该目录；而 app 自己的 FileProvider content:// URI 会被
 *     DocumentsUI 当作未知文档、退回默认的 Downloads 页面（0.0.5-3 模拟器实测）。
 *  3. 根不是外部存储（第三方 SAF 提供方 / 无法映射）或没有文件管理器接收时，回退到旧路径：
 *     文件 scheme 一律经 app 的 [FileProvider] 转成带临时读权限的 content:// URI（provider_paths
 *     只暴露 `Yomik/novel/` 与 `Yomik/comic/` 两个窄目录）；SAF 根保持 content:// 并授予读权限。
 *     优先打开条目本身；失败（没有应用接收）时对文件再尝试其所在目录。
 *  4. 依次尝试解析出的 MIME 与通用兜底 MIME；全部失败返回 [OpenBookLocationResult.NoHandler]，
 *     调用方按结果给出明确提示 —— 绝不静默、绝不崩溃。
 */
sealed interface OpenBookLocationResult {
    /** 已成功把 Intent 交给系统（或至少有一个应用接受）。 */
    data object Opened : OpenBookLocationResult

    /** 书籍条目不存在（被移动/删除）或根不可用下的路径无效。 */
    data object NotFound : OpenBookLocationResult

    /** 条目存在，但没有任何应用可以接收打开它的 Intent。 */
    data object NoHandler : OpenBookLocationResult

    /** 库根不可用或解析过程中出现异常。 */
    data object Failed : OpenBookLocationResult
}

/**
 * 在 [root] 的 [libraryDir]（`novel` 或 `comic`）下解析 [relativePath] 指向的条目。
 * 路径越界、条目不存在或读取异常一律返回 `null`。
 */
fun resolveBookEntry(root: UniFile?, libraryDir: String, relativePath: String): UniFile? {
    if (root == null || libraryDir.isBlank()) return null
    val segments = relativePath
        .split('/', '\\')
        .filter { it.isNotBlank() }
    if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
    return try {
        var current = root.findFile(libraryDir) ?: return null
        for (segment in segments) {
            current = current.findFile(segment) ?: return null
        }
        current.takeIf { it.exists() }
    } catch (e: Exception) {
        logWarn(e) { "resolveBookEntry failed for dir=$libraryDir" }
        null
    }
}

/** 顶层函数没有接收者；项目里的 logcat 是 Any 的扩展，这里用 Unit 作为接收者复用同一套脱敏日志。 */
private inline fun logWarn(e: Throwable, message: () -> String) {
    Unit.logcat(LogPriority.WARN, e, message)
}

/** 打开小说或本地漫画条目的文件/目录；路径相对 [libraryDir]（`novel`/`comic`）。 */
fun openBookLocation(
    context: Context,
    root: UniFile?,
    libraryDir: String,
    relativePath: String,
): OpenBookLocationResult {
    if (root == null) return OpenBookLocationResult.Failed
    val target = try {
        resolveBookEntry(root, libraryDir, relativePath)
    } catch (e: Exception) {
        logWarn(e) { "openBookLocation: resolve failed" }
        null
    } ?: return OpenBookLocationResult.NotFound

    val isFile = try {
        target.isFile
    } catch (_: Exception) {
        false
    }
    // 「打开所在位置」：优先让系统文件管理器直接定位到所在目录。
    val locationUri = runCatching { externalStorageDirectoryUri(context, target, isFile) }.getOrNull()
    if (locationUri != null &&
        launchView(context, locationUri, MIME_DOCUMENT_DIRECTORY, grantRead = false)
    ) {
        return OpenBookLocationResult.Opened
    }
    val candidates = buildList {
        add(target)
        if (isFile) {
            runCatching { target.parentFile }.getOrNull()?.let { add(it) }
        }
    }
    for (entry in candidates) {
        if (tryOpenEntry(context, entry)) return OpenBookLocationResult.Opened
    }
    return OpenBookLocationResult.NoHandler
}

private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private const val MIME_DOCUMENT_DIRECTORY = "vnd.android.document/directory"

/**
 * 把条目所在目录映射为 ExternalStorageProvider 的 document URI；无法映射（非外部存储根、
 * 非 ExternalStorageProvider 的 SAF 提供方、路径在卷之外）返回 null，由调用方回退。
 *
 * @param isFile 条目是文件时取它的父目录作为「所在位置」。
 */
internal fun externalStorageDirectoryUri(context: Context, entry: UniFile, isFile: Boolean): Uri? {
    val uri = runCatching { entry.uri }.getOrNull() ?: return null
    val documentId = when (uri.scheme?.lowercase()) {
        "content" -> {
            if (uri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
            val raw = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            if (isFile) parentDocumentId(raw) else raw
        }
        "file" -> {
            val file = runCatching { entry.filePath }.getOrNull()?.let(::File)
                ?: uri.path?.let(::File)
                ?: return null
            val dir = if (isFile) file.parentFile else file
            dir?.let { externalStorageDocumentId(context, it) }
        }
        else -> null
    } ?: return null
    return runCatching {
        DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, documentId)
    }.getOrNull()
}

/** 目录 [dir] 在外部存储卷内的 document id（`primary:relative/path`）；不在任何卷内返回 null。 */
internal fun externalStorageDocumentId(context: Context, dir: File): String? {
    val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null
    val volumes = runCatching {
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        manager?.storageVolumes.orEmpty()
    }.getOrDefault(emptyList())
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        for (volume in volumes) {
            val volumeDir = runCatching { volume.directory }.getOrNull() ?: continue
            val rel = relativePathInside(volumeDir, canonicalDir) ?: continue
            // 主卷的 uuid 为 null；可移动卷（SD 卡）的 uuid 就是 ExternalStorageProvider 的卷 id。
            val volumeId = volume.uuid ?: "primary"
            return "$volumeId:$rel"
        }
    }
    // API < 30：至少支持主外部存储（minSdk 26）。
    val rel = relativePathInside(Environment.getExternalStorageDirectory(), canonicalDir) ?: return null
    return "primary:$rel"
}

/** [target] 位于 [base] 之内时返回 `/` 分隔的相对路径（base 自身返回空串），否则 null。 */
internal fun relativePathInside(base: File, target: File): String? {
    val basePath = runCatching { base.canonicalPath }.getOrNull() ?: return null
    val targetPath = runCatching { target.canonicalPath }.getOrNull() ?: return null
    if (targetPath == basePath) return ""
    val prefix = if (basePath.endsWith(File.separator)) basePath else basePath + File.separator
    if (!targetPath.startsWith(prefix)) return null
    return targetPath.removePrefix(prefix).replace(File.separatorChar, '/')
}

/** `primary:Yomik/comic/Book/01.png` → `primary:Yomik/comic/Book`；没有父目录时返回 null。 */
internal fun parentDocumentId(documentId: String): String? {
    val colon = documentId.indexOf(':')
    if (colon < 0) return null
    val volume = documentId.substring(0, colon)
    val path = documentId.substring(colon + 1)
    val slash = path.lastIndexOf('/')
    if (slash <= 0) return null
    return "$volume:${path.substring(0, slash)}"
}

private fun tryOpenEntry(context: Context, entry: UniFile): Boolean {
    val uri = runCatching { entry.uri }.getOrNull() ?: return false
    val isDir = runCatching { entry.isDirectory }.getOrDefault(false)
    return when (uri.scheme?.lowercase()) {
        "content" -> {
            val resolved = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?: runCatching { entry.type }.getOrNull()
            val types = buildMimeCandidates(resolved, isDir)
            types.any { mime -> launchView(context, uri, mime) }
        }
        "file" -> {
            val file = runCatching { entry.filePath }.getOrNull()?.let(::File)
                ?: uri.path?.let(::File)
                ?: return false
            // file:// URI 不能直接跨应用传递（Android 7+ 抛 FileUriExposedException）；
            // 走本应用的 FileProvider 生成临时授权的 content:// URI。
            val contentUri = runCatching { file.getUriCompat(context) }.getOrNull() ?: return false
            val resolved = runCatching { context.contentResolver.getType(contentUri) }.getOrNull()
            val types = buildMimeCandidates(resolved, isDir)
            types.any { mime -> launchView(context, contentUri, mime) }
        }
        else -> false
    }
}

private fun buildMimeCandidates(resolved: String?, isDirectory: Boolean): List<String> {
    val clean = resolved?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
    return if (isDirectory) {
        // SAF 目录通常是 vnd.android.document/directory；不少第三方文件管理器只认 resource/folder。
        listOfNotNull(clean, "vnd.android.document/directory", "resource/folder", "*/*").distinct()
    } else {
        listOfNotNull(clean, "*/*").distinct()
    }
}

private fun launchView(
    context: Context,
    uri: Uri,
    mimeType: String,
    grantRead: Boolean = true,
): Boolean {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        if (grantRead) {
            // 外部查看器只需要读取；不授予写权限。
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uri.scheme == "content") {
                // ClipData 让临时授权在部分文件管理器/解析器上也能传递。
                clipData = ClipData.newRawUri("", uri)
            }
        }
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        logWarn(e) { "openBookLocation: no permission to view ${uri.scheme}" }
        false
    } catch (e: Exception) {
        logWarn(e) { "openBookLocation: startActivity failed ${uri.scheme}" }
        false
    }
}

/**
 * 从界面调用「打开文件所在位置」并在失败时用 Snackbar 给出**明确**原因（不静默）。
 * 小说详情与本地漫画详情共用这一入口。
 */
fun openBookLocationWithFeedback(
    context: Context,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    libraryDir: String,
    relativePath: String,
) {
    val root = runCatching { Injekt.get<LocalLibraryRoot>().getRoot() }.getOrNull()
    val result = runCatching { openBookLocation(context, root, libraryDir, relativePath) }
        .getOrElse { OpenBookLocationResult.Failed }
    if (result == OpenBookLocationResult.Opened) return
    val message = when (result) {
        OpenBookLocationResult.NotFound -> context.stringResource(MR.strings.open_location_not_found)
        OpenBookLocationResult.NoHandler -> context.stringResource(MR.strings.open_location_no_app)
        else -> context.stringResource(MR.strings.novel_open_location_failed)
    }
    scope.launch { snackbarHostState.showSnackbar(message) }
}
