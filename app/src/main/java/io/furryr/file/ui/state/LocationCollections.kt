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
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.location.LocationEvents
import io.furryr.file.store.LocationsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll

/**
 * Drawer rows as the provider-owned entries expose them.
 *
 * One map covers every section that registered rows; the shell never reads a
 * provider's typed store to draw the drawer, and a provider that changes its
 * own rows calls [LocationEvents] so the drawer reloads.
 */
@Stable
internal class LocationCollections(
    private val appContext: android.content.Context,
    private val world: AppWorld,
) {
    private var loadingJob: Job? = null
    private var watcherJob: Job? = null
    val isLoading: Boolean get() = loadingJob?.isActive == true

    suspend fun stop() {
        val jobs = listOfNotNull(loadingJob, watcherJob).distinct()
        jobs.forEach { it.cancel() }
        jobs.joinAll()
    }

    suspend fun watchChanges() {
        watcherJob = currentCoroutineContext()[Job]
        coroutineScope {
            world.vfs.providers().forEach { provider ->
                launch { provider.changes.collect { refreshLocations() } }
            }
        }
    }
    var locationEntries by mutableStateOf<Map<String, List<LocationEntry>>>(emptyMap())
        private set
    var locationRefreshKey by mutableIntStateOf(0)
        private set

    fun refreshLocations() {
        locationRefreshKey++
    }

    /** Reloads every provider-owned row, grouped by its registered section. */
    suspend fun loadLocations() {
        val job = currentCoroutineContext()[Job]
        loadingJob = job
        try {
            locationEntries = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    LocationsRepository.locationsBySection(appContext, world.vfs)
                }.getOrDefault(emptyMap())
            }
        } finally {
            if (loadingJob === job) loadingJob = null
        }
    }
}

@Composable
internal fun rememberLocationCollections(world: AppWorld): LocationCollections {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val state = remember(context, world) { LocationCollections(context, world) }
    LaunchedEffect(state, state.locationRefreshKey) { state.loadLocations() }
    LaunchedEffect(state) { state.watchChanges() }
    DisposableEffect(state) {
        // A provider that changes its own rows (a new container, a stopped
        // daemon) asks for a drawer reload through this one hook.
        val listener = { state.refreshLocations() }
        LocationEvents.notifyChanged = listener
        onDispose {
            if (LocationEvents.notifyChanged === listener) LocationEvents.notifyChanged = {}
        }
    }
    return state
}
