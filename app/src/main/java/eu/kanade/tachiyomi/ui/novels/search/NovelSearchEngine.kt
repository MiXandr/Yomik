package eu.kanade.tachiyomi.ui.novels.search

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.novel.epub.BlockType
import eu.kanade.tachiyomi.data.novel.epub.EpubContent
import eu.kanade.tachiyomi.data.novel.epub.EpubNovelParser
import eu.kanade.tachiyomi.ui.novels.reader.UniFileByteSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import logcat.LogPriority
import tachiyomi.core.common.util.system.SensitiveLog
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetHiddenSpaceIds
import tachiyomi.domain.novel.content.LargeTxtIndex
import tachiyomi.domain.novel.content.LargeTxtIndexCache
import tachiyomi.domain.novel.content.NovelContentCache
import tachiyomi.domain.novel.content.NovelProgress
import tachiyomi.domain.novel.content.ParsedNovel
import tachiyomi.domain.novel.content.TextEncodingDetector
import tachiyomi.domain.novel.content.TxtNovelParser
import tachiyomi.domain.novel.content.TxtParagraphs
import tachiyomi.domain.novel.model.Novel
import tachiyomi.domain.novel.model.NovelFormat
import tachiyomi.domain.novel.model.NovelType
import tachiyomi.domain.novel.repository.NovelRepository
import tachiyomi.domain.storage.service.LocalLibraryRoot
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.nio.charset.Charset

/**
 * One full-text search hit of the novel reader.
 *
 * [chapterIndex] indexes the reader's chapter list for [novelId] (the same order the reader exposes
 * in its TOC). [paragraphOrdinal] is the 0-based index among the chapter's **text blocks**, and is
 * exactly the ordinal `ChapterDoc.segments` / `SegmentLanding.ordinal` expects:
 *  - TXT / directory novels: the index into `TxtParagraphs.split(chapterText)` - the reader renders
 *    exactly that list as its text blocks;
 *  - EPUB: the index among the `EpubContent.Text` blocks that produce a text segment, so `Image`
 *    blocks and `BlockType.HR` / `BlockType.SPACE` blocks (rendered by `ChapterDoc` without a
 *    segment) do not increment it. Chapter 0 additionally includes the text blocks of the leading
 *    cover pages the reader drops and re-renders in front of it.
 *
 * [paragraphText] is the untruncated paragraph, so the reader can verify the landing position
 * independently of the (possibly windowed) [snippet].
 *
 * [withinChapterFraction] is a **layout-plausible estimate**: cumulative `TxtParagraphs.displayWidth`
 * of the text blocks before the match plus the width of the matched block before the match start,
 * divided by the chapter's total display width. It converges to the reader's authoritative fraction
 * (which is measured on the laid-out document) after the jump, but is not identical to it: images,
 * heading rendering and the reader's typography settings shift the real fraction slightly.
 *
 * [overallProgress] is computed with the shared progress model ([NovelProgress.overall]) — the same
 * formula as the reader's bottom percentage — so search results and the reader agree.
 */
data class NovelSearchHit(
    val novelId: Long,
    val novelTitle: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphOrdinal: Int,
    val paragraphText: String,
    val snippet: String,
    val highlightStart: Int,
    val highlightEnd: Int,
    val withinChapterFraction: Float,
    val overallProgress: Double,
    val chapterCount: Int,
    /**
     * 1-based ordinal of this match **within its paragraph** (see [NovelSearchHit.key]).
     *
     * This exists because `highlightStart` cannot identify a hit: it is a *snippet-local* offset and
     * two different matches of a long paragraph can collapse to the same value once the snippet
     * window trims the head. `(paragraphOrdinal, occurrenceIndex)` is unique per chapter by
     * construction, which is what a `LazyColumn` key needs.
     */
    val occurrenceIndex: Int = 1,
) {
    /**
     * Stable and **globally unique** `LazyColumn` key.
     *
     * Regression guard: this used to end with `highlightStart`, which produced duplicate keys
     * (`Key "35:53:63:33" was already used` crashed the app on a Redmi K60 when scrolling results).
     * `occurrenceIndex` is derived from the match enumeration order, so it is stable across
     * re-scrolls and cannot collide inside a paragraph.
     */
    val key: String get() = "$novelId:$chapterIndex:$paragraphOrdinal:$occurrenceIndex"
}

