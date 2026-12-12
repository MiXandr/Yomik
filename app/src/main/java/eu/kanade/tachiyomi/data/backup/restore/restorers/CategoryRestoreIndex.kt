package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryKind

/**
 * P2-38: the pure matching rules behind [CategoriesRestorer], extracted so they can be unit-tested
 * on a plain JVM (the restorer itself needs a SQLDelight driver, which is Android-only here).
 *
 * ## Why a separate object
 *
 * "Which existing category does this backup row belong to?" is the only part of a category restore
 * that can silently lose user data, and it is pure: it reads the current rows and the incoming rows
 * and decides match-or-insert. Keeping it out of the transaction makes every backwards-compatibility
 * rule testable without a database, and keeps [CategoriesRestorer] down to execution.
 *
 * ## Matching order
 *
 *  1. **same id AND same kind** — a backup from the same install;
 *  2. **same (name, kind)** — survives an id change but not a rename;
 *  3. **legacy name-only** — only for backups that predate `kind` (see [Decision.Source.LEGACY_NAME]);
 *  4. otherwise **insert**.
 *
 * ## Why the indexes are live
 *
 * Every row this restore creates is registered immediately. Without that, a backup containing two
 * entries with the same `(name, kind)` — merged or hand-edited backups, and historically the two
 * hidden-space rows — inserted the category twice, because the lookup maps still described the
 * pre-restore state. This also makes a repeated restore of the same file a no-op instead of a
 * duplicate factory.
 */
class CategoryRestoreIndex(existing: List<Category>) {

    private val byId: MutableMap<Long, Category> = existing.associateByTo(mutableMapOf()) { it.id }
    private val byNameAndKind: MutableMap<Pair<String, CategoryKind>, Category> =
        existing.associateByTo(mutableMapOf()) { it.name to it.kind }
    private val byName: MutableMap<String, MutableList<Category>> =
        existing.groupByTo(mutableMapOf()) { it.name }

    /** Next `sort` value for a category that has to be inserted. Never reuses an existing order. */
    var nextOrder: Long = existing.maxOfOrNull { it.order }?.plus(1) ?: 0
        private set

    /** Number of rows known to the index (initial + registered during this run). */
    val size: Int get() = byId.size

    /** Resolves one incoming backup row. Never mutates: call [register] after acting on the result. */
    fun resolve(incoming: BackupCategory): Decision {
        val kind = CategoryKind.fromValue(incoming.kind)

        // 1. Strongest signal: the row the backup was taken from.
        byId[incoming.id]?.takeIf { it.kind == kind }?.let {
            return Decision.Match(it, Decision.Source.ID_AND_KIND)
        }

        // 2. Same name within the same kind.
        byNameAndKind[incoming.name to kind]?.let {
            return Decision.Match(it, Decision.Source.NAME_AND_KIND)
        }

        // 3. Legacy backup: no `kind` field, so the row deserialises as COMIC. Before the novel stack
        //    every category *was* comic, so a single same-name row is genuinely "that category" and
        //    reusing it is the only lossless choice — inserting a comic twin would split the user's
        //    membership across two rows.
        //
        //    Deliberately narrow, because anything wider is guessing:
        //      - only when the incoming kind is the COMIC default (an explicit NOVEL row is never
        //        downgraded onto a comic category);
        //      - only when the name is unique across kinds — if both a comic and a novel category
        //        share the name, nothing identifies which one the backup meant, so it falls through
        //        to [insert-order] rather than silently merging into one of them.
        if (incoming.kind == CategoryKind.COMIC.value) {
            val sameName = byName[incoming.name].orEmpty()
            if (sameName.size == 1) {
                return Decision.Match(sameName.single(), Decision.Source.LEGACY_NAME)
            }
        }

        // 4. Nothing identifies an existing row: insert a new one.
        return Decision.Insert(order = nextOrder)
    }

    /**
     * Registers a category that this restore has just inserted.
     *
     * The `sort`/`flags`/`kind` come from the backup; only the id is assigned by the database.
     */
    fun register(created: Category) {
        byId[created.id] = created
        byNameAndKind[created.name to created.kind] = created
        byName.getOrPut(created.name) { mutableListOf() } += created
        nextOrder = maxOf(nextOrder, created.order + 1)
    }

    sealed interface Decision {
        data class Match(val category: Category, val source: Source) : Decision

        data class Insert(val order: Long) : Decision

        enum class Source {
            /** Same id and same kind. */
            ID_AND_KIND,

            /** Same (name, kind), different id. */
            NAME_AND_KIND,

            /** Backup predates `kind`; matched by a unique name. */
            LEGACY_NAME,
        }
    }
}
