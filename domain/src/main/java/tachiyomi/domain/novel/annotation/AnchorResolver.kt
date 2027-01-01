package tachiyomi.domain.novel.annotation

import java.security.MessageDigest

/**
 * Pure-JVM resolver for [TextAnchorV1] against parser block views.
 *
 * Coordinate space is UTF-16 code units inside [AnchorBlock.rawText]. Ordinal lookup uses
 * [AnchorBlock.ordinal] rather than list position, and all returned offsets are snapped to
 * Unicode code-point boundaries so surrogate pairs are never cut in half.
 */
object AnchorResolver {

    private const val FEATURE_MAX_UTF16 = 64
    private const val MAX_SCORED_CANDIDATES = 32
    private const val MAX_OCCURRENCES = 512
    private const val CONTEXT_COMPARE_UTF16 = 24
    private const val MIN_CONTEXT_SCORE = 0.85
    private const val MIN_SCORE_MARGIN = 0.06

    fun resolve(anchor: TextAnchorV1, blocks: List<AnchorBlock>): ResolvedAnchorResult {
        resolveExact(anchor, blocks)?.let { return it }
        return resolveByContext(anchor, blocks)
    }

    /** Lowercase hex SHA-256 of the canonical quote's UTF-8 bytes. */
    fun quoteHash(canonicalQuote: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonicalQuote.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = alphabet[v ushr 4]
            chars[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(chars)
    }

    /** Snaps an offset to a code-point boundary, moving backwards if it splits a surrogate pair. */
    fun snapToCodePointBoundary(text: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, text.length)
        return if (
            clamped in 1 until text.length &&
            Character.isHighSurrogate(text[clamped - 1]) &&
            Character.isLowSurrogate(text[clamped])
        ) {
            clamped - 1
        } else {
            clamped
        }
    }

    private fun normalizedHash(raw: String): String =
        raw.trim().removePrefix("sha256:").lowercase()

    private fun sliceInBlock(raw: String, start: Int, end: Int): String {
        val s = snapToCodePointBoundary(raw, start)
        val e = snapToCodePointBoundary(raw, end).coerceAtLeast(s)
        return if (e > s) raw.substring(s, e) else ""
    }

    private fun resolveExact(
        anchor: TextAnchorV1,
        blocks: List<AnchorBlock>,
    ): ResolvedAnchorResult? {
        if (anchor.startBlock > anchor.endBlock) return null

        val inRange = blocks.asSequence()
            .filter { it.selectable && it.ordinal in anchor.startBlock..anchor.endBlock }
            .distinctBy { it.ordinal }
            .sortedBy { it.ordinal }
            .toList()

        val first = inRange.firstOrNull { it.ordinal == anchor.startBlock } ?: return null
        val last = inRange.firstOrNull { it.ordinal == anchor.endBlock } ?: return null

        val rawStart = snapToCodePointBoundary(first.rawText, anchor.startUtf16)
        val rawEnd = snapToCodePointBoundary(last.rawText, anchor.endUtf16)
        if (first.ordinal == last.ordinal && rawEnd <= rawStart) return null

        val ranges = mutableListOf<ResolvedRawRange>()
        val slices = mutableListOf<String>()

        for (block in inRange) {
            val s = when {
                block.ordinal == anchor.startBlock && block.ordinal == anchor.endBlock -> rawStart
                block.ordinal == anchor.startBlock -> rawStart
                else -> 0
            }
            val e = when {
                block.ordinal == anchor.endBlock -> rawEnd
                else -> block.rawText.length
            }
            val safeEnd = snapToCodePointBoundary(block.rawText, e).coerceAtLeast(s)
            if (safeEnd > s) {
                slices += block.rawText.substring(s, safeEnd)
                ranges += ResolvedRawRange(block.ordinal, s, safeEnd)
            }
        }

        if (ranges.isEmpty()) return null
        val canonical = slices.joinToString("\n")
        if (!quoteMatches(anchor, canonical)) return null

        return ResolvedAnchorResult(
            status = AnchorResolutionStatus.EXACT,
            ranges = ranges,
            score = 1.0,
        )
    }

    private fun quoteMatches(anchor: TextAnchorV1, canonical: String): Boolean {
        val expectedHash = normalizedHash(anchor.quoteHash)
        return if (anchor.quoteLength > 0 && expectedHash.isNotEmpty()) {
            canonical.length == anchor.quoteLength && quoteHash(canonical) == expectedHash
        } else {
            canonical == anchor.quoteText
        }
    }

