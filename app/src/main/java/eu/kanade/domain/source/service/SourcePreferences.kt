package eu.kanade.domain.source.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Source-related preferences that still have a product use.
 *
 * Throwing away the old third-party source UI also throws away its catalogue preferences
 * (languages, pins, NSFW, migration sorting, extension repositories and so on): there is no
 * external catalogue left to filter or install. The built-in local and private-server sources do
 * not need any of them, so keeping mirrored preferences here would only create dead settings.
 */
class SourcePreferences(
    preferenceStore: PreferenceStore,
) {

    /**
     * Whether the "Server manga" entry is shown in the navigation.
     *
     * Defaults to `true` so existing behaviour is unchanged. Turning it off only hides the
     * navigation entry: the server feature itself keeps working and stays reachable from the
     * existing server settings.
     */
    val showServerMangaInNavigation: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_show_server_manga_in_navigation",
        true,
    )
}
