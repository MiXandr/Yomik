package eu.kanade.tachiyomi.ui.search.core

import kotlin.math.abs

/** A document whose title (and optional keyword list) has been prepared for matching once. */
class PreparedDoc(
    val doc: SearchDoc,
    val title: PreparedText,
    /** Settings aliases / keywords / summaries, prepared once. Empty for files and chapters. */
    val keywords: List<PreparedText> = emptyList(),
)

/** Immutable snapshot of everything the matcher can search. Built off the main thread. */
data class SearchIndex(
    val novels: List<PreparedDoc> = emptyList(),
    val mangas: List<PreparedDoc> = emptyList(),
    val novelChapters: List<PreparedDoc> = emptyList(),
    val mangaChapters: List<PreparedDoc> = emptyList(),
    val settings: List<PreparedDoc> = emptyList(),
) {
    val isEmpty: Boolean
        get() = novels.isEmpty() && mangas.isEmpty() && novelChapters.isEmpty() &&
            mangaChapters.isEmpty() && settings.isEmpty()

    val size: Int
        get() = novels.size + mangas.size + novelChapters.size + mangaChapters.size + settings.size
}

/**
 * The single, pure matching + ranking implementation used by the global search.
 *
 * Rules:
 *  - the query is trimmed, folded (full-width ASCII -> half-width, ASCII lowercase) and its
 *    whitespace collapsed;
 *  - direct text matching is always tried before pinyin, pinyin before fuzzy;
 *  - a whitespace separated multi-keyword query is AND-ed: every token has to match;
 *  - pinyin matching only considers complete syllables (full pinyin) or one initial per character
 *    (initials), so "any" never matches 三月 and "sany" never matches either;
 *  - polyphonic characters may use any of their readings, including in the initials path;
 *  - fuzzy matching is bounded: queries shorter than 3 characters never fuzzy match, the edit
 *    distance budget is 1/2/3 by query length, similarity must be >= 0.66, and fuzzy only applies
 *    to file names and setting titles (not chapter names);
 *  - all results are sorted with [SearchHitComparator]; at most [MAX_FUZZY_RESULTS] fuzzy hits
 *    survive, at most [MAX_CHAPTERS_PER_FILE] chapters per file are listed, and each section is
 *    capped at [MAX_RESULTS_PER_SECTION].
 */
object SearchMatcher {

    const val MAX_RESULTS_PER_SECTION: Int = 60
    const val MAX_CHAPTERS_PER_FILE: Int = 3
    const val MAX_FUZZY_RESULTS: Int = 8
    const val MIN_FUZZY_QUERY_LENGTH: Int = 3
    const val MIN_FUZZY_SIMILARITY: Float = 0.66f

    private const val MAX_POLYPHONE_QUERY = 64

    fun search(index: SearchIndex, rawQuery: String): List<SearchHit> {
        val q = SearchText.normalizeQuery(rawQuery)
        if (q.isEmpty()) return emptyList()
        val compact = q.replace(" ", "")
        val tokens = q.split(' ').filter { it.isNotEmpty() }

        val hits = ArrayList<SearchHit>(32)
        for (d in index.novels) matchPrepared(d, q, compact, tokens)?.let { hits += it }
        for (d in index.mangas) matchPrepared(d, q, compact, tokens)?.let { hits += it }
        for (d in index.novelChapters) matchPrepared(d, q, compact, tokens)?.let { hits += it }
        for (d in index.mangaChapters) matchPrepared(d, q, compact, tokens)?.let { hits += it }
        for (d in index.settings) matchSetting(d, q, compact, tokens)?.let { hits += it }

        return rank(hits)
    }

    // --- per-document evaluation -------------------------------------------------------------

    private fun matchPrepared(
        prepared: PreparedDoc,
        q: String,
        compact: String,
        tokens: List<String>,
    ): SearchHit? {
        val kind = prepared.doc.kind
        val m = matchText(kind, prepared.title, q, compact, tokens, allowFuzzy = kind.isFile) ?: return null
        return SearchHit(
            doc = prepared.doc,
            matchType = m.type,
            highlights = m.ranges,
            matchStart = m.start,
            coverage = m.coverage,
        )
    }

