package io.furryr.file.ui.components

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.AddonHost
import io.furryr.file.DefaultPath
import io.furryr.file.R
import io.furryr.file.core.LocationEntry
import io.furryr.file.core.Vfs
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.ui.components.drawer.LocationRow
import io.furryr.file.ui.components.drawer.LocationRowMenu
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.util.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One drawer group: a header plus the lazy-list content that belongs to it.
 *
 * The section table is data, so a new group is one entry, not another literal
 * block in the drawer; [visible] covers the picker/local-only shells and the
 * tools toggle.
 */
private class DrawerSection(
    val id: String,
    val titleRes: Int,
    val title: String? = null,
    val visible: Boolean,
    val content: LazyListScope.() -> Unit,
)

@Composable
fun FileDrawer(
    vfs: Vfs,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,

    onSettingsClick: () -> Unit,
    sortMode: Boolean = false,
    onToggleSortMode: () -> Unit = {},
    /** Picker shells get the same drawer without location CRUD. */
    allowEdit: Boolean = true,
    /** Picker shells do not need the tool entries. */
    showTools: Boolean = true,
    /** EXTRA_LOCAL_ONLY hides locations that need a network. */
    localOnly: Boolean = false,
    refreshKey: Int = 0,
    /** Provider-owned rows, already grouped by the section that owns them. */
    locationEntries: Map<String, List<LocationEntry>> = emptyMap(),
    onOpenLocation: (LocationEntry) -> Unit = {},
    /** Open the provider-owned edit form for a row; the shell only frames it. */
    onEditLocation: (LocationEntry) -> Unit = {},
    onLocationsChanged: () -> Unit = {},
    onLocationReorder: (section: String, ids: List<String>) -> Unit = { _, _ -> },
) {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Registry contributions are re-read after an in-place addon change; a
    // cached action from a disabled addon would keep a dead module alive.
    val registryRevision = if (AddonHost.isInstalled) AddonHost.registryRevision else 0
    val drawerContributions = remember(registryRevision) {
        if (AddonHost.isInstalled) AddonHost.runtime.registry.drawerSections() else emptyList()
    }
    val toolActions = remember(registryRevision) {
        if (AddonHost.isInstalled) {
            AddonHost.runtime.registry.actions("drawer.tools")
        } else {
            emptyList()
        }
    }
    var showDrawerMenu by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    var locationMenuTarget by remember { mutableStateOf<LocationEntry?>(null) }
    var draggedLocationId by remember { mutableStateOf<String?>(null) }
    var locationDragOffsetDp by remember { mutableStateOf(0f) }

    val dialogs = remember { DrawerDialogState() }


    val currentLocationReorder by rememberUpdatedState(onLocationReorder)

    var collapsedGroups by remember { mutableStateOf(setOf<Int>()) }

    fun toggleGroup(index: Int) {
        collapsedGroups = if (index in collapsedGroups) {
            collapsedGroups - index
        } else {
            collapsedGroups + index
        }
    }

    fun LazyListScope.locationRows(kind: String, entries: List<LocationEntry>) {
        itemsIndexed(entries, key = { _, entry -> "${kind}_${entry.id}" }) { _, entry ->
            Box(modifier = Modifier.fillMaxWidth()) {
                LocationRow(
                    entry = entry,
                    onClick = { onOpenLocation(entry) },
                    onLongClick = { if (allowEdit) locationMenuTarget = entry },
                    sortMode = sortMode,
                    isDragging = draggedLocationId == entry.id,
                    dragOffsetDp = if (draggedLocationId == entry.id) locationDragOffsetDp else 0f,
                    dragHandleModifier = if (sortMode) {
                        Modifier.pointerInput(kind, entry.id, entries) {
                            detectVerticalDragGestures(
                                onDragStart = { draggedLocationId = entry.id },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    locationDragOffsetDp += dragAmount.toDp().value
                                },
                                onDragEnd = {
                                    val id = draggedLocationId
                                    if (id != null) {
                                        val from = entries.indexOfFirst { it.id == id }
                                        if (from >= 0) {
                                            val steps = (locationDragOffsetDp / 56f).toInt()
                                            val to = (from + steps).coerceIn(entries.indices)
                                            if (to != from) {
                                                val ids = entries.map { it.id }.toMutableList()
                                                ids.add(to, ids.removeAt(from))
                                                currentLocationReorder(kind, ids)
                                            }
                                        }
                                    }
                                    draggedLocationId = null
                                    locationDragOffsetDp = 0f
                                },
                                onDragCancel = {
                                    draggedLocationId = null
                                    locationDragOffsetDp = 0f
                                },
                            )
                        }
                    } else Modifier,
                )
                LocationRowMenu(
                    entry = entry,
                    expanded = locationMenuTarget?.id == entry.id,
                    onDismiss = { locationMenuTarget = null },
                    onEdit = {
                        locationMenuTarget = null
                        onEditLocation(entry)
                    },
                    onToggleSort = onToggleSortMode,
                    scope = scope,
                    onChanged = onLocationsChanged,
                )
            }
        }
    }

    ModalDrawerSheet(modifier = Modifier.width((minOf(configuration.screenWidthDp, configuration.screenHeightDp) * 0.80).dp)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, top = 16.dp, bottom = 8.dp, end = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.drawer_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showAboutDialog = true },
                )
                if (!sortMode) {
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            if (darkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = stringResource(R.string.cd_toggle_theme),
                        )
                    }
                }
                if (allowEdit) {
                    Box {
                        IconButton(onClick = {
                            if (sortMode) {
                                onToggleSortMode()
                            } else {
                                showDrawerMenu = true
                            }
                        }) {
                            Icon(
                                if (sortMode) Icons.Default.Check else Icons.Default.MoreVert,
                                contentDescription = stringResource(
                                    if (sortMode) R.string.cd_done_sorting else R.string.cd_more,
                                ),
                            )
                        }
                        if (!sortMode) {
                            DropdownMenu(
                                expanded = showDrawerMenu,
                                onDismissRequest = { showDrawerMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.drawer_add_unified_location)) },
                                    leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                                    onClick = {
                                        showDrawerMenu = false
                                        dialogs.showAddLocationDialog = true
                                    },
                                )
                                drawerContributions.forEach { contribution ->
                                    val actions = if (AddonHost.isInstalled) {
                                        AddonHost.runtime.registry
                                            .actions("drawer.section.${contribution.id}")
                                    } else {
                                        emptyList()
                                    }
                                    actions.forEach { action ->
                                        DropdownMenuItem(
                                            text = { Text(action.label) },
                                            leadingIcon = { Icon(Icons.Default.Add, null) },
                                            onClick = {
                                                showDrawerMenu = false
                                                scope.launch {
                                                    action.invoke(
                                                        io.furryr.file.addon.ActionContext(context, scope),
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.drawer_sort)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null) },
                                    onClick = {
                                        showDrawerMenu = false
                                        onToggleSortMode()
                                    },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.settings)) },
                                    leadingIcon = { Icon(Icons.Default.Settings, null) },
                                    onClick = {
                                        showDrawerMenu = false
                                        onSettingsClick()
                                    },
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
            Spacer(Modifier.height(4.dp))
            // Rows come from the providers that registered each section; the
            // section order is the registry's own `order`, so nothing here
            // names local storage, a network protocol or a container.
            val locationSections = drawerContributions.mapNotNull { contribution ->
                if (contribution.id == "tools") return@mapNotNull null
                val entries = locationEntries[contribution.id].orEmpty()
                DrawerSection(
                    id = contribution.id,
                    titleRes = 0,
                    title = contribution.label(),
                    visible = !localOnly || entries.any { it.local },
                ) {
                    if (entries.isEmpty()) {
                        item(key = "_empty_${contribution.id}") {
                            Text(
                                text = stringResource(R.string.no_locations),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        locationRows(contribution.id, entries)
                    }
                }
            }
            val drawerSections = locationSections + listOf(
                DrawerSection(
                    id = "tools",
                    titleRes = R.string.drawer_group_tools,
                    visible = showTools,
                ) {
                    toolActions.forEach { action ->
                        item(key = "_tool_${action.id}") {
                            val describedAction = action as? io.furryr.file.addon.DescribedAction
                            val icon = describedAction?.icon
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            action.invoke(
                                                io.furryr.file.addon.ActionContext(context, scope),
                                            )
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                if (icon != null) {
                                    when (icon) {
                                        is PageIcon.Vector -> Icon(
                                            icon.image,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                        is PageIcon.Bitmap -> Icon(
                                            icon.image,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(16.dp))
                                }
                                Column {
                                    Text(action.label, style = MaterialTheme.typography.bodyLarge)
                                    describedAction
                                        ?.description
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let {
                                            Text(
                                                it,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                }
                            }
                        }
                    }
                },
            )
            LazyColumn(Modifier.weight(1f)) {
                drawerSections.forEachIndexed { index, section ->
                    if (!section.visible) return@forEachIndexed
                    item(key = "group_${section.id}") {
                        GroupHeader(
                            labelResId = section.titleRes,
                            label = section.title.orEmpty(),
                            isCollapsed = index in collapsedGroups,
                            onToggle = { toggleGroup(index) },
                        )
                    }
                    if (index !in collapsedGroups) section.content(this)
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }

    DrawerDialogs(
        state = dialogs,
        vfs = vfs,
        onLocationsChanged = onLocationsChanged,
    )

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false })
    }
}
