package io.furryr.file.store

import android.content.Context
import android.util.Log
import io.furryr.file.core.Vfs
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.location.LocationSupport

/**
 * App-facing facade over every provider-owned location row.
 *
 * A provider contributes rows through [LocationSupport.entries] and names the
 * one drawer section they belong to through [LocationSupport.locationSection];
 * the app never decodes a payload, never names a protocol field and never keeps
 * a second list. Ordering comes from the registered section's `order`.
 */
object LocationsRepository {
    private const val TAG = "LocationsRepository"

    /** Rows grouped by the registered section id their provider named. */
    fun locationsBySection(context: Context, vfs: Vfs): Map<String, List<LocationEntry>> =
        vfs.providers().mapNotNull { it as? LocationSupport }.groupBy { provider ->
            provider.locationSection
        }.mapNotNull { (section, providers) ->
            section?.let { id ->
                id to providers.flatMap { provider ->
                    runCatching { provider.entries(context) }
                        .onFailure { Log.w(TAG, "Location provider failed", it) }
                        .getOrDefault(emptyList())
                }
            }
        }.toMap()

    fun locations(context: Context, vfs: Vfs): List<LocationEntry> =
        locationsBySection(context, vfs).values.flatten()

    /**
     * Persist a dragged order for the provider that owns [providerId].
     *
     * The provider decides where the order lives; the shell only hands it the
     * ids the user arranged.
     */
    suspend fun reorder(
        context: Context,
        vfs: Vfs,
        providerId: String,
        ids: List<String>,
    ): Result<Unit> = runCatching {
        val provider = vfs.providers()
            .mapNotNull { it as? LocationSupport }
            .firstOrNull { it.locationWizard()?.provider == providerId }
            ?: error("No location provider $providerId")
        (provider as? OrderableLocations)?.reorder(context, ids)
            ?: error("This provider cannot reorder locations")
    }
}

/** A provider whose persisted rows the drawer can reorder by id. */
interface OrderableLocations {
    suspend fun reorder(context: Context, ids: List<String>): Result<Unit>
}
