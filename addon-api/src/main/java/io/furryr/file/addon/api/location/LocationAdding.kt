package io.furryr.file.addon.api.location

import androidx.compose.runtime.Composable

/**
 * A provider that contributes its own creation buttons to the add dialog's left.
 *
 * Independent of [LocationSupport.locationWizard]: the addon owns selection,
 * permissions and saving through [LocationStore]. Providers without these
 * actions do not implement this capability.
 */
interface LocationAdding {
    /**
     * Report success only after saving, and no result on cancellation. Respect
     * [enabled] and disable the action while its own save is in progress.
     */
    @Composable
    fun AddActions(enabled: Boolean, onResult: (Result<Unit>) -> Unit)
}