    private class JoinedBlocks(
        val text: String,
        val blocks: List<AnchorBlock>,
        /** Content start index (inclusive) for each entry of [blocks] in [text]. */
        val contentStarts: List<Int>,
        /** Content end index (exclusive, before the trailing `\n` separator) in [text]. */
        val contentEnds: List<Int>,
    ) {
        fun blockIndexAt(globalOffset: Int): Int {
            for (i in blocks.indices) {
                if (globalOffset < contentEnds[i] + 1 || i == blocks.lastIndex) {
                    return i
                }
            }
            return blocks.lastIndex
        }

        fun ordinalAt(globalOffset: Int): Int = blocks[blockIndexAt(globalOffset)].ordinal

        /** Returns snapped `(rawStart, rawEnd)` slices for every block intersecting `[start, end)`. */
        fun slicesFor(start: Int, end: Int): List<Triple<Int, Int, Int>> {
            val result = mutableListOf<Triple<Int, Int, Int>>()
            for (i in blocks.indices) {
                val cs = contentStarts[i]
                val ce = contentEnds[i]
                val overlapStart = maxOf(start, cs)
                val overlapEnd = minOf(end, ce)
                if (overlapEnd > overlapStart) {
                    val raw = blocks[i].rawText
                    val localStart = snapToCodePointBoundary(raw, overlapStart - cs)
                    val localEnd = snapToCodePointBoundary(raw, overlapEnd - cs).coerceAtLeast(localStart)
                    if (localEnd > localStart) {
                        result += Triple(blocks[i].ordinal, localStart, localEnd)
                    }
                }
            }
            return result
        }
    }

    private fun buildJoinedBlocks(blocks: List<AnchorBlock>): JoinedBlocks {
        val selectable = blocks.asSequence()
            .filter { it.selectable }
            .distinctBy { it.ordinal }
            .sortedBy { it.ordinal }
            .toList()

        val sb = StringBuilder()
        val kept = mutableListOf<AnchorBlock>()
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        for (block in selectable) {
            if (kept.isNotEmpty()) sb.append('\n')
            starts += sb.length
            sb.append(block.rawText)
            ends += sb.length
            kept += block
        }
        return JoinedBlocks(sb.toString(), kept, starts, ends)
    }

    private class ScoredCandidate(
        val ranges: List<ResolvedRawRange>,
        val score: Double,
        val hashMatches: Boolean,
        val startOrdinal: Int,
    )

    private fun resolveByContext(
        anchor: TextAnchorV1,
        blocks: List<AnchorBlock>,
    ): ResolvedAnchorResult {
        val orphaned = ResolvedAnchorResult(AnchorResolutionStatus.ORPHANED, emptyList(), 0.0)
        val joined = buildJoinedBlocks(blocks)
        if (joined.blocks.isEmpty()) return orphaned

        val feature = featureHead(anchor.quoteText).ifEmpty {
            featureTail(anchor.quoteTail)
        }
        if (feature.isEmpty()) return orphaned

        // Collect up to MAX_OCCURRENCES occurrences; allow overlapping matches by stepping 1 code unit.
        val occurrences = mutableListOf<Int>()
        var searchFrom = 0
        while (searchFrom <= joined.text.length - feature.length && occurrences.size < MAX_OCCURRENCES) {
            val idx = joined.text.indexOf(feature, searchFrom)
            if (idx < 0) break
            occurrences += idx
            searchFrom = idx + 1
        }
        if (occurrences.isEmpty()) return orphaned

        val orderedStarts = occurrences.sortedWith(
            compareByDescending<Int> { idx ->
                val block = joined.blocks[joined.blockIndexAt(idx)]
                anchor.startElementId != null && anchor.startElementId in block.elementIds
            }.thenBy { idx ->
                kotlin.math.abs(joined.ordinalAt(idx) - anchor.startBlock)
            },
        ).take(MAX_SCORED_CANDIDATES)

        val expectedQuoteLength = when {
            anchor.quoteLength > 0 -> anchor.quoteLength
            anchor.quoteText.isNotEmpty() -> anchor.quoteText.length
            else -> feature.length
        }
        val expectedHash = normalizedHash(anchor.quoteHash)

        val scored = orderedStarts.map { matchStart ->
            scoreCandidate(anchor, joined, matchStart, expectedQuoteLength, feature, expectedHash)
        }.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenBy { kotlin.math.abs(it.startOrdinal - anchor.startBlock) }
                .thenBy { it.ranges.firstOrNull()?.rawStart ?: 0 },
        )

        val best = scored.firstOrNull() ?: return orphaned
        val runnerUp = scored.getOrNull(1)
        val uniqueExactHash = best.hashMatches && scored.count { it.hashMatches } == 1
        val marginOk = runnerUp == null || (best.score - runnerUp.score) >= MIN_SCORE_MARGIN

