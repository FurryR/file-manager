package io.furryr.addon.folder.api

import io.furryr.file.addon.api.*
import io.furryr.file.core.VFolder
import io.furryr.file.addon.api.ForwardFactsView
import io.furryr.file.addon.api.ForwardUri
import io.furryr.file.addon.api.formatModifiedTime
import io.furryr.file.addon.api.formatPermissions
import io.furryr.file.addon.api.formatSize
import io.furryr.file.addon.api.folderText
import io.furryr.file.addon.api.FilePreviewIcon
import io.furryr.file.core.VNode
import io.furryr.file.core.model.FileEntry

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.view.View
import kotlinx.coroutines.delay

/**
 * The directory list. Entries, selection, loading and scroll live in
 * [FolderListing] (the renderer session); this composable only projects that
 * state and raises navigation/open gestures.
 */
@Composable
fun FolderContent(
    listing: FolderListing,
    path: String,
    worldId: String,
    errorContent: @Composable (Throwable, () -> Unit) -> Unit,
    committedPath: String = path,
    /** The node backing the listing, used for highlighting and drag availability. */
    folderOverride: VFolder? = null,
    onNavigationCancelled: () -> Unit = {},
    scrollToPath: String? = null,
    highlightPath: String? = null,
    highlightDirectory: String? = null,
    onScrollConsumed: () -> Unit = {},
    onHighlightConsumed: () -> Unit = {},
    onOpenEntry: (FileEntry, VNode?) -> Unit,
    onLongPress: (FileEntry) -> Unit,
    /** A file open (archive indexing, remote probe) is in flight. */
    opening: Boolean = false,
    onCancelOpening: () -> Unit = {},
    onFileDragStart: () -> Unit = {},
    onFileDragEnd: () -> Unit = {},
    /** The shell has frozen copy/move sources and is choosing a destination. */
    inTransfer: Boolean = false,
    /** A picker selects exactly one file; rows never become checkboxes. */
    singleSelection: Boolean = false,
    /** Optional MIME filter applied before the text filter. */
    entryFilter: (FileEntry) -> Boolean = { true },
    /** Picker shells navigate into a folder even while files are selected. */
    navigateFoldersInSelection: Boolean = false,
    /** Choosing hosts filter entries and keep selection scoped to explicit file taps. */
    rangeSelectionEnabled: Boolean = true,
) {
    var showOpeningSpinner by remember { mutableStateOf(false) }
    val spinnerVisible = listing.showSpinner || showOpeningSpinner
    val loadingScrimAlpha by animateFloatAsState(
        targetValue = if (spinnerVisible) 0.32f else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "loadingScrimAlpha"
    )
    val currentOnNavigationCancelled by rememberUpdatedState(onNavigationCancelled)
    val currentOnCancelOpening by rememberUpdatedState(onCancelOpening)

    val visibleEntries = remember(listing.entries, entryFilter) {
        listing.entries.filter(entryFilter)
    }
    val filteredEntries = remember(visibleEntries, listing.filterText) {
        if (listing.filterText.isBlank()) visibleEntries
        else visibleEntries.filter { it.name.contains(listing.filterText, ignoreCase = true) }
    }

    LaunchedEffect(opening) {
        if (!opening) {
            showOpeningSpinner = false
            return@LaunchedEffect
        }
        delay(300)
        showOpeningSpinner = true
    }


    // A reveal can arrive while this directory is already loaded or loading.
    // It must not depend on starting a new listing request.
    LaunchedEffect(highlightPath, highlightDirectory, listing.loadSequence, listing.isLoading) {
        if (highlightPath == null || listing.isLoading || listing.selectionLocked ||
            listing.loadedPath != path || listing.loadedOverride !== folderOverride ||
            listing.error != null || (highlightDirectory != null && highlightDirectory != path)
        ) return@LaunchedEffect
        val index = listing.entries.indexOfFirst { it.path == highlightPath }
        if (index >= 0) listing.setSelection(setOf(highlightPath), index)
        onHighlightConsumed()
    }

    LaunchedEffect(listing.activeAnimationRun, listing.animatedIndices) {
        if (listing.activeAnimationRun > 0 && listing.animatedIndices.isNotEmpty()) {
            val maxDelay = listing.animatedIndices.maxOf {
                ((it - listing.animationStartIndex) * 7).coerceAtMost(56)
            }
            delay(maxDelay + 160L)
            listing.finishAnimation()
        }
    }

    LaunchedEffect(scrollToPath, filteredEntries, listing.loadedPath, listing.loadSequence, listing.isLoading) {
        if (scrollToPath != null && !listing.isLoading && listing.loadedPath == path) {
            val index = filteredEntries.indexOfFirst { it.path == scrollToPath }
            if (index >= 0) {
                listing.listState.animateScrollToItem(index, 0)
                onScrollConsumed()
            }
        }
    }

    val error = listing.error
    if (error != null && !listing.isLoading) {
        errorContent(error) { listing.refresh(animate = false) }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listing.listState,
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                visibleEntries.isEmpty() && listing.loadedPath == path &&
                    !listing.isLoading && listing.error == null -> item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillParentMaxSize()
                    ) {
                        Text(folderText("empty_folder"))
                    }
                }
                visibleEntries.isEmpty() && listing.entries.isNotEmpty() &&
                    listing.loadedPath == path && !listing.isLoading &&
                    listing.error == null -> item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillParentMaxSize()
                    ) {
                        Text(folderText("no_results"))
                    }
                }
                visibleEntries.isNotEmpty() && filteredEntries.isEmpty() && listing.filterText.isNotBlank() -> item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillParentMaxSize()
                    ) {
                        Text(folderText("no_results"))
                    }
                }
                else -> itemsIndexed(
                    filteredEntries,
                    key = { i, entry -> "${i}_${entry.path}" },
                    contentType = { _, _ -> "file" },
                ) { index, entry ->
                    val node = listing.nodeFor(entry)
                    val selectionMode = !singleSelection &&
                        listing.selectedPaths.isNotEmpty() &&
                        !listing.selectionLocked &&
                        !inTransfer
                    val rowSelection = selectionMode &&
                        !(navigateFoldersInSelection && entry.isDirectory)
                    val onClick = {
                        if (!listing.isLoading && path == committedPath) {
                            if (rowSelection) {
                                listing.toggleSelection(entry)
                            } else {
                                onOpenEntry(entry, node)
                            }
                        }
                    }
                    val onRowLongPress = {
                        if (!listing.isLoading && !listing.selectionLocked &&
                            !inTransfer &&
                            path == committedPath
                        ) {
                            onLongPress(entry)
                        }
                    }
                    if (listing.activeAnimationRun > 0 && index in listing.animatedIndices) {
                        key(listing.activeAnimationRun, entry.path) {
                            AnimatedFileRow(
                                entry = entry,
                                node = node,
                                worldId = worldId,
                                isInternal = listing.isInternal,
                                draggable = folderOverride == null,
                                selected = entry.path in listing.selectedPaths,
                                selectionMode = rowSelection,
                                onFileDragStart = onFileDragStart,
                                onFileDragEnd = onFileDragEnd,
                                index = index - listing.animationStartIndex,
                                animationSeed = listing.activeAnimationRun,
                                onClick = onClick,
                                onLongPress = onRowLongPress,
                                onToggleSelection = {
                                    if (!inTransfer && !listing.isLoading && path == committedPath) listing.toggleSelection(entry)
                                },
                                onRangeSelect = {
                                    if (rangeSelectionEnabled && !singleSelection && !inTransfer && !listing.isLoading &&
                                        path == committedPath
                                    ) {
                                        listing.rangeSelectTo(entry)
                                    }
                                }
                            )
                        }
                    } else {
                        FileRow(
                            entry = entry,
                            node = node,
                            worldId = worldId,
                            isInternal = listing.isInternal,
                            draggable = folderOverride == null,
                            selected = entry.path in listing.selectedPaths,
                            selectionMode = rowSelection,
                            onFileDragStart = onFileDragStart,
                            onFileDragEnd = onFileDragEnd,
                            onClick = onClick,
                            onLongPress = onRowLongPress,
                            onToggleSelection = {
                                if (!inTransfer && !listing.isLoading && path == committedPath) listing.toggleSelection(entry)
                            },
                            onRangeSelect = {
                                if (rangeSelectionEnabled && !singleSelection && !inTransfer && !listing.isLoading &&
                                    path == committedPath
                                ) {
                                    listing.rangeSelectTo(entry)
                                }
                            }
                        )
                    }
                }
            }
        }
        if (listing.isLoading || opening) {
            val scrimColor = MaterialTheme.colorScheme.scrim
            Box(
                Modifier.fillMaxSize()
                    .drawBehind {
                        if (spinnerVisible) drawRect(scrimColor.copy(alpha = loadingScrimAlpha))
                    }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
            )
        }
        if (spinnerVisible) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(36.dp))
                    Spacer(Modifier.padding(vertical = 4.dp))
                    TextButton(onClick = {
                        if (opening) currentOnCancelOpening()
                        if (listing.isLoading) {
                            listing.cancelLoading()
                            currentOnNavigationCancelled()
                        }
                    }) {
                        Text(folderText("cancel"))
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedFileRow(
    entry: FileEntry,
    node: VNode?,
    worldId: String,
    isInternal: Boolean,
    draggable: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onFileDragStart: () -> Unit,
    onFileDragEnd: () -> Unit,
    index: Int,
    animationSeed: Int,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onToggleSelection: () -> Unit,
    onRangeSelect: () -> Unit
) {
    val itemDelay = (index * 7).coerceAtMost(56)
    var visible by remember(animationSeed, entry.path) { mutableStateOf(false) }
    LaunchedEffect(animationSeed, entry.path) { visible = true }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = 120,
            delayMillis = itemDelay,
            easing = FastOutSlowInEasing
        ),
        label = "itemAlpha"
    )
    val offsetY by animateFloatAsState(
        targetValue = if (visible) 0f else 10f,
        animationSpec = tween(
            durationMillis = 140,
            delayMillis = itemDelay,
            easing = FastOutSlowInEasing
        ),
        label = "itemOffsetY"
    )
    Box(
        modifier = Modifier.graphicsLayer {
            this.alpha = alpha
            this.translationY = offsetY
        }
    ) {
        FileRow(
            entry = entry,
            node = node,
            worldId = worldId,
            isInternal = isInternal,
            draggable = draggable,
            selected = selected,
            selectionMode = selectionMode,
            onFileDragStart = onFileDragStart,
            onFileDragEnd = onFileDragEnd,
            onClick = onClick,
            onLongPress = onLongPress,
            onToggleSelection = onToggleSelection,
            onRangeSelect = onRangeSelect
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    entry: FileEntry,
    node: VNode?,
    worldId: String,
    isInternal: Boolean,
    draggable: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onFileDragStart: () -> Unit,
    onFileDragEnd: () -> Unit,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onToggleSelection: () -> Unit,
    onRangeSelect: () -> Unit
) {
    val isDir = entry.isDirectory
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val modifiedText = remember(entry.modifiedAt, locale) { formatModifiedTime(entry.modifiedAt, locale) }
    val detailText = remember(isDir, entry.mode, entry.size) {
        if (isDir) formatPermissions(entry.mode, true)
        else "${formatPermissions(entry.mode, false)}  ${formatSize(entry.size)}"
    }
    val currentOnFileDragStart by rememberUpdatedState(onFileDragStart)
    val currentOnFileDragEnd by rememberUpdatedState(onFileDragEnd)
    var rowDragOffset by remember { mutableStateOf(0f) }
    val swipeOffset by animateFloatAsState(
        targetValue = rowDragOffset,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "swipeOffset"
    )
    val backgroundColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.background
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = swipeOffset }
            .background(backgroundColor)
            .combinedClickable(
                onClick = { if (selectionMode && !isDir) onToggleSelection() else onClick() },
                onLongClick = onLongPress
            )
            .pointerInput(entry.path, selectionMode) {
                var totalDrag = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                        rowDragOffset = 0f
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        totalDrag += dragAmount
                        rowDragOffset = totalDrag.coerceIn(-48f, 48f)
                    },
                    onDragEnd = {
                        if (kotlin.math.abs(totalDrag) > 32f) onRangeSelect()
                        rowDragOffset = 0f
                    },
                    onDragCancel = {
                        rowDragOffset = 0f
                    }
                )
            }
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        FilePreviewIcon(
            entry = entry,
            node = node,
            worldId = worldId,
            contentDescription = null,
            modifier = if (selectionMode) {
                Modifier
            // The single-argument lambda form is ambiguous in Compose 1.9
            // (transfer-data callback vs. the legacy gesture block), and this
            // row needs the gesture block: its `onDragEnd` is what tells the
            // shell the drag finished, so an abandoned drag closes the
            // terminal sheet instead of leaving it pinned open.
            } else Modifier.dragAndDropSource(block = {
                detectDragGestures(
                    onDragStart = {
                        // Files carry a tokenized content URI so other apps
                        // (e.g., ColorOS Content Portal) can read the bytes.
                        val clip = if (isDir) {
                            ClipData.newPlainText(entry.name, entry.path)
                        } else {
                            ClipData.newUri(
                                context.contentResolver,
                                entry.name,
                                requireNotNull(ForwardUri.buildPath) { "forwarded URIs are unavailable" }
                                    .invoke(
                                        entry.path,
                                        ForwardFactsView(entry.name, entry.size),
                                        worldId,
                                    ),
                            )
                        }
                        startTransfer(DragAndDropTransferData(
                            clipData = clip,
                            localState = entry,
                            flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ,
                        ))
                        currentOnFileDragStart()
                    },
                    onDrag = { change, _ -> change.consume() },
                    onDragEnd = { currentOnFileDragEnd() },
                )
            })
                // The default drag shadow caches the first draw. Keep the icon in
                // a child layer so async previews and badges can redraw independently.
                .graphicsLayer(),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = entry.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = if (isDir) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (entry.isSymlink) {
            Text(
                text = " ->",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = modifiedText,
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = detailText,
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
