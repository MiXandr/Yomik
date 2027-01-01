package tachiyomi.domain.novel.content

import java.util.regex.Matcher

/** A recognized chapter heading: the full heading [title] and its character [start] offset. */
data class ChapterHeading(
    val title: String,
    val start: Int,
)

/**
 * Recognizes chapter headings inside a decoded novel text.
 *
 * Rules are isolated here (never hardcoded in UI) and are **configurable**: callers may pass their
 * own [patterns] (e.g. user-defined custom rules); by default the built-in [DEFAULT_PATTERNS] are
 * used. The full heading line is preserved as the title (e.g. `第87章 再见`), and headings are only
 * matched at the start of a line.
 */
object ChapterRecognizer {

    val DEFAULT_PATTERNS: List<Regex> = listOf(
        // 第X章 / 第X卷 / 第X回 / 第X节 / 第X集 / 第X部 / 第X篇 (Arabic or Chinese numerals)
        Regex("""(?m)^\s*第\s*[0-9０-９零〇一二三四五六七八九十百千万两]+\s*[章卷回节集部篇][^\r\n]*"""),
        // Chapter N / CHAPTER N / chapter N
        Regex("""(?m)^\s*Chapter\s+\d+[^\r\n]*""", RegexOption.IGNORE_CASE),
        // Common unnumbered section markers
        Regex("""(?m)^\s*(序章|楔子|前言|引子|尾声|后记|番外|终章|大结局)[^\r\n]*"""),
    )

    /** Index into [DEFAULT_PATTERNS] for the `第…` heading rule. */
    private const val P_CN_NUMBERED = 0

    /** Index into [DEFAULT_PATTERNS] for the `Chapter N` heading rule. */
    private const val P_EN_NUMBERED = 1

    /** Index into [DEFAULT_PATTERNS] for the unnumbered section-marker rule. */
    private const val P_SECTION = 2

    /** First characters of [P_SECTION]'s alternatives, used as a zero-cost pre-filter. */
    private val SECTION_PREFIXES: List<String> = listOf(
        "序章", "楔子", "前言", "引子", "尾声", "后记", "番外", "终章", "大结局",
    )

    fun recognize(text: String, patterns: List<Regex> = DEFAULT_PATTERNS): List<ChapterHeading> {
        // Custom rules keep the original whole-text scan: a caller-supplied pattern may not be
        // line-anchored at all, so the line pre-filter below would silently change its behaviour.
        if (patterns != DEFAULT_PATTERNS) return recognizeWholeText(text, patterns)
        return recognizeLineAnchored(text)
    }

    /**
     * Reference implementation: scan the whole text with every pattern.
     *
     * Kept public as the semantic baseline: custom patterns fall back to it, and the equivalence
     * tests lock the fast path against it. Do not call it on multi-megabyte text in the reader.
     */
    fun recognizeWholeText(text: String, patterns: List<Regex>): List<ChapterHeading> {
        val headings = mutableListOf<ChapterHeading>()
        for (pattern in patterns) {
            for (match in pattern.findAll(text)) {
                val title = match.value.trim()
                if (isPlausibleHeading(title)) {
                    headings += ChapterHeading(title, match.range.first)
                }
            }
        }
        return headings.distinctBy { it.start }.sortedBy { it.start }
    }

    /**
     * Rejects body lines that happen to begin with a chapter marker.
     *
     * The `第X章` rule is line-anchored but not otherwise constrained, so a normal sentence like
     * `第二章的正文同样使用中文……。` used to become a heading: the real chapter was then cut at
     * that line (empty chapter) and the sentence became a fake chapter. Real headings are short
     * labels and do not end with sentence punctuation; body sentences do.
     */
    private fun isPlausibleHeading(title: String): Boolean {
        if (title.length !in 2..80) return false
        return title.last() !in "。！？；!?;"
    }

