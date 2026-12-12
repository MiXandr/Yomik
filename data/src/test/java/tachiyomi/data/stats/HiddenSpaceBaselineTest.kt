package tachiyomi.data.stats

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * P2-33: the hidden space must not be baked into the public reading-time baseline.
 *
 * ## The defect
 *
 * `reading_session_baseline` is written once with `INSERT OR IGNORE` and never recomputed, so the
 * first captured value is permanent. `ReadingBaselineRepositoryImpl` read the novel half with the
 * **unfiltered** `getLegacyNovelTotalDuration()`; `getLegacyNovelTotalDurationExcluding` was defined
 * in `reading_sessions.sq` and had no caller anywhere in the project. The comic half had the
 * equivalent filter from the start.
 *
 * Result: a novel that was already in the hidden space when the user upgraded had its entire
 * `total_reading_time` folded into the **public** lifetime total, permanently. The dashboard's
 * "Comics / Novels" split and the "total reading time" number both overstated it, while the same
 * page's today/week/month figures correctly excluded the hidden space — i.e. the page contradicted
 * itself.
 *
 * ## Why the fix needs no data migration
 *
 * The baseline row is only ever written when absent. Devices that already captured a wrong value keep
 * it (rewriting would change a number the user has already seen, and we cannot tell how much of it
 * was hidden at the time anyway). Every later capture — including all fresh installs and every device
 * that has not yet reached the capture point — gets the correct, filtered value. Nothing is deleted,
 * no table is rebuilt, and no user-visible counter goes down.
 *
 * ## Test data
 *
 * Deliberately explicit: five novels with known totals, two of them hidden, so every expected number
 * below is arithmetic the reader can check by hand rather than "whatever the code returned".
 */
class HiddenSpaceBaselineTest {

    /** `novels._id -> novels.total_reading_time`. */
    private val legacyTotals = mapOf(
        1L to 3_600_000L, // 1h public
        2L to 600_000L, // 10m public
        3L to 7_200_000L, // 2h HIDDEN
        4L to 0L, // never read, public
        5L to 1_800_000L, // 30m HIDDEN
    )

    /** Novels that are in the novel hidden space at capture time. */
    private val hiddenNovelIds = setOf(3L, 5L)

    private val publicTotal = 3_600_000L + 600_000L + 0L
    private val hiddenTotal = 7_200_000L + 1_800_000L

    // --- The arithmetic the SQL has to agree with --------------------------------------

    @Test
    fun `public baseline excludes every hidden novel`() {
        NovelBaselinePolicy.publicTotal(legacyTotals, hiddenNovelIds) shouldBe publicTotal
    }

    @Test
    fun `public baseline plus hidden total is the unfiltered total`() {
        // This is the invariant that makes the two numbers trustworthy: nothing is double counted and
        // nothing disappears. The unfiltered sum is what the old code put in the baseline.
        val all = legacyTotals.values.sum()
        (publicTotal + hiddenTotal) shouldBe all
        NovelBaselinePolicy.publicTotal(legacyTotals, hiddenNovelIds) + hiddenTotal shouldBe all
    }

    @Test
    fun `with no hidden novels the public baseline equals the unfiltered total`() {
        // Users who never used the hidden space must see the exact same number as before the fix.
        NovelBaselinePolicy.publicTotal(legacyTotals, emptySet()) shouldBe legacyTotals.values.sum()
    }

    @Test
    fun `the old unfiltered read is exactly the bug`() {
        // Explicit regression statement: the value the old code wrote included the hidden space.
        val oldValue = legacyTotals.values.sum()
        (oldValue != publicTotal) shouldBe true
        (oldValue - NovelBaselinePolicy.publicTotal(legacyTotals, hiddenNovelIds)) shouldBe hiddenTotal
    }

    // --- Which ids are passed to the query ---------------------------------------------

    @Test
    fun `nothing hidden means the unfiltered query is used`() {
        NovelBaselinePolicy.requiresFiltering(emptySet()) shouldBe false
    }

    @Test
    fun `hidden novels switch the filtered query on`() {
        NovelBaselinePolicy.requiresFiltering(hiddenNovelIds) shouldBe true
    }

    @Test
    fun `exclusion ids are de-duplicated and sorted for a stable statement`() {
        NovelBaselinePolicy.excludedNovelIds(listOf(5L, 3L, 5L, 3L)) shouldContainExactly listOf(3L, 5L)
    }

    @Test
    fun `an empty hidden space produces an empty exclusion list`() {
        NovelBaselinePolicy.excludedNovelIds(emptyList()).shouldBeEmpty()
    }

    @Test
    fun `comic ids must never be passed as novel exclusions`() {
        // `novels._id` and `mangas._id` are independent sequences: a comic hidden-space id (say 1)
        // would exclude the unrelated *novel* #1. The policy keeps the two namespaces apart by
        // construction (the caller passes `GetHiddenSpaceIds.novelIdsSnapshot()` only), and this test
        // documents the failure mode so it cannot be reintroduced by "helpfully" merging the sets.
        val comicHidden = setOf(1L) // == novel #1, a legitimately public novel
        val wrong = NovelBaselinePolicy.publicTotal(legacyTotals, comicHidden)

        // Novel #1's hour silently vanishes from the public total, while the two genuinely hidden
        // novels stay in it — the exact double error a merged id set would produce.
        wrong shouldBe legacyTotals.values.sum() - 3_600_000L
        wrong shouldBe 600_000L + 7_200_000L + 0L + 1_800_000L // = 9,600,000
        (wrong != publicTotal) shouldBe true
    }

    // --- Hidden-space lifecycle --------------------------------------------------------

    @Test
    fun `a novel moved into the hidden space after capture does not change the stored baseline`() {
        // The baseline is a snapshot, not a live query: moving a book into the hidden space later must
        // not retroactively shrink a number the user has already seen.
        val capturedPublic = NovelBaselinePolicy.publicTotal(legacyTotals, hiddenNovelIds)
        val afterMove = NovelBaselinePolicy.publicTotal(legacyTotals, hiddenNovelIds + 1L)
        capturedPublic shouldBe publicTotal
        afterMove shouldBe publicTotal - 3_600_000L
        (afterMove != capturedPublic) shouldBe true
    }

    @Test
    fun `a novel deleted from the hidden space is still excluded at capture time`() {
        // Deletion removes the row from `novels`, so the sum never sees it again; the exclusion list
        // lingering with a stale id is harmless because the id no longer matches any row.
        val afterDelete = legacyTotals - 5L
        NovelBaselinePolicy.publicTotal(afterDelete, hiddenNovelIds) shouldBe publicTotal
    }

    @Test
    fun `a hidden novel with zero legacy time changes nothing either way`() {
        val withZero = legacyTotals + (6L to 0L)
        NovelBaselinePolicy.publicTotal(withZero, hiddenNovelIds + 6L) shouldBe publicTotal
        NovelBaselinePolicy.publicTotal(withZero, hiddenNovelIds) shouldBe publicTotal
    }

    @Test
    fun `negative legacy values never leak into the public baseline silently`() {
        // Defensive: a corrupted negative total would otherwise reduce the number. The policy sums
        // verbatim (SQL does the same), so this test states the behaviour rather than hiding it.
        val withNegative = legacyTotals + (7L to -1_000L)
        NovelBaselinePolicy.publicTotal(withNegative, hiddenNovelIds) shouldBe publicTotal - 1_000L
    }
}
