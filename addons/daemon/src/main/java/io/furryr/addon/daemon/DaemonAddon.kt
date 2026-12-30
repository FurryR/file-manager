package io.furryr.addon.daemon

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.api.TerminalAccess
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.utility.api.UtilityApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DaemonAddon : Addon {
    override fun register(app: App) {
        DaemonManager.utilityBinaryDir = {
            try {
                app.api(UtilityApi::class.java)?.binaryDir()
            } catch (_: ClassNotFoundException) {
                null
            } catch (_: NoClassDefFoundError) {
                null
            }
        }
        val daemon = DaemonAdapter(app.context, app.scope)
        val binary = app.nativeDir()?.resolve("libfiledaemon.so")?.takeIf { it.isFile }
        app.runtime(object : io.furryr.file.addon.api.RuntimeWork {
            override val count: Int
                get() = daemon.connectedNamedCount()
            override fun summary(count: Int): String = app.text("daemon_runtime_summary", count)
            override fun stop() = daemon.closeNamedConnections()
            override fun addChangeListener(listener: () -> Unit) = daemon.addNamedChangeListener(listener)
            override fun removeChangeListener(listener: () -> Unit) = daemon.removeNamedChangeListener(listener)
        })
        val prefs = app.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        app.lifecycle(
            start = {
                daemon.install(binary)
                daemon.configure(
                    rootEnabled = prefs.getBoolean("root_enabled", false),
                    shellEnabled = prefs.getBoolean("shell_enabled", false),
                    suPath = prefs.getString("su_path", "") ?: "",
                    unlimitMemory = prefs.getBoolean("unlimit_memory", true),
                )
            },
            stop = { daemon.close() },
        )
        registerPermissionLifecycle(app, daemon, prefs)
        registerStartupSettings(app, daemon, prefs)
        app.lifecycle(
            start = {
                io.furryr.addon.daemon.api.HubActions.locationTargets = {
                    io.furryr.file.addon.api.FileWorlds.app()?.locationTargets?.invoke().orEmpty().map {
                        io.furryr.addon.daemon.api.HubLocation(it.kind, it.label, it.root)
                    }
                }
            },
            stop = { io.furryr.addon.daemon.api.HubActions.locationTargets = null },
        )
        app.export(DaemonApi::class.java, daemon)
    }

    /**
     * The daemon owns launch mode, the su path and its Shizuku permission. The
     * shell only renders the declared fields; nothing about this state lives in
     * the host module.
     */
    private fun registerStartupSettings(app: App, daemon: DaemonApi, prefs: SharedPreferences) {
        app.category("startup", { app.text("startup") }, priority = 500)
        app.config(
            "startup",
            ConfigField(
                "unlimit_memory",
                ConfigType.TOGGLE,
                { app.text("unlimit_memory") },
                { app.text("unlimit_memory_desc") },
                prefs.getBoolean("unlimit_memory", true).toString(),
                priority = 400,
            ),
            onChange = { owner, value ->
                val enabled = value == "true"
                prefs.edit().putBoolean("unlimit_memory", enabled).apply()
                withContext(Dispatchers.IO) { daemon.setUnlimitMemory(enabled) }
                if (enabled) warmUp(owner, daemon)
            },
        )
        app.config(
            "startup",
            ConfigField(
                "root_enabled",
                ConfigType.TOGGLE,
                { app.text("root_enabled") },
                { app.text("root_enabled_desc") },
                prefs.getBoolean("root_enabled", false).toString(),
                confirm = { owner -> closeTerminalsQuestion(owner) },
                priority = 300,
            ),
            onChange = { owner, value ->
                val enabled = value == "true"
                TerminalAccess.api?.destroyAllSessions()
                prefs.edit().putBoolean("root_enabled", enabled).apply()
                kotlinx.coroutines.withContext(Dispatchers.IO) { daemon.setRootEnabled(enabled) }
                warmUp(owner, daemon)
            },
        )
        app.config(
            "startup",
            ConfigField(
                "shell_enabled",
                ConfigType.TOGGLE,
                { app.text("shell_enabled") },
                { app.text("shell_enabled_desc") },
                prefs.getBoolean("shell_enabled", false).toString(),
                confirm = { owner -> closeTerminalsQuestion(owner) },
                priority = 200,
            ),
            onChange = { owner, value ->
                val enabled = value == "true"
                TerminalAccess.api?.destroyAllSessions()
                prefs.edit().putBoolean("shell_enabled", enabled).apply()
                kotlinx.coroutines.withContext(Dispatchers.IO) { daemon.setShellEnabled(enabled) }
                if (enabled && !daemon.hasShizukuPermission()) {
                    runCatching { rikka.shizuku.Shizuku.requestPermission(SHIZUKU_REQUEST_CODE) }
                }
                warmUp(owner, daemon)
            },
        )
        app.config(
            "startup",
            ConfigField(
                "su_path",
                ConfigType.TEXT,
                { app.text("custom_su") },
                { app.text("custom_su_desc") },
                prefs.getString("su_path", "").orEmpty(),
                confirm = { owner -> closeTerminalsQuestion(owner) },
                priority = 100,
            ),
            onChange = { owner, value ->
                val path = value.orEmpty()
                TerminalAccess.api?.destroyAllSessions()
                prefs.edit().putString("su_path", path).apply()
                kotlinx.coroutines.withContext(Dispatchers.IO) { daemon.setSuPath(path) }
                warmUp(owner, daemon)
            },
        )
    }

    private fun closeTerminalsQuestion(app: App): String? =
        if (TerminalAccess.api?.hasSessions() == true) {
            app.text("permission_change_close_terminals")
        } else {
            null
        }

    private fun warmUp(app: App, daemon: DaemonApi) {
        app.scope.launch(Dispatchers.IO) {
            daemon.ensureHost().onFailure { android.util.Log.e("DaemonAddon", "Cannot start host daemon", it) }
        }
    }

    private fun registerPermissionLifecycle(app: App, daemon: DaemonApi, prefs: SharedPreferences) {
        fun reconnectShell() {
            app.scope.launch(Dispatchers.IO) {
                if (prefs.getBoolean("shell_enabled", false) && !daemon.isRootAvailable()) {
                    daemon.reset()
                    daemon.ensureHost().onFailure {
                        android.util.Log.e("DaemonAddon", "Cannot reconnect host after Shizuku change", it)
                    }
                }
            }
        }
        val permission = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
                reconnectShell()
            }
        }
        val received = rikka.shizuku.Shizuku.OnBinderReceivedListener { reconnectShell() }
        val dead = rikka.shizuku.Shizuku.OnBinderDeadListener { reconnectShell() }
        app.lifecycle(
            start = {
                rikka.shizuku.Shizuku.addRequestPermissionResultListener(permission)
                rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(received)
                rikka.shizuku.Shizuku.addBinderDeadListener(dead)
            },
            stop = {
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permission)
                rikka.shizuku.Shizuku.removeBinderReceivedListener(received)
                rikka.shizuku.Shizuku.removeBinderDeadListener(dead)
            },
        )
    }

    private companion object {
        const val SHIZUKU_REQUEST_CODE = 100
    }
}
