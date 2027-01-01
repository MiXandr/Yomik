package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

data class ReaderChapter(val chapter: Chapter) {

    val stateFlow = MutableStateFlow<State>(State.Wait)
    var state: State
        get() = stateFlow.value
        set(value) {
            stateFlow.value = value
        }

    val pages: List<ReaderPage>?
        get() = (state as? State.Loaded)?.pages

    var pageLoader: PageLoader? = null

    var requestedPage: Int = 0

    /** Serializes loads of this chapter: preload + toolbar/manual navigation join one load. */
    internal val loadMutex = Mutex()

    private val lifecycleLock = Any()
    private var references = 0
    private var loadActive = false
    private var discardWhenLoaded = false

    constructor(chapter: tachiyomi.domain.chapter.model.Chapter) : this(chapter.toDbChapter())

    fun ref() {
        synchronized(lifecycleLock) {
            if (references == 0) {
                // Chapter became wanted again before the in-flight load finished.
                discardWhenLoaded = false
            }
            references++
        }
    }

    fun unref() {
        var toRecycle: PageLoader? = null
        synchronized(lifecycleLock) {
            if (references > 0) {
                references--
            }
            if (references == 0) {
                // Invalidate any load in progress. Never close its archive/scope while getPages()
                // is still using it: the owner recycles it as soon as the load exits.
                discardWhenLoaded = true
                if (!loadActive) {
                    toRecycle = pageLoader
                    pageLoader = null
                    state = State.Wait
                }
            }
        }
        toRecycle?.let(::recycleSafely)
    }

    internal fun isReferenced(): Boolean = synchronized(lifecycleLock) { references > 0 }

    internal fun beginLoad() {
        synchronized(lifecycleLock) {
            loadActive = true
            discardWhenLoaded = false
        }
    }

    /**
     * Publishes a completed load only if the chapter is still wanted. If [unref] invalidated it
     * while reading pages, recycle the newly-created loader here instead of publishing Loaded with
     * a closed loader or leaking it.
     */
    internal fun publishLoaded(loader: PageLoader, pages: List<ReaderPage>): Boolean {
        var recycle: PageLoader? = null
        val published = synchronized(lifecycleLock) {
            loadActive = false
            if (discardWhenLoaded) {
                if (pageLoader === loader) pageLoader = null
                state = State.Wait
                recycle = loader
                false
            } else {
                pageLoader = loader
                state = State.Loaded(pages)
                true
            }
        }
        recycle?.let(::recycleSafely)
        return published
    }

    /** Cleans up a failed/cancelled load without publishing a stale Error into a discarded chapter. */
    internal fun abortLoad(loader: PageLoader?, error: Throwable, cancelled: Boolean) {
        synchronized(lifecycleLock) {
            loadActive = false
            if (loader != null && pageLoader === loader) {
                pageLoader = null
            }
            state = if (cancelled || discardWhenLoaded) State.Wait else State.Error(error)
        }
        loader?.let(::recycleSafely)
    }

    /** Releases a loader left behind by a stale request that no longer owns this chapter. */
    internal fun discardIfUnreferenced() {
        var toRecycle: PageLoader? = null
        synchronized(lifecycleLock) {
            if (references == 0) {
                discardWhenLoaded = true
                if (!loadActive) {
                    toRecycle = pageLoader
                    pageLoader = null
                    state = State.Wait
                }
            }
        }
        toRecycle?.let(::recycleSafely)
    }

    private fun recycleSafely(loader: PageLoader) {
        runCatching { loader.recycle() }
            .onFailure {
                if (it is CancellationException) throw it
                logcat(LogPriority.WARN, it) { "Failed to recycle loader of chapter '${chapter.name}'" }
            }
    }

    sealed interface State {
        data object Wait : State
        data object Loading : State
        data class Error(val error: Throwable) : State
        data class Loaded(val pages: List<ReaderPage>) : State
    }
}
