package io.furryr.addon.terminal

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.AddonActivity
import io.furryr.file.addon.api.AddonThemed
import io.furryr.file.addon.api.FolderIcons
import io.furryr.addon.terminal.R
import io.furryr.file.terminal.TerminalIcons

/** Terminal colour schemes: built-in presets plus user-defined palettes. */
class TerminalColorSchemeActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            AddonThemed(darkTheme = prefs.getBoolean("dark_theme", true)) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    TerminalColorSchemePage(onBack = { finish() })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TerminalColorSchemePage(onBack: () -> Unit) {
    val context = LocalContext.current
    var schemes by remember { mutableStateOf(TerminalSchemeStore.schemes(context)) }
    var selectedId by remember { mutableStateOf(TerminalSchemeStore.current(context).id) }
    var editing by remember { mutableStateOf<TerminalColorScheme?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TerminalColorScheme?>(null) }

    fun refresh() {
        schemes = TerminalSchemeStore.schemes(context)
        selectedId = TerminalSchemeStore.current(context).id
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.terminal_scheme_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(TerminalIcons.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        editing = null
                        editorOpen = true
                    }) {
                        Icon(TerminalIcons.Add, contentDescription = stringResource(R.string.terminal_scheme_add))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
        ) {
            SectionHeader(stringResource(R.string.terminal_scheme_builtin))
            for (scheme in schemes.filterNot { it.custom }) {
                SchemeRow(
                    scheme = scheme,
                    selected = scheme.id == selectedId,
                    onSelect = {
                        TerminalSchemeStore.select(context, scheme.id)
                        selectedId = scheme.id
                    },
                )
            }
            SectionHeader(stringResource(R.string.terminal_scheme_custom))
            val customs = schemes.filter { it.custom }
            if (customs.isEmpty()) {
                Text(
                    text = stringResource(R.string.terminal_scheme_no_custom),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            for (scheme in customs) {
                SchemeRow(
                    scheme = scheme,
                    selected = scheme.id == selectedId,
                    onSelect = {
                        TerminalSchemeStore.select(context, scheme.id)
                        selectedId = scheme.id
                    },
                    onEdit = {
                        editing = scheme
                        editorOpen = true
                    },
                    onDelete = { deleting = scheme },
                )
            }
        }
    }

    if (editorOpen) {
        SchemeEditorDialog(
            initial = editing,
            fallback = TerminalSchemeStore.current(context).palette,
            onDismiss = { editorOpen = false },
            onSave = { scheme ->
                val id = TerminalSchemeStore.saveCustom(context, scheme)
                TerminalSchemeStore.select(context, id)
                refresh()
                editorOpen = false
            },
        )
    }

    deleting?.let { scheme ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.terminal_scheme_delete)) },
            text = { Text(stringResource(R.string.terminal_scheme_delete_confirm, scheme.displayName)) },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    TerminalSchemeStore.deleteCustom(context, scheme.id)
                    deleting = null
                    refresh()
                }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun SchemeRow(
    scheme: TerminalColorScheme,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
            Text(
                text = scheme.displayName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            PaletteSwatches(scheme)
        }
        if (onEdit != null && onDelete != null) {
            IconButton(onClick = onEdit) {
                Icon(
                    FolderIcons.DriveFileRenameOutline,
                    contentDescription = stringResource(R.string.terminal_scheme_edit),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    FolderIcons.Delete,
                    contentDescription = stringResource(R.string.terminal_scheme_delete),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PaletteSwatches(scheme: TerminalColorScheme) {
    val palette = scheme.palette
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 22.dp, height = 10.dp)
                .background(Color(palette.background), RoundedCornerShape(2.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
        )
        for (index in 0 until 16) {
            Box(
                Modifier
                    .size(8.dp)
                    .background(Color(palette.ansi.getOrElse(index) { 0 })),
            )
        }
        Box(
            Modifier
                .size(width = 10.dp, height = 10.dp)
                .background(Color(palette.foreground), RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun SchemeEditorDialog(
    initial: TerminalColorScheme?,
    fallback: TerminalPalette,
    onDismiss: () -> Unit,
    onSave: (TerminalColorScheme) -> Unit,
) {
    val palette = initial?.palette ?: TerminalPalette(
        fallback.ansi.copyOf(16),
        fallback.foreground,
        fallback.background,
        fallback.cursor,
    )
    var name by remember(initial) { mutableStateOf(initial?.displayName.orEmpty()) }
    var background by remember(initial) { mutableStateOf(TerminalSchemeStore.formatColor(palette.background)) }
    var foreground by remember(initial) { mutableStateOf(TerminalSchemeStore.formatColor(palette.foreground)) }
    var cursor by remember(initial) { mutableStateOf(TerminalSchemeStore.formatColor(palette.cursor)) }
    var ansi by remember(initial) {
        mutableStateOf((0 until 16).map { TerminalSchemeStore.formatColor(palette.ansi.getOrElse(it) { 0xFFFFFFFF.toInt() }) })
    }
    var error by remember { mutableStateOf<String?>(null) }
    val nameRequired = stringResource(R.string.terminal_scheme_name_required)
    val invalidColor = stringResource(R.string.terminal_scheme_invalid_color)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(
                if (initial == null) R.string.terminal_scheme_add else R.string.terminal_scheme_edit,
            ))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.terminal_scheme_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = background,
                    onValueChange = { background = it },
                    label = { Text(stringResource(R.string.terminal_scheme_background)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = foreground,
                    onValueChange = { foreground = it },
                    label = { Text(stringResource(R.string.terminal_scheme_foreground)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cursor,
                    onValueChange = { cursor = it },
                    label = { Text(stringResource(R.string.terminal_scheme_cursor)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                for (index in 0 until 16) {
                    OutlinedTextField(
                        value = ansi[index],
                        onValueChange = { value ->
                            ansi = ansi.toMutableList().also { it[index] = value }
                        },
                        label = { Text(stringResource(R.string.terminal_scheme_ansi, index)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = name.trim()
                val bg = TerminalSchemeStore.parseColor(background)
                val fg = TerminalSchemeStore.parseColor(foreground)
                val cur = TerminalSchemeStore.parseColor(cursor)
                val colors = ansi.map { TerminalSchemeStore.parseColor(it) }
                error = when {
                    trimmed.isEmpty() -> nameRequired
                    bg == null || fg == null || cur == null || colors.any { it == null } -> invalidColor
                    else -> null
                }
                if (error == null) {
                    onSave(
                        TerminalColorScheme(
                            id = initial?.id ?: "",
                            displayName = trimmed,
                            palette = TerminalPalette(
                                colors.map { it!! }.toIntArray(),
                                fg!!, bg!!, cur!!,
                            ),
                            custom = true,
                        ),
                    )
                }
            }) { Text(stringResource(R.string.terminal_scheme_save)) }
        },
    )
}
