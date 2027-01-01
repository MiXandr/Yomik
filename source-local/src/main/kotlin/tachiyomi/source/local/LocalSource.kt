package tachiyomi.source.local

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.ArchiveEntry
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.isImageExtension
import tachiyomi.core.common.util.system.isJunkEntryName
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.tachiyomi.MangaDetails
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.source.local.filter.OrderBy
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.MangaEntryResolution
import tachiyomi.source.local.io.archiveContainsSubdir
import tachiyomi.source.local.metadata.fillMetadata
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.days
import tachiyomi.domain.source.model.Source as DomainSource

class LocalSource(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val coverManager: LocalCoverManager,
) : Source, UnmeteredSource {

    private val json: Json by injectLazy()
    private val xml: XML by injectLazy()

    @Suppress("PrivatePropertyName")
    private val PopularFilters = FilterList(OrderBy.Popular(context))

    @Suppress("PrivatePropertyName")
    private val LatestFilters = FilterList(OrderBy.Latest(context))

    override val name: String = context.stringResource(MR.strings.local_source)

    override val id: Long = ID

    override val lang: String = "other"

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int) = getSearchManga(page, "", PopularFilters)

    override suspend fun getLatestUpdates(page: Int) = getSearchManga(page, "", LatestFilters)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withIOContext {
        val lastModifiedLimit = if (filters === LatestFilters) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }

        var mangaDirs = fileSystem.getFilesInBaseDirectory()
            // 目录漫画 + 单文件漫画（根目录直接放 zip/cbz 等）；隐藏条目忽略
            .filter { !it.name.orEmpty().startsWith('.') }
            .filter { it.isDirectory || Archive.isSupported(it) }
            .distinctBy { it.name }
            .filter {
                if (lastModifiedLimit == 0L && query.isBlank()) {
                    true
                } else if (lastModifiedLimit == 0L) {
                    it.name.orEmpty().contains(query, ignoreCase = true)
                } else {
                    it.lastModified() >= lastModifiedLimit
                }
            }

        filters.forEach { filter ->
            when (filter) {
                is OrderBy.Popular -> {
                    mangaDirs = if (filter.state!!.ascending) {
                        mangaDirs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() })
                    } else {
                        mangaDirs.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() })
                    }
                }
                is OrderBy.Latest -> {
                    mangaDirs = if (filter.state!!.ascending) {
                        mangaDirs.sortedBy(UniFile::lastModified)
                    } else {
                        mangaDirs.sortedByDescending(UniFile::lastModified)
                    }
                }
                else -> {
                    /* Do nothing */
                }
            }
        }

        val mangas = mangaDirs
            .map { mangaDir ->
                async {
                    SManga.create().apply {
                        title = if (mangaDir.isDirectory) {
                            mangaDir.name.orEmpty()
                        } else {
                            mangaDir.nameWithoutExtension.orEmpty()
                        }
                        url = mangaDir.name.orEmpty()

                        // Try to find the cover
                        coverManager.find(mangaDir.name.orEmpty())?.let {
                            thumbnail_url = it.uri.toString()
                        }
                    }
                }
            }
            .awaitAll()

        MangasPage(mangas, false)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = supervisorScope {
        val asyncManga = if (fetchDetails) async { getMangaDetails(manga) } else null
        val asyncChapters = if (fetchChapters) async { getChapterList(manga) } else null
        SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
    }

    // Manga details related
    private suspend fun getMangaDetails(manga: SManga): SManga = withIOContext {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.uri.toString()
        }

        // 单文件漫画（根目录直接放 zip/cbz 等）或目录不存在：没有“漫画目录”，跳过 ComicInfo 元数据增强。
        val mangaDir = fileSystem.getMangaDirectory(manga.url)
        if (mangaDir == null || !mangaDir.isDirectory) {
            return@withIOContext manga
        }

        // Augment manga details based on metadata files
        try {
            val mangaDirFiles = mangaDir.listFiles().orEmpty()

            val comicInfoFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_FILE }
            val noXmlFile = mangaDirFiles
                .firstOrNull { it.name == ".noxml" }
            val legacyJsonDetailsFile = mangaDirFiles
                .firstOrNull { it.extension == "json" }

            when {
                // Top level ComicInfo.xml
                comicInfoFile != null -> {
                    noXmlFile?.delete()
                    setMangaDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                }

                // Old custom JSON format
                // TODO: remove support for this entirely after a while
                legacyJsonDetailsFile != null -> {
                    json.decodeFromStream<MangaDetails>(legacyJsonDetailsFile.openInputStream()).run {
                        title?.let { manga.title = it }
                        author?.let { manga.author = it }
                        artist?.let { manga.artist = it }
                        description?.let { manga.description = it }
                        genre?.let { manga.genre = it.joinToString() }
                        status?.let { manga.status = it }
                    }
                    // Replace with ComicInfo.xml file
                    val comicInfo = manga.getComicInfo()
                    mangaDir
                        .createFile(COMIC_INFO_FILE)
                        ?.openOutputStream()
                        ?.use {
                            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
                            it.write(comicInfoString.toByteArray())
                            legacyJsonDetailsFile.delete()
                        }
                }

                // Copy ComicInfo.xml from chapter archive to top level if found
                noXmlFile == null -> {
                    val chapterArchives = mangaDirFiles.filter(Archive::isSupported)

                    val copiedFile = copyComicInfoFileFromChapters(chapterArchives, mangaDir)
                    if (copiedFile != null) {
                        setMangaDetailsFromComicInfoFile(copiedFile.openInputStream(), manga)
                    } else {
                        // Avoid re-scanning
                        mangaDir.createFile(".noxml")
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error setting manga details from local metadata for ${manga.title}" }
        }

        return@withIOContext manga
    }

    private fun <T> getComicInfoForChapter(chapter: UniFile, block: (InputStream) -> T): T? {
        return if (chapter.isDirectory) {
            chapter.findFile(COMIC_INFO_FILE)?.openInputStream()?.use(block)
        } else {
            chapter.archiveReader(context).use { reader ->
                reader.getInputStream(COMIC_INFO_FILE)?.use(block)
            }
        }
    }

    private fun copyComicInfoFileFromChapters(chapterArchives: List<UniFile>, folder: UniFile): UniFile? {
        for (chapter in chapterArchives) {
            val file = getComicInfoForChapter(chapter) f@{ stream ->
                return@f copyComicInfoFile(stream, folder)
            }
            if (file != null) return file
        }
        return null
    }

    private fun copyComicInfoFile(comicInfoFileStream: InputStream, folder: UniFile): UniFile? {
        return folder.createFile(COMIC_INFO_FILE)?.apply {
            openOutputStream().use { outputStream ->
                comicInfoFileStream.use { it.copyTo(outputStream) }
            }
        }
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        return AndroidXmlReader(stream, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    private fun setMangaDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        manga.copyFromComicInfo(parseComicInfo(stream))
    }

    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter) {
        val comicInfo = parseComicInfo(stream)

        comicInfo.title?.let { chapter.name = it.value }
        comicInfo.number?.value?.toFloatOrNull()?.let { chapter.chapter_number = it }
        comicInfo.translator?.let { chapter.scanlator = it.value }
    }

    // Chapters
    private suspend fun getChapterList(manga: SManga): List<SChapter> = withIOContext {
        // C-30（数据丢失）：这里**绝不能**用 `?: emptyList()` 表达"读不到"。
        //
        // 章节列表的返回值会被 [SyncChaptersWithSource] 当作权威快照：列表里没有的 url
        // 对应的章节行会被删除，而 `chapters` 删除会级联清掉 `history`（阅读进度/历史）。
        // 因此把三种情况严格分开：
        //  - 库根/条目暂时不可访问  → 抛 [LocalChaptersUnavailableException]，一行都不删；
        //  - 条目在磁盘上确实不存在 → 同样抛异常（删除整本书是 ComicLibraryScanner 在
        //    成功枚举 `comic/` 之后的责任，不在章节同步里做）；
        //  - 目录可读且确实没有章节 → 返回空列表（用户真的把章节文件删光了，允许清理）。
        val mangaEntry = when (val resolution = fileSystem.resolveMangaEntry(manga.url)) {
            is MangaEntryResolution.Found -> resolution.entry
            is MangaEntryResolution.Unavailable -> throw LocalChaptersUnavailableException(
                "cannot access local manga '${manga.url}': ${resolution.reason}",
                resolution.cause,
            )
            MangaEntryResolution.Missing -> throw LocalChaptersUnavailableException(
                "local manga '${manga.url}' is not present in the local source directory",
            )
        }

        // 目录子项只枚举一次，供"纯图片目录判定"与章节构建共用；
        // 枚举失败（SAF 抛异常 / listFiles 返回 null）不是"空目录"，必须抛异常。
        val directoryChildren = if (mangaEntry.isDirectory) {
            LocalSourceFileSystem.listChildrenOrNull(mangaEntry)
                ?: throw LocalChaptersUnavailableException(
                    "failed to list local manga directory '${manga.url}'",
                )
        } else {
            null
        }

        // 单文件漫画：文件本身即唯一“章节”（url 与 manga.url 相同，getFormat 按文件直接解析）。
        // 根目录的「纯图片目录」同样按单文件处理（目录本身 = 一个可阅读漫画，章节即目录自身）。
        val isSingleFile = directoryChildren == null || isImageOnlyDirectory(directoryChildren)

        // 多目录 ZIP（Phase 3-C-1）：单文件 archive 内存在 >=2 个有效顶层阅读单元 → 每个单元一个章节。
        // 仅一次流式遍历 entry 头（不解压），0/1 单元返回 null → 保持普通单 ZIP 单章节行为。
        //
        // 遍历抛异常（归档损坏/暂时不可读）时不得把结果当成"没有单元"：单章节行为本身
        // 不会删除任何行（url 仍是 manga.url），所以这里保持 null 是安全的。
        val multiDirUnits = if (isSingleFile && directoryChildren == null) {
            runCatching {
                mangaEntry.archiveReader(context).use { reader ->
                    reader.useEntries { entries -> detectMultiDirUnits(entries) }
                }
            }.getOrNull()
        } else {
            null
        }

        val chapters = if (multiDirUnits != null) {
            // 多目录 ZIP：每个阅读单元一个章节。url = manga.url/单元名（根图片单元用尾斜杠 manga.url/）。
            // 顶层目录名原样保留（中文/空格不转义，与多 ZIP 文件夹章节同约定，避免双重 URL 编码）。
            multiDirUnits.map { unit ->
                SChapter.create().apply {
                    val unitName = if (unit.isEmpty()) ROOT_UNIT_NAME else unit
                    url = if (unit.isEmpty()) "${manga.url}/" else "${manga.url}/$unit"
                    name = unitName
                    date_upload = mangaEntry.lastModified()
                    chapter_number = ChapterRecognition
                        .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                        .toFloat()
                    // 多目录单元不读取根级 ComicInfo（根级元数据属于整册，避免其 title 覆盖 Part 名）；
                    // 子目录内各自的 ComicInfo.xml 元数据增强留待后续阶段。
                }
            }
        } else {
            val chapterFiles = if (isSingleFile) {
                listOf(mangaEntry)
            } else {
                // C-30：必须复用上面**已成功枚举**的 directoryChildren，不能重新 listFiles()。
                // 旧实现 `mangaEntry.listFiles().orEmpty()` 会在第二次枚举失败时静默变成空列表，
                // 于是"一次瞬时 IO 失败"= "这本书没有章节" = 章节行与历史被级联删除。
                directoryChildren
                    .filterNot { it.name.orEmpty().startsWith('.') }
                    // 需求三 case C：归档类章节必须内容有效（archive 内至少存在 1 个有效漫画页图片），
                    // 不能仅凭扩展名把无效 zip（改名/损坏/纯文本）误计为章节。
                    // C-30：只有"确认无效"才排除，读不到（UNKNOWN）保留，详见 [isChapterFile]。
                    .filter { isChapterFile(it) }
            }
            chapterFiles
                .map { chapterFile ->
                    SChapter.create().apply {
                        url = if (isSingleFile) manga.url else "${manga.url}/${chapterFile.name}"
                        // 章节名 = 实际文件/文件夹名原样（zip 保留扩展名，如 "01.zip"；目录显示目录名）。
                        // 不人为生成「第一章/第二章」等章节序号。
                        name = chapterFile.name.orEmpty()
                        date_upload = chapterFile.lastModified()
                        chapter_number = ChapterRecognition
                            .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                            .toFloat()

                        // 单个损坏/不可读的章节文件不得让整个目录的章节列表消失：
                        // 原实现任一章节抛异常都会中断 getChapterList，界面表现为
                        // "这个文件夹没有章节"（上游 0.21.0 同类修复）。这里按章节隔离，
                        // 保留其余可读章节；取消异常继续向上传播。
                        try {
                            val format = Format.valueOf(chapterFile)
                            if (format is Format.Epub) {
                                format.file.epubReader(context).use { epub ->
                                    epub.fillMetadata(manga, this)
                                }
                            } else {
                                getComicInfoForChapter(chapterFile) { stream ->
                                    setChapterDetailsFromComicInfoFile(stream, this)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logcat(LogPriority.ERROR, e) { "Failed to read metadata for ${this.name}" }
                        }
                    }
                }
        }.sortedWith { c1, c2 ->
            c2.name.compareToCaseInsensitiveNaturalOrder(c1.name)
        }

        // Copy the cover from the first chapter found if not available
        if (manga.thumbnail_url.isNullOrBlank()) {
            chapters.lastOrNull()?.let { chapter ->
                updateCover(chapter, manga)
            }
        }

        android.util.Log.i("ZipPerfTrace", "local_chapters_list_ready count=${chapters.size}")
        chapters
    }

    /** 归档文件内容有效性（需求三 case C）：archive 内至少存在 1 个有效漫画页图片才算有效章节。
     *  仅流式遍历 entry 头（不解压），复用 [isArchiveComicPageImageName] 判定 —— 与
     *  [ArchivePageLoader] 的过滤链（只排垃圾、保留 `cover.*`）保持同一口径（P2-22）。
     *
     *  C-30：必须区分"归档内容为空/无效"与"归档打不开"。返回值见 [ArchiveValidity]。
     *  旧实现 `getOrDefault(false)` 把异常吞成 `false`，于是一次瞬时 IO 失败就让该章节
     *  从列表里消失，章节行随之被同步逻辑删除（连同该章的已读/进度）。
     */
    private fun archiveValidity(file: UniFile): ArchiveValidity = try {
        file.archiveReader(context).use { reader ->
            val hasPages = reader.useEntries { entries ->
                entries.any { it.isFile && isArchiveComicPageImageName(it.name) }
            }
            if (hasPages) ArchiveValidity.VALID else ArchiveValidity.INVALID
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) {
            "LocalSource: could not inspect archive '${SensitiveLog.path(file.name.orEmpty())}'"
        }
        ArchiveValidity.UNKNOWN
    }

    /** 归档类章节的内容有效性（C-30）：[UNKNOWN] 表示"没读到"，必须按"仍然存在"处理。 */
    private enum class ArchiveValidity { VALID, INVALID, UNKNOWN }

    /**
     * 章节文件是否应当计入章节列表。
     *
     * 保守原则（C-30）：只有**确认无效**（归档能打开且里面一张漫画页都没有）才排除；
     * 归档打不开（[ArchiveValidity.UNKNOWN]）一律保留 —— 保留一个暂时不可读的章节
     * 只是多点一次才报错，丢掉它则会删除章节行与阅读进度，两者代价完全不对等。
     */
    private fun isChapterFile(file: UniFile): Boolean {
        if (file.isDirectory) return true
        if (file.extension.equals("epub", true)) return true
        if (!Archive.isSupported(file)) return false
        return archiveValidity(file) != ArchiveValidity.INVALID
    }

    /**
     * 有效章节的权威轻量枚举（与 [getChapterList] 完全同一套分派规则，但不创建 SChapter、
     * 不读取 ComicInfo 等元数据）。专供「打开前章节数量判定」使用：单个 ZIP / 多目录 ZIP /
     * 纯图片目录 / 文件夹多文件统一走这里，保证书架点击与扫描/详情/阅读器使用同一份有效章节结果。
     *
     * 返回章节 url 列表（语义同 DB 章节 url）：
     * - 单文件 archive：多目录 ZIP 有 >=2 个有效单元 → 每单元一个 url；否则文件自身即唯一章节；
     * - 纯图片目录：目录自身即唯一章节；
     * - 文件夹：每个有效子项（目录/有效归档/epub）一个 url，与 [getChapterList] 同一过滤器；
     *   一旦收集到 2 个即可停止（判定只区分 0/1/>=2，避免大文件夹逐项全量校验）。
     * 目录不存在/解析失败返回 emptyList（调用方按 0 章处理，绝不误进阅读器）。
     *
     * **注意**：本方法是只读的"能不能进阅读器"判定，返回空列表不会删除任何 DB 记录，
     * 因此这里保持"读不到 → 空"的宽松语义（调用方拿到 0 章只会阻止进入阅读器，
     * 不会触发章节同步）。**切勿**把它接到删除路径上：只有 [getChapterList] 的返回值
     * 才参与章节增删，而它用 [LocalChaptersUnavailableException] 区分"读不到"与"空"。
     */
    suspend fun listValidChapterUrls(manga: SManga): List<String> = withIOContext {
        val mangaEntry = fileSystem.getMangaDirectory(manga.url) ?: return@withIOContext emptyList()
        val directoryChildren = if (mangaEntry.isDirectory) {
            LocalSourceFileSystem.listChildrenOrNull(mangaEntry) ?: return@withIOContext emptyList()
        } else {
            null
        }
        val isSingleFile = directoryChildren == null || isImageOnlyDirectory(directoryChildren)

        if (isSingleFile && directoryChildren == null) {
            // 与 getChapterList 相同的多目录 ZIP 检测（detectMultiDirUnits 同一函数）。
            val units = runCatching {
                mangaEntry.archiveReader(context).use { reader ->
                    reader.useEntries { entries -> detectMultiDirUnits(entries) }
                }
            }.getOrNull()
            if (units != null) {
                return@withIOContext units.map { unit ->
                    if (unit.isEmpty()) "${manga.url}/" else "${manga.url}/$unit"
                }
            }
            return@withIOContext listOf(manga.url)
        }
        if (isSingleFile) {
            return@withIOContext listOf(manga.url)
        }

        // 文件夹：与 getChapterList 同一过滤规则，收集到 2 个即停。
        val result = mutableListOf<String>()
        for (child in directoryChildren.orEmpty()) {
            val name = child.name.orEmpty()
            if (name.startsWith('.')) continue
            val valid = isChapterFile(child)
            if (valid) {
                result.add("${manga.url}/$name")
                if (result.size >= 2) break
            }
        }
        result
    }

    /**
     * 章节封面（首图）缓存 URI：按与 Reader 页枚举同一套 Format 规则找到章节内第一个
     * 有效漫画页图片（[isComicPageImageName]，排除 cover.*、thumbs.db），把原始字节写入
     * app 私有缓存 `cacheDir/local_chapter_covers/` 并返回 file:// URI（Coil 可直接加载）。
     * 只读写首图（不解压整册、不重复扫描）；已缓存时直接返回，不重复提取。
     * 任何失败返回 null（UI 按占位图处理，不影响网格使用）。
     */
    suspend fun getChapterCoverUri(chapter: SChapter): String? = withIOContext {
        try {
            val cacheFile = chapterCoverFile(chapter.url)
            if (cacheFile.exists() && cacheFile.length() > 0L) {
                return@withIOContext Uri.fromFile(cacheFile).toString()
            }
            val bytes: ByteArray? = when (val format = getFormat(chapter)) {
                is Format.Archive -> format.file.archiveReader(context).use { reader ->
                    reader.useEntries { entries ->
                        entries
                            .filter { it.isFile && isComicPageImageName(it.name) }
                            .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
                            .firstOrNull()
                            ?.let { reader.getInputStream(it.name)?.readBytes() }
                    }
                }
                is Format.ArchiveSubdir -> format.file.archiveReader(context).use { reader ->
                    reader.useEntries { entries ->
                        entries
                            .filter {
                                it.isFile &&
                                    archiveContainsSubdir(format.subdir, it.name) &&
                                    isComicPageImageName(it.name)
                            }
                            .sortedWith { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
                            .firstOrNull()
                            ?.let { reader.getInputStream(it.name)?.readBytes() }
                    }
                }
                is Format.Directory -> format.file.listFiles()
                    ?.let { children ->
                        // P2-22：与 DirectoryPageLoader / 页数统计同一套目录页规则（同一份 names 快照）。
                        val names = children.mapNotNull { it.name }
                        children
                            .filter { !it.isDirectory && isDirectoryComicPageName(it.name.orEmpty(), names) }
                            .sortedWith { a, b ->
                                a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty())
                            }
                            .firstOrNull()
                            ?.openInputStream()
                            ?.readBytes()
                    }
                is Format.Epub -> format.file.epubReader(context).use { epub ->
                    epub.getImagesFromPages().firstOrNull()?.let { epub.getInputStream(it)?.readBytes() }
                }
            }
            if (bytes == null || bytes.isEmpty()) return@withIOContext null
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeBytes(bytes)
            Uri.fromFile(cacheFile).toString()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "LocalSource.getChapterCoverUri failed for chapter '${SensitiveLog.path(chapter.url)}'"
            }
            null
        }
    }

    /** 章节封面缓存文件（按章节 url 稳定寻址：url 唯一、含 manga 前缀，跨重扫稳定）。 */
    private fun chapterCoverFile(chapterUrl: String): File {
        val dir = File(context.cacheDir, CHAPTER_COVER_DIR).apply {
            if (!exists()) mkdirs()
        }
        val safe = chapterUrl
            .replace('/', '_')
            .replace('\\', '_')
            .take(80)
        return File(dir, "${safe}_${chapterUrl.hashCode().toUInt().toString(16)}.jpg")
    }

    // Filters
    override fun getFilterList() = FilterList(OrderBy.Popular(context))

    // Unused stuff
    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException("Unused")

    fun getFormat(chapter: SChapter): Format {
        try {
            // 按最后一个 '/' 切分：`Ri/Volume1/0.zip` → 目录 `Ri/Volume1` + 文件 `0.zip`；
            // 根目录单文件 `A.zip` 无 '/' → 直接在根目录查找。
            // 多目录 ZIP 章节：`Manga.zip/Part 1` 或 `Manga.zip/`（根图片单元）
            // → dirPath=`Manga.zip` 是 archive 文件 → ArchiveSubdir(file, 顶层段名)。
            val parts = chapter.url.split('/')
            val fileName = parts.last()
            val dirPath = parts.dropLast(1).joinToString("/")
            if (dirPath.isNotEmpty()) {
                val dirEntry = fileSystem.getBaseDirectory()?.let { fileSystem.findChild(it, dirPath) }
                if (dirEntry != null && Archive.isSupported(dirEntry)) {
                    return Format.ArchiveSubdir(dirEntry, fileName)
                }
            }
            val file = if (dirPath.isEmpty()) {
                fileSystem.getBaseDirectory()?.findFile(fileName)
            } else {
                fileSystem.findChild(fileSystem.getBaseDirectory(), dirPath)?.findFile(fileName)
            }
            return file?.let(Format.Companion::valueOf)
                ?: run {
                    logcat(LogPriority.ERROR) {
                        "LocalSource.getFormat: file for chapter '${SensitiveLog.path(
                            chapter.url,
                        )}' not found (fileName='$fileName')"
                    }
                    throw Exception(context.stringResource(MR.strings.chapter_not_found))
                }
        } catch (e: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format))
        }
    }

    /**
     * 章节实际可用页数（需求四/五）：与 Reader 页枚举**完全同规则**统计——
     * - Archive/ArchiveSubdir：archive 内 isFile + 子目录过滤 + [isArchiveComicPageImageName] + [ImageUtil.isImage]；
     * - Directory：listFiles 中非目录 + [isDirectoryComicPageName] + [ImageUtil.isImage]；
     * - Epub：getImagesFromPages().size。
     *
     * P1-6：archive 分支此前只判 `isImage`（扩展名），会把 macOS 的 `._001.jpg` 计入页数，
     * 于是「书架显示 N 页」与 Reader 实际可读页数不一致。现在与 Reader 共用同一判定。
     *
     * P2-22：archive 分支改用 [isArchiveComicPageImageName]（只排垃圾、**保留 `cover.*`**），
     * 与 `ArchivePageLoader` 一致；此前用 [isComicPageImageName] 会漏算 CBZ 里的 `cover.jpg`，
     * 导致详情页页数比阅读器少一页。
     */
    suspend fun getChapterPageCount(chapter: SChapter): Int? = withIOContext {
        try {
            when (val format = getFormat(chapter)) {
                is Format.Archive -> format.file.archiveReader(context).use { reader ->
                    reader.useEntries { entries ->
                        entries.count {
                            it.isFile &&
                                isArchiveComicPageImageName(it.name) &&
                                ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
                        }
                    }
                }
                is Format.ArchiveSubdir -> format.file.archiveReader(context).use { reader ->
                    reader.useEntries { entries ->
                        entries.count {
                            it.isFile &&
                                isArchiveComicPageImageName(it.name) &&
                                archiveContainsSubdir(format.subdir, it.name) &&
                                ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
                        }
                    }
                }
                is Format.Directory -> format.file.listFiles()
                    ?.let { children ->
                        // P2-22：与 DirectoryPageLoader 同一套「目录页」规则（cover.* 在没有其它正文图时
                        // 就是正文），否则详情页显示 0 页、阅读器却有 1 页（或反之）。
                        val names = children.mapNotNull { it.name }
                        children.count {
                            !it.isDirectory && isDirectoryComicPageName(it.name.orEmpty(), names) &&
                                ImageUtil.isImage(it.name)
                        }
                    }
                is Format.Epub -> format.file.epubReader(context).use { epub ->
                    epub.getImagesFromPages().size
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "LocalSource.getChapterPageCount failed for chapter '${SensitiveLog.path(chapter.url)}'"
            }
            null
        }
    }

    /**
     * 目录直接包含图片、且不含子目录/归档/电子书 → 视为一个“纯图片目录”漫画（章节即目录自身）。
     * 只要目录里有受支持的归档（zip/cbz…）或 epub，就按文件夹漫画处理（每个归档/子目录是一个章节）：
     * 否则扫描器预提取写入的 cover.jpg 会让「含 zip 的文件夹」被误判为纯图片目录，
     * 导致 zip 章节全部消失、只能看到目录内图片（多ZIP 无法阅读的老 Bug）。
     *
     * C-30：枚举结果由调用方传入（同一轮只枚举一次、且必须已成功）。旧实现在这里再
     * `listFiles()` 一次并在失败时 `getOrElse { emptyList() }` —— 一次权限抖动就会让含 zip
     * 的文件夹被误判成"纯图片目录"，章节列表随之从 N 章塌缩成 1 章，触发误删。
     */
    private fun isImageOnlyDirectory(children: List<UniFile>): Boolean {
        if (children.any { it.isDirectory }) return false
        if (children.any { Archive.isSupported(it) || it.extension.equals("epub", true) }) return false
        // P1-6：只有 AppleDouble/缩略图垃圾的目录不是漫画（否则会入架但打开即错误页）。
        // P2-22：改用与阅读器同一套目录页判定（`cover.*` 在无其它正文图时算正文），
        // 同时覆盖大小写扩展名 / `.jpeg`（旧实现用大小写敏感的 ImageUtil.isImage(name)，
        // 纯大写图片目录会被误判成"文件夹漫画"从而一章都没有）。
        val names = children.mapNotNull { it.name }
        return children.any { !it.isDirectory && isDirectoryComicPageName(it.name.orEmpty(), names) }
    }

    /**
     * 书架点击直进阅读器用：url 对应的顶层目录是否为「纯图片目录」漫画（无子目录/归档/电子书，
     * 但含至少一个受支持图片）。目录不存在/含子目录/含归档 → false（保持文件夹漫画章节选择行为）。
     */
    suspend fun isImageOnlyManga(url: String): Boolean = withIOContext {
        val entry = fileSystem.getMangaDirectory(url) ?: return@withIOContext false
        val children = LocalSourceFileSystem.listChildrenOrNull(entry) ?: return@withIOContext false
        isImageOnlyDirectory(children)
    }

    /**
     * 章节封面（首图）提取。
     *
     * P1-6：这里**不按** [isComicPageImageName] 过滤（该规则会排除 `cover.*`，
     * 而封面提取恰恰需要它），但必须排除 [isJunkEntryName] 认定的垃圾条目
     * （`._001.jpg` 等扩展名像图片、内容却是 AppleDouble 元数据）。
     */
    private fun updateCover(chapter: SChapter, manga: SManga): UniFile? {
        return try {
            when (val format = getFormat(chapter)) {
                is Format.Directory -> {
                    val entry = format.file.listFiles()
                        ?.sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(
                                f2.name.orEmpty(),
                            )
                        }
                        ?.find {
                            !it.isDirectory &&
                                !isJunkEntryName(it.name) &&
                                ImageUtil.isImage(it.name) { it.openInputStream() }
                        }

                    entry?.let { coverManager.update(manga, it.openInputStream()) }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                                .find {
                                    it.isFile &&
                                        !isJunkEntryName(it.name) &&
                                        ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
                                }
                        }

                        entry?.let { coverManager.update(manga, reader.getInputStream(it.name)!!) }
                    }
                }
                is Format.ArchiveSubdir -> {
                    format.file.archiveReader(context).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .filter {
                                    it.isFile &&
                                        !isJunkEntryName(it.name) &&
                                        archiveContainsSubdir(format.subdir, it.name)
                                }
                                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                                .find { ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        }

                        entry?.let { coverManager.update(manga, reader.getInputStream(it.name)!!) }
                    }
                }
                is Format.Epub -> {
                    format.file.epubReader(context).use { epub ->
                        val entry = epub.getImagesFromPages().firstOrNull()

                        entry?.let { coverManager.update(manga, epub.getInputStream(it)!!) }
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error updating cover for ${manga.title}" }
            null
        }
    }

    companion object {
        const val ID = 0L
        const val HELP_URL = "https://github.com/MiXandr/Yomik/blob/main/meta/HELP.md#local-files"

        /** 多目录 ZIP 根图片单元的章节展示名（url 用尾斜杠 `${manga.url}/` 表达根，见 getChapterList）。 */
        internal const val ROOT_UNIT_NAME = "Root"

        /** 章节封面缓存目录（app 私有缓存，ephemeral：清缓存/清数据后由网格重新提取）。 */
        private const val CHAPTER_COVER_DIR = "local_chapter_covers"

        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds
    }
}

