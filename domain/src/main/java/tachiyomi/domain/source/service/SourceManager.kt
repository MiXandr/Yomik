package tachiyomi.domain.source.service

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.domain.source.model.StubSource

interface SourceManager {

    val isInitialized: StateFlow<Boolean>

    val sources: Flow<List<Source>>

    fun get(sourceKey: Long): Source?

    /**
     * Returns the [Source] for [sourceKey], falling back to a [tachiyomi.domain.source.model.StubSource]
     * when no real source is loaded.
     *
     * ## A-03: never call this while a blocking DB read would be allowed to occur
     *
     * This entry point is non-suspending for source compatibility with existing callers, so it can
     * only return what is already in memory. It does **not** perform database or class-loader work:
     * on a cache miss it answers with an empty stub and schedules the real lookup off the calling
     * thread, so the cache converges on its own. The previous contract (blocking until the stub was
     * resolved) parked the calling thread on two DB reads plus extension initialisation, which is
     * an ANR path on cold start and when opening an old book whose extension is gone.
     *
     * Use [getOrStubSuspend] when the resolved stub is needed for display (e.g. showing a source's
     * name in a list).
     */
    fun getOrStub(sourceKey: Long): Source

    /**
     * Suspending counterpart of [getOrStub]: resolves (and persists) the stub source off the
     * calling thread and returns the resolved value.
     *
     * Unlike [getOrStub] this is the correct API for anything that needs the stub *content*
     * (name/lang/country) rather than just an identity.
     */
    suspend fun getOrStubSuspend(sourceKey: Long): Source

    fun getAll(): List<Source>

    fun getOnlineSources(): List<HttpSource>

    fun getStubSources(): List<StubSource>
}