/** A windowed, single-line snippet plus the match range inside it. */
data class NovelSearchSnippet(
    val text: String,
    val highlightStart: Int,
    val highlightEnd: Int,
)

/**
 * Snapshot of a (possibly still running) search.
 *
 * [hits] is cumulative: every emission replaces the previous list, so the UI just assigns it.
 * [capped] means the total-hit cap was reached and [hits] is the first N matches.
 */
data class NovelSearchProgress(
    val hits: List<NovelSearchHit> = emptyList(),
    val running: Boolean = false,
    val capped: Boolean = false,
    val scannedNovels: Int = 0,
    val totalNovels: Int = 0,
)

/**
 * Pure text handling for full-text search: query folding, match enumeration, snippet windowing.
 *
 * Kept free of Android / Compose dependencies so it is directly unit-testable.
 *
 * Matching rules:
 *  - the query is trimmed; a blank query matches nothing;
 *  - ASCII letters are compared case-insensitively, and full-width ASCII letters/digits are folded
 *    to their half-width form for comparison (the user's characters are never rewritten in the
 *    returned text);
 *  - everything else — Chinese punctuation (`，。！？…`) and full-width punctuation included — is
 *    compared literally, so a CJK query is never normalized away;
 *  - matching never crosses paragraph boundaries: it is applied per text block.
 */
object NovelSearchText {

    /** Snippet target width in characters (~2 lines at the reference typography). */
    const val SNIPPET_MAX_CHARS: Int = 100

    /** Characters of context kept before the match inside the snippet. */
    const val SNIPPET_LEAD_CHARS: Int = 32

    fun normalizeQuery(raw: String): String = raw.trim()

    /**
     * Folds one char for comparison only: full-width ASCII digits/letters become half-width and
     * ASCII letters become lowercase. Length is preserved 1:1, which is what lets offsets found on
     * the folded form be reused directly on the original text.
     */
    fun foldChar(c: Char): Char = when {
        c in '\uFF10'..'\uFF19' -> '0' + (c - '\uFF10')
        c in '\uFF21'..'\uFF3A' -> 'a' + (c - '\uFF21')
        c in '\uFF41'..'\uFF5A' -> 'a' + (c - '\uFF41')
        c in 'A'..'Z' -> c + 32
        else -> c
    }

    /** [foldChar] over a whole string, skipping the allocation when nothing needs folding. */
    fun fold(s: String): String {
        var needsFold = false
        for (c in s) {
            if (c in 'A'..'Z' || c in '\uFF10'..'\uFF19' || c in '\uFF21'..'\uFF3A' || c in '\uFF41'..'\uFF5A') {
                needsFold = true
                break
            }
        }
        if (!needsFold) return s
        return buildString(s.length) { for (c in s) append(foldChar(c)) }
    }

    /**
     * Start offsets of every non-overlapping occurrence of [foldedQuery] in [text], at most
     * [limit]. [foldedQuery] must already be folded with [fold].
     */
    fun findMatchStarts(text: String, foldedQuery: String, limit: Int): List<Int> {
        if (foldedQuery.isEmpty() || limit <= 0) return emptyList()
        val n = text.length
        val m = foldedQuery.length
        if (n < m) return emptyList()
        val out = ArrayList<Int>(1)
        var i = 0
        val last = n - m
        while (i <= last) {
            var k = 0
            while (k < m && foldChar(text[i + k]) == foldedQuery[k]) k++
            if (k == m) {
                out += i
                if (out.size >= limit) return out
                i += m
            } else {
                i++
            }
        }
        return out
    }

    /**
     * Whitespace-collapsed form of a paragraph plus the mapping `originalOffset -> collapsedOffset`
     * (`map.size == text.length + 1`). Used so a snippet is a single line while the highlight range
     * still points at the exact matched characters.
     */
    class Flat(val text: String, val map: IntArray) {
        fun offsetOf(original: Int): Int = map[original.coerceIn(0, map.size - 1)]
    }

