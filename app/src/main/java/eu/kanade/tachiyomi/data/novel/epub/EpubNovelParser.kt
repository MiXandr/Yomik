package eu.kanade.tachiyomi.data.novel.epub

import android.content.Context
import com.hippo.unifile.UniFile
import mihon.core.archive.EpubReader
import mihon.core.archive.epubReader
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

data class EpubMetadata(
    val title: String?,
    val author: String?,
    val language: String?,
    val publisher: String?,
)

data class EpubChapter(
    val title: String,
    val href: String,
)

/**
 * A node of the EPUB table of contents **with its original hierarchy preserved**.
 *
 * [href] is the resolved entry (may include an anchor fragment, e.g. `Text/ch1.xhtml#p12`).
 * Nodes without an [href] are pure grouping nodes (a NAV/NCX entry that only organises
 * children and has no reading target of its own).
 */
data class EpubTocNode(
    val title: String,
    val href: String?,
    val children: List<EpubTocNode>,
)

/**
 * Result of a full TOC parse: the flat reading-order chapter list plus the hierarchical TOC
 * tree of the same source. [tocTree] is null when the spine fallback was used (the spine carries
 * no hierarchy, so the UI must render a flat list instead of inventing levels).
 */
data class EpubChaptersWithToc(
    val chapters: List<EpubChapter>,
    val tocTree: List<EpubTocNode>?,
)

/** Semantic kind of a rendered XHTML block. */
enum class BlockType {
    PARAGRAPH,
    HEADING,
    LIST_ITEM,
    QUOTE,

    /** Horizontal rule (`<hr/>`), rendered as a divider line. */
    HR,

    /**
     * A genuinely empty block element (e.g. `<p></p>`, `<p>&nbsp;</p>`, `<div class="spacer">`)
     * kept for its intended spacing instead of being dropped, so meaningful blank separation
     * between sections (前言/正文) survives parsing.
     */
    SPACE,
}

/**
 * A clickable text range inside a block (from an `<a href=...>`), with character offsets relative
 * to the block's own [EpubContent.Text.text].
 */
data class TextLink(val start: Int, val end: Int, val href: String)

/** A single piece of rendered chapter content: either a text block or an inline image. */
sealed interface EpubContent {
    /**
     * A text block. [isHeading] is true when the text came from an XHTML heading tag (h1..h6);
     * [headingLevel] carries the exact level (1..6, 0 = body). [blockType] keeps the semantic
     * kind (paragraph / heading / list item / quote / hr) so the renderer can style it;
     * [listMarker] is the bullet/ordinal for list items, [indentLevel] the quote/list nesting
     * depth, [anchors] the `id`/`name` targets inside this block and [links] its `<a>` ranges.
     * [style] is the computed CSS style (relative units, applied against the reader's settings).
     */
    data class Text(
        val text: String,
        val isHeading: Boolean = false,
        val headingLevel: Int = if (isHeading) 1 else 0,
        val blockType: BlockType = if (isHeading) BlockType.HEADING else BlockType.PARAGRAPH,
        val listMarker: String? = null,
        val indentLevel: Int = 0,
        val anchors: List<String> = emptyList(),
        val links: List<TextLink> = emptyList(),
        val style: EpubTextStyle = EpubTextStyle.NONE,
    ) : EpubContent
    data class Image(val bytes: ByteArray, val mimeType: String?) : EpubContent
}

/**
 * Parses EPUB metadata and table of contents without loading the whole book. Chapter content is
 * read lazily via [readChapterText]; the cover is exposed as raw bytes via [readCover].
 */
class EpubNovelParser {

    fun parseMetadata(context: Context, file: UniFile): EpubMetadata {
        return try {
            file.epubReader(context).use { epub ->
                val doc = epub.getPackageDocument(epub.getPackageHref())
                EpubMetadata(
                    title = doc.getElementsByTag("dc:title").firstOrNull()?.text()?.trim()?.ifBlank { null },
                    author = doc.getElementsByTag("dc:creator").firstOrNull()?.text()?.trim()?.ifBlank { null },
                    language = doc.getElementsByTag("dc:language").firstOrNull()?.text()?.trim()?.ifBlank { null },
                    publisher = doc.getElementsByTag("dc:publisher").firstOrNull()?.text()?.trim()?.ifBlank { null },
                )
            }
        } catch (_: Exception) {
            EpubMetadata(null, null, null, null)
        }
    }

    fun parseChapters(context: Context, file: UniFile): List<EpubChapter> {
        return parseChaptersWithToc(context, file).chapters
    }

