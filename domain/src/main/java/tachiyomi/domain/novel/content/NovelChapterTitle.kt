package tachiyomi.domain.novel.content

/**
 * A chapter title split into its three typographic roles (see the novel reader's title block).
 *
 * - [kicker]: the leading structural token, e.g. `第一章`, `第四幕`, `序幕`, `Chapter 3`.
 * - [main]: the actual title text; never blank.
 * - [subtitle]: the trailing Latin-script rendering inside the title, e.g. `Bai Di Cheng`
 *   in `白帝城 Bai Di Cheng`. Null when the title carries no such run.
 *
 * Invariant: kicker / main / subtitle together cover the source title's content **exactly once**
 * (no part repeats another, nothing is dropped). Only whitespace runs are normalised.
 */
data class NovelTitleParts(
    val kicker: String?,
    val main: String,
    val subtitle: String?,
)

/**
 * A chapter title resolved against the chapter's own leading heading run (see
 * [NovelChapterTitles.resolve]).
 *
 * [parts] are the typographic rows to draw; [absorbedIndices] are the *indices inside the leading
 * heading run* whose blocks must not be drawn again (the title block already renders them). An
 * empty/null range means "no leading block repeats the title".
 */
data class NovelResolvedTitle(
    val parts: NovelTitleParts,
    val absorbedIndices: IntRange? = null,
)

/**
 * Pure, dependency-free splitter that turns a raw chapter title into [NovelTitleParts] for the
 * reader's title block.
 *
 * The splitter is deliberately conservative: a run is only promoted to a special role when the
 * role is unambiguous from the *structure* of the string (a known chapter-heading prefix, or a
 * trailing Latin run that reads as a transliteration). Everything else stays in
 * [NovelTitleParts.main], so the rendered title always reads exactly like the source.
 *
 * Pure JVM (no Android imports): unit-tested in `NovelChapterTitleTest`, and reusable by the
 * full-text-search subsystem for title matching/normalisation.
 */
object NovelChapterTitles {

    /**
     * Structural prefixes that are a complete kicker token on their own. They must be followed by
     * a space to count as a token — `尾声之后` is one title, not `尾声` + `之后`.
     */
    private val CJK_KICKER_PREFIXES = listOf(
        "序章", "序幕", "楔子", "前言", "引子", "尾声", "后记", "番外", "终章", "大结局",
    )

    /**
     * `第X章` style markers: numeral is arabic digits or CJK numerals, and the marker ends with a
     * structural measure word. These are self-delimiting, so a following CJK title may continue
     * without a space (`第一章剑来` is extremely common in TXT novels).
     */
    private val CJK_NUMBERED_KICKER = Regex(
        """^第\s*[0-9零〇一二三四五六七八九十百千万两]+\s*[章卷回节集部篇幕]""",
    )

    /** English `Chapter 3` / `Prologue` / `Interlude` style marker (the numeral is optional). */
    private val LATIN_KICKER = Regex(
        """^(?:chapter|chap\.?|book|volume|vol\.?|part|prologue|epilogue|interlude|afterword|preface)(?:\s*[0-9ivxlcdm]+)?""",
        RegexOption.IGNORE_CASE,
    )

    /** Any run of spaces handled as one separator: ASCII, ideographic, nb-sp, thin, zero-width. */
    private val SPACE_RUN = Regex("[ \\t\\u00A0\\u3000\\u2000-\\u200B]+")

    /**
     * Separators that may join the title to its Latin subtitle (`白帝城 · Bai Di Cheng`). They are
     * pure glue — dropped, never duplicated into another role.
     */
    private val TITLE_SEPARATORS = charArrayOf('-', '—', '–', '·', ':', '：', '|', '｜')

    /**
     * One subtitle token: ASCII letters/digits plus the punctuation transliterations really use.
     * CJK punctuation (`，。！？`) is deliberately NOT allowed, so a split can never swallow it.
     */
    private val LATIN_TOKEN = Regex("^[A-Za-z0-9][A-Za-z0-9'’\\-·:：&/]*$")

    private fun String.asciiLetterCount(): Int = count { it in 'A'..'Z' || it in 'a'..'z' }

