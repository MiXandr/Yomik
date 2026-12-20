package eu.kanade.presentation.novel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import com.hippo.unifile.UniFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tachiyomi.domain.novel.model.Novel
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Renders a novel cover from a `cover.*` file inside a directory novel or from the extracted EPUB
 * cover cache, falling back to a unified default cover.
 *
 * Decoded bitmaps are kept in a small LRU ([coverBitmapCache]) so scrolling the shelf never
 * re-decodes an already-seen cover, and [prefetchNovelCovers] warms the cache right after a scan so
 * the first scroll doesn't stall on image decode.
 *
 * ## URI 解析不在主线程（滚动性能）
 *
 * 旧实现把 `resolveCover`（SAF `findFile` 链，含 `UniFile.fromUri`）直接放在组合期的
 * `remember { }` 里跑：URI 缓存（256 条 LRU）未命中时，每个新组合的条目都要在**主线程**
 * 付 1~10ms 的 ContentResolver 往返，大书库滚动/预热线程还没跑完时反复触发——书架滚动
 * 掉帧随书库规模恶化的来源之一。现在：内存缓存命中走同步快路径（零 IO，当帧渲染）；
 * 未命中才在 IO 线程解析，完成后重组显示（短暂占位）。
 */
@Composable
fun NovelCover(
    novel: Novel,
    rootUri: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // ① 同步快路径：只读进程内 URI 缓存（纯内存），命中时与旧实现一样当帧直接渲染。
    val initialSource = remember(novel.coverPath, rootUri) {
        peekCoverUri(context, rootUri, novel)
    }
    var resolvedSource by remember(novel.coverPath, rootUri) { mutableStateOf(initialSource) }

    // ② 未命中 → IO 线程解析，完成后重组。已知无封面（缓存过 null）时同样快速返回 null，
    //    不会反复走 SAF；coverPath 为 null 时根本不启动解析。
    LaunchedEffect(novel.coverPath, rootUri) {
        if (novel.coverPath != null && resolvedSource == null) {
            resolvedSource = withContext(Dispatchers.IO) { resolveCover(context, rootUri, novel) }
        }
    }

    // Memory-cache key is the SOURCE cover URI (matches the prefetch/thumb cache); the Coil model is
    // the small disk thumbnail when one exists, so a cold-scroll cache miss reads a few KB instead
    // of the full source cover.
    val cacheKey = resolvedSource?.toString()
    val cached = cacheKey?.let { synchronized(coverBitmapCache) { coverBitmapCache[it] } }
    // `displayUriCached` does a disk `exists()` check on its first visit. Never run that on the
    // main thread: a memory hit is read synchronously above, otherwise resolve it on IO and let
    // the existing default cover show until the ready thumbnail arrives.
    var displayUri by remember(novel.coverPath, rootUri) {
        mutableStateOf(resolvedSource?.let(::peekDisplayUri))
    }
    LaunchedEffect(resolvedSource) {
        val source = resolvedSource
        if (source != null && displayUri == null) {
            displayUri = withContext(Dispatchers.IO) { displayUriCached(context, source) }
        }
    }

    when {
        cached != null -> Image(
            bitmap = cached,
            contentDescription = novel.title,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Low,
        )
        displayUri != null -> Box(modifier = modifier) {
            // Keep the same default cover underneath while Coil loads (and if it fails), but use
            // the non-subcomposing AsyncImage so the shelf does not build a subcomposition per row.
            DefaultNovelCover(novel.title, Modifier.matchParentSize())
            AsyncImage(
                model = displayUri,
                contentDescription = novel.title,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        }
        else -> DefaultNovelCover(novel.title, modifier)
    }
}

/**
 * 只读内存的封面 URI 快查：命中返回已解析的 uri（含"已知不存在"的 null 缓存判定交给调用方
 * 的异步路径），未命中返回 null 且**不做任何文件系统/SAF 访问**。
 */
internal fun peekCoverUri(context: Context, rootUri: String, novel: Novel): Uri? {
    val coverPath = novel.coverPath ?: return null
    val key = "$rootUri\u0000$coverPath"
    return synchronized(coverUriCache) { coverUriCache[key] }
}

/**
 * 「源封面 uri → 显示用 uri（磁盘缩略图优先）」的记忆化映射。
 *
 * 每个源 uri 只在首次访问时 stat 一次磁盘（`thumb.exists()`），之后全部走内存——旧实现
 * 每次**重组**都重新 stat 一次（组合期主线程 IO），滚动一次书架对同一封面重复付几十次。
 * 有界 LRU，防止大书库无限增长。
 */
private val displayUriMemo = object : LinkedHashMap<Uri, Uri?>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uri, Uri?>?): Boolean = size > 512
}

private fun peekDisplayUri(source: Uri): Uri? = synchronized(displayUriMemo) { displayUriMemo[source] }

