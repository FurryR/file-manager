package io.furryr.addon.browser.http

import android.content.res.Resources

/** Browser-owned HTTP resources for the parts that have no Context. */
internal object WebLabels {
    @Volatile
    var resources: Resources? = null

    fun get(id: Int): String = resources?.getString(id).orEmpty()
}
