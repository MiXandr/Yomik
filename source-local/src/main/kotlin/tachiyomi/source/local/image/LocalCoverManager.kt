package tachiyomi.source.local.image

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.File
import java.io.InputStream

private const val DEFAULT_COVER_NAME = "cover.jpg"

class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    fun find(mangaUrl: String): UniFile? {
        // 单文件漫画（url 指向 zip 等）没有“漫画目录”，封面在 app 私有缓存，
        // 这里同样返回缓存封面，保证浏览/详情路径与书架拿到同一个封面。
        val dir = fileSystem.getMangaDirectory(mangaUrl) ?: return null
        if (!dir.isDirectory) {
            val cacheFile = singleFileCoverFile(mangaUrl)
            return if (cacheFile.exists()) UniFile.fromFile(cacheFile) else null
        }
        return dir.listFiles().orEmpty()
            // Get all file whose names start with "cover"
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            // P1-6: 排除 macOS 的 `._cover.jpg`（AppleDouble，扩展名像图片但内容不是）
            .filterNot { isJunkEntryName(it.name) }
            // Get the first actual image
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
    }

    fun update(
        manga: SManga,
        inputStream: InputStream,
    ): UniFile? {
        val entry = fileSystem.getMangaDirectory(manga.url)
        if (entry == null) {
            inputStream.close()
            return null
        }
        if (entry.isDirectory) {
            // 目录漫画（原生）：封面写入 <manga目录>/cover.jpg，URI 由 UniFile 提供。
            val targetFile = find(manga.url) ?: entry.createFile(DEFAULT_COVER_NAME)!!
            inputStream.use { input ->
                targetFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
            DiskUtil.createNoMediaFile(entry, context)
            manga.thumbnail_url = targetFile.uri.toString()
            return targetFile
        }
        // 单文件漫画（如根目录 0.zip）：没有可写封面文件的漫画目录，
        // 封面写入 app 私有缓存（cacheDir/local_covers/<hash>.jpg），
        // thumbnail_url 用 file:// URI（Coil 可直接加载，NovelCover 同款路径）。
        val file = singleFileCoverFile(manga.url)
        inputStream.use { input ->
            file.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        manga.thumbnail_url = Uri.fromFile(file).toString()
        return null
    }

    /** 单文件漫画的私有封面缓存文件（按 mangaUrl 稳定寻址）。 */
    private fun singleFileCoverFile(mangaUrl: String): File {
        val dir = File(context.cacheDir, SINGLE_FILE_COVER_DIR).apply {
            if (!exists()) mkdirs()
        }
        val safe = mangaUrl
            .replace('/', '_')
            .replace('\\', '_')
            .take(80)
        return File(dir, "${safe}_${mangaUrl.hashCode().toUInt().toString(16)}.jpg")
    }

    private companion object {
        const val SINGLE_FILE_COVER_DIR = "local_covers"
    }
}
