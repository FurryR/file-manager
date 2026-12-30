package io.furryr.addon.terminal

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigFileStorage
import io.furryr.file.addon.ConfigOption
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.api.TerminalApi
import io.furryr.addon.terminal.TerminalSchemeStore
import io.furryr.file.addon.api.TerminalSpawnSpec
import io.furryr.file.addon.api.TerminalTab
import io.furryr.file.terminal.SessionManager
import io.furryr.file.terminal.TerminalStrings
import io.furryr.file.terminal.TermuxTerminalTab
import io.furryr.addon.container.api.ContainerApi

/**
 * The terminal as an addon.
 *
 * It contributes one backend: Termux's PTY surface. The tab list, the sheet,
 * the drawer and the extra-key row belong to the shell, so this addon never
 * draws a layout and never touches a drawer.
 */
class TerminalAddon : Addon {
    override fun register(app: App) {
        TerminalStrings.resources = app.resources
        TerminalStrings.packageName = app.addonId
        TerminalStrings.hostResources = app.context.resources
        TerminalStrings.hostPackageName = app.context.packageName
        app.terminal(Api(app.require(ContainerApi::class.java)))
        app.onClose { SessionManager.destroyAll() }
        app.runtime(object : io.furryr.file.addon.api.RuntimeWork {
            override val count: Int
                get() = SessionManager.getAllSessions().size
            override fun summary(count: Int): String = app.text("terminal_runtime_summary", count)
            override fun stop() = SessionManager.destroyAll()
            override fun addChangeListener(listener: () -> Unit) =
                SessionManager.addSessionChangeListener(listener)
            override fun removeChangeListener(listener: () -> Unit) =
                SessionManager.removeSessionChangeListener(listener)
        })
        val prefs = app.context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        app.category("terminal", { app.text("terminal_settings_category") }, priority = 200)
        app.config(
            "terminal",
            ConfigField(
                "terminal_font_size",
                ConfigType.INTEGER,
                { app.text("terminal_settings_font_size") },
                { app.text("terminal_settings_font_size_desc") },
                prefs.getInt("terminal_font_size", 9).toString(),
                min = 8,
                max = 128,
                priority = 200,
            ),
            onChange = { _, value ->
                val size = (value?.toIntOrNull() ?: 9).coerceIn(8, 128)
                prefs.edit().putInt("terminal_font_size", size).apply()
            },
        )
        app.config(
            "terminal",
            ConfigField(
                "terminal_font",
                ConfigType.FILE,
                { app.text("terminal_settings_font") },
                { app.text("terminal_settings_font_desc") },
                prefs.getString("terminal_font", ""),
                mimeTypes = listOf("font/ttf", "font/otf", "font/collection"),
                fileStorage = ConfigFileStorage("fonts/terminal") { android.graphics.Typeface.createFromFile(it) },
                priority = 300,
            ),
        )
        app.settingsAction(
            "terminal",
            object : io.furryr.file.addon.Action, io.furryr.file.addon.DescribedAction {
                override val id: String = "terminal.colorScheme"
                override val label: String get() = app.text("terminal_settings_color_scheme")
                override val description: String
                    get() = TerminalSchemeStore.current(app.context).displayName
                override fun state(context: io.furryr.file.addon.ActionContext) =
                    io.furryr.file.addon.ActionState()
                override suspend fun invoke(context: io.furryr.file.addon.ActionContext): Result<Unit> =
                    app.startActivity(context.context, TerminalColorSchemeActivity::class.java)
            },
            priority = 100,
        )
    }

    private class Api(private val containers: ContainerApi) : TerminalApi {
        override fun newTab(spec: TerminalSpawnSpec): TerminalTab = TermuxTerminalTab.start(
            spec.context,
            spec.label,
            spec.provider,
            spec.cwd,
            vfs = spec.vfs,
            containers = containers,
            create = spec.create,
        )

        override fun hasSessions(): Boolean = SessionManager.getAllSessions().isNotEmpty()

        override fun sessionCount(): Int = SessionManager.getAllSessions().size

        override fun destroyAllSessions() = SessionManager.destroyAll()

        override fun destroyContainerSessions(containerName: String) =
            SessionManager.destroyContainerSessions(containerName)

        override fun addSessionChangeListener(listener: () -> Unit) =
            SessionManager.addSessionChangeListener(listener)

        override fun removeSessionChangeListener(listener: () -> Unit) =
            SessionManager.removeSessionChangeListener(listener)

        override fun trackTerminalTarget(sessionId: String, target: String): java.io.Closeable =
            SessionManager.trackTerminalTarget(sessionId, target)
    }
}