    fun flatten(paragraph: String): Flat {
        val sb = StringBuilder(paragraph.length)
        val map = IntArray(paragraph.length + 1)
        var pendingSpace = false
        for (i in paragraph.indices) {
            val c = paragraph[i]
            if (c.isWhitespace()) {
                map[i] = sb.length
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                map[i] = sb.length
                sb.append(c)
            }
        }
        map[paragraph.length] = sb.length
        return Flat(sb.toString(), map)
    }

    /**
     * Builds a single-line snippet around `[matchStart, matchEnd)` of [flat], adding ellipses when
     * the window cuts the paragraph, and returns the match range in snippet coordinates.
     */
    fun snippet(
        flat: Flat,
        matchStart: Int,
        matchEnd: Int,
        maxChars: Int = SNIPPET_MAX_CHARS,
        leadChars: Int = SNIPPET_LEAD_CHARS,
    ): NovelSearchSnippet {
        val text = flat.text
        val hs = flat.offsetOf(matchStart).coerceIn(0, text.length)
        val he = flat.offsetOf(matchEnd).coerceIn(hs, text.length)
        if (text.isEmpty()) return NovelSearchSnippet("", 0, 0)
        val width = maxChars.coerceAtLeast(1)
        val lead = leadChars.coerceIn(0, width)

        var ws = (hs - lead).coerceAtLeast(0)
        var we = (ws + width).coerceAtMost(text.length)
        if (we - ws < width) ws = (we - width).coerceAtLeast(0)
        // Never cut the match itself, even when the query is longer than the snippet window.
        if (we < he) we = he
        if (ws > hs) ws = hs
        // Do not split a surrogate pair at either window edge.
        if (ws in 1 until text.length && text[ws].isLowSurrogate()) ws--
        if (we in 1 until text.length && text[we].isLowSurrogate()) we++

        val sb = StringBuilder(we - ws + 2)
        if (ws > 0) sb.append('…')
        val prefix = sb.length
        sb.append(text, ws, we)
        if (we < text.length) sb.append('…')

        val hStart = (prefix + (hs - ws)).coerceIn(0, sb.length)
        val hEnd = (prefix + (he - ws)).coerceIn(hStart, sb.length)
        return NovelSearchSnippet(sb.toString(), hStart, hEnd)
    }
}

/**
 * Pure single-pass chapter scanner shared by the engine and the unit tests.
 *
 * The chapter's text blocks are scanned once: display widths are accumulated as the loop advances,
 * so the [NovelProgress] fraction needs no second pass over the chapter, and hits are finalized
 * only after the chapter's total width is known.
 */
object NovelSearchMatcher {

    /** Max hits kept per paragraph (a paragraph repeating a word 40 times must not flood the list). */
    const val MAX_HITS_PER_PARAGRAPH: Int = 5

    /** Hard cap of the whole result list. */
    const val MAX_TOTAL_HITS: Int = 500

    /**
     * Per-chapter scan budget (text blocks). A pathological chapter cannot stall the whole search;
     * the engine keeps scanning the remaining chapters.
     */
    const val MAX_BLOCKS_PER_CHAPTER: Int = 50_000

    /** Hits of one chapter, plus whether the per-chapter scan budget was exhausted. */
    data class ChapterScan(
        val hits: List<NovelSearchHit>,
        val budgetExhausted: Boolean,
    )

    /** One chapter's text blocks, for [scanAll]. */
    data class Chapter(val title: String, val blocks: List<String>)