    /**
     * Splits [raw] into kicker / main / subtitle.
     *
     * Collapses inner space runs to a single ASCII space and trims. [NovelTitleParts.main] is never
     * blank: when nothing else survives, it is the whole trimmed source.
     */
    fun split(raw: String): NovelTitleParts {
        val normalized = raw.replace(SPACE_RUN, " ").trim()
        if (normalized.isEmpty()) {
            return NovelTitleParts(kicker = null, main = normalized, subtitle = null)
        }

        val (kicker, afterKicker) = takeKicker(normalized)

        // A title that is nothing but its own kicker ("第3章", "Prologue") keeps the whole source
        // as main: an empty main would render an empty title block.
        if (afterKicker.isEmpty()) {
            return NovelTitleParts(kicker = null, main = normalized, subtitle = null)
        }

        // Trailing Latin run -> subtitle. Tokens are collected from the end; at least two ASCII
        // letters overall, so a lone number ("第一卷 3") is never promoted to a subtitle.
        val tokens = afterKicker.split(' ')
        var firstSubtitleToken = tokens.size
        while (firstSubtitleToken > 0 && LATIN_TOKEN.matches(tokens[firstSubtitleToken - 1])) {
            firstSubtitleToken--
        }
        var subtitle: String? = null
        var main = afterKicker
        if (firstSubtitleToken > 0 && firstSubtitleToken < tokens.size) {
            // Only a *Latin* tail counts: the whole run must hold >= 2 ASCII letters, and the
            // remaining main must stay non-empty (so an all-English title stays entirely main).
            val candidate = tokens.subList(firstSubtitleToken, tokens.size).joinToString(" ")
            val head = tokens.subList(0, firstSubtitleToken).joinToString(" ")
            if (candidate.asciiLetterCount() >= 2 && head.isNotBlank()) {
                // The boundary must be a real word boundary. "白帝城，Bai Di Cheng" has "Bai" glued
                // to the CJK punctuation, so splitting there would strand it inside the main title;
                // keep the whole thing as main instead of producing a half-cut subtitle.
                val gluedToLatin = head.lastOrNull()?.let { it in 'A'..'Z' || it in 'a'..'z' } == true
                if (!gluedToLatin) {
                    subtitle = candidate
                    main = head
                }
            }
        }

        // A separator that used to join the two roles ("白帝城 - Bai Di Cheng") belongs to neither
        // rendered line: trim it off so the title block never draws a dangling dash.
        main = main.trimEnd(*TITLE_SEPARATORS).trim()
        subtitle = subtitle?.trimStart(*TITLE_SEPARATORS)?.trim()?.ifEmpty { null }
        if (main.isEmpty()) {
            // Everything was Latin (e.g. "Chapter 3 The Road"): no subtitle, keep the rest as main.
            return NovelTitleParts(
                kicker = kicker,
                main = afterKicker.trim().ifEmpty { normalized },
                subtitle = null,
            )
        }
        return NovelTitleParts(kicker = kicker, main = main, subtitle = subtitle)
    }

