package eu.kanade.presentation.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * States the boundary of the hidden shelf once, where the hidden content is shown.
 *
 * This is intentionally plain text rather than a dialog: hiding is a visibility filter, not an
 * access-control or encryption feature, and the user should be able to read that while browsing.
 */
@Composable
fun HiddenShelfNotice(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(MR.strings.hidden_space_notice),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