    /**
     * Parses the EPUB TOC once, returning both the flat reading-order chapter list and the
     * hierarchy-preserving tree of the selected source (EPUB3 NAV -> NCX -> spine). The flat list
     * and the tree come from the same document instance, so no TOC file is parsed twice.
     *
     * The result is cached process-wide keyed by (URI, size, last-modified): re-entering a book's
     * detail page or reader reuses the parsed TOC instead of re-reading the OPF + NAV/NCX every
     * time. The key includes size + mtime, so an edited file is re-parsed.
     */
    fun parseChaptersWithToc(context: Context, file: UniFile): EpubChaptersWithToc {
        val key = tocCacheKey(file)
        tocCacheGet(key)?.let { return it }
        val parsed = try {
            file.epubReader(context).use { epub ->
                val ref = epub.getPackageHref()
                val doc = epub.getPackageDocument(ref)
                val base = parentDir(ref)

                // 1) EPUB3 NAV 优先：同一个 nav 文档解析一次，同时得到平铺列表与层级树。
                val navHref = findNavHref(doc, base)
                val navDoc = navHref?.let { href ->
                    epub.getInputStream(href)?.use { s -> Jsoup.parse(s.bufferedReader().readText()) }
                }
                val nav = navDoc?.let { parseNavTocFromDoc(it, base) }.orEmpty()
                val navTree = navDoc?.let { parseNavTocTreeFromDoc(it, base) }.orEmpty()

                // 2) NCX 其次：同一个 ncx 文档解析一次。
                val ncxHref = findNcxHref(doc, base)
                val ncxDoc = ncxHref?.let { href ->
                    epub.getInputStream(href)?.use { s ->
                        Jsoup.parse(s.bufferedReader().readText(), "", Parser.xmlParser())
                    }
                }
                val ncx = ncxDoc?.let { parseNcxTocFromDoc(it, base) }.orEmpty()
                val ncxTree = ncxDoc?.let { parseNcxTocTreeFromDoc(it, base) }.orEmpty()

                // 3) spine 兜底（原有逻辑；spine 没有层级，树为 null）。
                //
                // ## P0：spine 只有在**真的要用**时才解析（这是「扫描一分多钟」的主因之一）
                //
                // 旧实现**无条件**先解析整个 spine 并逐章 `readChapterTitle()`：
                // `readChapterTitle` 会为每一章 `epub.getInputStream(href)`，而
                // `ArchiveReader.getInputStream` 每次都从归档头**线性扫描**到目标条目
                // （第 N 章要扫过前 N-1 个条目，且每个条目都带着解压开销）——
                // 于是 N 章的开销是 O(N²)。实测（模拟器，800 章、343KB 的普通 EPUB）：
                // `toc` 环节 **4174ms**，而随后 NAV 命中，这份结果被完全丢弃。
                //
                // 现在只在「NAV 与 NCX 都没给出章节」时才构造 spine，且构造时用**一次**
                // 归档遍历建立 "条目名 → 标题" 映射（O(N) 而不是 O(N²)）。
                val (chapters, tree) = when {
                    nav.isNotEmpty() -> nav to navTree
                    ncx.isNotEmpty() -> ncx to ncxTree
                    else -> spineChapters(epub, doc, ref) to null
                }
                EpubChaptersWithToc(chapters, tree)
            }
        } catch (_: Exception) {
            EpubChaptersWithToc(emptyList(), null)
        }
        // 只缓存解析成功的结果（解析失败每次重试，避免把损坏状态固化）。
        if (parsed.chapters.isNotEmpty() || parsed.tocTree != null) {
            tocCachePut(key, parsed)
        }
        return parsed
    }

    /** Finds the EPUB3 navigation document: manifest item with `properties~=nav`, else an item whose href is named `nav*`. */
    private fun findNavHref(packageDocument: Document, base: String): String? {
        val navItem = packageDocument.select("manifest > item[properties~=nav]").firstOrNull()
            ?: packageDocument.select("manifest > item").firstOrNull {
                it.attr("href").substringAfterLast('/').lowercase().startsWith("nav")
            }
        return navItem?.attr("href")?.let { resolve(base, it) }
    }

    /** Finds the NCX document: manifest item with `media-type="application/x-dtbncx+xml"`, else an item named `toc.ncx`. */
    private fun findNcxHref(packageDocument: Document, base: String): String? {
        val ncxItem = packageDocument.select("manifest > item[media-type~=x-dtbncx]").firstOrNull()
            ?: packageDocument.select("manifest > item").firstOrNull {
                it.attr("href").substringAfterLast('/').lowercase().endsWith(".ncx")
            }
        return ncxItem?.attr("href")?.let { resolve(base, it) }
    }