    /**
     * Resolves the title block's [NovelResolvedTitle.parts] together with the leading heading run
     * that merely repeats the chapter title and must therefore not be drawn a second time.
     *
     * [leading] holds the chapter's opening blocks that are *headings* (`<h1>`..`<h6>`), in document
     * order, and only up to the first non-heading block. Recognised shapes:
     *
     * - `[kicker-only, title, latin]` — `<h3>第二十幕</h3><h1>漆黑之日</h1><h2>Dark Night</h2>`:
     *   the chapters of the user's EPUB are split exactly like this, and parsing the `<h1>` alone
     *   dropped both the chapter number and the English subtitle. All three roles are recovered.
     * - `[kicker-only, title]`, `[title, latin]`, `[kicker-only, latin]`, `[title]`.
     *
     * A run is only absorbed when it is a genuine repeat of the title: the title row must match the
     * chapter's own title (whitespace/punctuation-insensitive), and a subtitle is only accepted when
     * it reads as the Latin rendering of that title (see [looksLikeSubtitleOf]). A real content
     * heading — e.g. a `<h2>` scene title that has nothing to do with the chapter name — never
     * matches, so it keeps rendering as a normal heading.
     *
     * Pure and JVM-testable; the reader only consumes the result.
     */
    fun resolve(title: String, leading: List<LeadingBlock>): NovelResolvedTitle {
        val fallback = split(title)
        // Which leading blocks can stand for the chapter head:
        //  - `isHeading` blocks are confirmed by the markup (EPUB `<h1>`..`<h6>`);
        //  - the chapter's FIRST block also qualifies when its text is exactly the parsed title.
        //    TXT scanners cut the chapter at the heading line but keep that line inside the
        //    chapter, so a TXT chapter opens with a plain paragraph repeating its own title
        //    ("第一章 元老 Old Head"); rendering it under the title block shows the title twice.
        // The text must match the title *exactly* (whitespace/punctuation-insensitive), so a real
        // opening paragraph — and any later repeat of the same words — is never touched.
        val run = mutableListOf<LeadingBlock>()
        for ((index, block) in leading.withIndex()) {
            val qualifies = block.isHeading || (index == 0 && sameHeadAs(block.text, title))
            if (!qualifies) break
            run += block
        }
        if (run.isEmpty()) return NovelResolvedTitle(fallback)

        val kickerOnly = run.indexOfFirst { it.text.isNotBlank() && kickerOnly(it.text) != null }
            .takeIf { it >= 0 }
            ?.let { run[it].text }
        // A chapter whose heading is nothing but its number ("序幕"): the parsed title already IS
        // that marker, so the block is a pure duplicate and there is no separate main title.
        if (kickerOnly != null &&
            run.count { it.text.isNotBlank() } == 1 &&
            compact(run[0].text) == compact(title)
        ) {
            return NovelResolvedTitle(
                parts = NovelTitleParts(kicker = uniqueKickerOrNull(run[0].text), main = title.trim(), subtitle = null),
                absorbedIndices = 0..0,
            )
        }

        if (kickerOnly == null) {
            // Shape without a separate marker: [title] or [title, latin].
            val head = run.firstOrNull() ?: return NovelResolvedTitle(fallback)
            if (!sameHeadAs(head.text, title)) return NovelResolvedTitle(fallback)
            val headParts = split(head.text)
            val subtitle = run.getOrNull(1)
                ?.takeIf { it.text.isNotBlank() && looksLikeSubtitleOf(it.text, headParts.main) }
                ?.text?.trim()
            // The head line may itself carry the subtitle (`第一章 元老 Old Head` as one block).
            val subtitleOfHead = if (headParts.subtitle != null) headParts.subtitle else subtitle
            val absorbed = if (subtitleOfHead != null && subtitle != null) 0..1 else 0..0
            return NovelResolvedTitle(
                NovelTitleParts(
                    kicker = headParts.kicker ?: fallback.kicker,
                    main = headParts.main.ifBlank { fallback.main },
                    subtitle = subtitleOfHead,
                ),
                absorbed,
            )
        }

        // Shape with a separate marker: [kicker-only, title] or [kicker-only, title, latin].
        val markerIndex = run.indexOfFirst { it.text.isNotBlank() }
        val titleIndex = (markerIndex + 1).takeIf { it < run.size } ?: return NovelResolvedTitle(fallback)
        if (!sameTitle(run[titleIndex].text, title)) return NovelResolvedTitle(fallback)
        val parsedKicker = kickerOnly.trim()
        val main = split(run[titleIndex].text).let { if (it.main.isNotBlank()) it.main else fallback.main }
        val subtitle = run.getOrNull(titleIndex + 1)
            ?.takeIf { it.text.isNotBlank() && looksLikeSubtitleOf(it.text, main) }
            ?.text?.trim()
        val last = if (subtitle != null) titleIndex + 1 else titleIndex
        return NovelResolvedTitle(
            parts = NovelTitleParts(kicker = parsedKicker, main = main, subtitle = subtitle),
            absorbedIndices = if (markerIndex <= last) markerIndex..last else null,
        )
    }

    /**
     * One candidate block from the chapter's opening heading run: its trimmed [text] and whether
     * the markup itself says it is a heading (`<h1>`..`<h6>`).
     */
    data class LeadingBlock(val text: String, val isHeading: Boolean)

    /** True when [candidate] reads as the same chapter title (whitespace/punctuation-insensitive). */
    private fun sameTitle(candidate: String, title: String): Boolean {
        val a = compact(candidate)
        if (a.isEmpty()) return false
        val b = compact(title)
        if (b.isEmpty()) return false
        if (a == b) return true
        // The parsed title may carry the marker that the block does not ("第一章 剑来" vs "剑来").
        val main = compact(split(title).main)
        return main.isNotEmpty() && a == main
    }

