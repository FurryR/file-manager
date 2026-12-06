package io.furryr.file.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/**
 * Only the icons these screens use, inlined so the addon does not depend on
 * the host icon package or grow `material-icons-extended`.
 */
internal object Icons {
    val Default: Filled get() = Filled

    object Filled {
        val Add: ImageVector by lazy {
            icon("Add", autoMirror = false) {
                path {
                    moveTo(19f, 13f)
                    horizontalLineToRelative(-6f)
                    verticalLineToRelative(6f)
                    horizontalLineToRelative(-2f)
                    verticalLineToRelative(-6f)
                    horizontalLineTo(5f)
                    verticalLineToRelative(-2f)
                    horizontalLineToRelative(6f)
                    verticalLineTo(5f)
                    horizontalLineToRelative(2f)
                    verticalLineToRelative(6f)
                    horizontalLineToRelative(6f)
                    verticalLineToRelative(2f)
                    close()
                }
            }
        }

        val ExpandLess: ImageVector by lazy {
            icon("ExpandLess", autoMirror = false) {
                path {
                    moveTo(12f, 8f)
                    lineToRelative(-6f, 6f)
                    lineToRelative(1.41f, 1.41f)
                    lineTo(12f, 10.83f)
                    lineToRelative(4.59f, 4.58f)
                    lineTo(18f, 14f)
                    close()
                }
            }
        }

        val ExpandMore: ImageVector by lazy {
            icon("ExpandMore", autoMirror = false) {
                path {
                    moveTo(16.59f, 8.59f)
                    lineTo(12f, 13.17f)
                    lineTo(7.41f, 8.59f)
                    lineTo(6f, 10f)
                    lineToRelative(6f, 6f)
                    lineToRelative(6f, -6f)
                    close()
                }
            }
        }
    }

    object AutoMirrored {
        object Filled {
            val ArrowBack: ImageVector by lazy {
                icon("ArrowBack", autoMirror = true) {
                    path {
                        moveTo(20f, 11f)
                        horizontalLineTo(7.83f)
                        lineToRelative(5.59f, -5.59f)
                        lineTo(12f, 4f)
                        lineToRelative(-8f, 8f)
                        lineToRelative(8f, 8f)
                        lineToRelative(1.41f, -1.41f)
                        lineTo(7.83f, 13f)
                        horizontalLineTo(20f)
                        verticalLineToRelative(-2f)
                        close()
                    }
                }
            }
        }
    }
}

private fun icon(
    name: String,
    autoMirror: Boolean,
    block: ImageVector.Builder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
    autoMirror = autoMirror,
).apply(block).build()

private fun ImageVector.Builder.path(block: PathBuilder.() -> Unit) {
    addPath(
        pathData = PathBuilder().apply(block).nodes,
        fill = SolidColor(Color.Black),
    )
}
