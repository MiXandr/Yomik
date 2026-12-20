package eu.kanade.tachiyomi.source

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap

class AndroidSourceManager(
    private val context: Context,
    private val sourceRepository: StubSourceRepository,
) : SourceManager {

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /**
     * A-04: [SupervisorJob] instead of a bare [kotlinx.coroutines.Job].
     *
     * Only the legacy-stub database collector runs in this scope today. Keeping the supervisor
     * means a database failure cannot permanently leave the built-in source map uninitialised.
     *
     * The scope lives for the lifetime of the process: this manager is an app-wide singleton and
     * must keep observing extension/database changes for as long as the app runs. Its two
     * collectors are the only children; each catches its own failures (see [startCollectors]), so
     * neither a database error nor a broken extension list can cancel the sibling.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sourcesMapFlow = MutableStateFlow(ConcurrentHashMap<Long, Source>())

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow.map { it.values.toList() }

    init {
        // A-04: guards against duplicate collectors if this class is ever instantiated twice
        // (e.g. a future non-singleton factory binding) - only the first instance may start them.
        // (`return` is not allowed inside an `init` block, hence the `if`/`else` form.)
        if (initializationStarted.compareAndSet(false, true)) {
            startCollectors()
        } else {
            logcat(LogPriority.WARN) { "AndroidSourceManager already initialised; skipping collectors" }
        }
    }

    private fun startCollectors() {
        /*
         * Yomik only ships built-in local and private-server sources. The old third-party APK
         * extension loader used to populate this map asynchronously; there is no plugin/source
         * discovery path any more, so the two supported sources are registered once, directly.
         */
        sourcesMapFlow.value = ConcurrentHashMap<Long, Source>(
            mapOf(
                LocalSource.ID to LocalSource(
                    context,
                    Injekt.get(),
                    Injekt.get(),
                ),
                // 电脑漫画内部数据源：注册后 getOrStub(RemoteMangaSource.ID)
                // 返回真实实例，内置阅读器才能用 RemotePageLoader 打开远程漫画。
                eu.kanade.tachiyomi.source.remote.RemoteMangaSource.ID to
                    eu.kanade.tachiyomi.source.remote.RemoteMangaSource(Injekt.get()),
            ),
        )
        _isInitialized.value = true

        scope.launch {
            sourceRepository.subscribeAll()
                .collectLatest { sources ->
                    try {
                        // A-04: the previous implementation built this map and dropped it, so rows
                        // recovered from the database never reached `stubSourcesMap` - and with
                        // them, never reached `getOrStub`/`getStubSources`. Now the collected
                        // values are written into the map this manager actually reads.
                        stubSourcesMap.putAll(sources.associateBy { it.id })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The stub table is a cache of last resort for legacy rows. Losing one
                        // emission must never cancel the source manager.
                        logcat(LogPriority.ERROR, e) { "Failed to collect stub sources" }
                    }
                }
        }
    }

    override fun get(sourceKey: Long): Source? {
        return sourcesMapFlow.value[sourceKey]
    }

    /**
     * A-03: non-blocking, non-suspending accessor.
     *
     * Returns the loaded source, or the stub if one is already known, otherwise an empty stub for
     * the id while the real lookup is scheduled off the calling thread. See the interface contract
     * for why this must never block.
     */
    override fun getOrStub(sourceKey: Long): Source {
        sourcesMapFlow.value[sourceKey]?.let { return it }
        stubSourcesMap[sourceKey]?.let { return it }
        val placeholder = emptyStub(sourceKey)
        val existing = stubSourcesMap.putIfAbsent(sourceKey, placeholder)
        if (existing == null) {
            scope.launch { resolveStubSource(sourceKey) }
        }
        return existing ?: placeholder
    }

    override suspend fun getOrStubSuspend(sourceKey: Long): Source {
        sourcesMapFlow.value[sourceKey]?.let { return it }
        stubSourcesMap[sourceKey]?.let { return it }
        return resolveStubSource(sourceKey)
    }

    override fun getAll() = sourcesMapFlow.value.values.toList()

    override fun getStubSources(): List<StubSource> {
        return stubSourcesMap.values.toList()
    }

    /** Resolves the legacy label for [id], falling back to an empty stub. */
    private suspend fun resolveStubSource(id: Long): StubSource {
        try {
            sourceRepository.getStubSource(id)?.let {
                stubSourcesMap[it.id] = it
                return it
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read stub source $id" }
        }

        val fallback = emptyStub(id)
        stubSourcesMap[id] = fallback
        return fallback
    }

    private fun emptyStub(id: Long) = StubSource(id = id, lang = "", name = "")

    private companion object {
        /** A-04: process-wide guard so duplicate instances never start duplicate collectors. */
        private val initializationStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}
