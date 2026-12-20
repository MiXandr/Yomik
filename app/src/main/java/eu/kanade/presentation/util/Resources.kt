package eu.kanade.presentation.util

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap

/**
 * Create a BitmapPainter from a drawable resource.
 * Use this only if [androidx.compose.ui.res.painterResource] doesn't work.
 *
 * The rasterized painter is shared between all call sites. `remember` alone is per-composition:
 * every `MangaCover` that entered the viewport rasterized its own copy of the error drawable
 * (~0.5 MB + a full bitmap decode per card), which showed up as a burst of slow UI frames while
 * the dashboard's "continue reading" row was being composed. The bitmap is immutable, so sharing
 * one painter is safe.
 *
 * @param id the resource identifier
 *
 * @return the bitmap associated with the resource
 */
@Composable
fun rememberResourceBitmapPainter(@DrawableRes id: Int): BitmapPainter {
    val context = LocalContext.current
    return remember(id) {
        synchronized(resourceBitmapPainterCache) {
            resourceBitmapPainterCache.getOrPut(id) {
                val drawable = ContextCompat.getDrawable(context, id)
                    ?: throw Resources.NotFoundException()
                BitmapPainter(drawable.toBitmap().asImageBitmap())
            }
        }
    }
}

private val resourceBitmapPainterCache = HashMap<Int, BitmapPainter>()
