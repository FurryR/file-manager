package io.furryr.file.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.furryr.file.core.LocationEntry
import io.furryr.file.store.LocationsRepository
import io.furryr.file.ui.components.FileDrawer
import io.furryr.file.ui.components.drawer.LocationEditDialog
import io.furryr.file.ui.state.LocationCollections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drawer wiring for the provider-owned location list.
 *
 * Rows, add, edit, rename, start, stop, delete and reorder all come from
 * [LocationCollections]; this host only supplies navigation and the slot the
 * provider's edit form is drawn into.
 */
@Composable
internal fun FileDrawerHost(
    vfs: io.furryr.file.core.Vfs,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    locations: LocationCollections,
    sortMode: Boolean,
    onToggleSortMode: () -> Unit,
    onNavigate: (String) -> Unit,
    onSettingsClick: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { locations.refreshLocations() }

    var editTarget by remember { mutableStateOf<LocationEntry?>(null) }

    FileDrawer(
        vfs = vfs,
        darkTheme = darkTheme,
        onToggleTheme = onToggleTheme,
        onSettingsClick = onSettingsClick,
        sortMode = sortMode,
        onToggleSortMode = onToggleSortMode,
        locationEntries = locations.locationEntries,
        onOpenLocation = { entry -> onNavigate(entry.root) },
        onEditLocation = { entry -> editTarget = entry },
        onLocationsChanged = { locations.refreshLocations() },
        onLocationReorder = { section, ids ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    LocationsRepository.reorder(context, vfs, section, ids)
                }
                locations.refreshLocations()
            }
        },
    )

    editTarget?.let { entry ->
        LocationEditDialog(
            entry = entry,
            onDismiss = { editTarget = null },
            onSaved = {
                editTarget = null
                locations.refreshLocations()
            },
        )
    }
}
