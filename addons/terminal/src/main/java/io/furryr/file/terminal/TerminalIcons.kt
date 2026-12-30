package io.furryr.file.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/** The terminal chrome icons, inlined so the addon needs no extra artifact. */
object TerminalIcons {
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
    val Close: ImageVector by lazy {
                icon("Close", autoMirror = false) {
                    path {
                        moveTo(19f, 6.41f)
                        lineTo(17.59f, 5f)
                        lineTo(12f, 10.59f)
                        lineTo(6.41f, 5f)
                        lineTo(5f, 6.41f)
                        lineTo(10.59f, 12f)
                        lineTo(5f, 17.59f)
                        lineTo(6.41f, 19f)
                        lineTo(12f, 13.41f)
                        lineTo(17.59f, 19f)
                        lineTo(19f, 17.59f)
                        lineTo(13.41f, 12f)
                        close()
                    }
                }
            }
    val Menu: ImageVector by lazy {
                icon("Menu", autoMirror = false) {
                    path {
                        moveTo(3f, 18f)
                        horizontalLineToRelative(18f)
                        verticalLineToRelative(-2f)
                        lineTo(3f, 16f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(3f, 13f)
                        horizontalLineToRelative(18f)
                        verticalLineToRelative(-2f)
                        lineTo(3f, 11f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(3f, 6f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(18f)
                        lineTo(21f, 6f)
                        lineTo(3f, 6f)
                        close()
                    }
                }
            }
    val Terminal: ImageVector by lazy {
                icon("Terminal", autoMirror = false) {
                    path {
                        moveTo(20f, 4f)
                        horizontalLineTo(4f)
                        curveTo(2.89f, 4f, 2f, 4.9f, 2f, 6f)
                        verticalLineToRelative(12f)
                        curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f)
                        horizontalLineToRelative(16f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(6f)
                        curveTo(22f, 4.9f, 21.11f, 4f, 20f, 4f)
                        close()
                        moveTo(20f, 18f)
                        horizontalLineTo(4f)
                        verticalLineTo(8f)
                        horizontalLineToRelative(16f)
                        verticalLineTo(18f)
                        close()
                        moveTo(18f, 17f)
                        horizontalLineToRelative(-6f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(6f)
                        verticalLineTo(17f)
                        close()
                        moveTo(7.5f, 17f)
                        lineToRelative(-1.41f, -1.41f)
                        lineTo(8.67f, 13f)
                        lineToRelative(-2.59f, -2.59f)
                        lineTo(7.5f, 9f)
                        lineToRelative(4f, 4f)
                        lineTo(7.5f, 17f)
                        close()
                    }
                }
            }
    val KeyboardReturn: ImageVector by lazy {
                    icon("KeyboardReturn", autoMirror = true) {
                        path {
                            moveTo(19f, 7f)
                            verticalLineToRelative(4f)
                            horizontalLineTo(5.83f)
                            lineToRelative(3.58f, -3.59f)
                            lineTo(8f, 6f)
                            lineToRelative(-6f, 6f)
                            lineToRelative(6f, 6f)
                            lineToRelative(1.41f, -1.41f)
                            lineTo(5.83f, 13f)
                            horizontalLineTo(21f)
                            verticalLineTo(7f)
                            close()
                        }
                    }
                }
}

private fun icon(name: String, autoMirror: Boolean, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror
    ).apply(block).build()

private fun ImageVector.Builder.path(block: PathBuilder.() -> Unit) {
    addPath(
        pathData = PathBuilder().apply(block).nodes,
        fill = SolidColor(Color.Black)
    )
}
