package tachiyomi.domain.novel.annotation

/** Immutable parser block view used by the pure-JVM anchor resolver. */
data class AnchorBlock(
    /** Ordinal in ChapterDoc.segments (text-segment ordinal). */
    val ordinal: Int,
    /** Parser raw body text (same coordinate space as TextSegment.rawText). */
    val rawText: String,
    /** XHTML id/name anchors attached to this block, if any. */
    val elementIds: List<String> = emptyList(),
    /** False for absorbed zero-height placeholder segments. */
    val selectable: Boolean = true,
)

data class ResolvedRawRange(
    val block: Int,
    val rawStart: Int,
    val rawEnd: Int,
)

enum class AnchorResolutionStatus {
    EXACT,
    CONTEXT_RECOVERED,
    ORPHANED,
}

data class ResolvedAnchorResult(
    val status: AnchorResolutionStatus,
    /** Non-empty only for EXACT or CONTEXT_RECOVERED. Never paint guessed ranges. */
    val ranges: List<ResolvedRawRange>,
    val score: Double = 0.0,
) {
    val firstRange: ResolvedRawRange? get() = ranges.firstOrNull()
}
