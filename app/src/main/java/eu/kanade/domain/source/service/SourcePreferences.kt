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
     * Fresh installs default to `false` (the server feature stays off the UI until the user
     * explicitly enables it in Server settings). Upgrading users keep their saved value, or the
     * legacy default `true` when they never touched it; App.migrateServerNavigationVisibility
     * handles that one-time distinction before any default is written.
     */
    val showServerMangaInNavigation: Preference<Boolean> = preferenceStore.getBoolean(
        SHOW_SERVER_MANGA_IN_NAVIGATION_KEY,
        false,
    )

    companion object {
        const val SHOW_SERVER_MANGA_IN_NAVIGATION_KEY = "pref_show_server_manga_in_navigation"

        /**
         * One-time visibility migration, testable without Android. Called while the stored
         * last_version_code differs from this build:
         *  - fresh install (previousVersion == 0) with no saved value -> persist false;
         *  - upgrade with no saved value -> persist true (the legacy effective default);
         *  - any explicitly saved true/false -> never overwritten.
         */
        fun migrateNavigationVisibility(
            visible: Preference<Boolean>,
            previousVersion: Int,
            currentVersion: Int,
        ) {
            if (previousVersion == currentVersion) return
            if (visible.isSet()) return
            visible.set(previousVersion != 0)
        }
    }
}