fun Manga.isLocal(): Boolean = source == LocalSource.ID

/** A local archive entry (like `0.zip` or a deep `Author/Vol01.zip`): a single-file comic. */
fun Manga.isSingleFileLocalComic(): Boolean =
    isLocal() && Archive.isSupportedName(url.substringAfterLast('/'))

/** A local entry that is a real folder or a deep/multi-part entry that needs aggregation:
 *  the only kind that should show the folder badge. */
fun Manga.isLocalFolderComic(): Boolean = isLocal() && !isSingleFileLocalComic()

/** ZIP 内部是否为“可作为漫画页”的图片：复用 [isImageExtension] 的扩展名判断，排除封面/系统缩略图
 *  （cover.*、thumbs.db 不计入阅读单元，Phase 3-B §1.4）。public 以便 JVM 单测直接覆盖。
 *
 *  大小写与 `.jpeg` 的处理已在 [isImageExtension] 源头完成（审计 R18 · C-02），
 *  这里只需负责排除封面/元数据文件。历史缺陷：曾把**原始大小写**的 `name` 传给
 *  区分大小写的 `isImageExtension`，导致 `.JPG` / `.PNG` / `.JPEG` 一律被判为非漫画页。
 *
 *  **P1-6**：进一步复用 [isJunkEntryName]，排除 macOS 打包产生的 AppleDouble（`._001.jpg`）
 *  与 `__MACOSX/` 内容，以及 thumbs.db/desktop.ini 等。这类条目的扩展名仍是 `.jpg`，
 *  只判扩展名必然被当成漫画页 → 用户看到满屏"无法解码"的错误页。
 *  这是**所有**漫画页枚举入口共用的唯一判定（ArchivePageLoader / DirectoryPageLoader /
 *  LocalSource 页数统计与章节封面 / 扫描器内容判定），不要在各处另写一套。 */