    private fun matchSetting(
        prepared: PreparedDoc,
        q: String,
        compact: String,
        tokens: List<String>,
    ): SearchHit? {
        val doc = prepared.doc
        val titleMatch = matchText(
            kind = SearchKind.SETTING,
            text = prepared.title,
            q = q,
            compact = compact,
            tokens = tokens,
            allowFuzzy = true,
        )
        if (titleMatch != null) {
            return SearchHit(
                doc = doc,
                matchType = titleMatch.type,
                highlights = titleMatch.ranges,
                matchStart = titleMatch.start,
                coverage = titleMatch.coverage,
            )
        }
        // Alias / keyword / summary hits. Never reported as a title match, and the UI shows the
        // matched alias text explicitly so the highlight never points at unrelated title chars.
        for (keyword in prepared.keywords) {
            val m = directWholeOrTokens(SearchKind.SETTING, keyword, q, tokens) ?: continue
            return SearchHit(
                doc = doc,
                matchType = SearchMatchType.SETTING_KEYWORD,
                highlights = emptyList(),
                matchStart = m.start,
                coverage = m.coverage,
                keywordText = keyword.original,
                keywordHighlights = m.ranges,
            )
        }
        return null
    }

    /** A match of one text field; ranges are in the original text, never folded coordinates. */
    private data class TextMatch(
        val type: SearchMatchType,
        val ranges: List<HighlightRange>,
        val start: Int,
        val coverage: Float,
    )

    private fun matchText(
        kind: SearchKind,
        text: PreparedText,
        q: String,
        compact: String,
        tokens: List<String>,
        allowFuzzy: Boolean,
    ): TextMatch? {
        directMatch(kind, text, q)?.let { return it }

        if (text.hasHan && compact.isNotEmpty() && SearchText.isAsciiAlnum(compact)) {
            pinyinMatch(kind, text, compact)?.let { return it }
        }

        if (tokens.size > 1) {
            val parts = ArrayList<TextMatch>(tokens.size)
            var ok = true
            for (token in tokens) {
                val m = singleTokenMatch(kind, text, token)
                if (m == null) {
                    ok = false
                    break
                }
                parts += m
            }
            if (ok) return combine(parts, text.original.length)
        }

        if (allowFuzzy && tokens.size == 1) {
            fuzzyMatch(kind, text, q)?.let { return it }
        }
        return null
    }

    private fun singleTokenMatch(kind: SearchKind, text: PreparedText, token: String): TextMatch? {
        directMatch(kind, text, token)?.let { return it }
        if (text.hasHan && SearchText.isAsciiAlnum(token)) {
            pinyinMatch(kind, text, token)?.let { return it }
        }
        return null
    }

    /** Direct (folded, case-insensitive) title matching for the whole query. */
    private fun directMatch(kind: SearchKind, text: PreparedText, needle: String): TextMatch? {
        if (needle.isEmpty()) return null
        val title = text.folded
        if (title.length < needle.length) return null
        val starts = occurrences(title, needle)
        if (starts.isEmpty()) return null
        val exact = title.length == needle.length
        val prefix = title.startsWith(needle)
        val ranges = merge(starts.map { HighlightRange(it, it + needle.length) })
        return TextMatch(
            type = SearchMatchType.forDirect(kind, exact, prefix),
            ranges = ranges,
            start = ranges.first().start,
            coverage = coverageOf(ranges, title.length),
        )
    }

    /** Direct matching used for alias / keyword / summary texts: no exact/prefix classification. */
    private fun directWholeOrTokens(
        kind: SearchKind,
        text: PreparedText,
        q: String,
        tokens: List<String>,
    ): TextMatch? {
        directMatch(kind, text, q)?.let { return it }
        if (tokens.size > 1) {
            val parts = ArrayList<TextMatch>(tokens.size)
            for (t in tokens) {
                val m = directMatch(kind, text, t) ?: return null
                parts += m
            }
            return combine(parts, text.original.length)
        }
        return null
    }

    private fun combine(parts: List<TextMatch>, titleLength: Int): TextMatch {
        val ranges = merge(parts.flatMap { it.ranges })
        val start = ranges.minOfOrNull { it.start } ?: 0
        // The weakest part determines the overall tier (AND semantics: all parts must match).
        val weakest = parts.maxByOrNull { it.type.tier }?.type ?: SearchMatchType.FILE_CONTAINS
        return TextMatch(
            type = weakest,
            ranges = ranges,
            start = start,
            coverage = coverageOf(ranges, titleLength),
        )
    }

    // --- pinyin ------------------------------------------------------------------------------

