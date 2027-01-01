package tachiyomi.domain.novel.annotation

/**
 * Rebuilds [TextAnchorV1] quote/hash/context metadata for a sub-range (e.g. a retained highlight
 * fragment after overlap normalization) so persisted fragments still pass exact verification
 * after process restart. Canonical quote construction mirrors [AnchorResolver] exactly.
 */
object AnchorQuoteBuilder {

    fun forRange(
        template: TextAnchorV1,
        range: HighlightRangeMath.BlockRange,
        blocks: List<AnchorBlock>,
    ): TextAnchorV1 {
        val inRange = blocks
            .filter { it.selectable && it.ordinal in range.startBlock..range.endBlock }
            .distinctBy { it.ordinal }
            .sortedBy { it.ordinal }
        val slices = ArrayList<String>()
        for (block in inRange) {
            val s = when (block.ordinal) {
                range.startBlock -> AnchorResolver.snapToCodePointBoundary(block.rawText, range.startUtf16)
                else -> 0
            }.coerceIn(0, block.rawText.length)
            val e = (if (block.ordinal == range.endBlock) range.endUtf16 else block.rawText.length)
                .let { AnchorResolver.snapToCodePointBoundary(block.rawText, it) }
                .coerceIn(s, block.rawText.length)
            if (e > s) slices += block.rawText.substring(s, e)
        }
        if (slices.isEmpty()) return template.copy(
            startBlock = range.startBlock,
            startUtf16 = range.startUtf16,
            endBlock = range.endBlock,
            endUtf16 = range.endUtf16,
        )
        val canonical = slices.joinToString("\n")
        val firstBlock = inRange.first()
        val lastBlock = inRange.last()

        val ordered = blocks.filter { it.selectable }.sortedBy { it.ordinal }
        val firstPos = ordered.indexOfFirst { it.ordinal == firstBlock.ordinal }
        val lastPos = ordered.indexOfLast { it.ordinal == lastBlock.ordinal }
        val before = buildString {
            if (firstPos >= 0) {
                val raw = firstBlock.rawText
                append(raw, 0, range.startUtf16.coerceIn(0, raw.length))
            }
        }.let { tailRaw ->
            val parts = ArrayList<String>()
            if (firstPos > 0) {
                val prevRaw = ordered[firstPos - 1].rawText
                parts += prevRaw.takeLast(64) + "\n"
            }
            parts += tailRaw
            parts.joinToString("").takeLast(64)
        }
        val after = buildString {
            val raw = lastBlock.rawText
            append(raw, range.endUtf16.coerceIn(0, raw.length), raw.length)
        }.let { headRaw ->
            val nextPart = if (lastPos >= 0 && lastPos < ordered.lastIndex) {
                "\n" + ordered[lastPos + 1].rawText.take(64)
            } else ""
            (headRaw + nextPart).take(64)
        }

        return template.copy(
            startBlock = range.startBlock,
            startUtf16 = range.startUtf16,
            endBlock = range.endBlock,
            endUtf16 = range.endUtf16,
            quoteText = canonical.take(2048),
            quoteTail = if (canonical.length > 2048) canonical.takeLast(128) else "",
            quoteLength = canonical.length,
            quoteHash = AnchorResolver.quoteHash(canonical),
            contextBefore = before,
            contextAfter = after,
            startElementId = firstBlock.elementIds.firstOrNull() ?: template.startElementId,
            endElementId = lastBlock.elementIds.firstOrNull() ?: template.endElementId,
        )
    }
}