fun isComicPageImageName(name: String): Boolean {
    if (isJunkEntryName(name)) return false
    val start = name.lastIndexOf('/').let { if (it >= 0) it + 1 else 0 }
    if (name.length - start >= 6 && name.startsWith("cover.", startIndex = start, ignoreCase = true)) return false
    return isImageExtension(name)
}

/**
 * 是否为「封面文件名」（`cover.jpg` / `Cover.PNG` / `cover.webp`……）：只看文件名，不看上下文。
 *
 * P2-22：`cover.*` **不能在所有入口一律排除** —— 目录型漫画里的 `cover.jpg` 可能是扫描器
 * 预提取写入的元数据（应排除），也可能是用户自己唯一的正文图（必须可读）。真正的取舍只能由
 * 调用方按**上下文**决定，所以这里把「是不是封面名」与「是不是漫画页」拆成两个独立谓词：
 *  - [`isComicPageImageName`]：`cover.*` 一律不是页（压缩包/单元检测等**无目录上下文**的场景）；
 *  - [`isDirectoryComicPageName`]：目录场景，`cover.*` 在**没有别的正文图**时就是正文。
 *
 * 判定与 [`LocalCoverManager`] 的封面寻址规则一致（文件名主干 == "cover"，且是受支持图片扩展名），
 * 否则会出现「扫描器认为是封面、阅读器认为是正文」的第三种口径。
 */
