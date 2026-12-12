package tachiyomi.domain.novel.model

/**
 * A chapter of a [Novel].
 *
 * [relativePath] is relative to the `novel/` directory and is the stable identifier used to
 * preserve reading state across scans. [volume]/[volumeIndex] model the future
 * "novel -> volume -> chapter" hierarchy (a `null` volume means the chapter belongs directly
 * to the novel).
 *
 * [sortIndex] is the natural sort position (0-based), [sizeBytes]/[lastModified] are the file
 * fingerprint used for change detection, and [read]/[position] are the per-chapter reading
 * state ([position] is a fraction in `0.0..1.0`).
 */
data class NovelChapter(
    val id: Long,
    val novelId: Long,
    val title: String,
    val volume: String?,
    val volumeIndex: Long?,
    val relativePath: String,
    val sortIndex: Long,
    val sizeBytes: Long,
    val lastModified: Long,
    val read: Boolean,
    val position: Double,
)
