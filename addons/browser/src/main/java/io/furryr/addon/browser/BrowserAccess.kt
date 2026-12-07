package io.furryr.addon.browser

import android.content.Context
import android.webkit.WebView
import io.furryr.file.addon.api.AddonBindings

/** What the browser policy says about an address or a server-declared type. */
enum class BrowserPageVerdict { PAGE, UNDECIDED, NOT_PAGE }

/** One attached userscript bridge; the page drives its document-start hook. */
interface UserScriptSession {
    fun onPageStarted()
    fun detach()
}

/**
 * Browser services the addon provides to the page.
 *
 * The filter engine, the script store and the settings screens belong to the
 * browser addon, so the addon installs this implementation itself.
 */
interface BrowserHost {
    /** Eager routing: the address alone says the browser owns it. */
    fun likelyPage(address: String): Boolean

    /** Settle an eagerly opened page after the server answered with [mime]. */
    fun verdict(mime: String?, name: String?): BrowserPageVerdict

    fun shouldBlock(
        context: Context,
        url: String,
        sourceUrl: String,
        requestType: String,
        method: String,
    ): Boolean

    fun refreshUserScripts(context: Context)

    fun attachUserScripts(
        context: Context,
        view: WebView,
        onOpenUrl: (String) -> Unit,
    ): UserScriptSession?
}

/** Process-wide handle published by the browser addon while it is active. */
object BrowserAccess {
    val host: BrowserHost? get() = AddonBindings.get(BrowserHost::class.java)

    fun likelyPage(address: String): Boolean = host?.likelyPage(address) ?: false

    fun verdict(mime: String?, name: String?): BrowserPageVerdict =
        host?.verdict(mime, name) ?: BrowserPageVerdict.UNDECIDED
}