fun isCoverArtImageName(name: String?): Boolean {
    if (name == null) return false
    if (isJunkEntryName(name)) return false
    val base = name.substringAfterLast('/')
    if (base.isEmpty()) return false
    val stem = base.substringBeforeLast('.', base)
    if (!stem.equals("cover", ignoreCase = true)) return false
    return isImageExtension(base)
}

/**
 * **目录型漫画**的页判定（P2-22 的权威规则；[DirectoryPageLoader] / [`LocalSource`] 页数统计与
 * 章节封面共用，不要各写一套）。
 *
 * 规则（与压缩包分支**有意不同**，见 [isArchiveComicPageImageName]）：
 * 1. 常规漫画页 → 是（[isComicPageImageName]）；
 * 2. 垃圾/元数据/非图片 → 不是；
 * 3. `cover.*` → **只有在该目录没有任何常规漫画页时**才算正文。
 *
 * 为什么第 3 条这样定：
 *  - 目录里既有正文图又有 `cover.jpg` 时，后者是 App 提取写入的封面元数据（`LocalCoverManager`）——
 *    排除它才不会让纯图片目录漫画多出一个重复尾页；
 *  - 目录里**只有** `cover.*` 时，若仍排除，就会出现「扫描器判定可入库 → 章节存在 → 打开 0 页 →
 *    阅读器报"页面列表为空"并退出」的自相矛盾（本项报告的缺陷）。此时唯一的图就是用户能看到的内容，
 *    排除它等于**丢弃用户真正的图片**，违反"不得误删或忽略用户真正的漫画正文图片"。
 *
 * 因此"只有封面"的目录现在是**可读的 1 页漫画**，而不是"入架但打不开"的坏书。
 *
 * @param siblingNames 同目录下**所有**直接子项的名字（含自身），用于判断是否存在其它正文图。
 */
