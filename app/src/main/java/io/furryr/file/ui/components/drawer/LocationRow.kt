package io.furryr.file.ui.components.drawer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.util.formatSize

/**
 * One drawer row for a location a provider owns.
 *
 * The drawer knows only what a [LocationEntry] carries — a title, a subtitle and
 * an optional usage bar — so a new provider needs no row code here, and the
 * list stays a plain list no matter which provider produced an entry.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocationRow(
    entry: LocationEntry,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    sortMode: Boolean = false,
    isDragging: Boolean = false,
    dragOffsetDp: Float = 0f,
    dragHandleModifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isDragging) Modifier.offset(y = dragOffsetDp.dp) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        when (val icon = (entry.provider as LocationSupport).locationIcon) {
            is PageIcon.Vector -> Icon(
                icon.image,
                contentDescription = null,
                modifier = Modifier.width(24.dp),
            )
            is PageIcon.Bitmap -> Icon(
                icon.image,
                contentDescription = null,
                modifier = Modifier.width(24.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.subtitle.isNotEmpty()) {
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            entry.storage?.let { storage ->
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = {
                        if (storage.totalBytes > 0) {
                            (storage.totalBytes - storage.usableBytes).toFloat() / storage.totalBytes
                        } else {
                            0f
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                )
                Text(
                    text = "${stringResource(R.string.used)} " +
                        "${formatSize(storage.totalBytes - storage.usableBytes)}/" +
                        formatSize(storage.totalBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (sortMode) {
            Spacer(Modifier.width(8.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(36.dp).then(dragHandleModifier),
            ) {
                Icon(
                    Icons.Default.DragHandle,
                    contentDescription = stringResource(R.string.cd_drag_reorder),
                )
            }
        }
    }
}
