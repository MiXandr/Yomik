package tachiyomi.presentation.core.components.material

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Short enough to feel responsive, long enough for the pull spinner to be perceived. */
const val DefaultMinimumRefreshMillis: Long = 900L

@Immutable
data class RefreshIndicatorHandle(
    val refreshing: Boolean,
    val onRefresh: () -> Unit,
)

/**
 * Keeps the refresh indicator visible for at least [minDisplayMillis] after a user pull.
 *
 * Covers the failure modes that are independent of data latency:
 *  - a scan/repository returning before the next frame must not make the spinner flash and vanish;
 *  - a refresh with no new data is still a real refresh and gets the same complete animation;
 *  - a fast failure still releases the visual state after the minimum instead of sticking.
 *
 * The caller's own loading state remains authoritative for longer operations: this handle ORs its
 * short hold with [externalRefreshing], so the indicator hides only after both have finished.
 */
@Composable
fun rememberRefreshIndicator(
    externalRefreshing: Boolean,
    onRefresh: () -> Unit,
    minDisplayMillis: Long = DefaultMinimumRefreshMillis,
): RefreshIndicatorHandle {
    require(minDisplayMillis >= 0L) { "minDisplayMillis must be >= 0" }
    val scope = rememberCoroutineScope()
    val currentOnRefresh = rememberUpdatedState(onRefresh)
    var holding by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }

    val trigger: () -> Unit = remember(scope, minDisplayMillis) {
        {
            holding = true
            generation += 1
            val myGeneration = generation
            // Invoke immediately: zero-latency data sources can otherwise finish before
            // recomposition observes the true state, skipping the spinner entirely.
            currentOnRefresh.value()
            scope.launch {
                delay(minDisplayMillis)
                if (generation == myGeneration) holding = false
            }
        }
    }

    return RefreshIndicatorHandle(
        refreshing = externalRefreshing || holding,
        onRefresh = trigger,
    )
}
