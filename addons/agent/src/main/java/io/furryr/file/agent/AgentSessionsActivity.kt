package io.furryr.file.agent

import android.os.Bundle
import android.text.format.DateUtils
import io.furryr.file.addon.AddonActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.addon.agent.R

class AgentSessionsActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AgentTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SessionsPage(onBack = { finish() })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var loaded by remember { mutableStateOf(runCatching { AgentSettings.sessions(context) }) }
    val sessions = loaded.getOrDefault(emptyList())
    var viewing by remember { mutableStateOf<AgentSettings.SessionInfo?>(null) }
    var renaming by remember { mutableStateOf<AgentSettings.SessionInfo?>(null) }

    fun reload() {
        loaded = runCatching { AgentSettings.sessions(context) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.agent_sessions)) },
                navigationIcon = { AgentBackButton(onBack) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            val loadError = loaded.exceptionOrNull()
            if (loadError != null) {
                Text(
                    loadError.agentErrorText(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
            } else if (sessions.isEmpty()) {
                Text(
                    stringResource(R.string.agent_sessions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            for (session in sessions) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(session.title, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${session.messageCount} ${stringResource(R.string.agent_session_messages)} · " +
                                DateUtils.getRelativeTimeSpanString(session.updatedAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { viewing = session }) {
                        Text(stringResource(R.string.agent_session_view))
                    }
                    TextButton(onClick = { renaming = session }) {
                        Text(stringResource(R.string.agent_session_rename))
                    }
                    TextButton(
                        onClick = {
                            AgentSettings.deleteSession(context, session.id)
                            reload()
                        },
                    ) {
                        Text(stringResource(R.string.agent_session_delete))
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }

    viewing?.let { session ->
        SessionViewDialog(session = session, onDismiss = { viewing = null })
    }
    renaming?.let { session ->
        RenameDialog(
            session = session,
            onDismiss = { renaming = null },
            onSave = { title ->
                runCatching { AgentSettings.renameSession(context, session.id, title) }
                    .onSuccess {
                        renaming = null
                        reload()
                    }
                    .onFailure { error ->
                        android.widget.Toast.makeText(
                            context, error.agentErrorText(), android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
            },
        )
    }
}

@Composable
private fun SessionViewDialog(
    session: AgentSettings.SessionInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val loaded = remember(session.id) { runCatching { AgentSettings.sessionMessages(context, session.id) } }
    val messages = loaded.getOrDefault(emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(session.title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                val loadError = loaded.exceptionOrNull()
                if (loadError != null) {
                    Text(loadError.agentErrorText(), color = MaterialTheme.colorScheme.error)
                } else if (messages.isEmpty()) {
                    Text(stringResource(R.string.agent_sessions_empty))
                }
                for (message in messages) {
                    Text(
                        message.role.replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(message.content, style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.confirm)) }
        },
    )
}

@Composable
private fun RenameDialog(
    session: AgentSettings.SessionInfo,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var title by remember { mutableStateOf(session.title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.agent_session_rename_title)) },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                label = { Text(stringResource(R.string.agent_session_title)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = { onSave(title) },
            ) { Text(stringResource(R.string.confirm)) }
        },
    )
}