    /**
     * Scans [blocks] (the chapter's text blocks, images already removed) for [query].
     *
     * @param remaining how many more hits the overall list can still accept.
     */
    fun scanChapter(
        novelId: Long,
        novelTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        blocks: List<String>,
        query: String,
        chapterCount: Int,
        remaining: Int = MAX_TOTAL_HITS,
        maxHitsPerParagraph: Int = MAX_HITS_PER_PARAGRAPH,
        blockBudget: Int = MAX_BLOCKS_PER_CHAPTER,
    ): ChapterScan {
        val q = NovelSearchText.normalizeQuery(query)
        if (q.isEmpty() || remaining <= 0 || blocks.isEmpty()) return ChapterScan(emptyList(), false)
        val foldedQuery = NovelSearchText.fold(q)
        val limit = blocks.size.coerceAtMost(blockBudget)
        val budgetExhausted = blocks.size > limit

        // Raw hits carry the width of everything before them; the fraction is finalized once the
        // chapter's total width is known (single pass, no second scan of the chapter).
        val raw = ArrayList<RawHit>(4)
        var prefixWidth = 0L
        var full = false

        for (ordinal in 0 until limit) {
            val text = blocks[ordinal]
            if (text.isEmpty()) continue
            // The width is needed for every block (the total is the fraction denominator), and for
            // a matched block it also gives the width of the text before the match.
            val width = TxtParagraphs.displayWidth(text)
            if (full) {
                // The overall cap was hit inside this chapter: keep accumulating widths so the
                // fractions already recorded stay correct, but stop producing hits.
                prefixWidth += width
                continue
            }
            val starts = NovelSearchText.findMatchStarts(text, foldedQuery, maxHitsPerParagraph)
            if (starts.isNotEmpty()) {
                val flat = NovelSearchText.flatten(text)
                for ((occurrence, start) in starts.withIndex()) {
                    val end = start + q.length
                    raw += RawHit(
                        ordinal = ordinal,
                        paragraph = text,
                        snippet = NovelSearchText.snippet(flat, start, end),
                        prefixWidth = prefixWidth + TxtParagraphs.displayWidth(text.substring(0, start)),
                        occurrenceIndex = occurrence + 1,
                    )
                    if (raw.size >= remaining) {
                        full = true
                        break
                    }
                }
            }
            prefixWidth += width
        }

        if (raw.isEmpty()) return ChapterScan(emptyList(), budgetExhausted)
        val totalWidth = prefixWidth.coerceAtLeast(1L)
        val hits = raw.map { r ->
            val fraction = (r.prefixWidth.toDouble() / totalWidth.toDouble()).toFloat().coerceIn(0f, 1f)
            NovelSearchHit(
                novelId = novelId,
                novelTitle = novelTitle,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                paragraphOrdinal = r.ordinal,
                paragraphText = r.paragraph,
                snippet = r.snippet.text,
                highlightStart = r.snippet.highlightStart,
                highlightEnd = r.snippet.highlightEnd,
                withinChapterFraction = fraction,
                overallProgress = NovelProgress.overall(chapterIndex, fraction, chapterCount),
                chapterCount = chapterCount,
                occurrenceIndex = r.occurrenceIndex,
            )
        }
        return ChapterScan(hits, budgetExhausted)
    }

    /**
     * Scans an in-memory chapter list end to end (unit tests, and callers that already hold the
     * whole book). The production engine streams chapter by chapter instead, so it never retains a
     * second copy of the book.
     */
    fun scanAll(
        novelId: Long,
        novelTitle: String,
        chapters: List<Chapter>,
        query: String,
        totalCap: Int = MAX_TOTAL_HITS,
    ): List<NovelSearchHit> {
        if (NovelSearchText.normalizeQuery(query).isEmpty() || chapters.isEmpty()) return emptyList()
        val out = ArrayList<NovelSearchHit>()
        for (index in chapters.indices) {
            val remaining = totalCap - out.size
            if (remaining <= 0) break
            out += scanChapter(
                novelId = novelId,
                novelTitle = novelTitle,
                chapterIndex = index,
                chapterTitle = chapters[index].title,
                blocks = chapters[index].blocks,
                query = query,
                chapterCount = chapters.size,
                remaining = remaining,
            ).hits
        }
        return out
    }

    private class RawHit(
        val ordinal: Int,
        val paragraph: String,
        val snippet: NovelSearchSnippet,
        val prefixWidth: Long,
        /** 1-based index of this match inside [paragraph]. */
        val occurrenceIndex: Int,
    )
}

