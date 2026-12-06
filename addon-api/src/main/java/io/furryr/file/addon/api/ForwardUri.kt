package io.furryr.file.addon.api

import android.net.Uri
import io.furryr.file.core.VFile

/** The facts a forwarded `content://` URI reports to a receiving app. */
data class ForwardFactsView(
    val name: String? = null,
    val size: Long = -1L,
    val mime: String? = null,
)

/**
 * Host-owned forwarding seam.
 *
 * A renderer addon can hand a file to the platform (installer, share sheet)
 * but cannot sign a `content://` URI itself; the app installs [build].
 */
object ForwardUri {
    @Volatile
    var build: ((VFile, ForwardFactsView, String) -> Uri)? = null

    /** Address-only variant for entries that were never resolved to a node. */
    @Volatile
    var buildPath: ((String, ForwardFactsView, String) -> Uri)? = null
}