/** 返回 [source] 的显示 uri：命中缩略图缓存则用缩略图，否则用源封面。结果按 uri 记忆化。 */
private fun displayUriCached(context: Context, source: Uri): Uri {
    val memoized = synchronized(displayUriMemo) { displayUriMemo[source] }
    if (memoized != null) return memoized
    val resolved = resolveDisplayUri(context, source)
    synchronized(displayUriMemo) { displayUriMemo[source] = resolved }
    return resolved
}

/**
 * Returns the decoded cover bitmap for [novel] from the in-memory LRU, or null (caller shows a
 * placeholder). Used by the native RecyclerView shelf so scrolling draws cached bitmaps directly
 * (no Coil / decode / upload on the scroll path).
 */
internal fun coverBitmapFor(context: Context, rootUri: String, novel: Novel): ImageBitmap? {
    val key = resolveCover(context, rootUri, novel)?.toString() ?: return null
    synchronized(coverBitmapCache) { coverBitmapCache[key] }?.let { return it }
    // Fallback: the tiny disk thumbnail (written by loadThumb at prefetch/scan time). The memory
    // LRU's byte budget only holds ~17 of the full-size 400x600 covers, so on large shelves the
    // prefetch pass evicts the first-screen keys and the pure-cache binder would otherwise show
    // placeholders. Reading the ~2KB thumb on a bind miss (~2-4ms) keeps every valid cover visible
    // regardless of library size, without unbounded memory.
    val thumb = File(File(context.cacheDir, THUMB_DIR), "thumb_${key.hashCode()}.jpg")
    if (thumb.exists() && thumb.length() > 0) {
        val bmp = runCatching { BitmapFactory.decodeFile(thumb.absolutePath)?.asImageBitmap() }.getOrNull()
        if (bmp != null) {
            synchronized(coverBitmapCache) { coverBitmapCache[key] = bmp }
            return bmp
        }
    }
    return null
}

/**
 * Prefers the small disk thumbnail (created at scan/prefetch time) over the source cover, so Coil
 * decodes a ~1KB thumbnail instead of the possibly multi-MB source image on a cold scroll.
 */
private fun resolveDisplayUri(context: Context, source: Uri): Uri {
    val thumb = File(File(context.cacheDir, THUMB_DIR), "thumb_${source.toString().hashCode()}.jpg")
    return if (thumb.exists() && thumb.length() > 0) Uri.fromFile(thumb) else source
}

/**
 * Warms the decoded-cover cache for every novel on the shelf (not just the first screenful):
 * memory -> disk thumbnail (so a later app open reads the tiny thumb instead of re-decoding the
 * source cover) -> decode the source cover as a last resort. All work happens on [Dispatchers.IO]
 * with small pauses between decodes so the UI thread is never blocked.
 */
internal suspend fun prefetchNovelCovers(context: Context, rootUri: String, novels: List<Novel>) {
    if (rootUri.isBlank() || novels.isEmpty()) return
    // ## 性能修复：`resolveCover` 必须在 IO 上跑
    //
    // 旧实现把 `novels.mapNotNull { resolveCover(...) }` 写在 `withContext(IO)` **之前**，
    // 而调用方是 `LaunchedEffect`（组合上下文 = Main）。`resolveCover` 内部在缓存未命中时
    // 走 `UniFile.fromUri` + 逐段 `findFile`（SAF 下每段都是一次 ContentResolver 往返），
    // 于是**整库的 SAF 查询压在主线程**上。
    //
    // 雪上加霜：它的 URI 缓存上限是 256，书库更大时每轮必然全 miss；而调用方的 key
    // （`NovelLibraryScreen.novelCoverSignature()`）是按**当前排序顺序**拼接的，
    // 所以改排序方向、切分类页签、输入搜索词都会让 key 变化 → 整轮重跑。
    // 三者叠加就是"小说书架滚动/操作明显不跟手"的直接来源。
    //
    // 现在把"解析 + 解码"整体放进 IO：主线程只负责提交这个挂起调用。
    withContext(Dispatchers.IO) {
        val targets = novels.mapNotNull { resolveCover(context, rootUri, it)?.toString() }
        if (targets.isEmpty()) return@withContext
        // If every cover is already in the memory cache, do nothing. This makes the shelf's
        // LaunchedEffect(novels) cheap on sort/filter/search changes, which re-fire with the same
        // cover set and previously triggered a full decode pass each time.
        val allCached = targets.all { synchronized(coverBitmapCache) { coverBitmapCache.containsKey(it) } }
        if (allCached) return@withContext
        // 首屏优先：先解码可见的前 ~12 本（无间停，让首屏封面尽快出现），
        // 其余后台慢慢补齐（每张之间让出，避免与 UI 的 IO 竞争）。
        for (key in targets.take(FIRST_SCREEN_COVERS)) {
            if (synchronized(coverBitmapCache) { coverBitmapCache.containsKey(key) }) continue
            loadThumb(context, key, Uri.parse(key))
        }
        for (key in targets.drop(FIRST_SCREEN_COVERS)) {
            if (synchronized(coverBitmapCache) { coverBitmapCache.containsKey(key) }) continue
            loadThumb(context, key, Uri.parse(key))
            delay(2)
        }
    }
}

