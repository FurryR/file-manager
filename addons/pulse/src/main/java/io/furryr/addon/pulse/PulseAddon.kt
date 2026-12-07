package io.furryr.addon.pulse

import android.content.Context
import android.content.pm.PackageManager
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.addon.pulse.api.PulseApi
import java.io.File

/**
 * The resident PulseAudio host.
 *
 * The addon owns the app-side listener (`UdsFdServer`), the private-process
 * service body, the embedded core and its settings. The app and containers
 * only see [PulseApi].
 */
class PulseAddon : Addon {
    override fun register(app: App) {
        app.export(PulseApi::class.java, Api)
        val prefs = app.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        app.lifecycle(
            start = {
                PulseManager.configure(
                    prefs.getBoolean("pulse_enabled", true),
                    prefs.getBoolean("pulse_mic_enabled", false),
                    prefs.getInt("pulse_buffer_ms", PulseApi.DEFAULT_BUFFER_MS)
                        .coerceIn(PulseApi.MIN_BUFFER_MS, PulseApi.MAX_BUFFER_MS),
                )
                PulseManager.ensureResident(app.context)
            },
            stop = { PulseManager.close() },
        )
        PulseManager.serviceIntent = { app.serviceIntent(PulseService::class.java) }
        app.category("container", { app.text("pulse_settings_category") }, priority = 400)
        app.config(
            "container",
            ConfigField(
                "pulse_enabled",
                ConfigType.TOGGLE,
                { app.text("pulse_settings_enabled") },
                { app.text("pulse_settings_enabled_desc") },
                prefs.getBoolean("pulse_enabled", true).toString(),
                priority = 600,
            ),
            onChange = { owner, value ->
                val enabled = value != "false"
                prefs.edit().putBoolean("pulse_enabled", enabled).apply()
                PulseManager.setEnabled(owner.context, enabled)
            },
        )
        app.config(
            "container",
            ConfigField(
                "pulse_mic_enabled",
                ConfigType.TOGGLE,
                { app.text("pulse_settings_mic") },
                { app.text("pulse_settings_mic_desc") },
                prefs.getBoolean("pulse_mic_enabled", false).toString(),
                priority = 500,
            ),
            onChange = { owner, value ->
                val enabled = value == "true"
                if (enabled && owner.context.checkSelfPermission(
                        android.Manifest.permission.RECORD_AUDIO,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    (owner.context as? android.app.Activity)?.requestPermissions(
                        arrayOf(android.Manifest.permission.RECORD_AUDIO), 200,
                    )
                }
                prefs.edit().putBoolean("pulse_mic_enabled", enabled).apply()
                PulseManager.setMicEnabled(enabled)
            },
        )
        app.config(
            "container",
            ConfigField(
                "pulse_buffer_ms",
                ConfigType.INTEGER,
                { app.text("pulse_settings_buffer") },
                null,
                prefs.getInt("pulse_buffer_ms", PulseApi.DEFAULT_BUFFER_MS).toString(),
                min = PulseApi.MIN_BUFFER_MS.toLong(),
                max = PulseApi.MAX_BUFFER_MS.toLong(),
                unit = "ms",
                priority = 400,
            ),
            onChange = { owner, value ->
                val ms = (value?.toIntOrNull() ?: PulseApi.DEFAULT_BUFFER_MS)
                    .coerceIn(PulseApi.MIN_BUFFER_MS, PulseApi.MAX_BUFFER_MS)
                prefs.edit().putInt("pulse_buffer_ms", ms).apply()
                PulseManager.setBufferMs(ms)
            },
        )
    }

    private object Api : PulseApi {
        override fun configure(enabled: Boolean, micEnabled: Boolean, bufferMs: Int) =
            PulseManager.configure(enabled, micEnabled, bufferMs)

        override fun isEnabled(): Boolean = PulseManager.isEnabled()

        override fun isMicEnabled(): Boolean = PulseManager.isMicEnabled()

        override fun bufferMs(): Int = PulseManager.bufferMs()

        override fun setEnabled(context: Context, value: Boolean) =
            PulseManager.setEnabled(context, value)

        override fun setMicEnabled(value: Boolean) = PulseManager.setMicEnabled(value)

        override fun setBufferMs(value: Int) = PulseManager.setBufferMs(value)

        override fun ensureResident(context: Context) = PulseManager.ensureResident(context)

        override fun ensureHost(context: Context) = PulseManager.ensureHost(context)

        override fun socketDir(context: Context): File = PulseManager.socketDir(context)

        override fun socketPath(context: Context): File = PulseManager.socketPath(context)

        override fun environment(): Map<String, String> = PulseManager.environment()
    }
}
