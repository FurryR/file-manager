package io.furryr.addon.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.ActionState
import io.furryr.file.addon.App
import io.furryr.file.addon.api.ClipboardAction
import io.furryr.file.addon.api.ClipboardEntry
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.runCatchingCancellable

internal data class CompressRequest(val name: String, val options: Compression)

internal class CompressAction(private val app: App) : Action {
    override val id = "compress"
    override val label get() = app.text("archive_compress")
    override val menuIcon get() = FolderIcons.Archive

    override fun state(context: ActionContext): ActionState {
        return ActionState(
            visible = context.renderer != null && context.selection.isNotEmpty(),
            enabled = context.selection.all { validName(it.name) },
        )
    }

    override suspend fun invoke(context: ActionContext) = runCatchingCancellable {
        val host = checkNotNull(context.renderer)
        val selected = context.selection
        check(selected.isNotEmpty())
        val first = selected.singleOrNull()
        val base = when (first) {
            is VFile -> first.name.substringBeforeLast('.').ifBlank { first.name }
            is VFolder -> first.name
            else -> context.folder?.name?.takeIf(::validName) ?: app.text("archive_default")
        }
        val request = host.popup<CompressRequest?> { resolve ->
            CompressDialog(app, base) { resolve(it) }
        } ?: return@runCatchingCancellable
        host.putOnClipboard(
            selected.map { ClipboardEntry(it, it.name) },
            ClipboardAction.COPY,
            CompressOperation(app, selected, request.name, request.options),
        )
    }
}

@Composable
private fun CompressDialog(
    app: App,
    base: String,
    resolve: (CompressRequest?) -> Unit,
) {
    var name by remember { mutableStateOf("$base.zip") }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var method by remember(format) { mutableStateOf(format.methods.first()) }
    var level by remember { mutableIntStateOf(5) }
    var password by remember { mutableStateOf("") }
    val tar = format == ArchiveFormat.TAR
    val invalid = when {
        !validName(name.trim()) -> app.text("archive_bad_name")
        format == ArchiveFormat.ZIP && (password.length > 99 || password.any { it.code !in 32..126 }) ->
            app.text("archive_zip_password")
        else -> null
    }
    val cancel = { resolve(null) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(app.text("archive_compress")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(app.text("archive_name")) })
                Choice(app.text("archive_format"), format, ArchiveFormat.entries.filter { it.canCreate },
                    { it.extension }) { next ->
                    val stem = if (name.endsWith(".${format.extension}", true)) name.substringBeforeLast('.') else name
                    name = "$stem.${next.extension}"
                    format = next
                }
                if (!tar) {
                    Choice(app.text("archive_level"), level, listOf(0, 1, 3, 5, 7, 9),
                        { if (it == 0) app.text("archive_store") else it.toString() }) { level = it }
                    if (level != 0) Choice(app.text("archive_method"), method, format.methods, { it }) { method = it }
                    PasswordField(app.text("archive_optional_password"), password) { password = it }
                }
                invalid?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = name.trim()
                    val filename = if (trimmed.endsWith(".${format.extension}", true)) trimmed
                    else "$trimmed.${format.extension}"
                    val options = Compression(format, if (tar) 0 else level, method, if (tar) "" else password)
                    resolve(CompressRequest(filename, options))
                },
                enabled = invalid == null,
            ) {
                Text(app.text("archive_compress"))
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(app.text("cancel")) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(
    label: String,
    selected: T,
    values: List<T>,
    text: (T) -> String,
    choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = text(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (value in values) {
                DropdownMenuItem(text = { Text(text(value)) }, onClick = {
                    open = false
                    choose(value)
                })
            }
        }
    }
}

@Composable
internal fun PasswordField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}
