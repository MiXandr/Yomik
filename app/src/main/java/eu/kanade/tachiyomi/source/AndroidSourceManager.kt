package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.online.HttpSource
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
    private val extensionManager: ExtensionManager,
    private val sourceRepository: StubSourceRepository,
) : SourceManager {

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /**
     * A-04: [SupervisorJob] instead of a bare [kotlinx.coroutines.Job].
     *
     * With a plain `Job()` any child that fails (a crashing extension during load, a database
     * error while persisting a stub) cancelled the whole scope, taking the sibling collector down
     * with it and permanently leaving [isInitialized] at `false`. With a supervisor, each child
     * fails on its own and the others keep running; failures are handled per collector below.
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

    /**
     * A-04: extension (source list) collector.
     *
     * Kept independent from the stub-source collector: an extension failing to enumerate its
     * sources must not stop database-recovered stubs from being registered, and vice versa.
     */
    private fun startCollectors() {
        scope.launch {
            // A-04: failure handling is per *emission*, not via Flow.catch.
            //
            // Both upstream flows are hot StateFlows, and `catch` on a SharedFlow only sees
            // exceptions thrown while subscribing - it can never catch an exception raised by the
            // upstream producer while emitting (Kotlin even flags that overload as deprecated for
            // exactly this reason). Wrapping the body of collectLatest instead is what actually
            // keeps one bad emission (a malformed extension, a database hiccup while reading the
            // stub table) from cancelling this collector.
            extensionManager.installedExtensionsFlow
                .collectLatest { extensions ->
                    try {
                        val mutableMap = ConcurrentHashMap<Long, Source>(
                            mapOf(
                                LocalSource.ID to LocalSource(
                                    context,
                                    Injekt.get(),
                                    Injekt.get(),
                                ),
                                // 电脑漫画内部数据源：注册后 getOrStub(RemoteMangaSource.ID)
                                // 返回真实实例，内置阅读器 才能用 RemotePageLoader 打开远程漫画。
                                eu.kanade.tachiyomi.source.remote.RemoteMangaSource.ID to
                                    eu.kanade.tachiyomi.source.remote.RemoteMangaSource(Injekt.get()),
                            ),
                        )
                        extensions.forEach { extension ->
                            extension.sources.forEach {
                                mutableMap[it.id] = it
                                registerStubSource(StubSource.from(it))
                            }
                        }
                        sourcesMapFlow.value = mutableMap
                        _isInitialized.value = true
                    } catch (e: CancellationException) {
                        // A-04: never turn cancellation into a business failure.
                        throw e
                    } catch (e: Exception) {
                        // The flow is hot and will emit again on the next install/uninstall, which
                        // is what recovers the state; the scope (and the sibling collector) stay
                        // alive meanwhile.
                        logcat(LogPriority.ERROR, e) { "Failed to apply installed extensions" }
                    }
                }
        }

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
                        // The stub table is a cache of last resort; losing one emission only
                        // degrades labels of removed extensions, so it must never cancel the
                        // manager.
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

    override fun getOnlineSources() = sourcesMapFlow.value.values.filterIsInstance<HttpSource>()

    override fun getStubSources(): List<StubSource> {
        val onlineSourceIds = getOnlineSources().map { it.id }
        return stubSourcesMap.values.filterNot { it.id in onlineSourceIds }
    }

    private fun registerStubSource(source: StubSource) {
        scope.launch {
            try {
                val dbSource = sourceRepository.getStubSource(source.id)
                if (dbSource == source) return@launch
                sourceRepository.upsertStubSource(source.id, source.lang, source.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to persist stub source ${source.id}" }
            }
        }
    }

    /**
     * Resolves the stub for [id] from the database, falling back to the extension's known source
     * metadata and finally to an empty stub, so an old book always opens even when its extension
     * was uninstalled.
     */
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

        try {
            extensionManager.getSourceData(id)?.let {
                stubSourcesMap[it.id] = it
                registerStubSource(it)
                return it
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to resolve extension metadata for source $id" }
        }

        // Final fallback: a still-usable stub whose name/lang are just unknown. Never fail the
        // lookup itself, otherwise old books whose extension disappeared become unopenable.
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
