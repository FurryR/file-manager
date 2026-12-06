package io.furryr.file.devtools

import android.content.Context
import android.webkit.WebView

/**
 * The page a DevTools tab is attached to.
 *
 * The browser renderer implements it; the tab asks whether the page is still
 * alive and for the WebView whose CDP socket it proxies.
 */
internal interface DevToolsHost {
    val devToolsAlive: Boolean

    /** The WebView target; created on demand when the tab opens first. */
    fun devToolsView(context: Context): WebView?
}

