package tachiyomi.domain.novel.annotation

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.domain.novel.annotation.HighlightRangeMath.BlockRange
import tachiyomi.domain.novel.annotation.HighlightRangeMath.ColoredRange

class HighlightRangeMathTest {

    private fun r(
        sb: Int,
        ss: Int,
        eb: Int,
        es: Int,
    ) = BlockRange(sb, ss, eb, es)

    private fun span(id: String, range: BlockRange, color: Int = 1) = ColoredRange(id, range, color)

    private class IdGen {
        private var next = 1
        fun next(): String = "derived-${next++}"
    }

    /** Simulates the repository's transaction: delete overlapping rows, then upsert retained + main. */
    private fun applyPlan(
        existing: List<ColoredRange>,
        plan: HighlightRangeMath.NormalizationPlan,
    ): List<ColoredRange> {
        val byId = existing.associateBy { it.id }.toMutableMap()
        plan.deleteIds.forEach { byId.remove(it) }
        plan.retained.forEach { frag ->
            byId[frag.id] = ColoredRange(frag.id, frag.range, frag.colorArgb)
        }
        byId[plan.main.id] = plan.main
        return byId.values.toList()
    }

    @Test
    fun `cross block overlap uses lexicographic block and utf16 ordering`() {
        val cross = r(0, 5, 2, 10)
        HighlightRangeMath.overlaps(cross, r(0, 0, 0, 5)) shouldBe false // touches start
        HighlightRangeMath.overlaps(cross, r(0, 4, 0, 6)) shouldBe true
        HighlightRangeMath.overlaps(cross, r(1, 0, 1, 1)) shouldBe true
        HighlightRangeMath.overlaps(cross, r(2, 10, 3, 0)) shouldBe false // touches end
        HighlightRangeMath.overlaps(cross, r(2, 9, 2, 11)) shouldBe true
        HighlightRangeMath.overlaps(cross, r(3, 0, 3, 10)) shouldBe false
    }

    @Test
    fun `touching new range leaves non overlapping highlights completely untouched`() {
        val existing = listOf(span("left", r(0, 0, 1, 10), 11), span("right", r(1, 20, 2, 0), 22))
        val newRange = r(1, 10, 1, 20)
        val plan = HighlightRangeMath.normalizeForInsert(existing, newRange, "new", 33)

        plan.deleteIds shouldBe emptyList()
        plan.retained shouldBe emptyList()
        plan.main shouldBe ColoredRange("new", newRange, 33)

        val applied = applyPlan(existing, plan)
        applied.map { it.id }.toSet() shouldBe setOf("left", "right", "new")
        applied.first { it.id == "left" }.colorArgb shouldBe 11
    }

    @Test
    fun `partial overlap on left trims old range to suffix`() {
        val existing = listOf(span("old", r(2, 10, 2, 100), 7))
        val plan = HighlightRangeMath.normalizeForInsert(existing, r(2, 0, 2, 40), "new", 99)

        plan.deleteIds shouldBe listOf("old")
        plan.retained.map { it.range } shouldContainExactly listOf(r(2, 40, 2, 100))
        plan.retained.first().colorArgb shouldBe 7
        plan.retained.first().id shouldBe "old"

        val applied = applyPlan(existing, plan)
        applied.map { it.range } shouldContainExactlyInAnyOrder listOf(r(2, 40, 2, 100), r(2, 0, 2, 40))
    }

    @Test
    fun `partial overlap on right trims old range to prefix`() {
        val existing = listOf(span("old", r(1, 0, 1, 50), 5))
        val plan = HighlightRangeMath.normalizeForInsert(existing, r(1, 40, 1, 80), "new", 8)

        plan.deleteIds shouldBe listOf("old")
        plan.retained.map { it.range } shouldContainExactly listOf(r(1, 0, 1, 40))
        plan.main.range shouldBe r(1, 40, 1, 80)
    }

    @Test
    fun `new range inside old range splits into left and right fragments`() {
        val ids = IdGen()
        val existing = listOf(span("old", r(0, 5, 3, 50), 42))
        val plan = HighlightRangeMath.normalizeForInsert(
            existing = existing,
            newRange = r(1, 10, 2, 20),
            newId = "new",
            newColorArgb = 99,
            newIdProvider = { ids.next() },
        )

        plan.deleteIds shouldBe listOf("old")
        plan.retained.map { it.range } shouldContainExactly listOf(
            r(0, 5, 1, 10),
            r(2, 20, 3, 50),
        )
        plan.retained.map { it.id } shouldContainExactly listOf("old", "derived-1")
        plan.retained.all { it.colorArgb == 42 && it.sourceId == "old" } shouldBe true
    }