fun isDirectoryComicPageName(name: String, siblingNames: Collection<String>): Boolean {
    if (isComicPageImageName(name)) return true
    if (!isCoverArtImageName(name)) return false
    // cover.*：目录里没有任何常规漫画页时，它才是唯一内容 → 视为正文。
    return siblingNames.none { isComicPageImageName(it) }
}

/**
 * **压缩包内**的页判定（P2-22）：与 [`ArchivePageLoader`] 的过滤链保持一致 —— 只排除
 * [`isJunkEntryName`] 认定的垃圾条目，**保留 `cover.*`**。
 *
 * 为什么与目录分支相反：CBZ 里的 `cover.jpg` 是用户自己的内容，很多单行本的第一页就叫
 * `cover.jpg`。历史上 `LocalSource.archiveContainsComicPages` 误用了
 * [`isComicPageImageName`]（会排除 cover.*），于是"只有 cover.jpg 的 CBZ"在文件夹漫画里
 * 被当成无效章节丢弃，而 `ArchivePageLoader` 打开同一文件却能显示那一页 —— 同一份数据两套结论。
 *
 * 注意：这里只做**文件名**层面的判定（扩展名大小写不敏感）；内容嗅探仍由 loader 负责。
 */
fun isArchiveComicPageImageName(name: String?): Boolean {
    if (name == null) return false
    if (isJunkEntryName(name)) return false
    return isImageExtension(name)
}

