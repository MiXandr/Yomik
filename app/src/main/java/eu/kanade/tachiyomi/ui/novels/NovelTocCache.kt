package eu.kanade.tachiyomi.ui.novels

import android.content.Context
import eu.kanade.tachiyomi.data.novel.epub.NovelTocNode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 磁盘持久化的主页目录树缓存：详情页打开时**首帧同步读取**，树形目录立刻渲染，
 * 不出现"正在加载目录…"的空窗。首次构建后写入；再次进入（含冷启动/换进程）直接命中。
 *
 * 校验键为 (fileSize, lastModified) 指纹：文件被修改（size/mtime 变化）后缓存自动失效，
 * 由后台重新解析覆盖。缓存文件放 cacheDir（可随时清除，不影响任何用户数据）。
 */
object NovelTocCache {

    /** 可序列化的目录节点（与 [NovelTocNode] 字段一一对应）。 */
    @Serializable
    data class CachedNode(
        val title: String,
        val href: String? = null,
        val chapterIndex: Int? = null,
        val children: List<CachedNode> = emptyList(),
        val path: String,
    )

    /** 可序列化的叶子目标（与主页目录行点击目标对应）。 */
    @Serializable
    data class CachedLeaf(
        val title: String,
        val href: String? = null,
        val chapterId: Long? = null,
    )

    /** 缓存内容：树 + 叶子 + 文件指纹。 */
    @Serializable
    data class CachedToc(
        val fingerprint: String,
        val tree: List<CachedNode>,
        val leaves: List<CachedLeaf>,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 指纹 = "size:lastModified"，与进程内 TOC 缓存键同源。 */
    fun fingerprint(size: Long, lastModified: Long): String = "$size:$lastModified"

    private fun cacheFile(context: Context, novelId: Long): File =
        File(context.cacheDir, "novel_toc_cache").apply { mkdirs() }
            .resolve("$novelId.json")

    /** 读取缓存；无缓存/解析失败返回 null。 */
    fun read(context: Context, novelId: Long): CachedToc? {
        return try {
            val f = cacheFile(context, novelId)
            if (!f.exists()) return null
            val text = f.readText()
            if (text.isBlank()) {
                f.delete()
                return null
            }
            json.decodeFromString<CachedToc>(text)
        } catch (_: Exception) {
            null
        }
    }

    /** 写入缓存（原子替换，避免并发读半文件）。 */
    fun write(context: Context, novelId: Long, toc: CachedToc) {
        try {
            val f = cacheFile(context, novelId)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(json.encodeToString(CachedToc.serializer(), toc))
            if (!tmp.renameTo(f)) {
                // rename 失败（跨设备/被占用）时回退直接覆盖。
                if (f.exists()) f.delete()
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
            // 缓存写失败只损失"下次秒开"，不影响本次显示。
        }
    }

    /** 清空单本缓存（重扫删除书后调用）。 */
    fun invalidate(context: Context, novelId: Long) {
        try {
            cacheFile(context, novelId).delete()
        } catch (_: Exception) {
        }
    }

    // --- 转换 ---

    fun toCachedNode(node: NovelTocNode): CachedNode = CachedNode(
        title = node.title,
        href = node.href,
        chapterIndex = node.chapterIndex,
        children = node.children.map(::toCachedNode),
        path = node.path,
    )

    fun toNode(cached: CachedNode): NovelTocNode = NovelTocNode(
        title = cached.title,
        href = cached.href,
        chapterIndex = cached.chapterIndex,
        children = cached.children.map(::toNode),
        path = cached.path,
    )
}
