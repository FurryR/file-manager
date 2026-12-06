package io.furryr.file.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Termux's terminal body: the shared surface, the extra-key row and the
 * per-tab failure/lost overlays. The tab commits this, so the shell never
 * draws terminal pixels.
 */
@Composable
internal fun TerminalSurfaceBody(
    tab: TerminalViewTab,
    enabled: Boolean,
    modifier: Modifier,
) {
    val current = tab.session
    val failure = tab.error
    // The surface is bound before the PTY exists. Focus it as soon as the
    // sheet is shown so the first tap only has to raise the IME instead of
    // racing the focus hand-off; a newly connected session asks for the IME
    // itself once it becomes usable.
    LaunchedEffect(tab, enabled, current) {
        if (!enabled) return@LaunchedEffect
        tab.inputState.requestFocus()
        if (current != null && !tab.connectionLost) tab.inputState.requestIme()
    }
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            TerminalViewComposable(
                session = current,
                modifier = Modifier.fillMaxSize(),
                enabled = enabled && current != null,
                inputState = tab.inputState,
            )
            if (current == null && failure != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            TerminalIcons.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            failure,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        if (!tab.connecting) {
                            TextButton(onClick = tab::retry, modifier = Modifier.padding(top = 4.dp)) {
                                Text(hostText("terminal_retry"))
                            }
                        }
                    }
                }
            }
            if (tab.connectionLost) {
                // Plain in-content overlay: the terminal drawer stays usable.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            TerminalIcons.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            hostText("terminal_connection_lost_title"),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        Text(
                            if (tab.remote) {
                                hostText("terminal_connection_lost")
                            } else {
                                hostText(
                                    "terminal_exited_abnormally",
                                    current?.exitStatus ?: -1,
                                )
                            },
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp),
                        )
                        TextButton(onClick = tab::requestClose, modifier = Modifier.padding(top = 4.dp)) {
                            Text(hostText("terminal_close"))
                        }
                    }
                }
            }
        }
        // The row stays in the layout while a session is connecting or has
        // been lost: hiding it would shrink the terminal and then move it
        // again once the session arrives.
        TerminalExtraKeys(
            inputState = tab.inputState,
            enabled = enabled && current != null && !tab.connectionLost,
            onOpenDrawer = tab::requestOpenDrawer,
        )
    }
}
