package tachiyomi.presentation.core.components.material

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Locks the dashboard pull-to-refresh consumption contract that fixes the "top is locked after
 * overscrolling" symptom: a reverse drag must never be spent on retracting the indicator.
 */
class ResponsivePullRefreshTest {

    private val thresholdPx = 210f

    private fun fixture(
        enabled: Boolean = true,
        refreshing: Boolean = false,
    ): Triple<ResponsivePullToRefreshState, ResponsivePullToRefreshConnection, () -> Int> {
        var refreshes = 0
        val state = ResponsivePullToRefreshState()
        val connection = ResponsivePullToRefreshConnection(
            state = state,
            enabledState = mutableStateOf(enabled),
            refreshingState = mutableStateOf(refreshing),
            onRefresh = { refreshes++ },
            thresholdPx = thresholdPx,
        )
        return Triple(state, connection, { refreshes })
    }

    @Test
    fun `leftover downward drag at the top pulls the indicator and is consumed`() {
        val (state, connection, _) = fixture()

        val consumed = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, 100f),
            source = NestedScrollSource.UserInput,
        )

        consumed shouldBe Offset(0f, 100f)
        state.distanceFraction shouldBe pullRefreshFraction(100f, thresholdPx)
    }

    @Test
    fun `reverse drag is never consumed and retracts the indicator immediately`() {
        val (state, connection, _) = fixture()
        connection.onPostScroll(Offset.Zero, Offset(0f, 800f), NestedScrollSource.UserInput)
        val pulledFraction = state.distanceFraction
        (pulledFraction > 0f) shouldBe true

        val firstReverse = connection.onPreScroll(Offset(0f, -100f), NestedScrollSource.UserInput)

        firstReverse shouldBe Offset.Zero
        state.distanceFraction shouldBe pullRefreshFraction(700f, thresholdPx)

        val restOfReverse = connection.onPreScroll(Offset(0f, -700f), NestedScrollSource.UserInput)
        restOfReverse shouldBe Offset.Zero
        state.distanceFraction shouldBe 0f
        // The stock Material 3 node consumes the first 100px (and keeps consuming up to the full
        // pulled distance); that consumption is exactly the dead zone measured at the dashboard top.
    }

    @Test
    fun `reverse drag consumes the pull distance even when the indicator fraction is clamped`() {
        val (state, connection, _) = fixture()
        connection.onPostScroll(Offset.Zero, Offset(0f, 5000f), NestedScrollSource.UserInput)
        state.distanceFraction shouldBe 2f

        connection.onPreScroll(Offset(0f, -4500f), NestedScrollSource.UserInput) shouldBe Offset.Zero
        state.distanceFraction shouldBe pullRefreshFraction(500f, thresholdPx)
    }

    @Test
    fun `reverse drag below the threshold is also consumed by nobody`() {
        val (state, connection, _) = fixture()
        connection.onPostScroll(Offset.Zero, Offset(0f, 50f), NestedScrollSource.UserInput)

        connection.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput) shouldBe Offset.Zero
        state.distanceFraction shouldBe 0f
    }

    @Test
    fun `drag is ignored while refreshing or disabled`() {
        val (refreshingState, refreshingConnection, _) = fixture(refreshing = true)
        refreshingConnection.onPostScroll(
            Offset.Zero,
            Offset(0f, 100f),
            NestedScrollSource.UserInput,
        ) shouldBe Offset.Zero
        refreshingState.distanceFraction shouldBe 0f

        val (disabledState, disabledConnection, _) = fixture(enabled = false)
        disabledConnection.onPostScroll(
            Offset.Zero,
            Offset(0f, 100f),
            NestedScrollSource.UserInput,
        ) shouldBe Offset.Zero
        disabledState.distanceFraction shouldBe 0f
    }

    @Test
    fun `non user input never pulls or consumes`() {
        val (state, connection, _) = fixture()

        connection.onPostScroll(
            Offset.Zero,
            Offset(0f, 100f),
            NestedScrollSource.SideEffect,
        ) shouldBe Offset.Zero
        state.distanceFraction shouldBe 0f
        connection.onPreScroll(Offset(0f, -100f), NestedScrollSource.SideEffect) shouldBe Offset.Zero
    }

    @Test
    fun `pull fraction follows the Material 3 drag scale and resistance curve`() {
        pullRefreshFraction(0f, 100f) shouldBe 0f
        pullRefreshFraction(100f, 100f) shouldBe 0.5f
        pullRefreshFraction(200f, 100f) shouldBe 1f
        pullRefreshFraction(400f, 100f) shouldBe 1.75f
        pullRefreshFraction(600f, 100f) shouldBe 2f
        pullRefreshFraction(100000f, 100f) shouldBe 2f
    }

    @Test
    fun `no pull distance leaves the fling untouched`() {
        val (_, connection, _) = fixture()
        val available = Velocity(0f, 1234f)

        kotlinx.coroutines.runBlocking {
            connection.onPreFling(available) shouldBe Velocity.Zero
        }
    }
}
