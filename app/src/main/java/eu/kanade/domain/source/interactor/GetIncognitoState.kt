package eu.kanade.domain.source.interactor

import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Resolves whether incognito mode applies to a source.
 *
 * ## Why [extensionManager] is injected lazily (P0 cold-start ANR, 2026-12-08)
 *
 * The very first thing `MainActivity`'s composition does is
 * `getIncognitoState.await(null)` (see `MainActivity.kt`), which only ever reads
 * `basePreferences.incognitoMode` — with a null `sourceId` it returns before touching extensions
 * at all.
 *
 * A **non-lazy constructor parameter**, however, is evaluated when the interactor is *constructed*,
 * which happens while the first composition is running. Resolving `ExtensionManager` is not a cheap
 * object: its `init` block runs `initExtensions()` → `ExtensionLoader.loadExtensions()` →
 * `PackageManager.getInstalledPackages(...)` plus classloader work, and `AppModule` also makes it
 * transitively reachable by `NetworkHelper` (which itself triggered WebView provider startup
 * through `CookieManager.getInstance()`).
 *
 * That is the exact dependency chain in the captured startup ANR: the main thread was `Blocked`
 * inside `SynchronizedLazyImpl.getValue` waiting for a singleton lock that a background prewarm
 * thread held while it was still inside WebView initialisation. The app was killed as
 * "not responding" before it drew a single frame.
 *
 * Deferring this parameter means resolving incognito state for `sourceId == null` — the startup
 * path — constructs nothing beyond the two preference holders, so the first composition no longer
 * pulls the extension/WebView graph onto the main thread. `subscribe(null)` likewise never reads it
 * (it only observes `basePreferences`).
 */
class GetIncognitoState(
    private val basePreferences: BasePreferences,
    private val sourcePreferences: SourcePreferences,
    private val extensionManagerProvider: () -> ExtensionManager,
) {

    /**
     * Secondary constructor kept for callers/tests that already hold a concrete instance.
     *
     * Production wiring passes `get()::let`-style indirection through `DomainModule`, so this is
     * purely a convenience for direct construction.
     */
    constructor(
        basePreferences: BasePreferences,
        sourcePreferences: SourcePreferences,
        extensionManager: ExtensionManager,
    ) : this(basePreferences, sourcePreferences, { extensionManager })

    /** Resolved on first use only. */
    private val extensionManager: ExtensionManager by lazy { extensionManagerProvider() }

    fun await(sourceId: Long?): Boolean {
        if (basePreferences.incognitoMode.get()) return true
        if (sourceId == null) return false
        val extensionPackage = extensionManager.getExtensionPackage(sourceId) ?: return false

        return extensionPackage in sourcePreferences.incognitoExtensions.get()
    }

    fun subscribe(sourceId: Long?): Flow<Boolean> {
        if (sourceId == null) return basePreferences.incognitoMode.changes()

        return combine(
            basePreferences.incognitoMode.changes(),
            sourcePreferences.incognitoExtensions.changes(),
            extensionManager.getExtensionPackageAsFlow(sourceId),
        ) { incognito, incognitoExtensions, extensionPackage ->
            incognito || (extensionPackage in incognitoExtensions)
        }
            .distinctUntilChanged()
    }
}
