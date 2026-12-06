package io.furryr.file.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.furryr.file.core.Vfs

/** Drawer dialog state. */
internal class DrawerDialogState {
    var showAddLocationDialog by mutableStateOf(false)
}

/** Provider-owned dialogs the drawer can open. */
@Composable
internal fun DrawerDialogs(
    state: DrawerDialogState,
    vfs: Vfs,
    onLocationsChanged: () -> Unit,
) = with(state) {
    if (showAddLocationDialog) {
        AddLocationDialog(
            providers = vfs.providers(),
            onDismiss = { showAddLocationDialog = false },
            onCreated = {
                showAddLocationDialog = false
                onLocationsChanged()
            },
        )
    }
}
