package io.furryr.file.ui.components.drawer

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.furryr.file.R
import io.furryr.file.core.LocationEntry
import io.furryr.file.ui.icons.Icons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The one context menu for a provider-owned location row.
 *
 * Every item comes from the entry's own [io.furryr.file.core.LocationActions],
 * so the drawer never needs a per-feature dialog: an entry that cannot rename
 * simply leaves the action unsupported and the item does nothing.
 */
@Composable
internal fun LocationRowMenu(
    entry: LocationEntry,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onToggleSort: () -> Unit,
    scope: CoroutineScope? = null,
    onChanged: () -> Unit = {},
) {
    val actions = entry.actions
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (actions != null) {
            if (actions.canStart) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_start)) },
                    leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                    onClick = {
                        onDismiss()
                        scope?.launch { actions.start(); onChanged() }
                    },
                )
            }
            if (actions.canStop) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_stop)) },
                    leadingIcon = { Icon(Icons.Default.PowerSettingsNew, null) },
                    onClick = {
                        onDismiss()
                        scope?.launch { actions.stop(); onChanged() }
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.drawer_edit)) },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { onDismiss(); onEdit() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.drawer_delete)) },
                leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = {
                    onDismiss()
                    scope?.launch { actions.delete(); onChanged() }
                },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.drawer_sort)) },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null) },
            onClick = { onDismiss(); onToggleSort() },
        )
    }
}
