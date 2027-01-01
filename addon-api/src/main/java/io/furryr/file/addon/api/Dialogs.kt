package io.furryr.file.addon.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.furryr.file.core.DirectoryStats
import io.furryr.file.addon.Action
import io.furryr.file.addon.FileMenuItem
import io.furryr.file.core.model.FileEntry

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun FrontEllipsisText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = 1
) {
    var displayText by remember(text) { mutableStateOf(text) }
    Text(
        text = displayText,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
        onTextLayout = { result: TextLayoutResult ->
            val visibleEnd = result.getLineEnd(lineIndex = 0, visibleEnd = true)
            if (visibleEnd in 1 until displayText.length) {
                val candidate = "\u2026" + displayText.takeLast(visibleEnd - 1)
                if (candidate.length < displayText.length) {
                    displayText = candidate
                }
            }
        }
    )
}


@Composable
fun InfoDialog(path: String, info: DirectoryStats, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folderText("info_title")) },
        text = { Text("$path\n${info.usableBytes} / ${info.totalBytes}") },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(folderText("ok")) }
        }
    )
}

@Composable
fun EntryInfoDialog(entry: FileEntry, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.name) },
        text = {
            val type = if (entry.isDirectory) {
                folderText("info_folder")
            } else {
                folderText("info_file")
            }
            val symlink = if (entry.isSymlink) {
                " (${folderText("info_symlink")})"
            } else {
                ""
            }
            Column {
                Text("${folderText("path_label")}: ${entry.path}")
                Text("${folderText("info_type")}: $type$symlink")
                Text(
                    "${folderText("info_modified")}: " +
                        formatModifiedTime(entry.modifiedAt, LocalConfiguration.current.locales[0])
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(folderText("ok")) }
        }
    )
}

@Composable
fun CreateDialog(
    initialPath: String,
    onDismiss: () -> Unit,
    onCreateFile: (String) -> Unit,
    onCreateFolder: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folderText("create_title")) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(folderText("name_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text(folderText("cancel")) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { if (name.isNotBlank()) onCreateFile(name) }
                ) { Text(folderText("file_button")) }
                TextButton(
                    onClick = { if (name.isNotBlank()) onCreateFolder(name) }
                ) { Text(folderText("folder_button")) }
            }
        }
    )
}

@Composable
fun ContextMenu(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onProperties: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    onBookmark: () -> Unit,
    bookmarked: Boolean = false,
    canCopy: Boolean = true,
    canMove: Boolean = true,
    canShare: Boolean = true,
    canModify: Boolean = true,
    extensions: List<FileMenuItem>,
    onExtension: (Action) -> Unit,
    openWithOnly: Boolean = false,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 340.dp),
        ) {
            Column(
                modifier = Modifier.padding(8.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (openWithOnly) {
                    Row(Modifier.fillMaxWidth()) {
                        ActionRow(
                            folderText("open_with_title"),
                            FolderIcons.OpenInNew,
                            onOpenWith,
                            Modifier.weight(1f),
                            enabled = !entry.isDirectory,
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth()) {
                        ActionRow(folderText("copy"), FolderIcons.ContentCopy, onCopy, Modifier.weight(1f), enabled = canCopy)
                        ActionRow(folderText("move_"), FolderIcons.ContentCut, onMove, Modifier.weight(1f), enabled = canMove)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        ActionRow(folderText("rename"), FolderIcons.DriveFileRenameOutline, onRename, Modifier.weight(1f), enabled = canModify)
                        ActionRow(folderText("delete"), FolderIcons.Delete, onDelete, Modifier.weight(1f), enabled = canModify)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        ActionRow(folderText("properties"), FolderIcons.Info, onProperties, Modifier.weight(1f))
                        ActionRow(folderText("share"), FolderIcons.Share, onClick = onShare, modifier = Modifier.weight(1f), enabled = canShare)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        ActionRow(
                            folderText("open_with_title"),
                            FolderIcons.OpenInNew,
                            onOpenWith,
                            Modifier.weight(1f),
                            enabled = !entry.isDirectory,
                        )
                        ActionRow(
                            folderText(if (bookmarked) "bookmark_remove" else "bookmark_add"),
                            if (bookmarked) FolderIcons.Star else FolderIcons.StarBorder,
                            onBookmark,
                            Modifier.weight(1f),
                        )
                    }
                    for (pair in extensions.chunked(2)) {
                        Row(Modifier.fillMaxWidth()) {
                            for ((action, enabled) in pair) {
                                ActionRow(action.label, action.menuIcon ?: FolderIcons.Info,
                                    { onExtension(action) }, Modifier.weight(1f), enabled)
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun OperationProgressDialog(
    progress: OperationProgress,
    sourceParent: String,
    targetPath: String,
    onHide: () -> Unit,
    onCancel: () -> Unit
) {
    val computing = progress.totalBytes == 0L
    val remaining = progress.totalBytes - progress.copiedBytes
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                progress.title ?: if (progress.isCopy) folderText("copying_title")
                else folderText("moving_title")
            )
        },
        text = {
            Column {
                if (computing) {
                    if (progress.title != null) {
                        FrontEllipsisText(
                            text = "${folderText("name_label")}: ${progress.currentName}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(folderText("computing_size"), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    FrontEllipsisText(
                        text = "${folderText("name_label")}: ${progress.currentName}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${folderText("from_label")}: $sourceParent",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${folderText("to_label")}: $targetPath",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${folderText("remaining_label")}: ${formatSize(remaining)} / ${formatSize(progress.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${folderText("speed_label")}: ${formatSize(progress.speedBytesPerSec)}/s",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (progress.copiedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onHide) {
                Text(folderText("hide"))
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(folderText("cancel"))
            }
        }
    )
}

@Composable
fun BatchRenameDialog(
    count: Int,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var pattern by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folderText("batch_rename_title", count)) },
        text = {
            Column {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(folderText("regex_label")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text(folderText("replacement_label")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(folderText("cancel")) }
        },
        confirmButton = {
            TextButton(onClick = { if (pattern.isNotBlank()) onConfirm(pattern, replacement) }) {
                Text(folderText("confirm"))
            }
        }
    )
}

@Composable
fun DeleteConfirmDialog(entries: List<FileEntry>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val names = remember(entries) {
        val shown = entries.take(5).joinToString("\n") { it.name }
        if (entries.size > 5) "$shown\n…" else shown
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folderText("delete")) },
        text = { Text("${folderText("delete_confirm")}\n\n$names") },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(folderText("cancel")) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(folderText("delete")) }
        }
    )
}

@Composable
fun RenameDialog(entry: FileEntry, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var newName by remember { mutableStateOf(entry.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folderText("rename_title")) },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text(folderText("new_name_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(folderText("cancel")) }
        },
        confirmButton = {
            TextButton(
                onClick = { if (newName.isNotBlank() && newName != entry.name) onConfirm(newName) }
            ) { Text(folderText("confirm")) }
        }
    )
}

@Composable
fun CopyMovePlaceDialog(
    isCopy: Boolean,
    sourceName: String,
    targetPath: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isCopy) folderText("copy_to_here") else folderText("move_to_here"))
        },
        text = {
            Column {
                Text(sourceName, style = MaterialTheme.typography.bodyLarge)
                Text("-> $targetPath", style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(folderText("cancel")) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(folderText("confirm")) }
        }
    )
}


