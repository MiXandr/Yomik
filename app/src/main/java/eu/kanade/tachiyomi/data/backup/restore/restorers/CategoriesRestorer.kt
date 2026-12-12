package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestoreIndex.Decision
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Restores categories, matching existing rows by the **most stable** key available.
 *
 * ## What was wrong
 *
 * The old implementation matched only by `name`, and silently skipped any category it could not
 * match (`mapNotNull`). Two consequences the audit flagged:
 *  - renaming a category before restoring lost every book's membership in it, with **no message**;
 *  - the novel/comic distinction did not exist in the backup format, so a novel category came back
 *    as a comic one.
 *
 * ## Matching order
 *
 * The rules live in [CategoryRestoreIndex] (pure, unit-tested): id+kind, then (name, kind), then a
 * narrow legacy name-only step for backups that predate [BackupCategory.kind], then insert. This
 * class only executes the decision inside one transaction and reports the outcome.
 *
 * ## P2-38: repeated / overlapping restores must not create duplicates
 *
 * The lookup maps are **live** — every row created here is registered immediately (see
 * [CategoryRestoreIndex.register]) — so a backup that itself contains two entries with the same
 * `(name, kind)` resolves the second onto the row created for the first, and restoring the same file
 * twice is a no-op instead of a duplicate factory.
 *
 * ## Reported, never guessed
 *
 * [Result.unmatched] lists every incoming name that already exists under a **different** kind and
 * had to be inserted as a new row: that is the only case where the outcome can look surprising in
 * the category manager (two rows with the same name, one comic and one novel). [Result.legacyMatched]
 * counts rows that were accepted by name alone because the backup carried no `kind`; those keep their
 * pre-migration meaning instead of being guessed.
 */
class CategoriesRestorer(
    private val database: Database = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
) {

    /**
     * @param backupCategories categories from the backup file.
     * @return which categories were created, which matched an existing row, and which names were
     *   ambiguous across kinds (empty in the normal case).
     */
    suspend operator fun invoke(backupCategories: List<BackupCategory>): Result {
        if (backupCategories.isEmpty()) return Result(emptyList(), emptyList(), emptyList())

        val dbCategories = getCategories.await()
        val index = CategoryRestoreIndex(dbCategories)

        val created = mutableListOf<Category>()
        val matched = mutableListOf<Category>()
        val conflicts = mutableListOf<String>()
        var legacyMatched = 0

        val categories = database.transactionWithResult {
            backupCategories
                .sortedBy { it.order }
                .map { incoming ->
                    when (val decision = index.resolve(incoming)) {
                        is Decision.Match -> {
                            if (decision.source == Decision.Source.LEGACY_NAME) legacyMatched++
                            matched += decision.category
                            decision.category
                        }

                        is Decision.Insert -> {
                            val kind = CategoryKind.fromValue(incoming.kind)
                            // A same-name row of the opposite kind means the user will see two rows
                            // with one name. That is the correct outcome (never merge across kinds),
                            // but it must be visible, not silent.
                            if (dbCategories.any { it.name == incoming.name && it.kind != kind }) {
                                conflicts += "${incoming.name}(${kind.name})"
                            }
                            database.categoriesQueries
                                .insert(incoming.name, decision.order, incoming.flags, kind.value)
                                .let { id -> incoming.toCategory(id).copy(order = decision.order) }
                                .also { category ->
                                    created += category
                                    index.register(category)
                                }
                        }
                    }
                }
        }

        libraryPreferences.categorizedDisplaySettings.set(
            (dbCategories + categories)
                .distinctBy { it.flags }
                .size > 1,
        )

        if (created.isNotEmpty() || matched.isNotEmpty()) {
            logcat {
                "Category restore: ${matched.size} matched" +
                    (if (legacyMatched == 0) "" else " ($legacyMatched by name only, legacy backup)") +
                    ", ${created.size} created" +
                    if (conflicts.isEmpty()) "" else ", ${conflicts.size} name conflicts"
            }
        }
        if (conflicts.isNotEmpty()) {
            logcat(LogPriority.WARN) {
                "Category restore created same-name rows for the other kind: ${conflicts.joinToString()}"
            }
        }

        return Result(
            created = created,
            matched = matched,
            unmatched = conflicts,
            legacyMatched = legacyMatched,
        )
    }

    /**
     * Current `(name, kind) → id` mapping, for callers that need to re-link memberships after
     * categories were restored (novel restore, P0-3b/P0-3a).
     */
    suspend fun currentCategoryIdByKey(): Map<Pair<String, CategoryKind>, Long> {
        val categories = getCategories.await()
        return buildMap {
            categories.forEach { category ->
                // A duplicate (name, kind) cannot exist after restore, but keep the lowest id if it
                // does so the mapping is deterministic.
                val key = category.name to category.kind
                val existing = this[key]
                if (existing == null || category.id < existing) put(key, category.id)
            }
        }
    }

    /**
     * Outcome of a restore.
     *
     * @param created categories inserted because no existing row matched.
     * @param matched categories that already existed and were reused (memberships land on them).
     * @param unmatched names that had to be inserted because the same name already exists under the
     *   other kind. Never silently swallowed, and never resolved by guessing.
     * @param legacyMatched how many of [matched] were resolved **by name only** because the backup
     *   predates [BackupCategory.kind]. Purely informational (the outcome is still a match).
     */
    data class Result(
        val created: List<Category>,
        val matched: List<Category>,
        val unmatched: List<String>,
        val legacyMatched: Int = 0,
    ) {
        val hasWarnings: Boolean get() = unmatched.isNotEmpty()
    }
}
