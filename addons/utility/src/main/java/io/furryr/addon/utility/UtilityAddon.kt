package io.furryr.addon.utility

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import io.furryr.addon.browser.api.BrowserApi
import io.furryr.addon.folder.api.FolderApi
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.TerminalUtilityHost
import io.furryr.addon.utility.api.UtilityApi
import java.io.File

/**
 * The `run0`/`here` and Termux-style shell clients, shipped as this addon's
 * payload.
 *
 * The runtime extracts `assets/lib/<abi>/` once per version; this addon marks
 * the files executable and publishes the directory, and the daemon links the
 * names into the PATH directory every shell inherits. It also installs the
 * clipboard/open host callbacks; folder and browser navigation are optional
 * integrations resolved through their own APIs when those addons are active.
 */
class UtilityAddon : Addon {
    override fun register(app: App) {
        // Capture this addon's native directory while `register` owns the
        // identity: `App.nativeDir()` resolves against the current owner, which
        // is the last addon by the time the exported API is called.
        val nativeDir = app.nativeDir()
        val api = object : UtilityApi {
            override fun binaryDir(): String? {
                val dir = nativeDir ?: return null
                for (name in NAMES) {
                    val file = File(dir, name)
                    if (file.exists()) file.setExecutable(true, true)
                }
                return dir.absolutePath
            }
        }
        app.export(UtilityApi::class.java, api)
        app.onClose { cleanupBinaries(app.context) }

        val context = app.context
        TerminalUtilityHost.clipboardGet = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = clipboard?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(context)?.toString()
            } else {
                null
            }
        }
        TerminalUtilityHost.clipboardSet = { text ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("termux", text))
        }
        TerminalUtilityHost.openUrl = { url, newTab ->
            runCatching { app.api(BrowserApi::class.java) }.getOrNull()?.openUrl(context, url, newTab)
                ?: Result.failure(IllegalStateException("Browser addon is not enabled"))
        }
        TerminalUtilityHost.openPath = { address, directory ->
            runCatching { app.api(FolderApi::class.java) }.getOrNull()
                ?.open(context, address, reveal = !directory)
                ?: Result.failure(IllegalStateException("Folder addon is not enabled"))
        }
    }

    private fun cleanupBinaries(context: Context) {
        val dir = File(context.filesDir, "bin")
        (NAMES + "xdg-open").forEach { File(dir, it).delete() }
        runCatching {
            if (dir.isDirectory && dir.listFiles()?.isEmpty() == true) dir.delete()
        }
    }

    private companion object {
        val NAMES = listOf(
            "run0", "here",
            "termux-clipboard-get", "termux-clipboard-set",
            "termux-open", "termux-open-url",
        )
    }
}
