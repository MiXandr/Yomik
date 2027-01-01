package eu.kanade.tachiyomi.data.remotemanga

/**
 * Result of merging a server folder listing into the local remote-comics mirror.
 *
 * The mirror is monotonic: a cached page never moves backwards, and a completed flag is never
 * cleared. This is deliberately NOT two-way synchronisation — the server has no per-record
 * timestamp in the folder listing, so the app cannot tell which side is newer when the server
 * reports an earlier position. Existing chapter progress in the app database is never replaced.
 */
internal data class RemoteProgressState(
    val page: Int,
    val read: Boolean,
)

/**
 * Merge server progress into the local cache without regressing locally saved progress.
 *
 * @param localPage cached 1-based page, or null when this comic has never been cached.
 * @param localRead whether the local cache already recorded the comic as finished.
 * @param serverPage 1-based page reported by the server.
 * @param serverRead read flag reported by the server.
 * @param numPages server page count; 0 means unknown and must not be used to infer "finished".
 */
internal fun mergeRemoteProgress(
    localPage: Int?,
    localRead: Boolean,
    serverPage: Int,
    serverRead: Boolean,
    numPages: Int,
): RemoteProgressState {
    val page = if (localPage != null) maxOf(localPage, serverPage) else serverPage
    val reachedEnd = numPages > 0 && page >= numPages
    return RemoteProgressState(
        page = page,
        read = serverRead || localRead || (localPage != null && reachedEnd),
    )
}

/**
 * Builds the write-only YACReader `/v2/sync` line for a device reading position.
 *
 * The server does not return a newer position from this endpoint. Upload failures leave the
 * device's app-database and local-cache position untouched.
 */
internal fun remoteProgressUploadLine(
    libraryUuid: String,
    comicId: Int,
    hash: String,
    remotePage: Int,
    read: Boolean,
    timestampMs: Long,
): String = "u\t$libraryUuid\t$comicId\t$hash\t$remotePage\t0\t$timestampMs\t1\t${if (read) 1 else 0}"
