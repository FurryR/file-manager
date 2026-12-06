package io.furryr.file.agent

import android.content.Context
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.furryr.file.addon.api.AddonThemed

private const val SETTINGS_PREFS = "settings"

@Composable
internal fun AgentTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
        .getBoolean("dark_theme", true)
    AddonThemed(dark, content)
}

@Composable
internal fun AgentBackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
    }
}

internal fun Throwable.agentErrorText(): String = message ?: javaClass.simpleName
