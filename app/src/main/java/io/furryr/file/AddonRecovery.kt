package io.furryr.file

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.addon.api.FileWorlds
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.screens.AddonsActivity

/** A host-only entrance, including when no addon code or catalog can be loaded. */
@Composable
internal fun AddonShell(worldId: String?, content: @Composable (AppWorld) -> Unit) {
    val world = FileWorlds.snapshot().firstOrNull { it.id == worldId }
    val runtime = if (AddonHost.isInstalled) AddonHost.runtime else null
    val startupFailure = AddonHost.startupFailure
    val startupFailures = runtime?.startupFailures.orEmpty()
    val failed = startupFailure != null || startupFailures.isNotEmpty()
    val addonErrorCount = remember(startupFailures) {
        startupFailures.asSequence().map { it.addonId }.filter { it != "host" }.toSet().size
    }
    val shellRevision = AddonHost.shellRevision
    val recoveryKey = remember(startupFailure, startupFailures, shellRevision) {
        arrayListOf(
            shellRevision.toString(),
            startupFailure?.javaClass?.name.orEmpty(), startupFailure?.message.orEmpty(),
        ).apply {
            startupFailures.sortedWith(compareBy({ it.addonId }, { it.reason })).forEach {
                add(it.addonId)
                add(it.reason)
            }
        }
    }
    var dismissedRecoveryKey by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    LaunchedEffect(failed) {
        if (!failed) dismissedRecoveryKey = null
    }
    Column(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = failed && dismissedRecoveryKey != recoveryKey,
            enter = expandVertically(
                animationSpec = tween(220),
                expandFrom = Alignment.Top,
            ) + fadeIn(tween(220)),
            exit = shrinkVertically(
                animationSpec = tween(220),
                shrinkTowards = Alignment.Top,
            ) + fadeOut(tween(180)),
        ) {
            AddonRecovery(addonErrorCount, onDismiss = { dismissedRecoveryKey = recoveryKey })
        }
        if (world != null && !AddonHost.frozen && AddonHost.isInstalled && AddonHost.startupFailure == null) {
            key(world, AddonHost.shellRevision) {
                Box(Modifier.weight(1f)) { content(world) }
            }
        } else if (!failed) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun AddonRecovery(addonErrorCount: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.error,
        contentColor = MaterialTheme.colorScheme.onError,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
            context.startActivity(Intent(context, AddonsActivity::class.java))
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    addonErrorCount > 0 -> stringResource(R.string.addon_error_banner, addonErrorCount)
                    else -> stringResource(R.string.addon_startup_failed_banner)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(16.dp),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.addon_close))
            }
        }
    }
}
