package eu.kanade.domain.source.interactor

import eu.kanade.domain.base.BasePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Resolves whether incognito mode applies to a source.
 *
 * Third-party extensions are gone, so there is no longer a per-extension incognito set. Incognito
 * is now one process-wide local privacy preference. The `sourceId` parameter remains in the API
 * because callers still identify their source while reading; it simply has no effect on the
 * answer.
 */
class GetIncognitoState(
    private val basePreferences: BasePreferences,
) {
    fun await(sourceId: Long?): Boolean = basePreferences.incognitoMode.get()

    fun subscribe(sourceId: Long?): Flow<Boolean> {
        return basePreferences.incognitoMode.changes().distinctUntilChanged()
    }
}
