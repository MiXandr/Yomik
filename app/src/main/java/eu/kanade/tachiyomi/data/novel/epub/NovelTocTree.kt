package eu.kanade.tachiyomi.data.novel.epub

/**
 * Node of a novel TOC tree with the EPUB's original hierarchy preserved.
 *
 * [href] is the resolved entry (may include an anchor fragment, e.g. `Text/ch1.xhtml#p12`);
 * [chapterIndex] is the index into the reading-chapter list the node maps to (`null` = pure
 * grouping node with no reading target of its own); [path] is a stable node identifier
 * ("0", "0.1", …) used to track expand/collapse state, stable across list rebuilds.
 *
 * Shared by the reader's table-of-contents sheet and the novel home-page navigation so both
 * surfaces understand a given EPUB's hierarchy, titles, order and targets identically.
 */
data class NovelTocNode(
    val title: String,
    val href: String?,
    val chapterIndex: Int?,
    val children: List<NovelTocNode>,
    val path: String,
)

/** A reading-chapter leaf: its display title plus the resolved entry href (anchor allowed). */
data class NovelTocLeaf(
    val title: String,
    val href: String?,
)

/**
 * Builds the shared TOC tree from the EPUB's original [EpubTocNode] hierarchy ([epubTree],
 * null when the spine fallback was used) and the flat reading-order [leaves].
 *
 * Original tree nodes are matched to leaves by their href without the anchor fragment (each leaf
 * index is consumed at most once, so different anchor entries of the same file map to their own
 * leaves). Nodes that match nothing are kept as pure grouping nodes; leaves not covered by the
 * tree (e.g. spine chapters missing from the NAV) are appended as top-level leaves so the
 * directory stays complete. When [epubTree] is null, a flat, hierarchy-free leaf list is
 * produced (no fake parent/child relationships are invented).
 */
fun buildNovelTocTree(
    epubTree: List<EpubTocNode>?,
    leaves: List<NovelTocLeaf>,
): List<NovelTocNode> {
    val roots: List<NovelTocNode>
    if (epubTree != null) {
        // href(without anchor) -> queue of unconsumed leaf indices
        val queues = HashMap<String, ArrayDeque<Int>>()
        leaves.forEachIndexed { index, leaf ->
            val key = leaf.href?.substringBefore('#')
            if (key != null && key.isNotBlank()) {
                queues.getOrPut(key) { ArrayDeque() }.addLast(index)
            }
        }
        fun take(key: String): Int? {
            val queue = queues[key] ?: return null
            val index = queue.removeFirstOrNull() ?: return null
            if (queue.isEmpty()) queues.remove(key)
            return index
        }
        fun convert(nodes: List<EpubTocNode>, parentPath: String): List<NovelTocNode> =
            nodes.mapIndexed { i, node ->
                val path = if (parentPath.isEmpty()) "$i" else "$parentPath.$i"
                val index = node.href?.let { href -> take(href.substringBefore('#')) }
                NovelTocNode(node.title, node.href, index, convert(node.children, path), path)
            }
        roots = convert(epubTree, "")
    } else {
        roots = leaves.mapIndexed { index, leaf ->
            NovelTocNode(leaf.title, leaf.href, index, emptyList(), "$index")
        }
    }

    val covered = mutableSetOf<Int>()
    fun collect(node: NovelTocNode) {
        node.chapterIndex?.let { covered += it }
        node.children.forEach(::collect)
    }
    roots.forEach(::collect)
    val missing = leaves.indices.filter { it !in covered }.map { index ->
        val leaf = leaves[index]
        NovelTocNode(leaf.title, leaf.href, index, emptyList(), "missing_$index")
    }
    return roots + missing
}

/** All node paths that have children (i.e. are expandable) in a TOC tree. */
fun expandableTocPaths(roots: List<NovelTocNode>): Set<String> {
    val out = mutableSetOf<String>()
    fun walk(nodes: List<NovelTocNode>) {
        for (node in nodes) {
            if (node.children.isNotEmpty()) out += node.path
            walk(node.children)
        }
    }
    walk(roots)
    return out
}