/**
 * Streaming full-text search over the novel library.
 *
 * The design constraints, all of which are the reason this class is separate from the UI:
 *  - **off the main thread**: the whole flow runs on [Dispatchers.IO] via `flowOn`;
 *  - **cancellable**: the ViewModel cancels the previous search when a new query arrives; the
 *    engine re-checks cancellation between every chapter, so a library-wide scan stops promptly;
 *  - **incremental**: hits are emitted in batches of [BATCH_SIZE], so a long search shows results
 *    immediately instead of after the last book;
 *  - **no whole-book retention**: chapter content is produced one chapter at a time and dropped
 *    before the next one. Large single-file TXT streams chapter byte ranges (`readByteRange` +
 *    the charset detected once for the whole file), small TXT reuses the shared [NovelContentCache]
 *    parse (the same cache and keys the reader uses, so opening the book afterwards is free), EPUB
 *    reads blocks per chapter lazily, and directory novels read one chapter file at a time;
 *  - **same content as the reader**: chapters are produced exactly like
 *    `NovelReaderViewModel.loadChapters` / `loadChapterContent`, so text-block ordinals and the
 *    chapter table (including the EPUB leading-cover drop) match the reader;
 *  - **novels only**: the repository iterates the `novels` table, never comics;
 *  - **hidden space is a data-source boundary**: the hidden-space id set is resolved *before* any
 *    book is opened and applied to the candidate list, so a hidden novel is never indexed, never
 *    read and therefore cannot leak its title, chapter names or body text through a snippet. The
 *    filter lives here (not in the results UI) so a new caller cannot forget it.
 */