    @Test
    fun `new range fully covering old range removes old row without fragments`() {
        val existing = listOf(span("small", r(1, 10, 1, 20), 3))
        val plan = HighlightRangeMath.normalizeForInsert(existing, r(0, 0, 2, 0), "big", 4)

        plan.deleteIds shouldBe listOf("small")
        plan.retained shouldBe emptyList()
        applyPlan(existing, plan) shouldContainExactly listOf(ColoredRange("big", r(0, 0, 2, 0), 4))
    }

    @Test
    fun `exact same range updates existing row color and id without duplicate or delete`() {
        val existing = listOf(span("existing-uuid", r(1, 5, 2, 15), 100))
        val target = r(1, 5, 2, 15)
        val plan = HighlightRangeMath.normalizeForInsert(existing, target, "incoming-uuid", 200)

        plan.deleteIds shouldBe emptyList()
        plan.retained shouldBe emptyList()
        plan.main shouldBe ColoredRange("existing-uuid", target, 200)

        val applied = applyPlan(existing, plan)
        applied shouldContainExactly listOf(ColoredRange("existing-uuid", target, 200))
    }

    @Test
    fun `saving same highlight twice is idempotent`() {
        val existing = listOf(span("old", r(0, 0, 0, 100), 1))
        val newRange = r(0, 20, 0, 50)
        val ids1 = IdGen()
        val firstPlan = HighlightRangeMath.normalizeForInsert(existing, newRange, "main-id", 9, { ids1.next() })
        val afterFirst = applyPlan(existing, firstPlan)

        val ids2 = IdGen()
        val secondPlan = HighlightRangeMath.normalizeForInsert(afterFirst, newRange, "main-id", 9, { ids2.next() })
        val afterSecond = applyPlan(afterFirst, secondPlan)

        secondPlan.deleteIds shouldBe emptyList()
        secondPlan.retained shouldBe emptyList()
        afterSecond shouldBe afterFirst
    }

    @Test
    fun `cross block multi row overlap produces cross block fragments with distinct uuids`() {
        val ids = IdGen()
        val existing = listOf(
            span("a", r(0, 0, 1, 50), 11),
            span("b", r(2, 0, 3, 10), 22),
            span("untouched", r(5, 0, 5, 30), 33),
        )
        val plan = HighlightRangeMath.normalizeForInsert(
            existing = existing,
            newRange = r(1, 20, 2, 5),
            newId = "new",
            newColorArgb = 44,
            newIdProvider = { ids.next() },
        )

        plan.deleteIds shouldContainExactlyInAnyOrder listOf("a", "b")
        plan.retained.map { it.range } shouldContainExactlyInAnyOrder listOf(
            r(0, 0, 1, 20), // cross-block prefix of `a`
            r(2, 5, 3, 10), // cross-block suffix of `b`
        )
        plan.retained.map { it.id }.toSet().size shouldBe 2
        ("new" !in plan.retained.map { it.id }) shouldBe true

        val applied = applyPlan(existing, plan)
        applied.first { it.id == "untouched" }.colorArgb shouldBe 33
        applied.first { it.id == "new" }.range shouldBe r(1, 20, 2, 5)
    }

    @Test
    fun `fragment ids never collide with main or untouched ids`() {
        val existing = listOf(span("main-id", r(0, 0, 0, 10), 1))
        val plan = HighlightRangeMath.normalizeForInsert(
            existing = existing,
            newRange = r(0, 5, 0, 20),
            newId = "main-id",
            newColorArgb = 2,
            newIdProvider = { "fresh-${existing.hashCode()}-${System.nanoTime()}" },
        )
        val applied = applyPlan(existing, plan)
        applied.map { it.id }.toSet().size shouldBe applied.size
        applied.map { it.range }.toSet().size shouldBe 2
    }

    @Test
    fun `invalid empty or reversed new range is rejected`() {
        assertThrows<IllegalArgumentException> {
            HighlightRangeMath.normalizeForInsert(emptyList(), r(1, 5, 1, 5), "x", 1)
        }
        assertThrows<IllegalArgumentException> {
            HighlightRangeMath.normalizeForInsert(emptyList(), r(2, 0, 1, 99), "x", 1)
        }
    }

    @Test
    fun `filterIntersecting finds all overlapping ranges and ignores touching boundaries`() {
        val items = listOf(
            "one" to r(0, 0, 0, 10),
            "two" to r(0, 10, 0, 20),
            "three" to r(1, 0, 1, 10),
        )
        HighlightRangeMath.filterIntersecting(items, r(0, 10, 1, 0)) shouldContainExactly listOf("two")
    }
}
