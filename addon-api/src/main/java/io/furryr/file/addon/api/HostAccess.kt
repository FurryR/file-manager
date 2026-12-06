package io.furryr.file.addon.api

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Host entries an addon starts directly.
 *
 * The picker is an exported host activity; an addon only needs its component
 * name and the result extra, never a host callback. The selected address is
 * returned alongside the document/tree URI so a signed picker token never has
 * to be decoded outside the host.
 */
object HostPicker {
    const val ACTIVITY = "io.furryr.file.picker.FilePickerActivity"

    /** Selected address (`Path.toString()`) for the returned single document/tree. */
    const val EXTRA_PATH = "io.furryr.file.extra.PICKER_PATH"

    fun intent(hostPackage: String, action: String): Intent =
        Intent(action).setClassName(hostPackage, ACTIVITY)

    /**
     * Standard document semantics with an explicit host picker component.
     * Addon resource contexts override packageName but retain the host ApplicationInfo.
     */
    class OpenDocument : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input)
                .setClassName(context.applicationInfo.packageName, ACTIVITY)
    }

    class CreateDocument(mimeType: String) : ActivityResultContracts.CreateDocument(mimeType) {
        override fun createIntent(context: Context, input: String): Intent =
            super.createIntent(context, input)
                .setClassName(context.applicationInfo.packageName, ACTIVITY)
    }
}
