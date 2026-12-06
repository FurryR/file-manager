package io.furryr.addon.apk.api

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/** The two APK icons, inlined so the shared dialog needs no extra artifact. */
object ApkIcons {
    val Description: ImageVector by lazy {
                icon("Description", autoMirror = false) {
                    path {
                        moveTo(14f, 2f)
                        lineTo(6f, 2f)
                        curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
                        lineTo(4f, 20f)
                        curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f)
                        lineTo(18f, 22f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        lineTo(20f, 8f)
                        lineToRelative(-6f, -6f)
                        close()
                        moveTo(16f, 18f)
                        lineTo(8f, 18f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(8f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(16f, 14f)
                        lineTo(8f, 14f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(8f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(13f, 9f)
                        lineTo(13f, 3.5f)
                        lineTo(18.5f, 9f)
                        lineTo(13f, 9f)
                        close()
                    }
                }
            }
    val Android: ImageVector by lazy {
                icon("Android", autoMirror = false) {
                    path {
                        moveTo(17.6f, 9.48f)
                        lineToRelative(1.84f, -3.18f)
                        curveToRelative(0.16f, -0.31f, 0.04f, -0.69f, -0.26f, -0.85f)
                        curveToRelative(-0.29f, -0.15f, -0.65f, -0.06f, -0.83f, 0.22f)
                        lineToRelative(-1.88f, 3.24f)
                        curveToRelative(-2.86f, -1.21f, -6.08f, -1.21f, -8.94f, 0f)
                        lineTo(5.65f, 5.67f)
                        curveToRelative(-0.19f, -0.29f, -0.58f, -0.38f, -0.87f, -0.2f)
                        curveTo(4.5f, 5.65f, 4.41f, 6.01f, 4.56f, 6.3f)
                        lineTo(6.4f, 9.48f)
                        curveTo(3.3f, 11.25f, 1.28f, 14.44f, 1f, 18f)
                        horizontalLineToRelative(22f)
                        curveTo(22.72f, 14.44f, 20.7f, 11.25f, 17.6f, 9.48f)
                        close()
                        moveTo(7f, 15.25f)
                        curveToRelative(-0.69f, 0f, -1.25f, -0.56f, -1.25f, -1.25f)
                        curveToRelative(0f, -0.69f, 0.56f, -1.25f, 1.25f, -1.25f)
                        reflectiveCurveTo(8.25f, 13.31f, 8.25f, 14f)
                        curveTo(8.25f, 14.69f, 7.69f, 15.25f, 7f, 15.25f)
                        close()
                        moveTo(17f, 15.25f)
                        curveToRelative(-0.69f, 0f, -1.25f, -0.56f, -1.25f, -1.25f)
                        curveToRelative(0f, -0.69f, 0.56f, -1.25f, 1.25f, -1.25f)
                        reflectiveCurveToRelative(1.25f, 0.56f, 1.25f, 1.25f)
                        curveTo(18.25f, 14.69f, 17.69f, 15.25f, 17f, 15.25f)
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
    val Search: ImageVector by lazy {
        icon("Search", autoMirror = false) {
            path {
                moveTo(15.5f, 14f)
                horizontalLineToRelative(-0.79f)
                lineToRelative(-0.28f, -0.27f)
                curveTo(15.41f, 12.59f, 16f, 11.11f, 16f, 9.5f)
                curveTo(16f, 5.91f, 13.09f, 3f, 9.5f, 3f)
                reflectiveCurveTo(3f, 5.91f, 3f, 9.5f)
                reflectiveCurveTo(5.91f, 16f, 9.5f, 16f)
                curveToRelative(1.61f, 0f, 3.09f, -0.59f, 4.23f, -1.57f)
                lineToRelative(0.27f, 0.28f)
                verticalLineToRelative(0.79f)
                lineToRelative(5f, 4.99f)
                lineTo(20.49f, 19f)
                lineToRelative(-4.99f, -5f)
                close()
                moveTo(9.5f, 14f)
                curveTo(7.01f, 14f, 5f, 11.99f, 5f, 9.5f)
                reflectiveCurveTo(7.01f, 5f, 9.5f, 5f)
                reflectiveCurveTo(14f, 7.01f, 14f, 9.5f)
                reflectiveCurveTo(11.99f, 14f, 9.5f, 14f)
                close()
            }
        }
    }
    val Sort: ImageVector by lazy {
        icon("Sort", autoMirror = false) {
            path {
                moveTo(3f, 18f)
                horizontalLineToRelative(6f)
                verticalLineToRelative(-2f)
                horizontalLineTo(3f)
                verticalLineToRelative(2f)
                close()
                moveTo(3f, 6f)
                verticalLineToRelative(2f)
                horizontalLineToRelative(18f)
                verticalLineTo(6f)
                horizontalLineTo(3f)
                close()
                moveTo(3f, 13f)
                horizontalLineToRelative(12f)
                verticalLineToRelative(-2f)
                horizontalLineTo(3f)
                verticalLineToRelative(2f)
                close()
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
