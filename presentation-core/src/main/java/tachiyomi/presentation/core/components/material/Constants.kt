package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp

const val DISABLED_ALPHA = .38f
const val SECONDARY_ALPHA = .78f

class Padding {

    val extraLarge = 32.dp

    val large = 24.dp

    val medium = 16.dp

    val small = 8.dp

    val extraSmall = 4.dp
}

/**
 * Shared [Padding] instance.
 *
 * `MaterialTheme.padding` is a plain (non-`@Composable`) extension property, so it is re-read on
 * **every** recomposition of every composable that references it — there are ~350 such references
 * across the app, and the scrollable screens (`Dashboard*`, `ContinueReadingSection`,
 * `LibraryStatusSection`, `RemoteBrowseScreens`, …) re-read several of them per item per frame
 * while the user drags. The old getter did `get() = Padding()` and therefore allocated a fresh
 * object on each read, i.e. dozens of short-lived allocations per scrolled frame feeding the
 * young-generation GC — a classic source of the "scroll feels slightly sticky / micro-hitch"
 * symptom on low-end devices, and pure churn even on fast ones.
 *
 * [Padding] is immutable (five `val`s of `Dp`, a value class over `Float`), so a single shared
 * instance is behaviourally identical to allocating a new one.
 *
 * **Declaration order matters**: this is a file-level property and Kotlin initializes file-level
 * properties in source order. Anything else in this file that reads `MaterialTheme.padding`
 * (e.g. [topSmallPaddingValues]) must be declared *after* it, otherwise it observes the still-null
 * backing field and throws `ExceptionInInitializerError` on first access.
 */
private val SharedPadding = Padding()

val MaterialTheme.padding: Padding
    get() = SharedPadding

val topSmallPaddingValues = PaddingValues(top = MaterialTheme.padding.small)
