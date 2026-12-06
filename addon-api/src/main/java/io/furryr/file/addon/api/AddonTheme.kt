package io.furryr.file.addon.api

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Host theme bridge for addon screens.
 *
 * Addon settings used to live in the host and inherited its palette (including
 * the selected colour scheme and AMOLED black). They now run from addon APKs,
 * which cannot depend on `:app`; the host installs its theme here once and every
 * addon page renders through [AddonThemed] instead of a plain Material scheme.
 */
object AddonTheme {
    @Volatile
    var host: (@Composable (darkTheme: Boolean, content: @Composable () -> Unit) -> Unit)? = null
}

@Composable
fun AddonThemed(darkTheme: Boolean, content: @Composable () -> Unit) {
    val host = AddonTheme.host
    if (host != null) {
        host(darkTheme, content)
    } else {
        MaterialTheme(
            colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme(),
            content = content,
        )
    }
}
