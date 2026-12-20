package eu.kanade.presentation.dashboard

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-level guard for the two scroll hot-path decisions that fixed the dashboard's top lock:
 *  - it must keep the reverse-first overscroll wrapper (platform stretch may not eat reverse drags)
 *  - it must keep [tachiyomi.presentation.core.components.material.ResponsivePullRefresh], whose
 *    nested-scroll connection never consumes a reverse delta while retracting the indicator.
 *
 * The stock Material 3 `PullRefresh` consumes the first `distancePulled` pixels of a reverse drag
 * (measured: 800 px dead zone at the top of this dashboard on the emulator). Do not reintroduce it.
 */
class DashboardScrollPerformanceTest {
    private val screenSource by lazy {
        repoFile("app/src/main/java/eu/kanade/presentation/dashboard/DashboardScreenContent.kt")
            .readText()
    }

    @Test
    fun `dashboard uses the responsive pull refresh instead of the stock one`() {
        assertTrue(screenSource.contains("ResponsivePullRefresh("))
        assertTrue(
            screenSource.contains("import tachiyomi.presentation.core.components.material.ResponsivePullRefresh"),
        )
        assertFalse(screenSource.contains("import tachiyomi.presentation.core.components.material.PullRefresh"))
    }

    @Test
    fun `dashboard scroll keeps the reverse-first overscroll wrapper`() {
        assertTrue(screenSource.contains("rememberReverseFirstOverscrollEffect()"))
        assertTrue(screenSource.contains("overscrollEffect = overscrollEffect"))
    }

    private fun repoFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("File not found: $relative (cwd=${File(".").absolutePath})")
    }
}
