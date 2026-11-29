package io.furryr.file.ui.components
import io.furryr.file.ui.theme.*
import io.furryr.file.ui.screens.*
import io.furryr.file.ui.components.*
import io.furryr.file.ui.util.*
import io.furryr.file.model.*
import io.furryr.file.render.SortMode
import io.furryr.file.R
import io.furryr.file.clipboard.ClipboardStore

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.model.FileEntry
import io.furryr.file.model.OperationProgress
import io.furryr.file.ui.util.formatSize

import androidx.compose.foundation.layout.width
import io.furryr.file.ui.icons.Icons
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
import androidx.compose.ui.res.stringResource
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
        title = { Text(stringResource(R.string.info_title)) },
        text = { Text("$path\n${info.summary(LocalContext.current)}") },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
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
                stringResource(R.string.info_folder)
            } else {
                stringResource(R.string.info_file)
            }
            val symlink = if (entry.isSymlink) {
                " (${stringResource(R.string.info_symlink)})"
            } else {
                ""
            }
            Column {
                Text("${stringResource(R.string.path_label)}: ${entry.path}")
                Text("${stringResource(R.string.info_type)}: $type$symlink")
                Text(
                    "${stringResource(R.string.info_modified)}: " +
                        formatModifiedTime(entry.modifiedAt)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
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
        title = { Text(stringResource(R.string.create_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { if (name.isNotBlank()) onCreateFile(name) }
                ) { Text(stringResource(R.string.file_button)) }
                TextButton(
                    onClick = { if (name.isNotBlank()) onCreateFolder(name) }
                ) { Text(stringResource(R.string.folder_button)) }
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
    canModify: Boolean = true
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
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(Modifier.fillMaxWidth()) {
                    ActionRow(stringResource(R.string.copy), Icons.Default.ContentCopy, onCopy, Modifier.weight(1f), enabled = canCopy)
                    ActionRow(stringResource(R.string.move_), Icons.Default.ContentCut, onMove, Modifier.weight(1f), enabled = canMove)
                }
                Row(Modifier.fillMaxWidth()) {
                    ActionRow(stringResource(R.string.rename), Icons.Default.DriveFileRenameOutline, onRename, Modifier.weight(1f), enabled = canModify)
                    ActionRow(stringResource(R.string.delete), Icons.Default.Delete, onDelete, Modifier.weight(1f), enabled = canModify)
                }
                Row(Modifier.fillMaxWidth()) {
                    ActionRow(stringResource(R.string.properties), Icons.Default.Info, onProperties, Modifier.weight(1f))
                    ActionRow(stringResource(R.string.share), Icons.Default.Share, onClick = onShare, modifier = Modifier.weight(1f), enabled = canShare)
                }
                Row(Modifier.fillMaxWidth()) {
                    ActionRow(
                        stringResource(R.string.open_with_title),
                        Icons.AutoMirrored.Filled.OpenInNew,
                        onOpenWith,
                        Modifier.weight(1f),
                        enabled = ClipboardStore.state.entries.size <= 1 && !entry.isDirectory,
                    )
                    ActionRow(
                        stringResource(if (bookmarked) R.string.bookmark_remove else R.string.bookmark_add),
                        if (bookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                        onBookmark,
                        Modifier.weight(1f),
                    )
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
                if (progress.isCopy) stringResource(R.string.copying_title)
                else stringResource(R.string.moving_title)
            )
        },
        text = {
            Column {
                if (computing) {
                    Text(stringResource(R.string.computing_size), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    FrontEllipsisText(
                        text = "${stringResource(R.string.name_label)}: ${progress.currentName}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${stringResource(R.string.from_label)}: $sourceParent",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${stringResource(R.string.to_label)}: $targetPath",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${stringResource(R.string.remaining_label)}: ${formatSize(remaining)} / ${formatSize(progress.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${stringResource(R.string.speed_label)}: ${formatSize(progress.speedBytesPerSec)}/s",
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
                Text(stringResource(R.string.hide))
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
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
        title = { Text(stringResource(R.string.batch_rename_title, count)) },
        text = {
            Column {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(R.string.regex_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text(stringResource(R.string.replacement_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(onClick = { if (pattern.isNotBlank()) onConfirm(pattern, replacement) }) {
                Text(stringResource(R.string.confirm))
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
        title = { Text(stringResource(R.string.delete)) },
        text = { Text("${stringResource(R.string.delete_confirm)}\n\n$names") },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete)) }
        }
    )
}

@Composable
fun RenameDialog(entry: FileEntry, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var newName by remember { mutableStateOf(entry.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text(stringResource(R.string.new_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(
                onClick = { if (newName.isNotBlank() && newName != entry.name) onConfirm(newName) }
            ) { Text(stringResource(R.string.confirm)) }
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
            Text(if (isCopy) stringResource(R.string.copy_to_here) else stringResource(R.string.move_to_here))
        },
        text = {
            Column {
                Text(sourceName, style = MaterialTheme.typography.bodyLarge)
                Text("-> $targetPath", style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.confirm)) }
        }
    )
}


