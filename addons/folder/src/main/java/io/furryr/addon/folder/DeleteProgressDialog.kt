package io.furryr.addon.folder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.api.formatSize
import io.furryr.file.addon.api.folderText

data class DeleteProgress(
    val totalBytes: Long,
    val completedBytes: Long,
    val totalItems: Long,
    val completedItems: Long,
    val currentName: String,
) {
    val computing: Boolean get() = totalBytes == 0L && totalItems == 0L
    val byBytes: Boolean get() = totalBytes > 0L
    val fraction: Float
        get() = when {
            byBytes -> (completedBytes.toDouble() / totalBytes.toDouble()).toFloat()
            totalItems > 0L -> completedItems.toFloat() / totalItems.toFloat()
            else -> 0f
        }.coerceIn(0f, 1f)
}

@Composable
internal fun DeleteProgressDialog(
    progress: DeleteProgress,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(folderText("delete")) },
        text = {
            Column {
                Text(
                    text = progress.currentName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                if (progress.computing) {
                    Text(
                        text = folderText("computing_size"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (progress.byBytes) {
                            "${formatSize(progress.completedBytes)} / ${formatSize(progress.totalBytes)}"
                        } else {
                            "${progress.completedItems}/${progress.totalItems}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(folderText("cancel")) }
        },
        confirmButton = {},
    )
}