    /**
     * Equivalence-preserving fast path for [DEFAULT_PATTERNS].
     *
     * All three default rules are line-anchored (`(?m)^\s*`), so a heading can only start at the
     * first non-blank position of a line. Instead of running three regular expressions over the
     * whole decoded text (which is pathologically slow on Android for multi-megabyte input, and
     * allocates a lot of transient state), we walk line boundaries cheaply, pre-filter each line by
     * its first character(s), and only then run the **original Pattern** against a zero-copy
     * `region()` limited to that line's leading whitespace + the line itself.
     *
     * Subtlety this preserves exactly: `\s` includes `\n`, so `(?m)^\s*` may consume preceding
     * blank lines. The match therefore starts at an *earlier line start* than the heading's own
     * line — and `ChapterHeading.start` is what slices chapters, so getting it wrong would corrupt
     * chapter boundaries. [earliestAnchoringStart] reproduces that offset.
     */
    private fun recognizeLineAnchored(text: String): List<ChapterHeading> {
        val headings = mutableListOf<ChapterHeading>()
        val n = text.length
        var lineStart = 0
        while (lineStart <= n) {
            var lineEnd = text.indexOf('\n', lineStart)
            if (lineEnd < 0) lineEnd = n
            val contentStart = skipRegexWhitespace(text, lineStart, lineEnd)
            if (contentStart < lineEnd) {
                val patternIndex = candidatePatternIndex(text, contentStart, lineEnd)
                if (patternIndex >= 0) {
                    val regionStart = earliestAnchoringStart(text, contentStart)
                    if (regionStart >= 0) {
                        // Run the ORIGINAL pattern against a small slice of just this line (plus
                        // the whitespace run that `(?m)^\s*` may consume). `substring` is exactly
                        // equivalent to `matcher.region(...)` + `useAnchoringBounds(true)`: both
                        // make `^`/`$` anchor to the ends of the same character range. The only
                        // difference is the offset base, corrected by adding `regionStart`.
                        //
                        // Deliberately NOT `matcher.region(...)` on the whole text: on the device
                        // (ART/Harmony regex) a region-limited `find()` still cost ~20.8ms per
                        // candidate line over 7M chars (5757ms / 277 lines), i.e. the input length
                        // is re-walked per call. On a one-line slice the input is ~100 chars, so
                        // that cost is gone. The equivalence tests lock both forms to the reference.
                        val slice = text.substring(regionStart, lineEnd)
                        val match = matchHeadingSlice(slice)
                        if (match != null) {
                            headings += ChapterHeading(match.title, regionStart + match.start)
                        }
                    }
                }
            }
            if (lineEnd >= n) break
            lineStart = lineEnd + 1
        }
        return headings.distinctBy { it.start }.sortedBy { it.start }
    }

    /**
     * Matches a default heading rule against [slice] — a character range starting at a multiline
     * `^` position (a line start, or the start of a whitespace run) and ending at `\n` or EOF.
     * Shared with `StreamingTxtIndexer` so both recognizers apply the exact same pattern, title
     * trimming and plausibility rules (2..80 chars, no trailing sentence punctuation).
     */
    internal fun matchHeadingSlice(slice: String): ChapterHeading? {
        val contentStart = skipRegexWhitespace(slice, 0, slice.length)
        if (contentStart >= slice.length) return null
        val patternIndex = candidatePatternIndex(slice, contentStart, slice.length)
        if (patternIndex < 0) return null
        val matcher: Matcher = DEFAULT_PATTERNS[patternIndex].toPattern().matcher(slice)
        if (!matcher.find()) return null
        val title = matcher.group().trim()
        return if (isPlausibleHeading(title)) ChapterHeading(title, matcher.start()) else null
    }

    /** Whitespace class exactly as Java regex `\s` defines it (NOT [Character.isWhitespace]). */
    internal fun isRegexWhitespace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    private fun skipRegexWhitespace(text: String, from: Int, to: Int): Int {
        var i = from
        while (i < to && isRegexWhitespace(text[i])) i++
        return i
    }

    /**
     * The `DEFAULT_PATTERNS` alternatives are mutually exclusive on a line's first characters
     * (`第` / `chapter` / one of the section words), so at most one pattern can match a given line.
     * Returns its index, or -1 when no rule can possibly match.
     */
    private fun candidatePatternIndex(text: String, at: Int, lineEnd: Int): Int {
        when (text[at]) {
            '第' -> return P_CN_NUMBERED
            'c', 'C' -> {
                if (startsWithIgnoreCase(text, at, lineEnd, "chapter")) return P_EN_NUMBERED
                return -1
            }
        }
        for (prefix in SECTION_PREFIXES) {
            if (startsWith(text, at, lineEnd, prefix)) return P_SECTION
        }
        return -1
    }

    private fun startsWith(text: String, at: Int, lineEnd: Int, literal: String): Boolean {
        if (at + literal.length > lineEnd) return false
        for (i in literal.indices) {
            if (text[at + i] != literal[i]) return false
        }
        return true
    }

    private fun startsWithIgnoreCase(text: String, at: Int, lineEnd: Int, literal: String): Boolean {
        if (at + literal.length > lineEnd) return false
        for (i in literal.indices) {
            val c = text[at + i]
            val expected = literal[i]
            if (c != expected && c.lowercaseChar() != expected) return false
        }
        return true
    }

    /**
     * Earliest position `L` in the whitespace run preceding [contentStart] where `^` holds in
     * MULTILINE mode (`L == 0` or `text[L-1] == '\n'`), i.e. where a `(?m)^\s*` match could begin.
     * Returns -1 when no such position exists (the heading-looking text is mid-line, so the
     * line-anchored patterns cannot match it — same outcome as the whole-text scan).
     */
    private fun earliestAnchoringStart(text: String, contentStart: Int): Int {
        var runStart = contentStart
        while (runStart > 0 && isRegexWhitespace(text[runStart - 1])) runStart--
        var l = runStart
        while (l <= contentStart) {
            if (l == 0 || text[l - 1] == '\n') return l
            l++
        }
        return -1
    }
}
