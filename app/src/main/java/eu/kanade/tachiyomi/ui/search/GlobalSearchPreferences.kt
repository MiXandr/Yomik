package eu.kanade.tachiyomi.ui.search

import tachiyomi.core.common.preference.PreferenceStore

/**
 * Search history for the global search.
 *
 * Privacy contract:
 *  - only **normalised user-typed queries that produced at least one visible result** are stored;
 *  - a query that matched nothing (including one that could only match hidden-space content) is
 *    never recorded, so the history cannot be used to probe the hidden space;
 *  - the history is a plain app-private preference, is capped at [MAX_ENTRIES], and can be cleared
 *    from the search screen in one tap.
 */
class GlobalSearchPreferences(
    private val preferenceStore: PreferenceStore,
) {
    private val historyPreference = preferenceStore.getString("global_search_history", "")

    fun history(): List<String> = decode(historyPreference.get())

    /** Adds [query] as the newest entry (deduplicated, capped). */
    fun add(query: String) {
        val q = query.replace('\n', ' ').replace('\r', ' ').trim()
        if (q.isEmpty()) return
        val next = (listOf(q) + history().filterNot { it == q }).take(MAX_ENTRIES)
        historyPreference.set(encode(next))
    }

    fun clear() {
        historyPreference.set("")
    }

    companion object {
        const val MAX_ENTRIES = 12

        fun decode(raw: String): List<String> = raw
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_ENTRIES)

        fun encode(entries: List<String>): String = entries.joinToString("\n")
    }
}
