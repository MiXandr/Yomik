package tachiyomi.domain.novel.annotation

import java.util.UUID

/**
 * Pure range math for novel highlights.
 *
 * Coordinates are UTF-16 code-unit offsets inside parser block text. Ranges are half-open
 * `[start, end)` and positions are compared lexicographically by `(block, utf16)`, so ranges
 * spanning several blocks work without concatenating chapter text.
 */
object HighlightRangeMath {

    data class BlockRange(
        val startBlock: Int,
        val startUtf16: Int,
        val endBlock: Int,
        val endUtf16: Int,
    )

    data class ColoredRange(
        val id: String,
        val range: BlockRange,
        val colorArgb: Int,
    )

    data class RetainedFragment(
        val id: String,
        val sourceId: String,
        val range: BlockRange,
        val colorArgb: Int,
    )

    /**
     * Plan for [normalizeForInsert].
     *
     * - [deleteIds]: overlapping old rows that must be deleted before inserts (exact-range row is
     *   reused in place and therefore excluded).
     * - [retained]: surviving left/right fragments to insert/upsert after deletion, with metadata
     *   copied from [RetainedFragment.sourceId].
     * - [main]: primary highlight row to upsert and return; reuses the existing row id when an
     *   existing highlight already covers exactly [BlockRange].
     */
    data class NormalizationPlan(
        val deleteIds: List<String>,
        val retained: List<RetainedFragment>,
        val main: ColoredRange,
    )

    fun comparePositions(
        blockA: Int,
        utf16A: Int,
        blockB: Int,
        utf16B: Int,
    ): Int = compareValuesBy(
        Pair(blockA, utf16A),
        Pair(blockB, utf16B),
        { it.first },
        { it.second },
    )

    fun isValidNonEmpty(range: BlockRange): Boolean =
        comparePositions(range.startBlock, range.startUtf16, range.endBlock, range.endUtf16) < 0

    fun isSameRange(a: BlockRange, b: BlockRange): Boolean =
        a.startBlock == b.startBlock &&
            a.startUtf16 == b.startUtf16 &&
            a.endBlock == b.endBlock &&
            a.endUtf16 == b.endUtf16

    /** Half-open intersection: touching endpoints (`a.end == b.start`) do NOT overlap. */
    fun overlaps(a: BlockRange, b: BlockRange): Boolean {
        if (!isValidNonEmpty(a) || !isValidNonEmpty(b)) return false
        val startsBeforeBEnds = comparePositions(
            a.startBlock,
            a.startUtf16,
            b.endBlock,
            b.endUtf16,
        ) < 0
        val bStartsBeforeAEnds = comparePositions(
            b.startBlock,
            b.startUtf16,
            a.endBlock,
            a.endUtf16,
        ) < 0
        return startsBeforeBEnds && bStartsBeforeAEnds
    }

    fun contains(outer: BlockRange, inner: BlockRange): Boolean =
        comparePositions(outer.startBlock, outer.startUtf16, inner.startBlock, inner.startUtf16) <= 0 &&
            comparePositions(inner.endBlock, inner.endUtf16, outer.endBlock, outer.endUtf16) <= 0

    /**
     * Normalizes existing highlights in the same chapter before saving a new highlight.
     *
     * - Non-overlapping rows are untouched (absent from `deleteIds` and `retained`).
     * - Overlapping rows are replaced by their surviving prefix `[oldStart, newStart)` and/or
     *   suffix `[newEnd, oldEnd)`. The first fragment keeps the old UUID, extra fragments get a
     *   fresh id from [newIdProvider] (never colliding with other live rows or the main id).
     * - If an existing row already has the exact same range, that row is updated in place
     *   (color/timestamp via [main] carrying its id) instead of creating a duplicate row.
     */
    fun normalizeForInsert(
        existing: List<ColoredRange>,
        newRange: BlockRange,
        newId: String,
        newColorArgb: Int,
        newIdProvider: () -> String = { UUID.randomUUID().toString() },
    ): NormalizationPlan {
        require(isValidNonEmpty(newRange)) { "Highlight range must be non-empty: $newRange" }

        val overlapping = existing.filter { overlaps(it.range, newRange) }
        val overlappingIds = overlapping.mapTo(HashSet()) { it.id }
        val nonOverlappingIds = existing.asSequence()
            .map { it.id }
            .filterNot { it in overlappingIds }
            .toMutableSet()

        val exactExisting = overlapping.firstOrNull {
            isSameRange(it.range, newRange)
        }

        val mainId = exactExisting?.id ?: run {
            // Avoid clobbering an unrelated non-overlapping row if caller reused an id.
            if (newId !in nonOverlappingIds) newId else generateUnusedId(newIdProvider, nonOverlappingIds)
        }

        val usedIds = nonOverlappingIds.toMutableSet()
        usedIds += mainId

        val deleteIds = mutableListOf<String>()
        val retained = mutableListOf<RetainedFragment>()

        for (old in overlapping) {
            if (exactExisting != null && old.id == exactExisting.id) {
                // Kept and updated via `main` (upsert), never deleted/re-created.
                continue
            }
            deleteIds += old.id

            val hasLeft = comparePositions(
                old.range.startBlock,
                old.range.startUtf16,
                newRange.startBlock,
                newRange.startUtf16,
            ) < 0
            val leftRange = if (hasLeft) {
                old.range.copy(endBlock = newRange.startBlock, endUtf16 = newRange.startUtf16)
            } else {
                null
            }
            val hasRight = comparePositions(
                old.range.endBlock,
                old.range.endUtf16,
                newRange.endBlock,
                newRange.endUtf16,
            ) > 0
            val rightRange = if (hasRight) {
                old.range.copy(startBlock = newRange.endBlock, startUtf16 = newRange.endUtf16)
            } else {
                null
            }

            val fragments = listOfNotNull(leftRange, rightRange).filter(::isValidNonEmpty)
            fragments.forEachIndexed { index, fragmentRange ->
                val preferredId = if (index == 0) old.id else newIdProvider()
                val fragmentId = if (preferredId !in usedIds) {
                    preferredId
                } else {
                    generateUnusedId(newIdProvider, usedIds)
                }
                usedIds += fragmentId
                retained += RetainedFragment(
                    id = fragmentId,
                    sourceId = old.id,
                    range = fragmentRange,
                    colorArgb = old.colorArgb,
                )
            }
        }

        return NormalizationPlan(
            deleteIds = deleteIds,
            retained = retained,
            main = ColoredRange(
                id = mainId,
                range = newRange,
                colorArgb = newColorArgb,
            ),
        )
    }

    fun filterIntersecting(
        existingIdsAndRanges: List<Pair<String, BlockRange>>,
        target: BlockRange,
    ): List<String> = existingIdsAndRanges.filter { overlaps(it.second, target) }.map { it.first }

    private fun generateUnusedId(
        newIdProvider: () -> String,
        usedIds: Set<String>,
    ): String {
        repeat(100) {
            val candidate = newIdProvider()
            if (candidate !in usedIds) return candidate
        }
        return "${UUID.randomUUID()}-${newIdProvider()}"
    }
}
