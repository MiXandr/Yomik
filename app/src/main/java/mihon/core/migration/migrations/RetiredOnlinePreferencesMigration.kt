package mihon.core.migration.migrations

import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext

/**
 * Removes preferences that only configured the retired third-party source/extension/migration UI.
 *
 * Key names are deliberately kept here as literals: the preference classes that owned them have
 * been deleted, and a cleanup migration must still be able to erase already-persisted values on
 * upgrade. None of these settings powers local files, LAN/Tailscale remote servers, or the
 * future device connection layer.
 */
class RetiredOnlinePreferencesMigration : Migration {
    // 0.0.3-4 / versionCode 304. Existing users at 0.0.3-3 (303) run this exactly once on upgrade.
    override val version: Float = 304f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val store = migrationContext.get<PreferenceStore>() ?: return@withIOContext false

        listOf(
            "extension_repos",
            Preference.appStateKey("trusted_extensions"),
            "incognito_extensions",
            "hidden_catalogues",
            "pinned_catalogues",
            "source_languages",
            "show_nsfw_source",
            "browse_hide_in_library_items",
            "pref_display_mode_catalogue",
            "migration_sources",
            "migration_flags",
            "migration_deep_search",
            "migration_prioritize_by_chapters",
            "migration_hide_unmatched",
            "migration_hide_without_updates",
            "pref_migration_sorting",
            "pref_migration_direction",
            Preference.appStateKey("has_filters_toggle_state"),
        ).forEach { key -> store.getStringSet(key, emptySet()).delete() }

        listOf("ext_updates_count").forEach { key -> store.getInt(key, 0).delete() }
        store.getLong(Preference.appStateKey("last_catalogue_source"), -1L).delete()

        true
    }
}