/**
 * 单 ZIP 内“有效顶层阅读单元”检测（Phase 3-B §1 定稿算法；纯函数，仅遍历 entry 头，不解压数据）：
 * - ZIP 根目录直接图片 → 单元 `""`（ZIP 根）；
 * - 每个有效顶层目录 → 单元 = 顶层段名；有效 = 该段下存在至少 1 张 [isComicPageImageName] 图片；
 * - 排除 `__MACOSX` / 隐藏顶层段 / 纯元数据目录（无漫画页图片）；
 * - 0 或 1 个单元 → 返回 null（普通单 ZIP：保持单章节连续阅读）；
 * - >= 2 个单元 → 多目录 ZIP：每个单元一个章节。
 */
fun detectMultiDirUnits(entries: Sequence<ArchiveEntry>): List<String>? {
    var hasRootImages = false
    val topHasImages = mutableMapOf<String, Boolean>()
    entries.forEach { entry ->
        val top = entry.name.substringBefore('/', "")
        if (top.isEmpty()) {
            if (entry.isFile && isComicPageImageName(entry.name)) hasRootImages = true
        } else {
            topHasImages.putIfAbsent(top, false)
            if (entry.isFile && isComicPageImageName(entry.name)) topHasImages[top] = true
        }
    }
    val units = mutableListOf<String>()
    if (hasRootImages) units.add("")
    topHasImages
        .filter { (top, hasImage) ->
            // P1-6：隐藏段（含 `._` 开头的 AppleDouble 目录）与 `__MACOSX` 一律不是阅读单元；
            // `isJunkEntryName` 覆盖大小写变体，避免 `__macOSX` 漏网。
            top.isNotBlank() && !top.startsWith('.') && !isJunkEntryName("$top/") && hasImage
        }
        .keys
        .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
        .forEach { units.add(it) }
    return units.takeIf { it.size >= 2 }
}

fun Source.isLocal(): Boolean = id == LocalSource.ID

fun DomainSource.isLocal(): Boolean = id == LocalSource.ID
