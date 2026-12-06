package io.furryr.file.ui.shell

import android.content.res.Configuration

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.core.DirectoryStats
import io.furryr.file.model.FileTab
import io.furryr.file.model.OperationProgress
import io.furryr.file.addon.api.TransferProgress
import io.furryr.file.addon.api.TransferAccess
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererMenuItem
import io.furryr.file.render.RendererMenuItemRow
import io.furryr.file.ui.components.TitleBlock
import io.furryr.file.ui.util.PathSuggestion
import io.furryr.file.ui.util.PathSuggestionSource
import kotlinx.coroutines.delay

/** Current shell orientation, shared by its bars and overlays. */
internal val LocalShellLandscape = androidx.compose.runtime.staticCompositionLocalOf { false }

/** AppLocale overrides only the locale, so the current configuration follows rotation. */
@Composable
internal fun windowIsLandscape(): Boolean =
    LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

@Composable
internal fun isLandscape(): Boolean = LocalShellLandscape.current

/**
 * Top bar: the one 2 dp progress strip, the path/title slot and the renderer
 * overflow menu. Tab and page state stay in the shell; this composable only
 * projects them and reports navigation back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShellTopBar(
    activeTab: FileTab,
    activeRenderer: RendererBase<*>?,
    tabRenderer: RendererBase<*>?,
    operationProgress: OperationProgress?,
    operationHidden: Boolean,
    copyMode: Boolean,
    remoteTransfers: List<TransferProgress>,
    loadProgress: Int?,
    suggestionSource: PathSuggestionSource,
    suggestionAnchor: Rect?,
    suggestionRightInset: Dp = 0.dp,
    onBounds: (Rect?) -> Unit,
    onTitleBounds: (Rect?) -> Unit,
    onNavigate: (String) -> Unit,
    onSuggestion: (PathSuggestion) -> Unit,
    onEditingChange: (Boolean) -> Unit,
    onOpenDrawer: () -> Unit,
    onSettings: () -> Unit,
    onExit: () -> Unit,
) {
    val webLoading = loadProgress != null
    val webProgress = (loadProgress ?: 0) / 100f
    // Idle handles stay registered until they close, so track the
    // one that produced the newest block instead of summing all.
    val transfer = remoteTransfers.maxByOrNull { it.updatedAt }
    val transferReading = (transfer?.reading ?: 0) > 0
    var transferLinger by remember { mutableStateOf(false) }
    // The strip disappears right after the last block lands, but a
    // short hold keeps it from flickering between 128 KiB blocks.
    LaunchedEffect(remoteTransfers) {
        if (transferReading) {
            transferLinger = true
        } else if (transferLinger) {
            delay(700)
            transferLinger = false
        }
    }
    val transferProgress = if (transfer != null && transfer.totalBytes > 0L) {
        (transfer.fetchedBytes.toFloat() / transfer.totalBytes).coerceIn(0f, 1f)
    } else {
        0f
    }
    var showMoreMenu by remember(activeTab.currentPage.id) { mutableStateOf(false) }
    var menuChildren by remember(activeTab.currentPage.id) { mutableStateOf<List<RendererMenuItem>?>(null) }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface)
            .fillMaxWidth()
            .onGloballyPositioned { onBounds(it.boundsInWindow()) },
    ) {
        if (operationProgress != null && !operationHidden) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
        } else if (copyMode) {
            // A frozen copy/move payload outlives the tab that made
            // it; the strip keeps the mode visible after switching.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
        } else if (transfer != null && (transferReading || transferLinger)) {
            // Remote block reads share the same 2 dp strip as page
            // and copy progress: one bar, no extra layout.
            LinearProgressIndicator(
                progress = { transferProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        } else if (webLoading) {
            // Same top strip as copy/move progress, so page loading
            // never adds a second bar or re-measures the content.
            // A fresh navigation reports progress 0 until the first
            // byte arrives; a determinate bar at 0 would draw
            // nothing, so keep an indeterminate animation visible
            // for that whole wait.
            if (webProgress > 0f) {
                LinearProgressIndicator(
                    progress = { webProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            }
        }
        titleAppBar(
            activeTab = activeTab,
            activeRenderer = activeRenderer,
            tabRenderer = tabRenderer,
            suggestionSource = suggestionSource,
            suggestionAnchor = suggestionAnchor,
            suggestionRightInset = suggestionRightInset,
            onTitleBounds = onTitleBounds,
            onNavigate = onNavigate,
            onSuggestion = onSuggestion,
            onEditingChange = onEditingChange,
            onOpenDrawer = onOpenDrawer,
            onSettings = onSettings,
            onExit = onExit,
            showMoreMenu = showMoreMenu,
            onShowMoreMenu = { showMoreMenu = it },
            menuChildren = menuChildren,
            onMenuChildren = { menuChildren = it },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun titleAppBar(
    activeTab: FileTab,
    activeRenderer: RendererBase<*>?,
    tabRenderer: RendererBase<*>?,
    suggestionSource: PathSuggestionSource,
    suggestionAnchor: Rect?,
    suggestionRightInset: Dp,
    onTitleBounds: (Rect?) -> Unit,
    onNavigate: (String) -> Unit,
    onSuggestion: (PathSuggestion) -> Unit,
    onEditingChange: (Boolean) -> Unit,
    onOpenDrawer: () -> Unit,
    onSettings: () -> Unit,
    onExit: () -> Unit,
    showMoreMenu: Boolean,
    onShowMoreMenu: (Boolean) -> Unit,
    menuChildren: List<RendererMenuItem>?,
    onMenuChildren: (List<RendererMenuItem>?) -> Unit,
) {
    val context = LocalContext.current
    TopAppBar(
        windowInsets = if (isLandscape()) WindowInsets(0, 0, 0, 0) else TopAppBarDefaults.windowInsets,
        // Material3 animates this container with its own spring. That
        // spring would chase the already-animated scheme and lag behind
        // the rest of the UI, so the bar stays transparent.
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
        title = {
            val titleSlot = activeRenderer?.titleSlot()
            if (titleSlot != null) {
                titleSlot(Modifier)
            } else {
                // Renderers own their path bar; the page caches
                // the last projection so a closed/restored page
                // still has a title and address.
                val titlePageState = activeTab.currentPage
                val rendererPath = titlePageState.pathInfo
                val titleDisplay = rendererPath?.title
                    ?: titlePageState.path
                    ?: activeTab.path
                val titleEditable = rendererPath?.editable ?: true
                TitleBlock(
                    path = activeTab.path,
                    // A location page reports the volume summary through its
                    // renderer; that must not depend on whether the renderer
                    // has submitted a path projection yet. Every directory
                    // renderer submits one, so gating on a null projection
                    // dropped the free-space line one frame after the switch.
                    info = if (titlePageState.location) {
                        tabRenderer?.locationInfo ?: DirectoryStats()
                    } else {
                        DirectoryStats()
                    },
                    onNavigate = onNavigate,
                    onBounds = onTitleBounds,
                    displayPath = titleDisplay,
                    editText = rendererPath?.editText ?: titleDisplay,
                    editable = titleEditable,
                    detail = rendererPath?.caption,
                    suggestionSource = suggestionSource,
                    suggestionAnchor = suggestionAnchor,
                    suggestionRightInset = suggestionRightInset,
                    onSuggestion = onSuggestion,
                    onEditingChange = onEditingChange,
                )
            }
        },
        navigationIcon = {
            IconButton(onClick = onOpenDrawer) {
                Icon(
                    Icons.Default.Menu,
                    contentDescription = stringResource(R.string.cd_menu),
                )
            }
        },
        actions = {
            Box {
                IconButton(onClick = {
                    onMenuChildren(null)
                    onShowMoreMenu(true)
                }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.cd_more),
                    )
                }
                DropdownMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = {
                        onShowMoreMenu(false)
                        onMenuChildren(null)
                    }
                ) {
                    val children = menuChildren
                    if (children != null) {
                        children.forEach { child ->
                            RendererMenuItemRow(
                                item = child,
                                onAction = { chosen ->
                                    chosen.onClick()
                                    onShowMoreMenu(false)
                                    onMenuChildren(null)
                                },
                                onSubmenu = { parent ->
                                    onMenuChildren(parent.children?.sortedByMenuPriority())
                                },
                            )
                        }
                    } else {
                        val menuItems = activeRenderer?.menuItems(context).orEmpty().sortedByMenuPriority()
                        menuItems.forEach { item ->
                            RendererMenuItemRow(
                                item = item,
                                onAction = { chosen ->
                                    chosen.onClick()
                                    onShowMoreMenu(false)
                                    onMenuChildren(null)
                                },
                                onSubmenu = { parent ->
                                    onMenuChildren(parent.children?.sortedByMenuPriority())
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings)) },
                            leadingIcon = { Icon(Icons.Default.Settings, null) },
                            onClick = {
                                onSettings()
                                onShowMoreMenu(false)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.exit)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, null) },
                            onClick = {
                                onExit()
                                onShowMoreMenu(false)
                            }
                        )
                    }
                }
            }
        }
    )
}

/** Sort only the visible level, retaining the source list when already ordered. */
private fun List<RendererMenuItem>.sortedByMenuPriority(): List<RendererMenuItem> {
    for (index in 1 until size) {
        if (this[index - 1].priority < this[index].priority) {
            return sortedByDescending { it.priority }
        }
    }
    return this
}
