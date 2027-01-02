package io.furryr.file.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.addon.api.location.LocationAdding
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.addon.api.location.LocationWizard
import io.furryr.file.core.FileProvider
import io.furryr.file.store.LocationDatabase
import io.furryr.file.ui.util.errorText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Add a location through whichever provider claims the typed address.
 *
 * The address is the input: a scheme or a path selects its provider's
 * [LocationWizard] and shows that form. Editing a form field writes the address
 * back through [LocationWizard.toAddress], so the one address line and the
 * protocol fields stay in step instead of listing every provider up front.
 */
@Composable
internal fun AddLocationDialog(
    providers: List<FileProvider>,
    onDismiss: () -> Unit,
    onCreated: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val supports = remember(providers) { providers.mapNotNull { it as? LocationSupport } }
    val additions = remember(providers) { providers.mapNotNull { it as? LocationAdding } }
    val wizards = remember(supports) {
        supports.mapNotNull { support ->
            support.locationWizard()?.let { support to it }
        }
    }
    var address by remember { mutableStateOf(TextFieldValue("")) }
    var protocolMenu by remember { mutableStateOf(false) }
    var selected by remember(wizards) { mutableStateOf<Pair<LocationSupport, LocationWizard>?>(null) }
    val values = remember(wizards) { mutableStateMapOf<String, String?>() }
    var error by remember(wizards) { mutableStateOf<String?>(null) }
    var saving by remember(wizards) { mutableStateOf(false) }

    // Only typed addresses are parsed back into fields. A form-generated
    // address must not reset names, partial ports or other in-progress edits.
    fun changeAddress(input: TextFieldValue) {
        address = input
        error = null
        val text = input.text
        if (hasProtocolHeader(text)) protocolMenu = false
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            selected = null
            values.clear()
            return
        }
        val hit = wizards.firstNotNullOfOrNull { (provider, wizard) ->
            wizard.fromAddress(trimmed)?.let { (provider to wizard) to it }
        }
        if (hit == null) {
            selected = null
            values.clear()
            return
        }
        if (selected?.second !== hit.first.second) {
            selected = hit.first
            values.clear()
        }
        hit.second.forEach { (key, value) -> if (value != null) values[key] = value }
    }

    // Picking a protocol fills the address header and shows its form, so the
    // user does not need to remember scheme spellings.
    fun chooseProtocol(hit: Pair<LocationSupport, LocationWizard>) {
        val wizard = hit.second
        val prefix = wizard.addressPrefix
        address = TextFieldValue(prefix, selection = TextRange(prefix.length))
        protocolMenu = false
        error = null
        if (selected?.second !== wizard) {
            selected = hit
            values.clear()
        }
        wizard.fromAddress(prefix)?.forEach { (key, value) -> if (value != null) values[key] = value }
    }

    // Form → address: a field edit rewrites the shared address line.
    fun syncAddress() {
        val wizard = selected?.second ?: return
        wizard.toAddress(values)?.let {
            if (it != address.text) {
                address = TextFieldValue(it, selection = TextRange(it.length))
                if (hasProtocolHeader(it)) protocolMenu = false
            }
        }
    }

    fun submit() {
        val (support, wizard) = selected ?: return
        saving = true
        error = null
        val submitted = values.toMap()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val location = wizard.commit(submitted).getOrThrow()
                    val payload = support.encodeLocation(location)
                        ?: error("This provider cannot store locations")
                    val id = support.locationId(location)
                        ?: error("This provider returned no location id")
                    val title = support.presentTitle(location) ?: wizard.title
                    LocationDatabase.init(context)
                    LocationDatabase.save(
                        io.furryr.file.addon.api.location.LocationRecord(
                            id = id,
                            provider = wizard.provider,
                            title = title,
                            sortOrder = -1,
                            payload = payload,
                        ),
                    ).getOrThrow()
                }
            }
            saving = false
            result.onSuccess { onCreated() }.onFailure {
                error = context.errorText(it, R.string.location_invalid)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.drawer_add_unified_location)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AddressField(
                    address = address,
                    onAddressChange = ::changeAddress,
                    error = error != null,
                    wizards = wizards,
                    expanded = protocolMenu,
                    onExpandedChange = { protocolMenu = it },
                    onPick = ::chooseProtocol,
                )
                val wizard = selected?.second
                if (wizard != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(wizard.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        wizard.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val formValues = remember(wizard) { AddressSyncingValues(values, ::syncAddress) }
                    wizard.Form(formValues)
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                    additions.forEach { adding ->
                        key(adding) {
                            adding.AddActions(enabled = !saving) { result ->
                                result.onSuccess { onCreated() }.onFailure {
                                    error = context.errorText(it, R.string.location_invalid)
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
                TextButton(onClick = ::submit, enabled = selected != null && !saving) {
                    Text(stringResource(R.string.confirm))
                }
            }
        },
    )
}

/** Address field with a protocol-header menu on the same input. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddressField(
    address: TextFieldValue,
    onAddressChange: (TextFieldValue) -> Unit,
    error: Boolean,
    wizards: List<Pair<LocationSupport, LocationWizard>>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPick: (Pair<LocationSupport, LocationWizard>) -> Unit,
) {
    val menuAvailable = wizards.isNotEmpty() && !hasProtocolHeader(address.text)
    val menuExpanded = expanded && menuAvailable
    ExposedDropdownMenuBox(
        expanded = menuExpanded,
        onExpandedChange = { if (menuAvailable) onExpandedChange(it) },
    ) {
        OutlinedTextField(
            value = address,
            onValueChange = onAddressChange,
            label = { Text(stringResource(R.string.location_path)) },
            placeholder = { Text(stringResource(R.string.location_path_hint)) },
            singleLine = true,
            isError = error,
            trailingIcon = if (menuAvailable) {
                { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuExpanded) }
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled = menuAvailable),
        )
        ExposedDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.heightIn(max = 200.dp),
        ) {
            wizards.forEach { hit ->
                val wizard = hit.second
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(wizard.title)
                            Text(
                                wizard.addressPrefix,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { onPick(hit) },
                )
            }
        }
    }
}

private val ProtocolHeader = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

/** A typed protocol header (https://, ftp://, …) already selects the form. */
private fun hasProtocolHeader(address: String): Boolean =
    ProtocolHeader.containsMatchIn(address.trim())

/** The provider form's map: every write also rewrites the shared address. */
private class AddressSyncingValues(
    private val backing: MutableMap<String, String?>,
    private val onChanged: () -> Unit,
) : MutableMap<String, String?> by backing {
    override fun put(key: String, value: String?): String? {
        val previous = backing.put(key, value)
        onChanged()
        return previous
    }
}
