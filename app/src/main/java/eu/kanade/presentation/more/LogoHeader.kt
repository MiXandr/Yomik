package eu.kanade.presentation.more

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R

/** Intrinsic aspect ratio of the Yomik mark artwork (615 x 484). */
private const val GLYPH_ASPECT = 615f / 484f

/**
 * Yomik brand header used at the top of the "More" and "About" pages.
 *
 * The mark is a **transparent glyph** (white artwork with the black field removed), tinted
 * with `onSurface`, so it reads correctly in light, dark and AMOLED themes and never paints a
 * black tile over a light background.
 *
 * Sizing note: the artwork is 615x484 (aspect ~1.27), i.e. a wide mark. It is therefore sized
 * by **height** and given the artwork's own aspect ratio. Forcing it into a square
 * `size(64.dp)` box stretched it horizontally, and constraining only the height let it expand
 * to the full width.
 */
@Composable
fun LogoHeader(
    iconPadding: PaddingValues = PaddingValues(),
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_yomik_glyph),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(iconPadding)
                .height(56.dp)
                .aspectRatio(GLYPH_ASPECT),
        )

        HorizontalDivider()
    }
}
