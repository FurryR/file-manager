package io.furryr.file.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/** Browser chrome icons, inlined so the addon needs no extra artifact. */
object BrowserIcons {
    val Language: ImageVector by lazy {
                icon("Language", autoMirror = false) {
                    path {
                        moveTo(11.99f, 2f)
                        curveTo(6.47f, 2f, 2f, 6.48f, 2f, 12f)
                        reflectiveCurveToRelative(4.47f, 10f, 9.99f, 10f)
                        curveTo(17.52f, 22f, 22f, 17.52f, 22f, 12f)
                        reflectiveCurveTo(17.52f, 2f, 11.99f, 2f)
                        close()
                        moveTo(18.92f, 8f)
                        horizontalLineToRelative(-2.95f)
                        curveToRelative(-0.32f, -1.25f, -0.78f, -2.45f, -1.38f, -3.56f)
                        curveToRelative(1.84f, 0.63f, 3.37f, 1.91f, 4.33f, 3.56f)
                        close()
                        moveTo(12f, 4.04f)
                        curveToRelative(0.83f, 1.2f, 1.48f, 2.53f, 1.91f, 3.96f)
                        horizontalLineToRelative(-3.82f)
                        curveToRelative(0.43f, -1.43f, 1.08f, -2.76f, 1.91f, -3.96f)
                        close()
                        moveTo(4.26f, 14f)
                        curveTo(4.1f, 13.36f, 4f, 12.69f, 4f, 12f)
                        reflectiveCurveToRelative(0.1f, -1.36f, 0.26f, -2f)
                        horizontalLineToRelative(3.38f)
                        curveToRelative(-0.08f, 0.66f, -0.14f, 1.32f, -0.14f, 2f)
                        curveToRelative(0f, 0.68f, 0.06f, 1.34f, 0.14f, 2f)
                        lineTo(4.26f, 14f)
                        close()
                        moveTo(5.08f, 16f)
                        horizontalLineToRelative(2.95f)
                        curveToRelative(0.32f, 1.25f, 0.78f, 2.45f, 1.38f, 3.56f)
                        curveToRelative(-1.84f, -0.63f, -3.37f, -1.9f, -4.33f, -3.56f)
                        close()
                        moveTo(8.03f, 8f)
                        lineTo(5.08f, 8f)
                        curveToRelative(0.96f, -1.66f, 2.49f, -2.93f, 4.33f, -3.56f)
                        curveTo(8.81f, 5.55f, 8.35f, 6.75f, 8.03f, 8f)
                        close()
                        moveTo(12f, 19.96f)
                        curveToRelative(-0.83f, -1.2f, -1.48f, -2.53f, -1.91f, -3.96f)
                        horizontalLineToRelative(3.82f)
                        curveToRelative(-0.43f, 1.43f, -1.08f, 2.76f, -1.91f, 3.96f)
                        close()
                        moveTo(14.34f, 14f)
                        lineTo(9.66f, 14f)
                        curveToRelative(-0.09f, -0.66f, -0.16f, -1.32f, -0.16f, -2f)
                        curveToRelative(0f, -0.68f, 0.07f, -1.35f, 0.16f, -2f)
                        horizontalLineToRelative(4.68f)
                        curveToRelative(0.09f, 0.65f, 0.16f, 1.32f, 0.16f, 2f)
                        curveToRelative(0f, 0.68f, -0.07f, 1.34f, -0.16f, 2f)
                        close()
                        moveTo(14.59f, 19.56f)
                        curveToRelative(0.6f, -1.11f, 1.06f, -2.31f, 1.38f, -3.56f)
                        horizontalLineToRelative(2.95f)
                        curveToRelative(-0.96f, 1.65f, -2.49f, 2.93f, -4.33f, 3.56f)
                        close()
                        moveTo(16.36f, 14f)
                        curveToRelative(0.08f, -0.66f, 0.14f, -1.32f, 0.14f, -2f)
                        curveToRelative(0f, -0.68f, -0.06f, -1.34f, -0.14f, -2f)
                        horizontalLineToRelative(3.38f)
                        curveToRelative(0.16f, 0.64f, 0.26f, 1.31f, 0.26f, 2f)
                        reflectiveCurveToRelative(-0.1f, 1.36f, -0.26f, 2f)
                        horizontalLineToRelative(-3.38f)
                        close()
                    }
                }
            }
    val Refresh: ImageVector by lazy {
                icon("Refresh", autoMirror = false) {
                    path {
                        moveTo(17.65f, 6.35f)
                        curveTo(16.2f, 4.9f, 14.21f, 4f, 12f, 4f)
                        curveToRelative(-4.42f, 0f, -7.99f, 3.58f, -7.99f, 8f)
                        reflectiveCurveToRelative(3.57f, 8f, 7.99f, 8f)
                        curveToRelative(3.73f, 0f, 6.84f, -2.55f, 7.73f, -6f)
                        horizontalLineToRelative(-2.08f)
                        curveToRelative(-0.82f, 2.33f, -3.04f, 4f, -5.65f, 4f)
                        curveToRelative(-3.31f, 0f, -6f, -2.69f, -6f, -6f)
                        reflectiveCurveToRelative(2.69f, -6f, 6f, -6f)
                        curveToRelative(1.66f, 0f, 3.14f, 0.69f, 4.22f, 1.78f)
                        lineTo(13f, 11f)
                        horizontalLineToRelative(7f)
                        verticalLineTo(4f)
                        lineToRelative(-2.35f, 2.35f)
                        close()
                    }
                }
            }
    val ContentCopy: ImageVector by lazy {
                icon("ContentCopy", autoMirror = false) {
                    path {
                        moveTo(16f, 1f)
                        lineTo(4f, 1f)
                        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                        verticalLineToRelative(14f)
                        horizontalLineToRelative(2f)
                        lineTo(4f, 3f)
                        horizontalLineToRelative(12f)
                        lineTo(16f, 1f)
                        close()
                        moveTo(19f, 5f)
                        lineTo(8f, 5f)
                        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                        verticalLineToRelative(14f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(11f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        lineTo(21f, 7f)
                        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
                        close()
                        moveTo(19f, 21f)
                        lineTo(8f, 21f)
                        lineTo(8f, 7f)
                        horizontalLineToRelative(11f)
                        verticalLineToRelative(14f)
                        close()
                    }
                }
            }
    val TextFields: ImageVector by lazy {
                icon("TextFields", autoMirror = false) {
                    path {
                        moveTo(2.5f, 4f)
                        verticalLineToRelative(3f)
                        horizontalLineToRelative(5f)
                        verticalLineToRelative(12f)
                        horizontalLineToRelative(3f)
                        verticalLineTo(7f)
                        horizontalLineToRelative(5f)
                        verticalLineTo(4f)
                        horizontalLineTo(2.5f)
                        close()
                        moveTo(21.5f, 9f)
                        horizontalLineToRelative(-9f)
                        verticalLineToRelative(3f)
                        horizontalLineToRelative(3f)
                        verticalLineToRelative(7f)
                        horizontalLineToRelative(3f)
                        verticalLineToRelative(-7f)
                        horizontalLineToRelative(3f)
                        verticalLineTo(9f)
                        close()
                    }
                }
            }
    val Link: ImageVector by lazy {
                icon("Link", autoMirror = false) {
                    path {
                        moveTo(3.9f, 12f)
                        curveToRelative(0f, -1.71f, 1.39f, -3.1f, 3.1f, -3.1f)
                        horizontalLineToRelative(4f)
                        lineTo(11f, 7f)
                        lineTo(7f, 7f)
                        curveToRelative(-2.76f, 0f, -5f, 2.24f, -5f, 5f)
                        reflectiveCurveToRelative(2.24f, 5f, 5f, 5f)
                        horizontalLineToRelative(4f)
                        verticalLineToRelative(-1.9f)
                        lineTo(7f, 15.1f)
                        curveToRelative(-1.71f, 0f, -3.1f, -1.39f, -3.1f, -3.1f)
                        close()
                        moveTo(8f, 13f)
                        horizontalLineToRelative(8f)
                        verticalLineToRelative(-2f)
                        lineTo(8f, 11f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(17f, 7f)
                        horizontalLineToRelative(-4f)
                        verticalLineToRelative(1.9f)
                        horizontalLineToRelative(4f)
                        curveToRelative(1.71f, 0f, 3.1f, 1.39f, 3.1f, 3.1f)
                        reflectiveCurveToRelative(-1.39f, 3.1f, -3.1f, 3.1f)
                        horizontalLineToRelative(-4f)
                        lineTo(13f, 17f)
                        horizontalLineToRelative(4f)
                        curveToRelative(2.76f, 0f, 5f, -2.24f, 5f, -5f)
                        reflectiveCurveToRelative(-2.24f, -5f, -5f, -5f)
                        close()
                    }
                }
            }
    val Share: ImageVector by lazy {
                icon("Share", autoMirror = false) {
                    path {
                        moveTo(18f, 16.08f)
                        curveToRelative(-0.76f, 0f, -1.44f, 0.3f, -1.96f, 0.77f)
                        lineTo(8.91f, 12.7f)
                        curveToRelative(0.05f, -0.23f, 0.09f, -0.46f, 0.09f, -0.7f)
                        reflectiveCurveToRelative(-0.04f, -0.47f, -0.09f, -0.7f)
                        lineToRelative(7.05f, -4.11f)
                        curveToRelative(0.54f, 0.5f, 1.25f, 0.81f, 2.04f, 0.81f)
                        curveToRelative(1.66f, 0f, 3f, -1.34f, 3f, -3f)
                        reflectiveCurveToRelative(-1.34f, -3f, -3f, -3f)
                        reflectiveCurveToRelative(-3f, 1.34f, -3f, 3f)
                        curveToRelative(0f, 0.24f, 0.04f, 0.47f, 0.09f, 0.7f)
                        lineTo(8.04f, 9.81f)
                        curveTo(7.5f, 9.31f, 6.79f, 9f, 6f, 9f)
                        curveToRelative(-1.66f, 0f, -3f, 1.34f, -3f, 3f)
                        reflectiveCurveToRelative(1.34f, 3f, 3f, 3f)
                        curveToRelative(0.79f, 0f, 1.5f, -0.31f, 2.04f, -0.81f)
                        lineToRelative(7.12f, 4.16f)
                        curveToRelative(-0.05f, 0.21f, -0.08f, 0.43f, -0.08f, 0.65f)
                        curveToRelative(0f, 1.61f, 1.31f, 2.92f, 2.92f, 2.92f)
                        curveToRelative(1.61f, 0f, 2.92f, -1.31f, 2.92f, -2.92f)
                        reflectiveCurveToRelative(-1.31f, -2.92f, -2.92f, -2.92f)
                        close()
                    }
                }
            }
    val Send: ImageVector by lazy {
                    icon("Send", autoMirror = true) {
                        path {
                            moveTo(2.01f, 21f)
                            lineTo(23f, 12f)
                            lineTo(2.01f, 3f)
                            lineTo(2f, 10f)
                            lineToRelative(15f, 2f)
                            lineToRelative(-15f, 2f)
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
    addPath(pathData = PathBuilder().apply(block).nodes, fill = SolidColor(Color.Black))
}
