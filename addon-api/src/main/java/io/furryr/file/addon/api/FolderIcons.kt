package io.furryr.file.addon.api

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/** Folder dialog icons, inlined so the shared module needs no artifact. */
object FolderIcons {
    val OpenInNew: ImageVector by lazy {
                    icon("OpenInNew", autoMirror = true) {
                        path {
                            moveTo(19f, 19f)
                            horizontalLineTo(5f)
                            verticalLineTo(5f)
                            horizontalLineToRelative(7f)
                            verticalLineTo(3f)
                            horizontalLineTo(5f)
                            curveToRelative(-1.11f, 0f, -2f, 0.9f, -2f, 2f)
                            verticalLineToRelative(14f)
                            curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f)
                            horizontalLineToRelative(14f)
                            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                            verticalLineToRelative(-7f)
                            horizontalLineToRelative(-2f)
                            verticalLineToRelative(7f)
                            close()
                            moveTo(14f, 3f)
                            verticalLineToRelative(2f)
                            horizontalLineToRelative(3.59f)
                            lineToRelative(-9.83f, 9.83f)
                            lineToRelative(1.41f, 1.41f)
                            lineTo(19f, 6.41f)
                            verticalLineTo(10f)
                            horizontalLineToRelative(2f)
                            verticalLineTo(3f)
                            horizontalLineToRelative(-7f)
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
    val ContentCut: ImageVector by lazy {
                icon("ContentCut", autoMirror = false) {
                    path {
                        moveTo(9.64f, 7.64f)
                        curveToRelative(0.23f, -0.5f, 0.36f, -1.05f, 0.36f, -1.64f)
                        curveToRelative(0f, -2.21f, -1.79f, -4f, -4f, -4f)
                        reflectiveCurveTo(2f, 3.79f, 2f, 6f)
                        reflectiveCurveToRelative(1.79f, 4f, 4f, 4f)
                        curveToRelative(0.59f, 0f, 1.14f, -0.13f, 1.64f, -0.36f)
                        lineTo(10f, 12f)
                        lineToRelative(-2.36f, 2.36f)
                        curveTo(7.14f, 14.13f, 6.59f, 14f, 6f, 14f)
                        curveToRelative(-2.21f, 0f, -4f, 1.79f, -4f, 4f)
                        reflectiveCurveToRelative(1.79f, 4f, 4f, 4f)
                        reflectiveCurveToRelative(4f, -1.79f, 4f, -4f)
                        curveToRelative(0f, -0.59f, -0.13f, -1.14f, -0.36f, -1.64f)
                        lineTo(12f, 14f)
                        lineToRelative(7f, 7f)
                        horizontalLineToRelative(3f)
                        verticalLineToRelative(-1f)
                        lineTo(9.64f, 7.64f)
                        close()
                        moveTo(6f, 8f)
                        curveToRelative(-1.1f, 0f, -2f, -0.89f, -2f, -2f)
                        reflectiveCurveToRelative(0.9f, -2f, 2f, -2f)
                        reflectiveCurveToRelative(2f, 0.89f, 2f, 2f)
                        reflectiveCurveToRelative(-0.9f, 2f, -2f, 2f)
                        close()
                        moveTo(6f, 20f)
                        curveToRelative(-1.1f, 0f, -2f, -0.89f, -2f, -2f)
                        reflectiveCurveToRelative(0.9f, -2f, 2f, -2f)
                        reflectiveCurveToRelative(2f, 0.89f, 2f, 2f)
                        reflectiveCurveToRelative(-0.9f, 2f, -2f, 2f)
                        close()
                        moveTo(12f, 12.5f)
                        curveToRelative(-0.28f, 0f, -0.5f, -0.22f, -0.5f, -0.5f)
                        reflectiveCurveToRelative(0.22f, -0.5f, 0.5f, -0.5f)
                        reflectiveCurveToRelative(0.5f, 0.22f, 0.5f, 0.5f)
                        reflectiveCurveToRelative(-0.22f, 0.5f, -0.5f, 0.5f)
                        close()
                        moveTo(19f, 3f)
                        lineToRelative(-6f, 6f)
                        lineToRelative(2f, 2f)
                        lineToRelative(7f, -7f)
                        lineTo(22f, 3f)
                        close()
                    }
                }
            }
    val Delete: ImageVector by lazy {
                icon("Delete", autoMirror = false) {
                    path {
                        moveTo(6f, 19f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(8f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(7f)
                        horizontalLineTo(6f)
                        verticalLineToRelative(12f)
                        close()
                        moveTo(19f, 4f)
                        horizontalLineToRelative(-3.5f)
                        lineToRelative(-1f, -1f)
                        horizontalLineToRelative(-5f)
                        lineToRelative(-1f, 1f)
                        horizontalLineTo(5f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(14f)
                        verticalLineTo(4f)
                        close()
                    }
                }
            }
    val DriveFileRenameOutline: ImageVector by lazy {
                icon("DriveFileRenameOutline", autoMirror = false) {
                    path {
                        moveTo(18.41f, 5.8f)
                        lineTo(17.2f, 4.59f)
                        curveToRelative(-0.78f, -0.78f, -2.05f, -0.78f, -2.83f, 0f)
                        lineToRelative(-2.68f, 2.68f)
                        lineTo(3f, 15.96f)
                        verticalLineTo(20f)
                        horizontalLineToRelative(4.04f)
                        lineToRelative(8.74f, -8.74f)
                        lineToRelative(2.63f, -2.63f)
                        curveToRelative(0.79f, -0.78f, 0.79f, -2.05f, 0f, -2.83f)
                        close()
                        moveTo(6.21f, 18f)
                        horizontalLineTo(5f)
                        verticalLineToRelative(-1.21f)
                        lineToRelative(8.66f, -8.66f)
                        lineToRelative(1.21f, 1.21f)
                        lineTo(6.21f, 18f)
                        close()
                        moveTo(11f, 20f)
                        lineToRelative(4f, -4f)
                        horizontalLineToRelative(6f)
                        verticalLineToRelative(4f)
                        horizontalLineTo(11f)
                        close()
                    }
                }
            }
    val Info: ImageVector by lazy {
                icon("Info", autoMirror = false) {
                    path {
                        moveTo(12f, 2f)
                        curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f)
                        reflectiveCurveToRelative(4.48f, 10f, 10f, 10f)
                        reflectiveCurveToRelative(10f, -4.48f, 10f, -10f)
                        reflectiveCurveTo(17.52f, 2f, 12f, 2f)
                        close()
                        moveTo(13f, 17f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(-6f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(6f)
                        close()
                        moveTo(13f, 9f)
                        horizontalLineToRelative(-2f)
                        lineTo(11f, 7f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(2f)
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
    val Star: ImageVector by lazy {
                icon("Star", autoMirror = false) {
                    path {
                        moveTo(12f, 17.27f)
                        lineTo(18.18f, 21f)
                        lineToRelative(-1.64f, -7.03f)
                        lineTo(22f, 9.24f)
                        lineToRelative(-7.19f, -0.61f)
                        lineTo(12f, 2f)
                        lineTo(9.19f, 8.63f)
                        lineTo(2f, 9.24f)
                        lineToRelative(5.46f, 4.73f)
                        lineTo(5.82f, 21f)
                        close()
                    }
                }
            }
    val StarBorder: ImageVector by lazy {
                icon("StarBorder", autoMirror = false) {
                    path {
                        moveTo(22f, 9.24f)
                        lineToRelative(-7.19f, -0.62f)
                        lineTo(12f, 2f)
                        lineTo(9.19f, 8.63f)
                        lineTo(2f, 9.24f)
                        lineToRelative(5.46f, 4.73f)
                        lineTo(5.82f, 21f)
                        lineTo(12f, 17.27f)
                        lineTo(18.18f, 21f)
                        lineToRelative(-1.63f, -7.03f)
                        lineTo(22f, 9.24f)
                        close()
                        moveTo(12f, 15.4f)
                        lineToRelative(-3.76f, 2.27f)
                        lineToRelative(1f, -4.28f)
                        lineToRelative(-3.32f, -2.88f)
                        lineToRelative(4.38f, -0.38f)
                        lineTo(12f, 6.1f)
                        lineToRelative(1.71f, 4.04f)
                        lineToRelative(4.38f, 0.38f)
                        lineToRelative(-3.32f, 2.88f)
                        lineToRelative(1f, 4.28f)
                        lineTo(12f, 15.4f)
                        close()
                    }
                }
            }
    val Folder: ImageVector by lazy {
                icon("Folder", autoMirror = false) {
                    path {
                        moveTo(10f, 4f)
                        horizontalLineTo(4f)
                        curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
                        lineTo(2f, 18f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(16f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(8f)
                        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
                        horizontalLineToRelative(-8f)
                        lineToRelative(-2f, -2f)
                        close()
                    }
                }
            }
    val Image: ImageVector by lazy {
                icon("Image", autoMirror = false) {
                    path {
                        moveTo(21f, 19f)
                        verticalLineTo(5f)
                        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
                        horizontalLineTo(5f)
                        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                        verticalLineToRelative(14f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(14f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        close()
                        moveTo(8.5f, 13.5f)
                        lineToRelative(2.5f, 3.01f)
                        lineTo(14.5f, 12f)
                        lineToRelative(4.5f, 6f)
                        horizontalLineTo(5f)
                        lineToRelative(3.5f, -4.5f)
                        close()
                    }
                }
            }
    val VideoFile: ImageVector by lazy {
                icon("VideoFile", autoMirror = false) {
                    path {
                        moveTo(14f, 2f)
                        horizontalLineTo(6.01f)
                        curveToRelative(-1.1f, 0f, -2f, 0.89f, -2f, 2f)
                        lineTo(4f, 20f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(12f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(8f)
                        lineTo(14f, 2f)
                        close()
                        moveTo(13f, 9f)
                        verticalLineTo(3.5f)
                        lineTo(18.5f, 9f)
                        horizontalLineTo(13f)
                        close()
                        moveTo(14f, 14f)
                        lineToRelative(2f, -1.06f)
                        verticalLineToRelative(4.12f)
                        lineTo(14f, 16f)
                        verticalLineToRelative(1f)
                        curveToRelative(0f, 0.55f, -0.45f, 1f, -1f, 1f)
                        horizontalLineTo(9f)
                        curveToRelative(-0.55f, 0f, -1f, -0.45f, -1f, -1f)
                        verticalLineToRelative(-4f)
                        curveToRelative(0f, -0.55f, 0.45f, -1f, 1f, -1f)
                        horizontalLineToRelative(4f)
                        curveToRelative(0.55f, 0f, 1f, 0.45f, 1f, 1f)
                        verticalLineTo(14f)
                        close()
                    }
                }
            }
    val AudioFile: ImageVector by lazy {
                icon("AudioFile", autoMirror = false) {
                    path {
                        moveTo(14f, 2f)
                        horizontalLineTo(6f)
                        curveTo(4.9f, 2f, 4.01f, 2.9f, 4.01f, 4f)
                        lineTo(4f, 20f)
                        curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f)
                        horizontalLineTo(18f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(8f)
                        lineTo(14f, 2f)
                        close()
                        moveTo(16f, 13f)
                        horizontalLineToRelative(-3f)
                        verticalLineToRelative(3.75f)
                        curveToRelative(0f, 1.24f, -1.01f, 2.25f, -2.25f, 2.25f)
                        reflectiveCurveTo(8.5f, 17.99f, 8.5f, 16.75f)
                        curveToRelative(0f, -1.24f, 1.01f, -2.25f, 2.25f, -2.25f)
                        curveToRelative(0.46f, 0f, 0.89f, 0.14f, 1.25f, 0.38f)
                        verticalLineTo(11f)
                        horizontalLineToRelative(4f)
                        verticalLineTo(13f)
                        close()
                        moveTo(13f, 9f)
                        verticalLineTo(3.5f)
                        lineTo(18.5f, 9f)
                        horizontalLineTo(13f)
                        close()
                    }
                }
            }
    val PictureAsPdf: ImageVector by lazy {
                icon("PictureAsPdf", autoMirror = false) {
                    path {
                        moveTo(20f, 2f)
                        lineTo(8f, 2f)
                        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                        verticalLineToRelative(12f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(12f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        lineTo(22f, 4f)
                        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
                        close()
                        moveTo(11.5f, 9.5f)
                        curveToRelative(0f, 0.83f, -0.67f, 1.5f, -1.5f, 1.5f)
                        lineTo(9f, 11f)
                        verticalLineToRelative(2f)
                        lineTo(7.5f, 13f)
                        lineTo(7.5f, 7f)
                        lineTo(10f, 7f)
                        curveToRelative(0.83f, 0f, 1.5f, 0.67f, 1.5f, 1.5f)
                        verticalLineToRelative(1f)
                        close()
                        moveTo(16.5f, 11.5f)
                        curveToRelative(0f, 0.83f, -0.67f, 1.5f, -1.5f, 1.5f)
                        horizontalLineToRelative(-2.5f)
                        lineTo(12.5f, 7f)
                        lineTo(15f, 7f)
                        curveToRelative(0.83f, 0f, 1.5f, 0.67f, 1.5f, 1.5f)
                        verticalLineToRelative(3f)
                        close()
                        moveTo(20.5f, 8.5f)
                        lineTo(19f, 8.5f)
                        verticalLineToRelative(1f)
                        horizontalLineToRelative(1.5f)
                        lineTo(20.5f, 11f)
                        lineTo(19f, 11f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(-1.5f)
                        lineTo(17.5f, 7f)
                        horizontalLineToRelative(3f)
                        verticalLineToRelative(1.5f)
                        close()
                        moveTo(9f, 9.5f)
                        horizontalLineToRelative(1f)
                        verticalLineToRelative(-1f)
                        lineTo(9f, 8.5f)
                        verticalLineToRelative(1f)
                        close()
                        moveTo(4f, 6f)
                        lineTo(2f, 6f)
                        verticalLineToRelative(14f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(14f)
                        verticalLineToRelative(-2f)
                        lineTo(4f, 20f)
                        lineTo(4f, 6f)
                        close()
                        moveTo(14f, 11.5f)
                        horizontalLineToRelative(1f)
                        verticalLineToRelative(-3f)
                        horizontalLineToRelative(-1f)
                        verticalLineToRelative(3f)
                        close()
                    }
                }
            }
    val Archive: ImageVector by lazy {
                icon("Archive", autoMirror = false) {
                    path {
                        moveTo(20.54f, 5.23f)
                        lineToRelative(-1.39f, -1.68f)
                        curveTo(18.88f, 3.21f, 18.47f, 3f, 18f, 3f)
                        horizontalLineTo(6f)
                        curveToRelative(-0.47f, 0f, -0.88f, 0.21f, -1.16f, 0.55f)
                        lineTo(3.46f, 5.23f)
                        curveTo(3.17f, 5.57f, 3f, 6.02f, 3f, 6.5f)
                        verticalLineTo(19f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(14f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(6.5f)
                        curveToRelative(0f, -0.48f, -0.17f, -0.93f, -0.46f, -1.27f)
                        close()
                        moveTo(12f, 17.5f)
                        lineTo(6.5f, 12f)
                        horizontalLineTo(10f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(4f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(3.5f)
                        lineTo(12f, 17.5f)
                        close()
                        moveTo(5.12f, 5f)
                        lineToRelative(0.81f, -1f)
                        horizontalLineToRelative(12f)
                        lineToRelative(0.94f, 1f)
                        horizontalLineTo(5.12f)
                        close()
                    }
                }
            }
    val Code: ImageVector by lazy {
                icon("Code", autoMirror = false) {
                    path {
                        moveTo(9.4f, 16.6f)
                        lineTo(4.8f, 12f)
                        lineToRelative(4.6f, -4.6f)
                        lineTo(8f, 6f)
                        lineToRelative(-6f, 6f)
                        lineToRelative(6f, 6f)
                        lineToRelative(1.4f, -1.4f)
                        close()
                        moveTo(14.6f, 16.6f)
                        lineToRelative(4.6f, -4.6f)
                        lineToRelative(-4.6f, -4.6f)
                        lineTo(16f, 6f)
                        lineToRelative(6f, 6f)
                        lineToRelative(-6f, 6f)
                        lineToRelative(-1.4f, -1.4f)
                        close()
                    }
                }
            }
    val TextSnippet: ImageVector by lazy {
                    icon("TextSnippet", autoMirror = true) {
                        path {
                            moveTo(20.41f, 8.41f)
                            lineToRelative(-4.83f, -4.83f)
                            curveTo(15.21f, 3.21f, 14.7f, 3f, 14.17f, 3f)
                            horizontalLineTo(5f)
                            curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f)
                            verticalLineToRelative(14f)
                            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                            horizontalLineToRelative(14f)
                            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                            verticalLineTo(9.83f)
                            curveTo(21f, 9.3f, 20.79f, 8.79f, 20.41f, 8.41f)
                            close()
                            moveTo(7f, 7f)
                            horizontalLineToRelative(7f)
                            verticalLineToRelative(2f)
                            horizontalLineTo(7f)
                            verticalLineTo(7f)
                            close()
                            moveTo(17f, 17f)
                            horizontalLineTo(7f)
                            verticalLineToRelative(-2f)
                            horizontalLineToRelative(10f)
                            verticalLineTo(17f)
                            close()
                            moveTo(17f, 13f)
                            horizontalLineTo(7f)
                            verticalLineToRelative(-2f)
                            horizontalLineToRelative(10f)
                            verticalLineTo(13f)
                            close()
                        }
                    }
                }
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
    val Sort: ImageVector by lazy {
                    icon("Sort", autoMirror = true) {
                        path {
                            moveTo(3f, 18f)
                            horizontalLineToRelative(6f)
                            verticalLineToRelative(-2f)
                            lineTo(3f, 16f)
                            verticalLineToRelative(2f)
                            close()
                            moveTo(3f, 6f)
                            verticalLineToRelative(2f)
                            horizontalLineToRelative(18f)
                            lineTo(21f, 6f)
                            lineTo(3f, 6f)
                            close()
                            moveTo(3f, 13f)
                            horizontalLineToRelative(12f)
                            verticalLineToRelative(-2f)
                            lineTo(3f, 11f)
                            verticalLineToRelative(2f)
                            close()
                        }
                    }
                }
    val Cloud: ImageVector by lazy {
                icon("Cloud", autoMirror = false) {
                    path {
                        moveTo(19.35f, 10.04f)
                        curveTo(18.67f, 6.59f, 15.64f, 4f, 12f, 4f)
                        curveTo(9.11f, 4f, 6.6f, 5.64f, 5.35f, 8.04f)
                        curveTo(2.34f, 8.36f, 0f, 10.91f, 0f, 14f)
                        curveToRelative(0f, 3.31f, 2.69f, 6f, 6f, 6f)
                        horizontalLineToRelative(13f)
                        curveToRelative(2.76f, 0f, 5f, -2.24f, 5f, -5f)
                        curveToRelative(0f, -2.64f, -2.05f, -4.78f, -4.65f, -4.96f)
                        close()
                    }
                }
            }
    val DesktopWindows: ImageVector by lazy {
                icon("DesktopWindows", autoMirror = false) {
                    path {
                        moveTo(20f, 3f)
                        horizontalLineTo(4f)
                        curveTo(2.9f, 3f, 2f, 3.9f, 2f, 5f)
                        verticalLineToRelative(10f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        horizontalLineToRelative(6f)
                        verticalLineToRelative(2f)
                        horizontalLineTo(8f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(8f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(6f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        verticalLineTo(5f)
                        curveTo(22f, 3.9f, 21.1f, 3f, 20f, 3f)
                    }
                }
            }
    val FilterAlt: ImageVector by lazy {
                icon("FilterAlt", autoMirror = false) {
                    path {
                        moveTo(4.25f, 5.61f)
                        curveTo(6.27f, 8.2f, 10f, 13f, 10f, 13f)
                        verticalLineToRelative(6f)
                        curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f)
                        horizontalLineToRelative(2f)
                        curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f)
                        verticalLineToRelative(-6f)
                        curveToRelative(0f, 0f, 3.72f, -4.8f, 5.74f, -7.39f)
                        curveTo(20.25f, 4.95f, 19.78f, 4f, 18.95f, 4f)
                        horizontalLineTo(5.04f)
                        curveTo(4.21f, 4f, 3.74f, 4.95f, 4.25f, 5.61f)
                        close()
                    }
                }
            }
    val SelectAll: ImageVector by lazy {
                icon("SelectAll", autoMirror = false) {
                    path {
                        moveTo(3f, 5f)
                        horizontalLineToRelative(2f)
                        lineTo(5f, 3f)
                        curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                        close()
                        moveTo(3f, 13f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        lineTo(3f, 11f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(7f, 21f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        lineTo(7f, 19f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(3f, 9f)
                        horizontalLineToRelative(2f)
                        lineTo(5f, 7f)
                        lineTo(3f, 7f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(13f, 3f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(2f)
                        lineTo(13f, 3f)
                        close()
                        moveTo(19f, 3f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(2f)
                        curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
                        close()
                        moveTo(5f, 21f)
                        verticalLineToRelative(-2f)
                        lineTo(3f, 19f)
                        curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
                        close()
                        moveTo(3f, 17f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        lineTo(3f, 15f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(9f, 3f)
                        lineTo(7f, 3f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(2f)
                        lineTo(9f, 3f)
                        close()
                        moveTo(11f, 21f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(19f, 13f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(19f, 21f)
                        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(19f, 9f)
                        horizontalLineToRelative(2f)
                        lineTo(21f, 7f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(19f, 17f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(15f, 21f)
                        horizontalLineToRelative(2f)
                        verticalLineToRelative(-2f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(15f, 5f)
                        horizontalLineToRelative(2f)
                        lineTo(17f, 3f)
                        horizontalLineToRelative(-2f)
                        verticalLineToRelative(2f)
                        close()
                        moveTo(7f, 17f)
                        horizontalLineToRelative(10f)
                        lineTo(17f, 7f)
                        lineTo(7f, 7f)
                        verticalLineToRelative(10f)
                        close()
                        moveTo(9f, 9f)
                        horizontalLineToRelative(6f)
                        verticalLineToRelative(6f)
                        lineTo(9f, 15f)
                        lineTo(9f, 9f)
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
