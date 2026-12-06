package io.furryr.file.addon.api

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
/** The exact leading image a renderer supplies for one page. */
sealed interface PageIcon {
    data class Vector(val image: ImageVector) : PageIcon
    data class Bitmap(val image: ImageBitmap) : PageIcon
}
