package io.furryr.addon.browser.api

import android.content.Context

/** Browser-tab navigation exported by the browser addon. */
interface BrowserApi {
    fun openUrl(context: Context, url: String, newTab: Boolean = true): Result<Unit>
}
