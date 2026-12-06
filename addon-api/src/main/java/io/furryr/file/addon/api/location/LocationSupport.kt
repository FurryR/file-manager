package io.furryr.file.addon.api.location

import android.content.Context
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.PageIcon

/**
 * Location persistence owned by one provider addon.
 *
 * [FileProvider] stays the pure file-operation contract. Providers that also
 * keep locations implement this beside it; the app never decodes a payload and
 * never names a protocol field. The rows themselves are neutral
 * [LocationEntry]s from `:core`, so this contract adds no second entry type.
 */
interface LocationSupport {
    /** Provider-owned add form; null when adding does not use a form. */
    fun locationWizard(): LocationWizard? = null

    /**
     * The registered drawer section these rows belong to.
     *
     * Declared once per provider, never per row: the drawer orders sections by
     * the section's own `order`, and a provider that shares a section (local
     * paths and SAF trees, every network protocol) names the same id.
     */
    val locationSection: String? get() = null

    /** Icon this provider supplies for every drawer row it contributes. */
    val locationIcon: PageIcon

    /**
     * Every drawer row this provider contributes, in its own order.
     *
     * One list covers persisted rows, live rows (containers) and built-in rows
     * (root, Home), so the drawer needs no special case and no second lookup.
     */
    fun entries(context: Context): List<LocationEntry> = emptyList()

    /** Encode this provider's location model. */
    fun encodeLocation(location: Any): ByteArray? = null

    /** Decode a payload this provider wrote earlier. */
    fun decodeLocation(payload: ByteArray): Any? = null

    /** Stable row id inside this provider. */
    fun locationId(location: Any): String? = null

    /** Drawer title for a freshly committed location; null uses the wizard name. */
    fun presentTitle(location: Any): String? = null
}
