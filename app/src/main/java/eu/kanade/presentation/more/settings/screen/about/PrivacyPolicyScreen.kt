package eu.kanade.presentation.more.settings.screen.about

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/** F07: bundled, always-accessible privacy policy (no external URL or network required). */
object PrivacyPolicyScreen : Screen() {

    @Composable
    override fun Content() {
        val handleBack = LocalBackPress.current
        val navigator = LocalNavigator.currentOrThrow
        val navigateUpAction: (() -> Unit)? = when (handleBack) {
            null -> ({ navigator.pop() })
            else -> ({ handleBack() })
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.privacy_policy),
                    navigateUp = navigateUpAction,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            ScrollbarLazyColumn(
                contentPadding = PaddingValues(
                    top = contentPadding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + MaterialTheme.padding.large,
                ),
            ) {
                item {
                    Text(
                        text = stringResource(MR.strings.privacy_policy_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                    )
                }
            }
        }
    }
}