    private fun pinyinMatch(kind: SearchKind, text: PreparedText, q: String): TextMatch? {
        // Complete pinyin first (P6/P7), initials second (P8/P9).
        val full = pinyinRanges(text, q, initials = false)
        if (full.isNotEmpty()) {
            return TextMatch(
                type = SearchMatchType.forPinyin(kind, initials = false),
                ranges = full,
                start = full.first().start,
                coverage = coverageOf(full, text.original.length),
            )
        }
        val initials = pinyinRanges(text, q, initials = true)
        if (initials.isNotEmpty()) {
            return TextMatch(
                type = SearchMatchType.forPinyin(kind, initials = true),
                ranges = initials,
                start = initials.first().start,
                coverage = coverageOf(initials, text.original.length),
            )
        }
        return null
    }

    /**
     * Ranges of [text] matched by [q] through complete syllables (or initials). The fast path
     * uses the pre-built primary-reading strings; a small DP handles polyphonic characters.
     */
    private fun pinyinRanges(text: PreparedText, q: String, initials: Boolean): List<HighlightRange> {
        val flat = if (initials) text.initials else text.pinyin
        val owner = if (initials) text.initialsOwner else text.pinyinOwner
        val boundary = if (initials) text.initialsBoundary else text.pinyinBoundary

        val fast = ArrayList<HighlightRange>()
        var from = 0
        while (from <= flat.length - q.length) {
            val idx = flat.indexOf(q, from)
            if (idx < 0) break
            val end = idx + q.length
            if (boundary[idx] && boundary[end]) {
                fast += HighlightRange(owner[idx], owner[end - 1] + 1)
            }
            from = idx + 1
        }
        if (fast.isNotEmpty()) return merge(fast)

        // Polyphone fallback: only when the primary readings did not match.
        if (q.length > MAX_POLYPHONE_QUERY) return emptyList()
        return merge(polyphoneRanges(text, q, initials))
    }

    private fun polyphoneRanges(text: PreparedText, q: String, initials: Boolean): List<HighlightRange> {
        val readings = text.readings ?: return emptyList()
        val n = readings.size
        val m = q.length
        if (n == 0 || m == 0) return emptyList()
        val options: Array<List<String>?> = Array(n) { i ->
            val rs = readings[i] ?: return@Array null
            if (initials) rs.map { it.substring(0, 1) }.distinct() else rs
        }
        // furthest(i, pos) = greatest end char index reachable, or -1. One memo for all starts.
        val memo = IntArray((n + 1) * (m + 1)) { UNKNOWN }
        fun furthest(i: Int, pos: Int): Int {
            if (pos == m) return i
            if (i >= n) return -1
            val key = i * (m + 1) + pos
            val cached = memo[key]
            if (cached != UNKNOWN) return cached
            val opts = options[i]
            var best = -1
            if (opts == null) {
                best = furthest(i + 1, pos)
            } else {
                for (o in opts) {
                    if (o.isNotEmpty() && q.startsWith(o, pos)) {
                        val e = furthest(i + 1, pos + o.length)
                        if (e > best) best = e
                    }
                }
            }
            memo[key] = best
            return best
        }

        val out = ArrayList<HighlightRange>()
        var i = 0
        while (i < n) {
            if (options[i] == null) {
                i++
                continue
            }
            val end = furthest(i, 0)
            if (end > i) {
                out += HighlightRange(i, end)
                i = end
            } else {
                i++
            }
        }
        return out
    }

    // --- fuzzy -------------------------------------------------------------------------------

    private fun fuzzyMatch(kind: SearchKind, text: PreparedText, q: String): TextMatch? {
        val n = q.length
        if (n < MIN_FUZZY_QUERY_LENGTH) return null
        val title = text.folded
        if (title.isEmpty()) return null
        val maxDist = when {
            n <= 5 -> 1
            n <= 10 -> 2
            else -> 3
        }.coerceAtMost(n / 3)
        if (maxDist < 1) return null

        val minLen = (n - maxDist).coerceAtLeast(1)
        val maxLen = minOf(title.length, n + maxDist)
        if (minLen > maxLen) return null

        var bestDist = maxDist + 1
        var bestStart = -1
        var bestLen = 0
        for (len in minLen..maxLen) {
            val lastStart = title.length - len
            for (start in 0..lastStart) {
                val d = boundedDistance(title, start, len, q, maxDist)
                if (d > maxDist) continue
                if (d < bestDist ||
                    (
                        d == bestDist && (
                            start < bestStart ||
                                (start == bestStart && abs(len - n) < abs(bestLen - n))
                            )
                        )
                ) {
                    bestDist = d
                    bestStart = start
                    bestLen = len
                }
            }
        }
        if (bestStart < 0) return null
        val similarity = 1f - bestDist.toFloat() / maxOf(n, bestLen).toFloat()
        if (similarity < MIN_FUZZY_SIMILARITY) return null

        val range = HighlightRange(bestStart, bestStart + bestLen)
        return TextMatch(
            type = SearchMatchType.FUZZY,
            ranges = listOf(range),
            start = bestStart,
            coverage = bestLen.toFloat() / title.length.coerceAtLeast(1),
        )
    }

