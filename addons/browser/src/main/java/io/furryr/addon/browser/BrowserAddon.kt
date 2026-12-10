package io.furryr.addon.browser

import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.ActionState
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.DescribedAction
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.api.BookmarkAccess
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.RendererMenuItem
import io.furryr.file.adblock.AdBlockEngine
import io.furryr.file.adblock.AdBlockSettings
import io.furryr.file.core.FileWorld
import io.furryr.file.render.BrowserStrings
import io.furryr.file.render.WebFactory
import io.furryr.file.userscript.UserScriptEngine
import io.furryr.file.userscript.UserScriptInjector
import io.furryr.file.userscript.UserScriptStore
import io.furryr.addon.browser.http.HttpProvider
import io.furryr.addon.browser.http.WebLabels
import io.furryr.addon.browser.http.WebTransferService
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.provider.ProviderSchemes
import android.webkit.WebView

/**
 * HTTP(S) resources, HTML, live URLs and browser-owned services: the WebView
 * renderer, DevTools, transfers, ad blocking and userscripts.
 */
class BrowserAddon : Addon {
    override fun register(app: App) {
        val context = app.context
        app.search(BrowserSearchProvider(context))
        BrowserStrings.resources = app.resources
        BrowserStrings.packageName = app.addonId
        BrowserStrings.assets = app.assets
        WebLabels.resources = app.resources
        val store = app.require(LocationStore::class.java)
        app.drawerSection("network", { app.text("drawer_group_network") }, order = 20)
        app.world { files ->
            val provider = HttpProvider(ProviderSchemes.web, store) { key -> app.text(key) }
            for (scheme in provider.schemes) files.vfs.register(scheme, provider)
        }
        WebTransferService.app = app
        WebTransferService.resources = app.resources
        app.transfers {
            app.startService(WebTransferService::class.java)
        }
        for (mime in listOf("text/html", "application/xhtml+xml")) {
            app.factory(
                FactoryBinding(
                    mime = mime,
                    bind = { world: FileWorld ->
                        WebFactory(world, app.text("open_with_browser"))
                    },
                ),
            )
        }
        app.binding(BrowserHost::class.java, AddonBrowserHost(app))
        app.backup(BrowserBackup)
        app.clearData {
            for (name in listOf("search_settings", "adblock_settings", "userscript_settings")) {
                context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
            java.io.File(context.filesDir, "userscripts").deleteRecursively()
            java.io.File(context.filesDir, "adblock").deleteRecursively()
            android.webkit.WebStorage.getInstance().deleteAllData()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
        }
        app.lifecycle(
            start = { AdBlockEngine.install(context, app.scope) },
            stop = {
                app.stopService(WebTransferService::class.java)
                AdBlockEngine.clear()
            },
        )
        BrowserSiteData.bookmarks = app.require(BookmarkAccess::class.java)
        app.category("browse", { app.text("settings_browse") }, priority = 600)
        app.settingsAction(
            "browse",
            settingsAction(
                app,
                SearchEngineSettingsActivity::class.java,
                title = { app.text("settings_search_engine") },
                description = { SearchEngines.current(context).label },
            ),
            priority = 600,
        )
        app.config(
            "browse",
            ConfigField(
                "search_suggestions",
                ConfigType.TOGGLE,
                { app.text("settings_search_suggestions") },
                { app.text("settings_search_suggestions_desc") },
                SearchSettings.suggestionsEnabled(context).toString(),
                priority = 500,
            ),
        )
        app.settingsAction(
            "browse",
            settingsAction(
                app,
                AdBlockSettingsActivity::class.java,
                title = { app.text("settings_adblock") },
                description = {
                    app.text(if (AdBlockSettings.isEnabled(context)) "adblock_enabled" else "adblock_disabled")
                },
            ),
            priority = 400,
        )
        app.settingsAction(
            "browse",
            settingsAction(
                app,
                UserScriptSettingsActivity::class.java,
                title = { app.text("settings_userscripts") },
                description = { app.text("userscripts_count", UserScriptStore.count(context)) },
            ),
            priority = 300,
        )
        app.settingsAction(
            "browse",
            settingsAction(
                app,
                SiteDataActivity::class.java,
                title = { app.text("settings_site_data") },
                description = { app.text("settings_site_data_desc") },
            ),
            priority = 200,
        )
        app.settingsAction(
            "browse",
            settingsAction(
                app,
                ClearSiteDataActivity::class.java,
                title = { app.text("settings_clear_data") },
                description = { app.text("settings_clear_data_desc") },
            ),
            priority = 100,
        )
    }

    private fun settingsAction(
        app: App,
        activity: Class<*>,
        title: () -> String,
        description: () -> String,
    ) = object : Action, DescribedAction {
        override val id: String = "browser.${activity.simpleName}"
        override val label: String get() = title()
        override val description: String get() = description()
        override fun state(context: ActionContext) = ActionState()
        override suspend fun invoke(context: ActionContext): Result<Unit> = runCatching {
            app.startActivity(context.context, activity).getOrThrow()
        }
    }

    private class AddonBrowserHost(private val app: App) : BrowserHost {
        override fun likelyPage(address: String): Boolean = WebPagePolicy.likelyPage(address)

        override fun verdict(mime: String?, name: String?): BrowserPageVerdict =
            WebPagePolicy.verdict(mime, name)

        override fun shouldBlock(
            context: android.content.Context,
            url: String,
            sourceUrl: String,
            requestType: String,
            method: String,
        ): Boolean = AdBlockEngine.shouldBlock(context, url, sourceUrl, requestType, method)

        override fun refreshUserScripts(context: android.content.Context) =
            UserScriptEngine.refreshIfChanged(context)

        override fun attachUserScripts(
            context: android.content.Context,
            view: WebView,
            onOpenUrl: (String) -> Unit,
        ): UserScriptSession? {
            val attached = UserScriptInjector.attach(context, app.assets, view, onOpenUrl)
                ?: return null
            return object : UserScriptSession {
                override fun onPageStarted() = attached.onPageStarted()
                override fun detach() = attached.detach()
            }
        }

    }

}