/** Returns the cover thumbnail for [key] from memory -> disk -> source decode, caching each step. */
private fun loadThumb(context: Context, key: String, uri: Uri): ImageBitmap? {
    synchronized(coverBitmapCache) { coverBitmapCache[key] }?.let { return it }
    val dir = File(context.cacheDir, THUMB_DIR)
    val file = File(dir, "thumb_${key.hashCode()}.jpg")
    val fromDisk = runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
    if (fromDisk != null) {
        synchronized(coverBitmapCache) { coverBitmapCache[key] = fromDisk }
        return fromDisk
    }
    val decoded = decodeSampledBitmap(context, uri, THUMB_REQ_W, THUMB_REQ_H) ?: return null
    synchronized(coverBitmapCache) { coverBitmapCache[key] = decoded }
    runCatching {
        dir.mkdirs()
        file.outputStream().use { out -> decoded.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 85, out) }
    }
    return decoded
}

/** Decodes a local (file:// or content://) cover, downsampled to ~[reqW]x[reqH] to bound memory. */
private fun decodeSampledBitmap(context: Context, uri: Uri, reqW: Int, reqH: Int): ImageBitmap? {
    return try {
        fun open(): InputStream? = when (uri.scheme) {
            "file" -> uri.path?.let { FileInputStream(it) }
            "content" -> context.contentResolver.openInputStream(uri)
            else -> null
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        open()?.use { BitmapFactory.decodeStream(it, null, opts) }?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

@Composable
fun DefaultNovelCover(
    title: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.AutoStories,
                contentDescription = title,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun resolveCover(context: Context, rootUri: String, novel: Novel): Uri? {
    val coverPath = novel.coverPath ?: return null
    val key = "$rootUri\u0000$coverPath"
    // 与 coverBitmapCache 一样用 synchronized 保护：prefetch（IO 线程）与网格 bind（主线程/
    // 封面加载线程）会并发调用 resolveCover，裸 LinkedHashMap 并发访问有破坏风险。
    synchronized(coverUriCache) {
        if (coverUriCache.containsKey(key)) return coverUriCache[key]
    }

    val result = try {
        if (coverPath.startsWith("/")) {
            val file = File(coverPath)
            if (file.exists()) Uri.fromFile(file) else null
        } else {
            if (rootUri.isBlank()) {
                null
            } else {
                val root = UniFile.fromUri(context, rootUri.toUri())
                val novelDir = root?.findFile(NOVEL_DIR)
                coverPath.split('/').fold(novelDir) { current, segment -> current?.findFile(segment) }?.uri
            }
        }
    } catch (e: Exception) {
        null
    }

    synchronized(coverUriCache) { coverUriCache[key] = result }
    return result
}

/**
 * Caches resolved cover URIs (including `null` for missing covers) so scrolling the shelf never
 * re-runs SAF `findFile` lookups or re-reads a missing resource. Bounded to avoid unbounded growth.
 */
private val coverUriCache = object : LinkedHashMap<String, Uri?>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Uri?>?): Boolean = size > 256
}

/** Decoded cover bitmaps keyed by URI. Keeps re-scrolls free of re-decoding; bounded LRU.
 *  按字节预算裁剪（约 16MB ≈ 42 张 256×384 ARGB），原来按 128 张封顶在最坏情况
 *  下约 50MB 堆（低内存设备有 OOM 风险）。磁盘缩略图（novel_covers_thumbs）兜底命中。 */
private val coverBitmapCache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
        if (size <= COVER_BITMAP_CACHE_MIN) return false
        var bytes = 0L
        for ((_, b) in this) {
            bytes += b.width.toLong() * b.height * 4
            if (bytes >= COVER_BITMAP_BUDGET_BYTES) return true
        }
        return false
    }
}

private const val NOVEL_DIR = "novel"
private const val THUMB_DIR = "novel_covers_thumbs"
private const val THUMB_REQ_W = 256
private const val THUMB_REQ_H = 384

/** 封面位图缓存最少保留张数（低于此不裁剪，避免小书架频繁失效）。 */
private const val COVER_BITMAP_CACHE_MIN = 16

/** 封面位图内存预算（16MB ≈ 42 张 256×384 ARGB_8888）。 */
private const val COVER_BITMAP_BUDGET_BYTES = 16 * 1024 * 1024

/** 优先解码的首屏封面数量（3 列 × 4 行，让进入后首屏封面尽快出现）。 */
private const val FIRST_SCREEN_COVERS = 12
