package io.furryr.addon.container

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.AddonActivity
import io.furryr.file.addon.api.AddonThemed

/**
 * The progress dialog reached from the container-creation notification.
 *
 * [ContainerCreation] owns the pull; this activity only projects its state and
 * closes once the work finished and the user dismissed the result.
 */
class ContainerCreateActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(0f)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            AddonThemed(prefs.getBoolean("dark_theme", true)) {
                val state by ContainerCreation.current.collectAsState()
                if (state == null) {
                    LaunchedEffect(Unit) { finish() }
                } else {
                    CreationDialog(state!!) { finish() }
                }
            }
        }
    }
}

@Composable
private fun CreationDialog(state: ContainerCreation.State, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (state.done) onClose() },
        title = { Text(stringResource(R.string.wizard_create)) },
        text = {
            Column {
                Text(state.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    state.image,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                val error = state.error
                when {
                    error != null -> Text(
                        error,
                        color = MaterialTheme.colorScheme.error,
                    )
                    state.done -> Text(stringResource(R.string.wizard_create_done))
                    else -> {
                        val progress = state.progress
                        if (progress == null) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.wizard_creating))
                    }
                }
            }
        },
        dismissButton = {},
        confirmButton = {
            if (state.done) {
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.wizard_close))
                }
            }
        },
    )
}