    fun readChapterText(context: Context, file: UniFile, href: String): String {
        return try {
            file.epubReader(context).use { epub ->
                // Strip the anchor fragment: a NAV/NCX href like `Text/ch1.xhtml#p12` points at a
                // section inside the file, but the zip entry is the file itself.
                epub.getInputStream(href.substringBefore('#'))?.use { Jsoup.parse(it, null, "").text() }.orEmpty()
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun readChapterBlocks(context: Context, file: UniFile, href: String): List<EpubContent> {
        return try {
            file.epubReader(context).use { epub ->
                val entry = href.substringBefore('#')
                val doc = epub.getInputStream(entry)?.use { Jsoup.parse(it, null, "") }
                if (doc == null) {
                    emptyList()
                } else {
                    val base = entry.substringBeforeLast('/', "")
                    // 外部 CSS 规则按书缓存（key 含 css 条目与文件 size/mtime）：
                    // 同一本书的各章节共享解析结果，切章/开新章不再重复读 zip + 重新解析。
                    val externalRules = mutableListOf<CssRule>()
                    doc.head()?.select("link[rel~=stylesheet]")?.forEach { link ->
                        val cssHref = link.attr("href")
                        if (cssHref.isNotBlank()) {
                            val cssEntry = resolve(base, cssHref)
                            val key = cssCacheKey(file, cssEntry)
                            var rules = cssCacheGet(key)
                            if (rules == null) {
                                rules = epub.getInputStream(cssEntry)?.use { s ->
                                    EpubCssParser.parse(s.readBytes().toString(Charsets.UTF_8))
                                }.orEmpty()
                                cssCachePut(key, rules)
                            }
                            externalRules += rules
                        }
                    }
                    parseBlocks(
                        doc = doc,
                        base = base,
                        externalRules = externalRules,
                        readEntry = { innerEntry -> epub.getInputStream(innerEntry)?.use { it.readBytes() } },
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Dropping leading cover-only pages (a spine item that is just a cover image with at most a
     * very short caption, e.g. `<p><img .../></p>`) so they do not show up as a "chapter" with a
     * degenerate scroll range (shorter than the viewport -> progress % jumps, dead-end at start).
     * The dropped pages are NOT returned here; the reader separately merges their content into the
     * first real chapter via [isCoverLike] + [readChapterBlocks] so the cover still renders as the
     * first strip block. At most [MAX_LEADING_COVER_PAGES] leading pages are dropped.
     */
    fun dropCoverPages(context: Context, file: UniFile, chapters: List<EpubChapter>): List<EpubChapter> {
        if (chapters.isEmpty()) return chapters
        val kept = mutableListOf<EpubChapter>()
        var dropped = 0
        for (ch in chapters) {
            if (kept.isEmpty() && dropped < MAX_LEADING_COVER_PAGES &&
                isCoverLike(readChapterBlocks(context, file, ch.href))
            ) {
                dropped++
            } else {
                kept += ch
            }
        }
        return kept
    }

    fun readCover(context: Context, file: UniFile): ByteArray? {
        return try {
            file.epubReader(context).use { epub ->
                val ref = epub.getPackageHref()
                val doc = epub.getPackageDocument(ref)
                val manifest = doc.select("manifest > item").associateBy { it.attr("id") }

                // EPUB 3: <item properties="cover-image">; EPUB 2: <meta name="cover" content="<id>">.
                val coverId = doc.select("manifest > item[properties~=cover-image]").firstOrNull()?.attr("id")
                    ?: doc.select("meta[name=cover]").firstOrNull()?.attr("content")
                val coverHref = coverId?.let { manifest[it]?.attr("href") }
                val coverEntry = coverHref?.let { resolve(parentDir(ref), it) }

                val bytes = coverEntry?.let { epub.getInputStream(it)?.use { s -> s.readBytes() } }
                if (bytes != null) {
                    bytes
                } else {
                    // Fallback: first image referenced inside a page (older books without cover metadata).
                    //
                    // ## P0：不能扫全书（这是「扫描一分多钟」的第二个来源）
                    //
                    // 旧实现调用 `epub.getImagesFromPages()`：它遍历**整个 spine**，
                    // 每页 `getInputStream()`（又是 O(N) 归档线性扫描）+ Jsoup 解析整个 XHTML，
                    // 然后把页内**所有**图片路径收集成一个列表 —— 我们只需要**第一张**。
                    // 实测（模拟器、800 章、无 cover 元数据的 343KB EPUB）：4.1 秒，
                    // 且随章节数线性恶化（每页都重扫归档 → 实际是 O(N²)）。
                    //
                    // 现在只解析前 [COVER_SCAN_PAGES] 页、拿到第一张图就停。
                    firstImageFromPages(epub, ref, doc)?.let { entry ->
                        epub.getInputStream(entry)?.use { s -> s.readBytes() }
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 从**前若干页**里取第一张图片的条目路径（找不到返回 null）。
     *
     * 只在没有 `cover-image` 元数据的老书上下文中被调用。与旧 `getImagesFromPages` 的差异：
     *  - 只解析前 [COVER_SCAN_PAGES] 页，命中即返回（旧实现遍历整本书）；
     *  - 每页只做一次元素遍历并在第一个 `img` 处停止（旧实现收集全部图片路径）。
     *
     * 封面在绝大多数书里就是第一卷第一页的图，因此这个上限不会漏掉真实封面；
     * 超出的情形（封面藏在很后面）本来也不该被当成封面。
     */
    private fun firstImageFromPages(epub: EpubReader, packageHref: String, doc: Document): String? {
        val pages = doc.select("manifest > item")
            .filter { "application/xhtml+xml" == it.attr("media-type") }
            .associateBy { it.attr("id") }
        val spine = doc.select("spine > itemref").mapNotNull { pages[it.attr("idref")] }
        val base = parentDir(packageHref)
        for (item in spine.take(COVER_SCAN_PAGES)) {
            val entryPath = resolve(base, item.attr("href"))
            val pageDoc = try {
                epub.getInputStream(entryPath)?.use { Jsoup.parse(it, null, "") }
            } catch (_: Exception) {
                null
            } ?: continue
            val imageBase = parentDir(entryPath)
            for (el in pageDoc.allElements) {
                val src = when (el.tagName()) {
                    "img" -> el.attr("src")
                    "image" -> el.attr("xlink:href")
                    else -> null
                }
                if (!src.isNullOrBlank()) return resolve(imageBase, src)
            }
        }
        return null
    }

    private fun readChapterTitle(epub: EpubReader, href: String): String? {
        return try {
            epub.getInputStream(href)?.use { stream ->
                val doc = Jsoup.parse(stream, null, "")
                doc.getElementsByTag("title").firstOrNull()?.text()?.trim()?.ifBlank { null }
                    ?: doc.getElementsByTag("h1").firstOrNull()?.text()?.trim()?.ifBlank { null }
                    ?: doc.getElementsByTag("h2").firstOrNull()?.text()?.trim()?.ifBlank { null }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Builds the spine-fallback chapter list **without** the O(N²) per-chapter archive scan.
     *
     * 旧实现在这里对 spine 的**每一章**调用 [readChapterTitle] → `getInputStream(href)`，
     * 而 `ArchiveReader.getInputStream` 每次都要从归档头线性扫到目标条目；N 章就是 O(N²)。
     *
     * 现在用 `ArchiveReader.readEntriesOnce`：**一次**顺序遍历把所有 spine 文档的标题读出来。
     * 任何一步失败都退回"文件名即标题"，与旧行为一致。
     *
     * 注意：本函数只在 NAV 与 NCX 都没有章节时才会被调用（见 [parseChaptersWithToc]）。
     */
    private fun spineChapters(
        epub: EpubReader,
        packageDocument: Document,
        packageHref: String,
    ): List<EpubChapter> {
        val hrefs = parseSpineHrefs(packageDocument, packageHref)
        if (hrefs.isEmpty()) return emptyList()
        val titles = try {
            readTitlesInOnePass(epub, hrefs.toSet())
        } catch (_: Exception) {
            emptyMap()
        }
        return hrefs.map { href ->
            EpubChapter(titles[href] ?: href.substringAfterLast('/').substringBeforeLast('.'), href)
        }
    }

    /**
     * 一次归档遍历读出多个 XHTML 的 `<title>` / `<h1>` / `<h2>`（与 [readChapterTitle] 同优先级）。
     *
     * 只解析文件头部区域：标题一定出现在文档前部，对超大章节逐字节解析整篇是纯浪费。
     * 这里按"读够足够字节就停止解析"的方式截断，既能拿到标题，又不会把整章读进内存。
     */
    private fun readTitlesInOnePass(epub: EpubReader, hrefs: Set<String>): Map<String, String> {
        val wanted = hrefs.toMutableSet()
        val out = HashMap<String, String>(hrefs.size)
        epub.readEntriesOnce(wanted) { name, bytes ->
            // 只取开头一段：<title>/<h1> 都在文档前部；1MB 足以覆盖任何正常 XHTML 的头部，
            // 同时避免为了标题把整章内容都留在内存里。
            val head = if (bytes.size <= TITLE_SCAN_LIMIT) bytes else bytes.copyOf(TITLE_SCAN_LIMIT)
            val title = try {
                val doc = Jsoup.parse(head.toString(Charsets.UTF_8), "", Parser.xmlParser())
                doc.getElementsByTag("title").firstOrNull()?.text()?.trim()?.ifBlank { null }
                    ?: doc.getElementsByTag("h1").firstOrNull()?.text()?.trim()?.ifBlank { null }
                    ?: doc.getElementsByTag("h2").firstOrNull()?.text()?.trim()?.ifBlank { null }
            } catch (_: Exception) {
                null
            }
            if (title != null) out[name] = title
        }
        return out
    }

    companion object {
        /**
         * 进程级 TOC 缓存（LRU，access-order）：按 (URI, size, mtime) 键控，详情页与阅读器
         * 共享，重进书页/重开阅读器不再重复读取 OPF + NAV/NCX。文件被修改（size/mtime 变化）
         * 自动失效。
         */
        private val companionTocCache =
            object : LinkedHashMap<String, EpubChaptersWithToc>(16, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, EpubChaptersWithToc>?,
                ): Boolean = size > 24
            }

        /**
         * 进程级「外部 CSS 解析结果」缓存：同一本书的各章节共享同一份外部样式表，按
         * (URI, size, mtime, cssEntry) 键控，切章/开新章不再重复读 zip + 重新解析 CSS 规则。
         */
        private val companionCssCache =
            object : LinkedHashMap<String, List<CssRule>>(16, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, List<CssRule>>?,
                ): Boolean = size > 24
            }

        private fun tocCacheKey(file: UniFile): String {
            val uri = runCatching { file.uri.toString() }.getOrDefault(file.name.orEmpty())
            return "$uri:${file.length()}:${file.lastModified()}"
        }

        private fun cssCacheKey(file: UniFile, cssEntry: String): String =
            "${tocCacheKey(file)}:$cssEntry"

        @Synchronized
        private fun tocCacheGet(key: String): EpubChaptersWithToc? = companionTocCache[key]

        @Synchronized
        private fun tocCachePut(key: String, value: EpubChaptersWithToc) {
            companionTocCache[key] = value
        }

        @Synchronized
        private fun cssCacheGet(key: String): List<CssRule>? = companionCssCache[key]

        @Synchronized
        private fun cssCachePut(key: String, value: List<CssRule>) {
            companionCssCache[key] = value
        }

        // For unit tests over a raw OPF/HTML document without an actual archive.
        @JvmStatic
        fun parseMetadataFromOpx(xml: String): EpubMetadata {
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            return EpubMetadata(
                title = doc.getElementsByTag("dc:title").firstOrNull()?.text()?.trim()?.ifBlank { null },
                author = doc.getElementsByTag("dc:creator").firstOrNull()?.text()?.trim()?.ifBlank { null },
                language = doc.getElementsByTag("dc:language").firstOrNull()?.text()?.trim()?.ifBlank { null },
                publisher = doc.getElementsByTag("dc:publisher").firstOrNull()?.text()?.trim()?.ifBlank { null },
            )
        }

        @JvmStatic
        fun htmlToText(html: String): String = Jsoup.parse(html).text()

        /** Max number of leading spine pages treated as cover pages and merged/dropped. */
        const val MAX_LEADING_COVER_PAGES = 2

        /**
         * 无 `cover-image` 元数据时，最多解析前多少页来找第一张图（P0）。
         * 封面几乎总在第一卷首页；给到 3 页足以覆盖"封面页 + 版权页 + 目录页"的常见排布，
         * 同时把旧实现"遍历整本书所有页"的 O(N²) 开销压成常数。
         */
        const val COVER_SCAN_PAGES = 3

        /** 读 `<title>` / `<h1>` 时最多解析的字节数（标题在文档前部，无需整章）。 */
        private const val TITLE_SCAN_LIMIT = 1024 * 1024

        /**
         * True when a rendered page is a "cover page": it contains at least one image and the total
         * amount of real text is negligible (<= 20 chars, e.g. nothing or just a short book title).
         * Pure and JVM-testable.
         */
        @JvmStatic
        fun isCoverLike(blocks: List<EpubContent>): Boolean {
            if (blocks.isEmpty()) return false
            var images = 0
            var textLength = 0
            for (b in blocks) {
                when (b) {
                    is EpubContent.Image -> images++
                    is EpubContent.Text -> textLength += b.text.length
                }
            }
            return images >= 1 && textLength <= 20
        }

        /**
         * TOC 优先级：EPUB3 NAV -> NCX -> spine。纯函数，便于单元测试。
         */
        @JvmStatic
        fun selectToc(
            nav: List<EpubChapter>,
            ncx: List<EpubChapter>,
            spine: List<EpubChapter>,
        ): List<EpubChapter> = when {
            nav.isNotEmpty() -> nav
            ncx.isNotEmpty() -> ncx
            else -> spine
        }

        /**
         * Parses an EPUB3 navigation document (`nav` with `epub:type="toc"`; fallback to the first
         * `nav`) into a flat, reading-order chapter list. Nested `ol/li` are walked depth-first and
         * every `a[href]` becomes a chapter; the link text is the title and the href is resolved
         * against [base]. Pure and JVM-testable.
         */
        @JvmStatic
        fun parseNavToc(html: String, base: String): List<EpubChapter> =
            parseNavTocFromDoc(Jsoup.parse(html), base)

        /**
         * Parses an EPUB3 navigation document into a hierarchy-preserving [EpubTocNode] tree.
         * Each `<li>` becomes one node: its first `a[href]` (or a direct span/text) provides the
         * title/href, nested `ol/ul` become children. Nodes without an href are pure groups.
         * Pure and JVM-testable.
         */
        @JvmStatic
        fun parseNavTocTree(html: String, base: String): List<EpubTocNode> =
            parseNavTocTreeFromDoc(Jsoup.parse(html), base)

        /** [parseNavToc] over an already-parsed document (used by [parseChaptersWithToc] to avoid a double parse). */
        @JvmStatic
        fun parseNavTocFromDoc(doc: Document, base: String): List<EpubChapter> {
            val nav = doc.select("nav[epub\\:type~=toc]").firstOrNull() ?: doc.selectFirst("nav")
                ?: return emptyList()
            val chapters = mutableListOf<EpubChapter>()
            fun walk(element: Element) {
                element.children().forEach { child ->
                    when {
                        child.tagName() == "a" && child.hasAttr("href") -> {
                            val href = child.attr("href")
                            val title = child.text().trim().ifBlank { href }
                            chapters += EpubChapter(title, resolve(base, href))
                        }
                        else -> walk(child)
                    }
                }
            }
            walk(nav)
            return chapters
        }

        /** [parseNavTocTree] over an already-parsed document (used by [parseChaptersWithToc]). */
        @JvmStatic
        fun parseNavTocTreeFromDoc(doc: Document, base: String): List<EpubTocNode> {
            val nav = doc.select("nav[epub\\:type~=toc]").firstOrNull() ?: doc.selectFirst("nav")
                ?: return emptyList()
            fun liChildren(container: Element): List<Element> =
                container.children()
                    .filter { it.tagName() == "ol" || it.tagName() == "ul" }
                    .flatMap { it.children() }
                    .filter { it.tagName() == "li" }

            fun walkLi(li: Element): EpubTocNode {
                // 只取 li 自身条目的链接/标题元素：嵌套 ol/ul 内的是子目录，不能算作本节点。
                // 有的 NAV 用 `<li><span>卷名</span><ol>…` 表达纯分组，span 内没有 a。
                val ownChildren = li.children().filter { it.tagName() != "ol" && it.tagName() != "ul" }
                val ownLink = ownChildren.firstNotNullOfOrNull { it.selectFirst("a[href]") }
                val ownSpan = ownChildren.firstNotNullOfOrNull { it.selectFirst("span") }
                val title = (ownLink?.text() ?: li.ownText().ifBlank { ownSpan?.text().orEmpty() }).trim()
                val href = ownLink?.attr("href")?.let { resolve(base, it) }
                val children = liChildren(li).map(::walkLi)
                return EpubTocNode(title, href, children)
            }

            return liChildren(nav).map(::walkLi)
        }

        /**
         * Parses an NCX table of contents (`navMap/navPoint`) into a flat reading-order list;
         * nested `navPoint`s are walked depth-first. Pure and JVM-testable.
         */
        @JvmStatic
        fun parseNcxToc(xml: String, base: String): List<EpubChapter> =
            parseNcxTocFromDoc(Jsoup.parse(xml, "", Parser.xmlParser()), base)

        /**
         * Parses an NCX table of contents into a hierarchy-preserving [EpubTocNode] tree:
         * each `navPoint` becomes one node (title from `navLabel/text`, href from `content/src`),
         * nested `navPoint`s become children. Nodes without a src are pure groups.
         * Pure and JVM-testable.
         */
        @JvmStatic
        fun parseNcxTocTree(xml: String, base: String): List<EpubTocNode> =
            parseNcxTocTreeFromDoc(Jsoup.parse(xml, "", Parser.xmlParser()), base)

        /** [parseNcxToc] over an already-parsed document (used by [parseChaptersWithToc]). */
        @JvmStatic
        fun parseNcxTocFromDoc(doc: Document, base: String): List<EpubChapter> {
            val chapters = mutableListOf<EpubChapter>()

            // 只取本 navPoint 自己的 label/src（直接子元素）：不能从子 navPoint 继承 content，
            // 否则无自身链接的分组节点会被误当作章节并复制子级链接。
            fun ownLabel(navPoint: Element): String? =
                navPoint.children().firstOrNull { it.tagName() == "navLabel" }
                    ?.selectFirst("text")?.text()?.trim()
            fun ownSrc(navPoint: Element): String? =
                navPoint.children().firstOrNull { it.tagName() == "content" }?.attr("src")
            fun walk(navPoint: Element) {
                val label = ownLabel(navPoint)
                val src = ownSrc(navPoint)
                if (!src.isNullOrBlank()) {
                    chapters += EpubChapter(label ?: src, resolve(base, src))
                }
                navPoint.children().forEach { child ->
                    if (child.tagName() == "navPoint") walk(child)
                }
            }
            doc.select("navMap > navPoint").forEach { walk(it) }
            return chapters
        }

        /** [parseNcxTocTree] over an already-parsed document (used by [parseChaptersWithToc]). */
        @JvmStatic
        fun parseNcxTocTreeFromDoc(doc: Document, base: String): List<EpubTocNode> {
            fun walk(navPoint: Element): EpubTocNode {
                val label = navPoint.children().firstOrNull { it.tagName() == "navLabel" }
                    ?.selectFirst("text")?.text()?.trim().orEmpty()
                val src = navPoint.children().firstOrNull { it.tagName() == "content" }?.attr("src")
                val children = navPoint.children()
                    .filter { it.tagName() == "navPoint" }
                    .map(::walk)
                return EpubTocNode(label, src?.takeIf { it.isNotBlank() }?.let { resolve(base, it) }, children)
            }
            return doc.select("navMap > navPoint").map(::walk)
        }

        /**
         * Flattens an [EpubTocNode] tree into the flat reading-order chapter list (preorder:
         * a node before its children, href-bearing nodes only). Used to keep the flat TOC parsers
         * and the tree parsers consistent, and by unit tests.
         */
        @JvmStatic
        fun flattenToc(nodes: List<EpubTocNode>): List<EpubChapter> {
            val out = mutableListOf<EpubChapter>()
            fun walk(list: List<EpubTocNode>) {
                for (node in list) {
                    if (node.href != null) out += EpubChapter(node.title, node.href)
                    walk(node.children)
                }
            }
            walk(nodes)
            return out
        }

        /**
         * Resolves the spine [itemref]s against the manifest into chapter [EpubChapter.href]s in
         * reading order. Extracted from [parseChapters] so the OPF structure can be unit-tested
         * without an actual archive.
         */
        @JvmStatic
        fun parseSpineHrefs(packageDocument: Document, packageHref: String): List<String> {
            val manifest = packageDocument.select("manifest > item").associateBy { it.attr("id") }
            val spine = packageDocument.select("spine > itemref").map { it.attr("idref") }
            val base = parentDir(packageHref)
            return spine.mapNotNull { manifest[it] }
                .map { resolve(base, it.attr("href")) }
                .filter { it.isNotBlank() }
        }

        private fun parentDir(path: String): String = path.substringBeforeLast('/', "")

        private fun resolve(base: String, href: String): String {
            val decodedHref = urlDecode(href)
            val raw = when {
                decodedHref.startsWith("/") -> decodedHref.removePrefix("/")
                base.isEmpty() -> decodedHref
                else -> "$base/$decodedHref"
            }
            return normalize(raw)
        }

        /**
         * Decodes percent-encoded EPUB hrefs (`%20` -> space, `%E4%B8%AD` -> UTF-8 char) without
         * turning a literal `+` into a space, which `URLDecoder` would otherwise do.
         */
        private fun urlDecode(value: String): String = try {
            java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            value
        }

        /** Collapses `.`/`..`/empty segments so `Text/../Images/cover.jpg` resolves to `Images/cover.jpg`. */
        private fun normalize(path: String): String {
            val parts = mutableListOf<String>()
            for (segment in path.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts.add(segment)
                }
            }
            return parts.joinToString("/")
        }

        /**
         * Walks chapter XHTML in document order and returns [EpubContent.Text] blocks and inline
         * images, preserving the source structure:
         *
         * - heading tags become heading blocks with their exact level (h1..h6);
         * - `<p>`/`<div>`/`<section>`/... become paragraph blocks; `<blockquote>` and list items
         *   carry an indent level; `<li>` gets its bullet/ordinal marker; `<hr/>` becomes a divider;
         * - **genuinely empty block elements** (`<p></p>`, `<p>&nbsp;</p>`, `<div class="spacer">`)
         *   are kept as [BlockType.SPACE] blocks so their intended spacing (前言/正文之间的空白)
         *   is not lost; containers that only wrap real content are never turned into spacers;
         * - `id`/`name` attributes are collected as anchor targets and `<a href=...>` ranges as
         *   clickable links (offsets relative to the block text);
         * - CSS from `<style>` blocks and inline `style` attributes is parsed here; external
         *   `<link rel=stylesheet>` files are parsed by the caller and passed in [externalRules]
         *   (cached per book), or read through [readEntry] when [externalRules] is null (tests /
         *   direct callers). Styles are applied per block via [EpubCssParser].
         *
         * Image `src`/`xlink:href` values are resolved against [base] (the chapter's directory).
         * Pure and JVM-testable.
         */
        @JvmStatic
        fun parseBlocks(
            html: String,
            base: String,
            externalRules: List<CssRule>? = null,
            readEntry: (String) -> ByteArray?,
        ): List<EpubContent> = parseBlocks(Jsoup.parse(html), base, externalRules, readEntry)

        /**
         * [parseBlocks] 的核心重载：接受**已解析**的 Document。
         *
         * `readChapterBlocks` 的章节 XHTML 在入口处已经 `Jsoup.parse` 过一次（用于读
         * `<link rel=stylesheet>`）；旧实现把 DOM `outerHtml()` 序列化回字符串、调用方
         * 再 `Jsoup.parse` 一次 —— 每次章节加载都白付一次全量解析 + 一次全量 DOM→字符串
         * 序列化（大章节是显著的分配压力/GC 抖动，翻章延迟近乎翻倍）。现在直接传 Document。
         */
        @JvmStatic
        fun parseBlocks(
            doc: Document,
            base: String,
            externalRules: List<CssRule>? = null,
            readEntry: (String) -> ByteArray?,
        ): List<EpubContent> {
            val body = doc.body() ?: return emptyList()

            // 1) Collect author CSS: 章节内 <style> 块 + （未预解析时）外部样式表。
            val rules = mutableListOf<CssRule>()
            if (!externalRules.isNullOrEmpty()) rules.addAll(externalRules)
            doc.head()?.let { head ->
                val css = StringBuilder()
                head.select("style").forEach { css.append(it.data()).append('\n') }
                if (externalRules == null) {
                    head.select("link[rel~=stylesheet]").forEach { link ->
                        val href = link.attr("href")
                        if (href.isNotBlank()) {
                            val entry = resolve(base, href)
                            readEntry(entry)?.let { bytes -> css.append(bytes.toString(Charsets.UTF_8)).append('\n') }
                        }
                    }
                }
                if (css.isNotEmpty()) rules += EpubCssParser.parse(css.toString())
            }

            val blocks = mutableListOf<EpubContent>()
            val buffer = StringBuilder()
            val pendingAnchors = mutableListOf<String>()
            val pendingLinks = mutableListOf<PendingLink>()
            // Open <ul>/<ol> stacks with per-list ordinal counters for list markers.
            val listStack = ArrayDeque<Pair<String, Int>>()

            fun headingLevelOf(tag: String?): Int = when (tag) {
                "h1" -> 1
                "h2" -> 2
                "h3" -> 3
                "h4" -> 4
                "h5" -> 5
                "h6" -> 6
                else -> 0
            }

            /** True when [el] or any ancestor has tag [tag] (semantic container of the block). */
            fun hasAncestorOrSelfTag(el: Element, tag: String): Boolean {
                var cur: Element? = el
                while (cur != null) {
                    if (cur.tagName().equals(tag, ignoreCase = true)) return true
                    cur = cur.parent()
                }
                return false
            }

            /** True when some ancestor of [el] has tag [tag]. */
            fun hasAncestorTag(el: Element, tag: String): Boolean {
                var cur: Element? = el.parent()
                while (cur != null) {
                    if (cur.tagName().equals(tag, ignoreCase = true)) return true
                    cur = cur.parent()
                }
                return false
            }

            fun blockTypeOf(el: Element?, level: Int): BlockType = when {
                level > 0 -> BlockType.HEADING
                el != null && hasAncestorTag(el, "blockquote") -> BlockType.QUOTE
                el != null && hasAncestorOrSelfTag(el, "li") -> BlockType.LIST_ITEM
                else -> BlockType.PARAGRAPH
            }

            fun indentLevelOf(el: Element?): Int {
                if (el == null) return 0
                var level = 0
                var cur: Element? = el.parent()
                while (cur != null) {
                    when (cur.tagName().lowercase()) {
                        "blockquote", "li" -> level++
                        else -> Unit
                    }
                    cur = cur.parent()
                }
                return level
            }

            fun currentListMarker(): String? {
                val top = listStack.lastOrNull() ?: return null
                if (top.first == "ol") {
                    val next = top.second + 1
                    listStack[listStack.size - 1] = top.first to next
                    return "$next."
                }
                return BULLETS[(listStack.size - 1).coerceAtMost(BULLETS.size - 1)]
            }

            fun isBlockTag(el: Element): Boolean = el.tagName().lowercase() in BLOCK_TAGS

            fun hasBoxSpacing(style: EpubTextStyle): Boolean =
                style.marginTopRatio != null || style.marginBottomRatio != null ||
                    style.paddingTopRatio != null || style.paddingBottomRatio != null

            /**
             * Emits the buffered text as a block, or — when the buffer holds only whitespace and
             * [element] is a genuinely empty block element (its subtree produced no child blocks /
             * images, tracked via [blocksBefore]) — a [BlockType.SPACE] block preserving the
             * element's intended spacing. [element] null (final body flush) never emits spacers.
             */
            fun flush(element: Element?, style: EpubTextStyle, blocksBefore: Int) {
                val raw = buffer.toString()
                val text = raw.trim()
                val leading = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) raw.length else it }
                if (text.isNotEmpty()) {
                    val level = headingLevelOf(element?.tagName())
                    val isHeading = level > 0
                    val type = blockTypeOf(element, level)
                    val marker = if (type == BlockType.LIST_ITEM) currentListMarker() else null
                    val indent = indentLevelOf(element)
                    val links = pendingLinks.mapNotNull { link ->
                        val s = link.start - leading
                        val e = link.end - leading
                        if (s >= 0 && e <= text.length && s < e) TextLink(s, e, link.href) else null
                    }
                    blocks += EpubContent.Text(
                        text = text,
                        isHeading = isHeading,
                        headingLevel = level,
                        blockType = type,
                        listMarker = marker,
                        indentLevel = indent,
                        anchors = pendingAnchors.toList(),
                        links = links,
                        style = style,
                    )
                } else if (element != null && blocks.size == blocksBefore && isBlockTag(element) &&
                    (hasBoxSpacing(style) || element.tagName().lowercase() in TEXT_LEVEL_BLOCKS)
                ) {
                    // 空元素：文本级空块（<p></p> / &nbsp;）或带 CSS 间距/内边距的空块
                    // （如 div.spacer / div.section-break）保留其间距意图；无间距的纯布局
                    // 空 div/section 仍丢弃，避免凭空多出间隔。
                    blocks += EpubContent.Text(
                        text = "",
                        isHeading = false,
                        headingLevel = 0,
                        blockType = BlockType.SPACE,
                        style = style,
                    )
                }
                pendingAnchors.clear()
                pendingLinks.clear()
                buffer.clear()
            }

            fun walk(node: Node, inherited: EpubTextStyle) {
                when {
                    node is TextNode -> buffer.append(node.text())
                    node is Element -> {
                        val tag = node.tagName().lowercase()
                        when (tag) {
                            "img", "image" -> {
                                flush(null, inherited, blocks.size)
                                val src = node.attr("src").ifBlank { node.attr("xlink:href") }
                                if (src.isNotBlank()) {
                                    val entry = resolve(base, src)
                                    val bytes = readEntry(entry)
                                    if (bytes != null) {
                                        blocks += EpubContent.Image(bytes, mimeTypeFor(entry))
                                    }
                                }
                            }
                            "br" -> buffer.append('\n')
                            "hr" -> {
                                flush(null, inherited, blocks.size)
                                blocks += EpubContent.Text(
                                    text = "",
                                    isHeading = false,
                                    headingLevel = 0,
                                    blockType = BlockType.HR,
                                )
                            }
                            else -> {
                                val isBlock = tag in BLOCK_TAGS
                                val level = headingLevelOf(tag)
                                val effective = EpubCssParser.computeStyle(node, rules, inherited, level)
                                if (effective.hidden || node.hasAttr("hidden")) return
                                // Anchor targets: `id` (XHTML/HTML5) and legacy `<a name=...>`.
                                val ids = listOfNotNull(
                                    node.id().takeIf { it.isNotBlank() },
                                    node.attr("name").takeIf { it.isNotBlank() },
                                )
                                ids.forEach { pendingAnchors += it }
                                val isLink = tag == "a"
                                val linkStart = if (isLink) buffer.length else -1
                                val linkHref = if (isLink) {
                                    node.attr("href").ifBlank { node.attr("xlink:href") }.takeIf { it.isNotBlank() }
                                } else {
                                    null
                                }
                                // 记录进入该元素时的块数：空元素判定用（子块 flush 会改变 blocks.size）。
                                val blocksBefore = blocks.size
                                if (tag == "ul" || tag == "ol") {
                                    listStack.addLast(tag to 0)
                                    node.childNodes().forEach { walk(it, effective) }
                                    listStack.removeLast()
                                } else {
                                    node.childNodes().forEach { walk(it, effective) }
                                }
                                if (isLink && linkHref != null && linkStart >= 0) {
                                    pendingLinks += PendingLink(linkStart, buffer.length, linkHref)
                                }
                                if (isBlock) {
                                    buffer.append('\n')
                                    flush(node, effective, blocksBefore)
                                }
                            }
                        }
                    }
                }
            }

            // Inherited base style: html -> body -> top-level content.
            val htmlStyle = EpubCssParser.computeStyle(doc.selectFirst("html"), rules, EpubTextStyle.NONE, 0)
            val bodyStyle = EpubCssParser.computeStyle(body, rules, htmlStyle, 0)
            body.childNodes().forEach { walk(it, bodyStyle) }
            flush(null, bodyStyle, blocks.size)
            return blocks
        }

        /** Public resolver for internal XHTML links (relative to a chapter's directory). */
        @JvmStatic
        fun resolveHref(base: String, href: String): String = resolve(base, href)

        private fun mimeTypeFor(entry: String): String? = when (entry.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            else -> null
        }

        private val BLOCK_TAGS = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
            "li", "blockquote", "section", "article", "aside",
            "header", "footer", "nav", "tr", "table", "ul", "ol",
        )

        /**
         * 文本级块标签：空的这类元素（如 `<p></p>`）通常表示有意空行，应保留为 [BlockType.SPACE]；
         * 纯结构容器（div/section/...）只有在自带 CSS 间距时才保留。
         */
        private val TEXT_LEVEL_BLOCKS = setOf("p", "li", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6")

        /** Bullet glyphs by list nesting depth (ul). */
        private val BULLETS = arrayOf("•", "◦", "▪", "–")

        /** An open `<a>` range captured during the walk (offsets into the raw buffer). */
        private data class PendingLink(val start: Int, val end: Int, val href: String)
    }
}
