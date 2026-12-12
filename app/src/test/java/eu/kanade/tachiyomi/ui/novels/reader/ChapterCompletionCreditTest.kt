package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Guards the "a chapter is credited to the reading statistics exactly once" rule.
 *
 * Two distinct sources of double counting must both be blocked:
 *  - `chapterRead` — the chapter was already read in a previous session (persisted flag);
 *  - membership in the session credit set — the chapter was credited earlier in THIS session,
 *    which matters because `ReaderChapter.read` is a snapshot taken by `loadChapters` and does
 *    not update when a chapter is marked read.
 */
class ChapterCompletionCreditTest {

    @Test
    fun `fresh unread chapter is credited`() {
        shouldCreditChapterCompletion(chapterRead = false, index = 3, alreadyCredited = emptySet()) shouldBe true
    }

    @Test
    fun `chapter read in a previous session is not credited again`() {
        shouldCreditChapterCompletion(chapterRead = true, index = 3, alreadyCredited = emptySet()) shouldBe false
    }

    @Test
    fun `chapter already credited in this session is not credited again`() {
        shouldCreditChapterCompletion(chapterRead = false, index = 3, alreadyCredited = setOf(3)) shouldBe false
    }

    @Test
    fun `other chapters stay credit eligible`() {
        val credited = setOf(3, 4)
        shouldCreditChapterCompletion(chapterRead = false, index = 5, alreadyCredited = credited) shouldBe true
        shouldCreditChapterCompletion(chapterRead = false, index = 2, alreadyCredited = credited) shouldBe true
    }

    @Test
    fun `read flag and session set are independent reasons to skip`() {
        // Both conditions true: still not credited (and no double negative flips it to true).
        shouldCreditChapterCompletion(chapterRead = true, index = 1, alreadyCredited = setOf(1)) shouldBe false
    }

    /**
     * Simulates the real reader sequence the fix targets:
     * cross chapter 2's end -> credit -> scroll back -> cross it again.
     * Only the first crossing may be credited.
     */
    @Test
    fun `scrolling back and forth over the same chapter end credits it once per session`() {
        val credited = mutableSetOf<Int>()
        val index = 2
        var completions = 0

        fun crossEnd() {
            if (shouldCreditChapterCompletion(chapterRead = false, index = index, alreadyCredited = credited)) {
                completions++
                credited += index
            }
        }

        crossEnd() // first crossing
        crossEnd() // scrolled back, crossed again
        crossEnd() // and again
        completions shouldBe 1
        credited shouldBe setOf(index)
    }

    /**
     * A NEW session re-runs `loadChapters`, so the credit set starts empty; the guard then relies
     * on the persisted read flag — which the repository fix now actually writes for single-file TXT.
     */
    @Test
    fun `a new session does not credit a chapter the persisted flag already marks read`() {
        var completions = 0
        fun crossEndInNewSession(chapterRead: Boolean) {
            val newSessionCredited = mutableSetOf<Int>()
            if (shouldCreditChapterCompletion(chapterRead, 2, newSessionCredited)) {
                completions++
                newSessionCredited += 2
            }
        }

        // Before the repository fix the flag was always false for single-file TXT -> repeat credits.
        crossEndInNewSession(chapterRead = false)
        crossEndInNewSession(chapterRead = false)
        completions shouldBe 2

        // After the fix the flag is true on reopen -> no credit.
        crossEndInNewSession(chapterRead = true)
        crossEndInNewSession(chapterRead = true)
        completions shouldBe 2
    }
}
