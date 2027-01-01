package eu.kanade.presentation.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active

/**
 * Single source for the filter action rendered in the top-right of both shelves. Keeping the
 * icon, content description and active/inactive tint here prevents the novel and comic
 * toolbars from drifting apart when the theme changes.
 */
@Composable
fun filterAppBarAction(
    hasActiveFilters: Boolean,
    onClick: () -> Unit,
): AppBar.Action {
    return AppBar.Action(
        title = stringResource(MR.strings.action_filter),
        icon = Icons.Outlined.FilterList,
        iconTint = if (hasActiveFilters) {
            MaterialTheme.colorScheme.active
        } else {
            LocalContentColor.current
        },
        onClick = onClick,
    )
}
