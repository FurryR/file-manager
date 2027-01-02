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
import io.furryr.file.addon.api.HostPages
import io.furryr.addon.browser.api.BrowserApi
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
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
import io.furryr.addon.browser.http.WebTransfers
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.provider.ProviderSchemes
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * HTTP(S) resources, HTML, live URLs and browser-owned services: the WebView
 * renderer, DevTools, transfers, ad blocking and userscripts.
 */
class BrowserAddon : Addon {
    override fun register(app: App) {
        val context = app.context
        app.export(BrowserApi::class.java, object : BrowserApi {
            override fun openUrl(
                context: android.content.Context,
                url: String,
                newTab: Boolean,
            ): Result<Unit> = runCatching {
                val scheme = android.net.Uri.parse(url).scheme?.lowercase()
                require(scheme == "http" || scheme == "https") { "Unsupported URL: $url" }
                HostPages.open(context, url, newTab = newTab)
            }
        })
        app.search(BrowserSearchProvider(context))
        BrowserStrings.resources = app.resources
        BrowserStrings.packageName = app.addonId
        BrowserStrings.assets = app.assets
        WebLabels.resources = app.resources
        val store = app.require(LocationStore::class.java)
        app.drawerSection("network", { app.text("drawer_group_network") }, order = 20)
        app.actions("drawer.tools", object : Action, DescribedAction {
            override val id: String = "browser.downloads"
            override val label: String get() = app.text("downloads_title")
            override val icon = PageIcon.Vector(Icons.Filled.Download)
            override val description: String? get() = app.text("downloads_desc")
            override fun state(context: ActionContext) = ActionState()
            override suspend fun invoke(context: ActionContext): Result<Unit> =
                app.startActivity(context.context, DownloadsActivity::class.java)
        })
        app.world { files ->
            val provider = HttpProvider(
                webSchemes = ProviderSchemes.web,
                store = store,
                text = { key -> app.text(key) },
                cacheDir = app.context.cacheDir,
            )
            for (scheme in provider.schemes) files.vfs.register(scheme, provider)
        }
        WebTransferService.app = app
        WebTransferService.resources = app.resources
        WebTransfers.setThreads(
            (app.configValue("download_threads") ?: "4").toIntOrNull() ?: 4,
        )
        WebTransfers.setFiles(
            (app.configValue("download_files") ?: "3").toIntOrNull() ?: 3,
        )
        WebTransfers.startService = {
            app.startService(WebTransferService::class.java)
        }
        for (mime in listOf("text/html", "application/xhtml+xml")) {
            app.fileIcon(
                FileIconBinding(
                    mime = mime,
                    icon = FolderIcons.Code,
                    tint = FileIconTint.Secondary,
                ),
            )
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
            BrowserDatabase.reset()
            AdBlockEngine.clear()
            AdBlockSettings.engineCache(context).delete()
            java.io.File(context.cacheDir, "http-blocks").deleteRecursively()
            context.getSharedPreferences("search_settings", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit()
            java.io.File(context.filesDir, "userscripts").deleteRecursively()
            java.io.File(context.filesDir, "adblock").deleteRecursively()
            android.webkit.WebStorage.getInstance().deleteAllData()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            io.furryr.file.render.WebDialogGuards.clear()
        }
        val application = context.applicationContext ?: context
        var trimCallbacks: ComponentCallbacks2? = null
        app.lifecycle(
            start = {
                AdBlockEngine.attach(app.scope)
                val callbacks = object : ComponentCallbacks2 {
                    @Suppress("DEPRECATION")
                    override fun onTrimMemory(level: Int) {
                        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                            AdBlockEngine.clear()
                            AdBlockEngine.resetAttempt()
                        }
                    }

                    override fun onLowMemory() {
                        AdBlockEngine.clear()
                        AdBlockEngine.resetAttempt()
                    }

                    override fun onConfigurationChanged(newConfig: Configuration) = Unit
                }
                withContext(Dispatchers.Main.immediate) {
                    trimCallbacks?.let(application::unregisterComponentCallbacks)
                    trimCallbacks = callbacks
                    application.registerComponentCallbacks(callbacks)
                }
            },
            stop = {
                withContext(Dispatchers.Main.immediate) {
                    trimCallbacks?.let(application::unregisterComponentCallbacks)
                    trimCallbacks = null
                }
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
        app.config(
            "browse",
            ConfigField(
                "download_threads",
                ConfigType.INTEGER,
                { app.text("settings_download_threads") },
                { app.text("settings_download_threads_desc") },
                "4",
                min = 1,
                max = 16,
                priority = 450,
            ),
            onChange = { _, value ->
                WebTransfers.setThreads(value?.toIntOrNull() ?: 4)
            },
        )
        app.config(
            "browse",
            ConfigField(
                "download_files",
                ConfigType.INTEGER,
                { app.text("settings_download_files") },
                { app.text("settings_download_files_desc") },
                "3",
                min = 1,
                max = 8,
                priority = 440,
            ),
            onChange = { _, value ->
                WebTransfers.setFiles(value?.toIntOrNull() ?: 3)
            },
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
