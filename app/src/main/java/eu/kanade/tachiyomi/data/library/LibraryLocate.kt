package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * One-shot "locate this file on its shelf" request, shared between the global search screen and
 * the two shelf tabs.
 *
 * The global search screen only posts a request and pops itself; the shelf tab that owns
 * [Kind] consumes it, resets its filters, switches to a page that contains the file, scrolls to
 * it and shows the accent highlight. [Request.token] makes two consecutive requests for the same
 * file distinct (so the highlight plays again) and [consume] only clears the request it was
 * given (a newer request is never lost to a late consumer).
 */
class LibraryLocate {

    enum class Kind { COMIC, NOVEL }

    data class Request(val kind: Kind, val id: Long, val token: Long)

    private val tokens = AtomicLong(0)

    private val _requests = MutableStateFlow<Request?>(null)
    val requests: StateFlow<Request?> = _requests.asStateFlow()

    fun requestComic(id: Long) {
        _requests.value = Request(Kind.COMIC, id, tokens.incrementAndGet())
    }

    fun requestNovel(id: Long) {
        _requests.value = Request(Kind.NOVEL, id, tokens.incrementAndGet())
    }

    /** Clear [request] only when it is still the current request. */
    fun consume(request: Request) {
        _requests.compareAndSet(request, null)
    }
}
