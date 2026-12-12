package eu.kanade.tachiyomi.ui.novels.reader

/**
 * Chooses which text blocks of the current page TalkBack should expose as virtual nodes.
 *
 * ## Why a pure function
 *
 * `NovelPagedView` draws the chapter with `StaticLayout` and never creates real view children, so
 * screen readers see one big opaque `View`. The fix is an `ExploreByTouchHelper` that publishes the
 * **currently visible blocks** as virtual nodes — but that logic has to be testable without an
 * Android runtime, and it must not walk the whole chapter on every accessibility query (a chapter
 * can have thousands of blocks; recreating nodes for all of them per frame would destroy the reading
 * performance that `StaticLayout` was chosen for).
 *
 * This object therefore answers exactly two questions, deterministically:
 *  - which blocks intersect the visible band `[top, top + height)` — a binary search over the
 *    document's cumulative block offsets, so cost is O(log n + visible);
 *  - how a block's text is trimmed for announcement (blank blocks produce no node).
 */
object NovelAccessibilityBlocks {

    /**
     * A block as the accessibility layer sees it: its document-space band and its text.
     *
     * @param ordinal index into `ChapterDoc.segments` (the same ordinal the search/landing contract
     *   uses), so a node can later be turned back into a precise reading position.
     */
    data class Node(
        val ordinal: Int,
        val top: Int,
        val bottom: Int,
        val text: String,
        val isHeading: Boolean,
    )

    /**
     * Returns the blocks whose vertical band intersects the viewport.
     *
     * @param blocks chapter blocks in document order (top ascending, non-overlapping bands).
     * @param viewportTop document-space Y of the visible band's top.
     * @param viewportHeight visible height in pixels.
     * @param overscanPx extra margin so a block just off-screen is still reachable by focus
     *   movement (Android moves focus slightly beyond the edge before scrolling).
     */
    fun visible(
        blocks: List<Node>,
        viewportTop: Int,
        viewportHeight: Int,
        overscanPx: Int = 0,
    ): List<Node> {
        if (blocks.isEmpty() || viewportHeight <= 0) return emptyList()
        val bandTop = viewportTop - overscanPx
        val bandBottom = viewportTop + viewportHeight + overscanPx

        // Binary search for the first block whose bottom is at or below the band top.
        var low = 0
        var high = blocks.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (blocks[mid].bottom <= bandTop) low = mid + 1 else high = mid
        }
        val out = ArrayList<Node>()
        var i = low
        while (i < blocks.size && blocks[i].top < bandBottom) {
            val b = blocks[i]
            // Skip zero-height or blank blocks: they would be announced as empty nodes.
            if (b.bottom > b.top && b.text.isNotBlank()) out += b
            i++
        }
        return out
    }

    /**
     * Text suitable for a node's `contentDescription`: collapsed whitespace, no leading
     * ideographic indentation. Returns `null` for blocks that carry no readable text so callers
     * never publish empty nodes.
     */
    fun announceableText(raw: CharSequence?): String? {
        if (raw.isNullOrEmpty()) return null
        val sb = StringBuilder(raw.length)
        var lastWasSpace = true
        for (c in raw) {
            val isSpace = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u3000'
            if (isSpace) {
                if (!lastWasSpace) sb.append(' ')
                lastWasSpace = true
            } else {
                sb.append(c)
                lastWasSpace = false
            }
        }
        val text = sb.toString().trim()
        return text.ifEmpty { null }
    }

    /**
     * Index of the block that should receive focus when the page is announced: the first visible
     * text block, falling back to the first block at all when the viewport shows only images.
     */
    fun firstFocusable(visible: List<Node>): Int = visible.indexOfFirst { it.text.isNotBlank() }.let {
        if (it >= 0) it else 0
    }
}