class NovelSearchEngine(
    private val repository: NovelRepository = Injekt.get(),
    private val context: Context = Injekt.get(),
    private val localLibraryRoot: LocalLibraryRoot = Injekt.get(),
    private val contentCache: NovelContentCache = Injekt.get(),
    private val largeIndexCache: LargeTxtIndexCache = Injekt.get(),
    /**
     * 用户手动指定的编码（P1-3）。
     *
     * 搜索必须与阅读器**用同一套编码**解同一本书，否则全文搜索会在 Big5 书上搜不到任何结果
     * （搜索按 GB18030 解出乱码，读者看到的正文却是正确的）——那种不一致比"搜不到"更难解释。
     */
    private val encodingOverrides: tachiyomi.domain.novel.service.NovelEncodingOverrideStore = Injekt.get(),
    private val epubParser: EpubNovelParser = EpubNovelParser(),
    private val getHiddenSpaceIds: GetHiddenSpaceIds = Injekt.get(),
) {

    /**
     * One chapter of the reader's chapter table, as the global chapter-name search needs it.
     *
     * [index] is the 0-based position in the reader's own chapter list; [href] is the EPUB href
     * (null for TXT / directory novels, which are opened by [index]).
     */
    data class NovelChapterRef(
        val title: String,
        val index: Int,
        val href: String?,
        val isEpub: Boolean,
    )

    /**
     * The reader's chapter names for [novel], for the global search's chapter-name index.
     *
     * Reuses the exact same [loadPlan] as the full-text search and the reader (EPUB cover-page
     * dropping, live streaming index for single-file TXT, DB rows for directory novels), so the
     * names/order searched here are the ones the reader actually shows. Only the chapter table is
     * built — no chapter body is read.
     */
    suspend fun chapterTitles(novel: Novel): List<NovelChapterRef> {
        val plan = try {
            loadPlan(novel)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) {
                "GlobalSearch: cannot load chapter names (${SensitiveLog.path(novel.relativePath)})"
            }
            null
        } ?: return emptyList()
        val isEpub = novel.format == NovelFormat.EPUB
        return plan.chapters.mapIndexed { index, chapter ->
            NovelChapterRef(
                title = chapter.title,
                index = index,
                href = if (isEpub) chapter.internalHref else chapter.path,
                isEpub = isEpub,
            )
        }
    }

    /**
     * Runs [query] over [scopeNovelId] (a single book) or the whole library when it is `null`.
     *
     * The returned flow is cold: collecting it starts the search and cancelling the collector
     * cancels the scan. Every emission is a complete snapshot of the results found so far.
     */
    fun search(query: String, scopeNovelId: Long?): Flow<NovelSearchProgress> = flow {
        val q = NovelSearchText.normalizeQuery(query)
        if (q.isEmpty()) {
            emit(NovelSearchProgress())
            return@flow
        }

        // Hidden space isolation happens on the candidate set, before any file is opened:
        // a book in the hidden space is never indexed, so neither its title, its chapter names
        // nor a body snippet can reach the results. Scanning "the current book" from inside the
        // reader keeps working because that path only ever resolves the book the user is reading
        // (and reading a hidden book is exactly the supported flow).
        //
        // The membership lookup is deliberately NOT wrapped in a catch: if it fails we must fail
        // closed (no scan, error surfaced) rather than fall through to an unfiltered library scan,
        // which is what returning an empty set here would mean.
        val novels = if (scopeNovelId != null) {
            listOfNotNull(repository.getNovelById(scopeNovelId))
        } else {
            val hiddenNovelIds = getHiddenSpaceIds.novelIdsSnapshot()
            if (hiddenNovelIds.isEmpty()) {
                repository.getAllNovels()
            } else {
                repository.getAllNovels().filterNot { it.id in hiddenNovelIds }
            }
        }
        val totalNovels = novels.size
        val hits = ArrayList<NovelSearchHit>()
        var capped = false
        var emitted = 0
        var scanned = 0

        emit(NovelSearchProgress(running = true, totalNovels = totalNovels))

        for (novel in novels) {
            currentCoroutineContext().ensureActive()
            if (capped) break
            scanned++

            val plan = try {
                loadPlan(novel)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) {
                    "NovelSearch: cannot index ${novel.title} (${SensitiveLog.path(novel.relativePath)})"
                }
                null
            }
            if (plan == null || plan.chapters.isEmpty()) {
                emit(snapshot(hits, running = true, capped = capped, scanned = scanned, total = totalNovels))
                continue
            }

            for (index in plan.chapters.indices) {
                if (capped) break
                currentCoroutineContext().ensureActive()
                val remaining = NovelSearchMatcher.MAX_TOTAL_HITS - hits.size
                if (remaining <= 0) {
                    capped = true
                    break
                }
                val blocks = try {
                    readChapterBlocks(plan, index)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "NovelSearch: cannot read chapter $index of ${novel.title}" }
                    emptyList()
                }
                if (blocks.isEmpty()) continue

                val scan = NovelSearchMatcher.scanChapter(
                    novelId = novel.id,
                    novelTitle = novel.title,
                    chapterIndex = index,
                    chapterTitle = plan.chapters[index].title,
                    blocks = blocks,
                    query = q,
                    chapterCount = plan.chapters.size,
                    remaining = remaining,
                )
                if (scan.hits.isNotEmpty()) hits += scan.hits
                if (hits.size >= NovelSearchMatcher.MAX_TOTAL_HITS) capped = true

                if (scan.hits.isNotEmpty() && (hits.size - emitted >= BATCH_SIZE || capped)) {
                    emitted = hits.size
                    emit(snapshot(hits, running = true, capped = capped, scanned = scanned, total = totalNovels))
                }
            }
            emit(snapshot(hits, running = true, capped = capped, scanned = scanned, total = totalNovels))
        }

        emit(snapshot(hits, running = false, capped = capped, scanned = scanned, total = totalNovels))
    }.flowOn(Dispatchers.IO)

    private fun snapshot(
        hits: List<NovelSearchHit>,
        running: Boolean,
        capped: Boolean,
        scanned: Int,
        total: Int,
    ): NovelSearchProgress = NovelSearchProgress(
        hits = hits.toList(),
        running = running,
        capped = capped,
        scannedNovels = scanned,
        totalNovels = total,
    )

    // --- Chapter table (mirrors NovelReaderViewModel.loadChapters) ------------------------------

    private class ChapterRef(
        val title: String,
        /** Directory novels: the chapter file path relative to the `novel/` directory. */
        val path: String? = null,
        val startByte: Int = 0,
        val endByte: Int = -1,
        val startOffset: Int = 0,
        val endOffset: Int = -1,
        val internalHref: String? = null,
    )

    private class Plan(
        val novel: Novel,
        val chapters: List<ChapterRef>,
        val largeIndex: LargeTxtIndex?,
        val parsed: ParsedNovel?,
        /** EPUB: text blocks of the dropped leading cover pages (rendered before chapter 0). */
        val leadingTexts: List<String>,
        val file: UniFile?,
    )

    private suspend fun loadPlan(novel: Novel): Plan? = when {
        novel.format == NovelFormat.EPUB -> loadEpubPlan(novel)
        novel.type == NovelType.SINGLE_FILE -> loadSingleFilePlan(novel)
        else -> loadDirectoryPlan(novel)
    }

    private fun loadEpubPlan(novel: Novel): Plan? {
        val file = resolveFile(novel.relativePath) ?: return null
        val all = epubParser.parseChaptersWithToc(context, file).chapters
        val kept = mutableListOf<ChapterRef>()
        val leading = mutableListOf<String>()
        var dropped = 0
        for (ch in all) {
            // Same rule as the reader: only leading cover-like pages are dropped (capped by
            // MAX_LEADING_COVER_PAGES) and their blocks are rendered before chapter 0; every later
            // chapter is kept by href only, without parsing it here.
            val blocks = if (kept.isEmpty() && dropped < EpubNovelParser.MAX_LEADING_COVER_PAGES) {
                epubParser.readChapterBlocks(context, file, ch.href)
            } else {
                null
            }
            if (blocks != null && EpubNovelParser.isCoverLike(blocks)) {
                dropped++
                leading += blocks.filterIsInstance<EpubContent.Text>().map { it.text }
            } else {
                kept += ChapterRef(title = ch.title, internalHref = ch.href)
            }
        }
        return Plan(novel, kept, null, null, leading, file)
    }

    private fun loadSingleFilePlan(novel: Novel): Plan? {
        val file = resolveFile(novel.relativePath) ?: return null
        // P1-3：与阅读器共用同一份用户编码覆盖，保证"搜索到的位置"和"阅读器显示的位置"一致。
        val override = TextEncodingDetector.forName(encodingOverrides.overrideOf(novel.id))
        return if (file.length() > TxtNovelParser.LARGE_FILE_THRESHOLD_BYTES) {
            val index = indexCached(file, override)
            Plan(
                novel = novel,
                chapters = index.chapters.map {
                    ChapterRef(title = it.title, startByte = it.startByte, endByte = it.endByte)
                },
                largeIndex = index,
                parsed = null,
                leadingTexts = emptyList(),
                file = file,
            )
        } else {
            val parsed = parseCached(file, readBytes(file), override)
            Plan(
                novel = novel,
                chapters = parsed.chapters.map {
                    ChapterRef(title = it.title, startOffset = it.startOffset, endOffset = it.endOffset)
                },
                largeIndex = null,
                parsed = parsed,
                leadingTexts = emptyList(),
                file = file,
            )
        }
    }

    private suspend fun loadDirectoryPlan(novel: Novel): Plan {
        val chapters = repository.getChaptersAsFlow(novel.id).first()
            .map { ChapterRef(title = it.title, path = it.relativePath) }
        return Plan(novel, chapters, null, null, emptyList(), null)
    }

    // --- Chapter content (mirrors NovelReaderViewModel.loadChapterContent) ----------------------

    private fun readChapterBlocks(plan: Plan, index: Int): List<String> = when {
        plan.novel.format == NovelFormat.EPUB -> readEpubBlocks(plan, index)
        plan.largeIndex != null -> {
            val file = plan.file ?: return emptyList()
            val ch = plan.chapters[index]
            if (ch.endByte <= ch.startByte) return emptyList()
            val length = (ch.endByte - ch.startByte).toLong()
            TxtNovelParser.requireMaterializableChapterSize(length)
            val range = readByteRange(file, ch.startByte.toLong(), length)
            TxtParagraphs.split(TextEncodingDetector.decode(range, plan.largeIndex.charset))
        }
        plan.parsed != null -> {
            val ch = plan.chapters[index]
            val text = plan.parsed.text
            val end = ch.endOffset.coerceAtMost(text.length)
            if (ch.startOffset !in 0 until end) return emptyList()
            TxtParagraphs.split(text.substring(ch.startOffset, end))
        }
        else -> {
            val path = plan.chapters[index].path ?: return emptyList()
            val file = resolveFile(path) ?: return emptyList()
            TxtNovelParser.requireMaterializableChapterSize(file.length())
            val bytes = readBytes(file)
            TxtParagraphs.split(TextEncodingDetector.decode(bytes, TextEncodingDetector.detect(bytes)))
        }
    }

    private fun readEpubBlocks(plan: Plan, index: Int): List<String> {
        val file = plan.file ?: return emptyList()
        val href = plan.chapters[index].internalHref ?: return emptyList()
        val blocks = epubParser.readChapterBlocks(context, file, href)
        // The reader falls back to the flattened chapter text only when the chapter yields no block
        // at all (`mapped.isEmpty()`), i.e. including image blocks, and that fallback becomes one
        // ordinary paragraph. Mirroring it keeps the ordinals identical instead of inventing a text
        // block the reader does not have.
        val base = if (blocks.isEmpty()) {
            listOf(epubParser.readChapterText(context, file, href))
        } else {
            blocks.mapNotNull { block ->
                if (block !is EpubContent.Text) return@mapNotNull null
                // `ChapterDoc` does not create a text segment for a horizontal rule or an empty
                // spacer block (`BlockType.HR` / `BlockType.SPACE`), so they must not occupy an
                // ordinal either: `SegmentLanding.ordinal` indexes `ChapterDoc.segments`.
                if (block.blockType == BlockType.HR || block.blockType == BlockType.SPACE) return@mapNotNull null
                block.text
            }
        }
        // The reader renders the dropped leading cover page(s) before chapter 0, so their text
        // blocks occupy the first ordinals of chapter 0.
        return if (index == 0 && plan.leadingTexts.isNotEmpty()) plan.leadingTexts + base else base
    }

    // --- File access (identical to the reader, so the same bytes are searched) ------------------

    private fun resolveFile(relativePath: String): UniFile? {
        val uri = localLibraryRoot.getRootUri()
        if (uri.isBlank()) return null
        return try {
            val root = UniFile.fromUri(context, uri.toUri())
            val novelDir = root?.findFile(NOVEL_DIR)
            relativePath.split('/').fold(novelDir) { acc, segment -> acc?.findFile(segment) }
        } catch (_: Exception) {
            null
        }
    }

    private fun readBytes(file: UniFile): ByteArray {
        val expected = file.length()
        var bytes = try {
            file.openInputStream().use { it.readBytes() }
        } catch (_: Exception) {
            ByteArray(0)
        }
        if (expected > 0 && bytes.size.toLong() != expected) {
            // Transient short read (file still being written): retry once, exactly like the reader.
            bytes = try {
                file.openInputStream().use { it.readBytes() }
            } catch (_: Exception) {
                ByteArray(0)
            }
        }
        return bytes
    }

    private fun readByteRange(file: UniFile, start: Long, length: Long): ByteArray = try {
        file.openInputStream().use { input ->
            var remaining = start
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0L) break
                remaining -= skipped
            }
            val size = length.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val out = ByteArray(size)
            var offset = 0
            while (offset < size) {
                val read = input.read(out, offset, size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == size) out else out.copyOf(offset)
        }
    } catch (_: Exception) {
        ByteArray(0)
    }

    private fun parseCached(file: UniFile, bytes: ByteArray, override: Charset? = null): ParsedNovel {
        val size = file.length()
        val mtime = file.lastModified()
        val key = file.uri.toString()
        // 有用户覆盖时不走共享缓存（key 不含编码，复用会污染自动检测的条目）。
        if (override == null) {
            contentCache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)?.let { return it }
        }
        val parsed = TxtNovelParser.parse(bytes, override)
        // Never cache an incomplete parse (a truncated read would poison later opens).
        if (override == null && bytes.size.toLong() == size) {
            contentCache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, parsed)
        }
        return parsed
    }

    private fun indexCached(file: UniFile, override: Charset? = null): LargeTxtIndex {
        val size = file.length()
        val mtime = file.lastModified()
        val key = file.uri.toString()
        if (override == null) {
            largeIndexCache.get(key, size, mtime, TxtNovelParser.PARSE_VERSION)?.let { return it }
        }
        // Streamed: searching a large book must not materialize it either.
        val index = TxtNovelParser.indexStreaming(UniFileByteSource(file), size, override)
        if (override == null && index.totalBytes.toLong() == size) {
            largeIndexCache.put(key, size, mtime, TxtNovelParser.PARSE_VERSION, index)
        }
        return index
    }

    companion object {
        /** Hits per incremental emission. */
        const val BATCH_SIZE: Int = 20

        /** Same directory name the reader resolves against (`root/novel`). */
        private const val NOVEL_DIR = "novel"
    }
}
