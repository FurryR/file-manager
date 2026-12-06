package io.furryr.file.ui.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.furryr.file.AppRuntime
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.location.LocationEvents
import io.furryr.file.store.LocationsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drawer rows as the provider-owned entries expose them.
 *
 * One map covers every section that registered rows; the shell never reads a
 * provider's typed store to draw the drawer, and a provider that changes its
 * own rows calls [LocationEvents] so the drawer reloads.
 */
@Stable
internal class LocationCollections(private val appContext: android.content.Context) {
    var locationEntries by mutableStateOf<Map<String, List<LocationEntry>>>(emptyMap())
        private set
    var locationRefreshKey by mutableIntStateOf(0)
        private set

    fun refreshLocations() {
        locationRefreshKey++
    }

    /** Reloads every provider-owned row, grouped by its registered section. */
    suspend fun loadLocations() {
        val all = withContext(Dispatchers.IO) {
            runCatching {
                LocationsRepository.locationsBySection(
                    appContext,
                    AppRuntime.appWorld(appContext).files.vfs,
                )
            }.getOrDefault(emptyMap())
        }
        locationEntries = all
    }
}

@Composable
internal fun rememberLocationCollections(): LocationCollections {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val state = remember(context) { LocationCollections(context) }
    LaunchedEffect(state.locationRefreshKey) { state.loadLocations() }
    LaunchedEffect(state) {
        AppRuntime.appWorld(context).files.vfs.providers().forEach { provider ->
            launch { provider.changes.collect { state.refreshLocations() } }
        }
    }
    DisposableEffect(state) {
        // A provider that changes its own rows (a new container, a stopped
        // daemon) asks for a drawer reload through this one hook.
        LocationEvents.notifyChanged = { state.refreshLocations() }
        onDispose { LocationEvents.notifyChanged = {} }
    }
    return state
}