    /**
     * True when [candidate] is the chapter head itself rather than a mention of the title: it equals
     * the full title, the title without its Latin subtitle (`第一章 元老` for
     * `第一章 元老 Old Head`), the bare main title, or the marker + main title.
     *
     * This is the rule a TXT chapter's opening line is matched with. It is deliberately an
     * **equality** test — never a prefix test — so an opening paragraph that merely begins with the
     * chapter name (`第一章 元老走进教堂，坐下。`) is never absorbed.
     */
    private fun sameHeadAs(candidate: String, title: String): Boolean {
        if (sameTitle(candidate, title)) return true
        val a = compact(candidate)
        if (a.isEmpty()) return false
        // `第一章 元老 Old Head` is the parsed title; a head line may stop before the subtitle.
        val parts = split(title)
        val withoutSubtitle = compact(
            buildString {
                parts.kicker?.let { append(it) }
                append(parts.main)
            },
        )
        return withoutSubtitle.isNotEmpty() && a == withoutSubtitle
    }

    /**
     * True when [candidate] reads as the Latin rendering of [main]: at least two ASCII letters and
     * no CJK ideographs.
     *
     * Two rejections keep this fail-safe (a rejected candidate is simply rendered as an ordinary
     * heading, so no content is ever hidden):
     * - a block that *starts* with a structural heading marker (`Chapter Summary`, `Part One`) reads
     *   as its own heading, not as a rendering of the chapter's Chinese title;
     * - when both sides are Latin, the letters must match (a re-cased subtitle such as
     *   `白帝城` / `Bai Di Cheng` has no Chinese side, so it passes on the first rule alone).
     */
    fun looksLikeSubtitleOf(candidate: String, main: String): Boolean {
        val sub = candidate.trim()
        if (sub.asciiLetterCount() < 2) return false
        if (sub.any { it in '\u4E00'..'\u9FFF' || it in '\u3040'..'\u30FF' }) return false
        if (LATIN_KICKER.containsMatchIn(sub)) return false
        val mainLetters = main.filter { it in 'A'..'Z' || it in 'a'..'z' }
        if (mainLetters.isEmpty()) return true
        return sub.filter { it in 'A'..'Z' || it in 'a'..'z' }
            .equals(mainLetters, ignoreCase = true)
    }

    private fun uniqueKickerOrNull(raw: String): String? = kickerOnly(raw)

    /** Whitespace- and CJK-punctuation-insensitive identity key for a title text. */
    private fun compact(text: CharSequence): String = buildString(text.length) {
        for (ch in text) {
            if (ch.isWhitespace()) continue
            when (ch) {
                '：', ':', '·', '—', '–', '-', '、', '，', ',', '。', '.', '（', '）', '(', ')', '《', '》' -> Unit
                else -> append(ch)
            }
        }
    }

    /**
     * Returns [raw]'s kicker when the whole string is **nothing but** a structural marker
     * (`第二十幕`, `序幕`, `Chapter 3`), or null otherwise.
     *
     * This is the discriminator the reader uses to recognise a chapter's leading heading run in
     * the XHTML (`<h3>第二十幕</h3><h1>漆黑之日</h1><h2>Dark Night</h2>`): a block that is a bare
     * marker can only be the chapter number, never a real content heading.
     */
    fun kickerOnly(raw: String): String? {
        val normalized = raw.replace(SPACE_RUN, " ").trim()
        if (normalized.isEmpty()) return null
        val (kicker, rest) = takeKicker(normalized)
        return kicker?.takeIf { rest.isEmpty() }
    }

    /**
     * Returns the kicker (or null) plus the remaining text after it. A marker only counts as a
     * kicker when something follows it — the caller handles the "kicker only" case by keeping the
     * whole title as main.
     */
    private fun takeKicker(s: String): Pair<String?, String> {
        // 1) Bare prefix tokens, which need a following space to be delimited.
        for (prefix in CJK_KICKER_PREFIXES) {
            if (!s.startsWith(prefix)) continue
            val rest = s.substring(prefix.length)
            if (rest.isEmpty()) return prefix to ""
            if (rest.first() == ' ') return prefix to rest.trim()
        }
        // 2) Self-delimiting numbered CJK marker: 第一章 / 第3卷 / 第四幕.
        CJK_NUMBERED_KICKER.find(s)?.let { m ->
            val rest = s.substring(m.range.last + 1)
            if (rest.isEmpty()) return m.value.trim() to ""
            // The measure word ends the token, so any following text starts the main title.
            return m.value.trim() to rest.trim()
        }
        // 3) English marker: "Chapter 3", "Prologue".
        LATIN_KICKER.find(s)?.let { m ->
            val rest = s.substring(m.range.last + 1)
            if (rest.isEmpty()) return m.value.trim() to ""
            if (rest.first() == ' ') return m.value.trim() to rest.trim()
            // "Chapter3" glued to the title is not a marker we can delimit safely.
        }
        return null to s
    }
}
