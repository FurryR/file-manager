package io.furryr.file.addon.api.source

import android.os.ParcelFileDescriptor

/**
 * Capability for a source backed by a kernel descriptor.
 *
 * The returned descriptor is a new duplicate owned by the caller; the caller
 * must close it. Duplicates share the underlying open-file description.
 */
interface DescriptorSource {
    fun duplicateDescriptor(): ParcelFileDescriptor
}