        return if (best.ranges.isNotEmpty() && best.score >= MIN_CONTEXT_SCORE && (marginOk || uniqueExactHash)) {
            ResolvedAnchorResult(
                status = AnchorResolutionStatus.CONTEXT_RECOVERED,
                ranges = best.ranges,
                score = best.score,
            )
        } else {
            orphaned
        }
    }

    private fun scoreCandidate(
        anchor: TextAnchorV1,
        joined: JoinedBlocks,
        matchStart: Int,
        expectedQuoteLength: Int,
        feature: String,
        expectedHash: String,
    ): ScoredCandidate {
        val tentativeEnd = minOf(joined.text.length, matchStart + expectedQuoteLength.coerceAtLeast(feature.length))
        val rawSlices = joined.slicesFor(matchStart, tentativeEnd)
        val canonical = rawSlices.mapNotNull { (ordinal, s, e) ->
            val block = joined.blocks.firstOrNull { it.ordinal == ordinal } ?: return@mapNotNull null
            sliceInBlock(block.rawText, s, e).takeIf { it.isNotEmpty() }
        }.joinToString("\n")

        val hashMatches = expectedHash.isNotEmpty() && quoteHash(canonical) == expectedHash
        val quoteScore = when {
            hashMatches -> 1.0
            anchor.quoteText.isNotEmpty() -> textSimilarity(anchor.quoteText, canonical)
            anchor.quoteTail.isNotEmpty() && canonical.isNotEmpty() -> {
                val tail = anchor.quoteTail.takeLastCodePointSafe(64)
                textSimilarity(tail, canonical.takeLastCodePointSafe(tail.length))
            }
            else -> feature.length.toDouble() / maxOf(canonical.length, feature.length, 1)
        }

        // Global end position of the last returned slice (so contextAfter follows the actual span).
        val lastSlice = rawSlices.lastOrNull()
        val endInJoined = if (lastSlice != null) {
            val idx = joined.blocks.indexOfFirst { it.ordinal == lastSlice.first }
            joined.contentStarts[idx] + lastSlice.third
        } else {
            tentativeEnd
        }

        val beforeRaw = joined.text.substring(0, matchStart.coerceIn(0, joined.text.length))
        val beforeTrimmed = beforeRaw.dropLastWhile { it == '\n' }
        val contextBeforeScore = contextScore(anchor.contextBefore.takeLastCodePointSafe(CONTEXT_COMPARE_UTF16), listOf(beforeRaw, beforeTrimmed), isSuffix = true)

        val afterRaw = joined.text.substring(endInJoined.coerceIn(0, joined.text.length))
        val afterTrimmed = afterRaw.dropWhile { it == '\n' }
        val contextAfterScore = contextScore(anchor.contextAfter.takeCodePointSafe(CONTEXT_COMPARE_UTF16), listOf(afterRaw, afterTrimmed), isSuffix = false)

        val startBlockIndex = joined.blockIndexAt(matchStart)
        val startBlock = joined.blocks[startBlockIndex]
        val elementScore = when {
            anchor.startElementId.isNullOrBlank() -> 0.5
            anchor.startElementId in startBlock.elementIds -> 1.0
            else -> 0.0
        }
        val distance = kotlin.math.abs(startBlock.ordinal - anchor.startBlock)
        val distanceScore = 1.0 / (1.0 + distance * 0.25)

        val score = if (hashMatches) {
            0.70 +
                0.06 * contextBeforeScore +
                0.06 * contextAfterScore +
                0.10 * elementScore +
                0.08 * distanceScore
        } else {
            0.45 * quoteScore +
                0.20 * contextBeforeScore +
                0.20 * contextAfterScore +
                0.10 * elementScore +
                0.05 * distanceScore
        }

        return ScoredCandidate(
            ranges = rawSlices.map { ResolvedRawRange(it.first, it.second, it.third) },
            score = score,
            hashMatches = hashMatches,
            startOrdinal = startBlock.ordinal,
        )
    }

    private fun contextScore(expected: String, actualWindows: List<String>, isSuffix: Boolean): Double {
        if (expected.isEmpty()) return 0.5
        val best = actualWindows.maxOf { window ->
            val candidate = if (isSuffix) {
                window.takeLastCodePointSafe(expected.length)
            } else {
                window.takeCodePointSafe(expected.length)
            }
            textSimilarity(expected, candidate)
        }
        return best
    }

    /** Positional character match ratio normalized by the longer string length. */
    private fun textSimilarity(expected: String, actual: String): Double {
        if (expected.isEmpty() && actual.isEmpty()) return 1.0
        val denominator = maxOf(expected.length, actual.length)
        if (denominator == 0) return 0.0
        val overlap = minOf(expected.length, actual.length)
        var matches = 0
        for (i in 0 until overlap) {
            if (expected[i] == actual[i]) matches++
        }
        return matches.toDouble() / denominator
    }

    private fun featureHead(quote: String): String =
        quote.takeCodePointSafe(FEATURE_MAX_UTF16)

    private fun featureTail(quote: String): String {
        if (quote.isEmpty()) return ""
        val take = minOf(FEATURE_MAX_UTF16, quote.length)
        var start = quote.length - take
        if (start > 0 && Character.isLowSurrogate(quote[start]) && Character.isHighSurrogate(quote[start - 1])) {
            start--
        }
        return quote.substring(start)
    }

    private fun String.takeCodePointSafe(maxUtf16: Int): String {
        if (length <= maxUtf16) return this
        var end = maxUtf16.coerceAtLeast(0)
        if (end > 0 && end < length && Character.isHighSurrogate(this[end - 1]) && Character.isLowSurrogate(this[end])) {
            end--
        }
        return substring(0, end)
    }

    private fun String.takeLastCodePointSafe(maxUtf16: Int): String {
        if (length <= maxUtf16) return this
        var start = length - maxUtf16.coerceAtLeast(0)
        if (start > 0 && start < length && Character.isLowSurrogate(this[start]) && Character.isHighSurrogate(this[start - 1])) {
            start--
        }
        return substring(start)
    }
}