    /** Levenshtein distance between `a[aStart, aStart+aLen)` and [b], returning `limit+1` early. */
    private fun boundedDistance(a: String, aStart: Int, aLen: Int, b: String, limit: Int): Int {
        val n = b.length
        if (abs(aLen - n) > limit) return limit + 1
        var prev = IntArray(n + 1) { it }
        var cur = IntArray(n + 1)
        for (i in 1..aLen) {
            cur[0] = i
            var rowMin = cur[0]
            val ac = a[aStart + i - 1]
            for (j in 1..n) {
                val cost = if (ac == b[j - 1]) 0 else 1
                val v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit) return limit + 1
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[n]
    }

    // --- ranking / limits --------------------------------------------------------------------

    private fun rank(hits: List<SearchHit>): List<SearchHit> {
        val sorted = hits.sortedWith(SearchHitComparator)

        // Global fuzzy budget: fuzzy is a last resort, never allowed to flood the list.
        var fuzzyKept = 0
        val capped = ArrayList<SearchHit>(sorted.size)
        for (hit in sorted) {
            if (hit.matchType.isFuzzy) {
                if (fuzzyKept >= MAX_FUZZY_RESULTS) continue
                fuzzyKept++
            }
            capped += hit
        }

        // Chapters of one file are merged: only the best MAX_CHAPTERS_PER_FILE are listed and the
        // best one tells the UI how many further matches the file has.
        val chapterGroups: Map<Pair<SearchKind, Long?>, List<SearchHit>> = capped
            .filter { it.doc.kind.isChapter }
            .groupBy { it.doc.kind to it.doc.parentId }

        val perKindCount = IntArray(SearchKind.entries.size)
        val out = ArrayList<SearchHit>(capped.size)
        for (hit in capped) {
            val kind = hit.doc.kind
            if (perKindCount[kind.ordinal] >= MAX_RESULTS_PER_SECTION) continue
            if (kind.isChapter) {
                val group = chapterGroups[kind to hit.doc.parentId].orEmpty()
                val index = group.indexOf(hit)
                if (index >= MAX_CHAPTERS_PER_FILE) continue
                perKindCount[kind.ordinal]++
                out += if (index == 0 && group.size > MAX_CHAPTERS_PER_FILE) {
                    hit.copy(extraMatchCount = group.size - MAX_CHAPTERS_PER_FILE)
                } else {
                    hit
                }
            } else {
                perKindCount[kind.ordinal]++
                out += hit
            }
        }
        return out
    }

    // --- helpers -----------------------------------------------------------------------------

    /** All (possibly overlapping) start offsets of [needle] in [haystack]. */
    private fun occurrences(haystack: String, needle: String): List<Int> {
        if (needle.isEmpty() || haystack.length < needle.length) return emptyList()
        val out = ArrayList<Int>(2)
        var from = 0
        while (from <= haystack.length - needle.length) {
            val idx = haystack.indexOf(needle, from)
            if (idx < 0) break
            out += idx
            from = idx + 1
        }
        return out
    }

    /** Sorts ranges and merges overlapping / adjacent ones (keeps highlight output canonical). */
    internal fun merge(ranges: List<HighlightRange>): List<HighlightRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedWith(compareBy({ it.start }, { it.end }))
        val out = ArrayList<HighlightRange>(sorted.size)
        var cur = sorted[0]
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.start <= cur.end) {
                if (next.end > cur.end) cur = HighlightRange(cur.start, next.end)
            } else {
                out += cur
                cur = next
            }
        }
        out += cur
        return out
    }

    private fun coverageOf(ranges: List<HighlightRange>, length: Int): Float {
        if (length <= 0) return 0f
        var covered = 0
        for (r in ranges) covered += (r.end - r.start)
        return (covered.toFloat() / length.toFloat()).coerceIn(0f, 1f)
    }

    private const val UNKNOWN = -2
}
