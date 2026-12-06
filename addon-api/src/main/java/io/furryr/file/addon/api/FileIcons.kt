package io.furryr.file.addon.api

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import io.furryr.file.core.ContentKind
import io.furryr.file.core.ContentTypes

/**
 * The MIME table decides what a file is; this file only chooses a glyph for
 * the resulting [ContentKind]. A addon that registers an extension gets an
 * icon without touching the UI.
 */
private fun kindOfFile(name: String, isDirectory: Boolean): ContentKind? {
    if (isDirectory) return null
    return ContentTypes.kindOf(ContentTypes.fromName(name), name)
}

fun iconForFile(name: String, isDirectory: Boolean): ImageVector = when (kindOfFile(name, isDirectory)) {
    null -> FolderIcons.Folder
    ContentKind.IMAGE -> FolderIcons.Image
    ContentKind.VIDEO -> FolderIcons.VideoFile
    ContentKind.AUDIO -> FolderIcons.AudioFile
    ContentKind.PDF -> FolderIcons.PictureAsPdf
    ContentKind.ARCHIVE -> FolderIcons.Archive
    ContentKind.CODE -> FolderIcons.Code
    ContentKind.TEXT -> FolderIcons.TextSnippet
    ContentKind.BINARY -> FolderIcons.Description
}

// Icons carry the file kind through hue, not just shape: folders use the
// primary accent, media the warm tertiary accent and code/archives the
// secondary accent, so a directory listing is scannable at a glance while
// every tint still comes from a Material 3 role.
@Composable
fun fileIconTint(name: String, isDirectory: Boolean): Color {
    val scheme = MaterialTheme.colorScheme
    return when (kindOfFile(name, isDirectory)) {
        null -> scheme.primary
        ContentKind.IMAGE, ContentKind.VIDEO, ContentKind.AUDIO -> scheme.tertiary
        ContentKind.ARCHIVE, ContentKind.CODE -> scheme.secondary
        ContentKind.PDF, ContentKind.TEXT, ContentKind.BINARY -> scheme.onSurfaceVariant
    }
}
