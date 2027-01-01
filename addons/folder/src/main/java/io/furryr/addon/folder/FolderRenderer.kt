package io.furryr.addon.folder

import io.furryr.file.addon.api.*

import io.furryr.addon.folder.api.FolderRendererState
import io.furryr.file.addon.api.PageSession
import io.furryr.file.addon.api.PageState
import io.furryr.file.addon.api.TitleSlot
import io.furryr.file.addon.api.RenderCapabilities
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererMenuItem
import io.furryr.file.addon.api.RendererPath
import io.furryr.file.addon.api.SelectCapabilities
import io.furryr.file.addon.api.SessionView
import io.furryr.addon.folder.api.FolderContent
import io.furryr.addon.folder.api.FolderListing
import io.furryr.addon.folder.api.FolderPageState
import io.furryr.file.addon.api.FilterTitle
import io.furryr.addon.folder.api.SortDialog
import io.furryr.file.addon.api.SortMode
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.folderText
import io.furryr.file.addon.api.TerminalFactory
import io.furryr.file.home.HomeEntry
import io.furryr.file.home.HomeEntryKind

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.ClipboardEntry
import io.furryr.file.addon.api.ClipboardState
import io.furryr.file.addon.api.ClipboardSink
import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.NodeTotals
import io.furryr.file.core.Path
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.Vfs
import io.furryr.file.core.measureNode
import io.furryr.file.core.model.FileEntry
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.TerminalAccess
import io.furryr.file.addon.api.TerminalSpawnSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Give fast folders a moment to finish before showing the opening popup. */
private const val PROGRESS_POPUP_DELAY = 150L


/**
 * A directory page. The path and the name known at open time are enough to
 * show a title before the listing loads; [cachedInfo] carries volume facts
 * from the folder that opened this one, so the first frame already has the
 * right free-space summary.
 */

/** A folder title available before the listing loads. */
private fun String.pathLabel(): String? {
    if (isBlank()) return null
    val parsed = runCatching { Path.parse(this) }.getOrNull()
    return parsed?.name?.takeIf { it.isNotBlank() }
        ?: substringAfterLast('/').ifBlank { this }
}

/**
 * A folder opened from a loaded listing shares that listing's volume. Carry
 * its already-known facts into the new page state so the first frame keeps
 * the same free-space summary instead of waiting for another stat.
 */
private fun seedVolumeFacts(renderer: RendererBase<*>, listing: FolderListing) {
    val target = renderer as? FolderRenderer ?: return
    if (target.state.path.toString().isBlank()) return
    val current = listing.loadedPath ?: return
    val currentPath = runCatching { Path.parse(current) }.getOrNull() ?: return
    val targetPath = target.state.path
    if (currentPath.isViewed || targetPath.isViewed) return
    if (targetPath.parent() != currentPath) return
    val info = listing.directoryInfo
    if (info.totalBytes <= 0 && info.usableBytes <= 0) return
    target.state.cachedInfo = info
}

/**
 * Resource half of a directory page: the listing, its scope and the host
 * binding. It carries no UI: menus, dialogs and titles belong to
 * [FolderRenderer], which keeps them alive across tab switches exactly like
 * the session keeps the listing.
 */
internal class FolderRendererSession(
    private val vfs: Vfs,
    initialSelection: Set<String>,
    initialSelectedIndex: Int,
    initialState: FolderPageState? = null,
    private val loader: FolderLoader? = null,
) : PageSession<FolderPageState>(initialState) {
    internal var host: RendererContext? = null
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val listing = FolderListing(
        vfs = vfs,
        scope = scope,
        onSelectionChanged = { paths, index, entries ->
            host?.onSelectionChanged(paths, index, entries)
        },
        inTransfer = { host?.clipboardInTransfer == true },
        loader = loader,
    )


    init {
        listing.seedSelection(initialSelection, initialSelectedIndex)
    }

    internal val state: FolderPageState = seedState ?: FolderPageState("")

    override val isLocationRenderer: Boolean get() = true

    internal val entries: List<FileEntry> get() = listing.entries
    internal val selectedEntries: List<FileEntry> get() = listing.selectedEntries
    internal val selectedPaths: Set<String> get() = listing.selectedPaths
    internal fun selectAll() = listing.selectAll()
    internal fun invertSelection() = listing.invertSelection()
    internal fun selectSameType() = listing.selectSameType()
    internal fun setSelection(paths: Set<String>, index: Int) = listing.setSelection(paths, index)
    internal fun clearSelection() = listing.clearSelection()
    internal fun clearDisplayedSelection() = listing.clearDisplayedSelection()

    internal fun refreshListing(
        animate: Boolean,
        highlightPath: String?,
        highlightDirectory: String?,
    ) {
        listing.refresh(
            animate = animate,
            highlightPath = highlightPath,
            highlightDirectory = highlightDirectory,
        )
    }

    internal fun useHost(host: RendererContext) {
        this.host = host
    }

    override fun dispose() {
        listing.close()
        scope.cancel()
    }

    override fun reset() {
        host = null
    }
}

/**
 * A directory tab as a normal renderer.
 *
 * The session owns the listing and selection, so switching tabs keeps both.
 * Every menu, dialog and title mode lives here, next to the view that draws
 * it; the shell only pushes [FolderRendererState].
 */
class FolderRenderer(
    private val vfs: Vfs,
    private val initialSelection: Set<String> = emptySet(),
    private val initialSelectedIndex: Int = -1,
    initialState: FolderPageState? = null,
    private val loader: FolderLoader? = null,
) : RendererBase<FolderPageState>(initialState), SelectCapabilities {
    val state: FolderPageState get() = folderSession.state
    override val pagePath: String get() = state.path.toString()
    override val pageIcon: PageIcon
        get() = PageIcon.Vector(
            FileIconRegistry.resolve(
                mime = FileIconRegistry.DIRECTORY_MIME,
                isDirectory = true,
                scheme = state.path.scheme,
            ).icon,
        )

    override val entries: List<FileEntry> get() = listing.entries
    override val selectedEntries: List<FileEntry> get() = listing.selectedEntries
    override val selectedPaths: Set<String> get() = listing.selectedPaths
    override val loadedFolder: VFolder? get() = listing.loadedFolder
    override val loadedPath: String? get() = listing.loadedPath
    override val directoryInfo: DirectoryStats get() = listing.directoryInfo
    override val isLoading: Boolean get() = listing.isLoading
    override val error: Throwable? get() = listing.error
    override fun toggleSelection(entry: FileEntry) = listing.toggleSelection(entry)
    override fun nodeFor(entry: FileEntry): VNode? = listing.nodeFor(entry)
    override fun selectAll() = listing.selectAll()
    override fun invertSelection() = listing.invertSelection()
    override fun selectSameType() = listing.selectSameType()
    override fun setSelection(paths: Set<String>, index: Int) = listing.setSelection(paths, index)
    override fun clearSelection() = listing.clearSelection()
    override fun clearDisplayedSelection() = listing.clearDisplayedSelection()
    override fun refreshListing(
        animate: Boolean,
        highlightPath: String?,
        highlightDirectory: String?,
    ) {
        listing.refresh(
            animate = animate,
            highlightPath = highlightPath,
            highlightDirectory = highlightDirectory,
        )
    }

    override fun createSession(state: FolderPageState?): PageSession<FolderPageState> =
        FolderRendererSession(vfs, initialSelection, initialSelectedIndex, state, loader)

    private val folderSession: FolderRendererSession get() = session as FolderRendererSession
    internal val listing: FolderListing get() = folderSession.listing

    internal fun bindHost(host: RendererContext) = folderSession.useHost(host)

    /** Keep the page's durable path in step with the shell's location. */
    internal fun syncPath(path: String) {
        state.path = Path.parse(path)
    }

    /** The node this page was opened from, if any. */
    internal fun folderNode(): VFolder? = state.folder

    /** A structural view may provide the same modify operations as a directory. */
    internal fun isReadOnly(): Boolean =
        listing.loadedCapabilities.rename == null && listing.loadedCapabilities.delete == null

    override val isLocationRenderer: Boolean get() = true

    /** The renderer's own create dialog, opened by the "+" slot. */
    var showCreateDialog by mutableStateOf(false)
        internal set

    /** The renderer's own sort dialog, opened by its menu. */
    var showSortDialog by mutableStateOf(false)
        internal set

    /** The renderer's own delete confirmation. */
    var deleteEntries by mutableStateOf<List<FileEntry>?>(null)
        internal set

    /** The renderer's own running delete progress. */
    var deleteProgress by mutableStateOf<DeleteProgress?>(null)
        internal set
    private var deleteJob: Job? = null

    /** The renderer's own single-entry rename dialog. */
    var renameEntry by mutableStateOf<FileEntry?>(null)
        internal set

    /** The renderer's own batch rename dialog and its frozen targets. */
    var batchRenameEntries by mutableStateOf<List<FileEntry>?>(null)
        internal set

    private var hereMenuJob: Job? = null
    private var entered = false
    private var refreshOnEnter = false
    private var filterText by mutableStateOf("")
    private var filterOpen by mutableStateOf(false)

    private fun setFilter(text: String) {
        filterText = text
        listing.setFilter(text)
    }

    private fun toggleFilter() {
        filterOpen = !filterOpen
        if (!filterOpen) setFilter("")
    }

    private fun closeFilter() {
        filterOpen = false
        setFilter("")
    }

    override suspend fun enter(host: RendererContext) {
        bindHost(host)
        // Pending preparation and committed display enter the same activation.
        // Only a real re-entry may discard the previous activation's animation.
        closeFilter()
        host.context?.let { context ->
            localFolderTitle(context, state.path)?.let { state.title = it }
        }
        host.submitTitle(title)
        // Loading belongs to the session lifecycle, not to composition.
        val refresh = refreshOnEnter
        refreshOnEnter = false
        val path = state.path.toString()
        val loadedPath = listing.loadedPath
        val needsLoad = loadedPath != path || listing.loadedOverride !== state.folder || listing.error != null
        if (!entered) {
            if (!refresh || needsLoad || listing.entries.isEmpty()) listing.finishAnimation()
            entered = true
        }
        if (!needsLoad) {
            if (refresh) {
                listing.refresh(
                    animate = true,
                    highlightPath = host.listingHighlightPath,
                    highlightDirectory = host.listingHighlightDirectory,
                )
            }
            host.commit { h, dark, modifier ->
                FolderSessionView(this).Content(h, dark, modifier)
            }
            return
        }
        val animate = loadedPath == null || loadedPath != path
        if (loader != null && state.folder != null) {
            // A proxy's slow listing may decompress for a while before it can
            // enumerate entries. Keep the old page alive and show a progress
            // popup instead of committing an empty folder with a spinner.
            val job = listing.load(
                path = path,
                folderOverride = state.folder,
                animate = animate,
                highlightPath = host.listingHighlightPath,
                highlightDirectory = host.listingHighlightDirectory,
                onNavigationLoaded = host::onFolderLoaded,
                onHighlightConsumed = host::onHighlightConsumed,
            )
            if (job != null) {
                val fast = withTimeoutOrNull(PROGRESS_POPUP_DELAY) {
                    job.join()
                    true
                } ?: false
                if (!fast && !job.isCompleted) {
                    val finished = host.popup<Boolean> { resolve ->
                        LaunchedEffect(job) {
                            job.join()
                            resolve(true)
                        }
                        OpeningProgressDialog(
                            progress = listing.loadProgress,
                            onCancel = {
                                listing.cancelLoading()
                                resolve(false)
                            },
                        )
                    }
                    if (finished != true) {
                        listing.cancelLoading()
                        host.dismissPending()
                        return
                    }
                }
            }
            host.commit { h, dark, modifier ->
                FolderSessionView(this).Content(h, dark, modifier)
            }
        } else {
            host.commit { h, dark, modifier ->
                FolderSessionView(this).Content(h, dark, modifier)
            }
            listing.load(
                path = path,
                folderOverride = state.folder,
                animate = animate,
                highlightPath = host.listingHighlightPath,
                highlightDirectory = host.listingHighlightDirectory,
                onNavigationLoaded = host::onFolderLoaded,
                onHighlightConsumed = host::onHighlightConsumed,
            )
        }
    }

    override val locationInfo: DirectoryStats
        get() {
            val live = listing.directoryInfo
            if (live.totalBytes > 0 || live.usableBytes > 0) return live
            return state.cachedInfo ?: live
        }

    override val title: String?
        get() {
            return state.title?.takeIf { it.isNotBlank() }
                ?: state.folder?.name?.takeIf { it.isNotBlank() }
                ?: state.path.toString().pathLabel()
        }

    override val visitEntry: HomeEntry?
        get() {
            val path = pagePath
            if (listing.loadedPath != path || listing.error != null) return null
            return HomeEntry(HomeEntryKind.FOLDER, path, title.orEmpty(), path)
        }

    override fun pathBar(context: Context): RendererPath? {
        val path = state.path.toString()
        if (path.isBlank()) return null
        return RendererPath(
            title = path,
            caption = "".takeIf { it.isNotEmpty() },
            editText = path,
        )
    }

    override fun titleSlot(): TitleSlot? {
        if (!filterOpen) return null
        return { modifier ->
            FilterTitle(
                text = filterText,
                onTextChange = ::setFilter,
                onClose = ::closeFilter,
                modifier = modifier,
            )
        }
    }

    internal val terminalPath: String?
        get() = listing.loadedPath?.takeIf {
            if (TerminalAccess.api == null) return@takeIf false
            val folder = listing.loadedFolder ?: return@takeIf false
            val exec = folder.provider as? ExecProvider ?: return@takeIf false
            runCatching { exec.terminalPath(folder, folder) }.getOrNull() != null
        }

    override fun matchesLocation(path: String): Boolean = true

    override fun menuItems(context: Context): List<RendererMenuItem> = buildList {
        add(
            RendererMenuItem(
                title = context.folderText("refresh"),
                icon = FolderIcons.Refresh,
                priority = 400,
                onClick = { listing.refresh(animate = true) },
            ),
        )
        add(
            RendererMenuItem(
                title = context.folderText("filter_title"),
                icon = FolderIcons.FilterAlt,
                priority = 300,
                onClick = ::toggleFilter,
            ),
        )
        add(
            RendererMenuItem(
                title = context.folderText("sort_title"),
                icon = FolderIcons.Sort,
                priority = 200,
                onClick = { showSortDialog = true },
            ),
        )
        val hereFolder = listing.loadedFolder ?: state.folder
        add(
            RendererMenuItem(
                title = context.folderText("select_here"),
                icon = FolderIcons.SelectAll,
                enabled = hereFolder != null && !listing.selectionLocked && !listing.isLoading,
                priority = 100,
                onClick = ::openHereMenu,
            ),
        )
        val entry = visitEntry
        val bookmarks = folderSession.host?.bookmarks
        if (entry != null && bookmarks != null) {
            val bookmarked = bookmarks.isBookmarked(entry)
            add(
                RendererMenuItem(
                    title = context.folderText(if (bookmarked) "bookmark_remove" else "bookmark_add"),
                    icon = if (bookmarked) FolderIcons.Star else FolderIcons.StarBorder,
                    onClick = { bookmarks.toggle(entry) },
                ),
            )
        }
    }

    /** Open the file menu for the folder being browsed, or its archive file at a view root. */
    internal fun openHereMenu() {
        val folder = listing.loadedFolder ?: state.folder ?: return
        val host = folderSession.host ?: return
        if (listing.selectionLocked || listing.isLoading) return
        val path = pagePath
        hereMenuJob?.cancel()
        hereMenuJob = folderSession.scope.launch {
            val node = if (folder.path.isViewed &&
                folder.path.views.lastOrNull().isNullOrEmpty()
            ) {
                val backing = folder.path.parent() ?: return@launch
                withContext(Dispatchers.IO) { vfs.node(backing).getOrNull() }
            } else {
                folder
            }
            if (node == null) return@launch
            // Resolving an archive backing file may outlive this location.
            if (host !== folderSession.host || pagePath != path || listing.isLoading) return@launch
            host.showFileMenu(listOf(ClipboardEntry(node, node.name)))
        }
    }

    internal fun openEntryMenu(entry: FileEntry) {
        val host = folderSession.host ?: return
        host.showFileMenu(listing.clipboardEntries(listOf(entry)))
    }

    override val capabilities: RenderCapabilities
        get() {
            val folder = listing.loadedFolder
            val up = folder?.parent?.let { parent -> { openParent(parent) } }
            val terminal = folder?.let { current ->
                // The terminal addon owns the tab implementation; without it
                // there is nowhere to open a terminal from this folder.
                if (TerminalAccess.api == null) return@let null
                val exec = current.provider as? ExecProvider ?: return@let null
                if (runCatching { exec.terminalPath(current, current) }.getOrNull() == null) {
                    return@let null
                }
                TerminalFactory { ctx ->
                    TerminalAccess.api?.newTab(
                        TerminalSpawnSpec(
                            ctx,
                            current.name,
                            exec,
                            current,
                            vfs,
                        ) { rows, cols, terminalId ->
                            exec.terminal(current, rows, cols, terminalId)
                        },
                    )
                }
            }
            val caps = listing.loadedCapabilities
            return RenderCapabilities(
                create = if (caps.createFile != null || caps.createDirectory != null) {
                    { showCreateDialog = true }
                } else {
                    null
                },
                rename = if (caps.rename != null) ::requestRename else null,
                delete = if (caps.delete != null) ::requestDelete else null,
                up = up,
                terminal = terminal,
                select = this,
            )
        }

    /** Up: route the owning folder and append it as a new stop. */
    private fun openParent(parent: VFolder) {
        val session = folderSession
        val host = session.host ?: return
        session.scope.launch {
            try {
                host.open(host.opener.route(parent))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                host.reportError(error)
            }
        }
    }

    internal fun createEntry(context: Context, name: String, directory: Boolean) {
        val caps = listing.loadedCapabilities
        showCreateDialog = false
        folderSession.scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (directory) {
                        caps.createDirectory?.invoke(name)?.getOrThrow()
                            ?: error("cannot create a folder here")
                    } else {
                        caps.createFile?.invoke(name)?.getOrThrow()
                            ?: error("cannot create a file here")
                    }
                }
            }
            Toast.makeText(
                context,
                result.exceptionOrNull()?.let { it.errorText() }
                    ?: context.folderText("toast_created", name),
                Toast.LENGTH_SHORT,
            ).show()
            listing.refresh(animate = true)
        }
    }

    /** Open the renderer's own delete confirmation for [entries]. */
    internal fun requestDelete(entries: List<FileEntry>) {
        deleteEntries = entries
    }

    /** Open a single rename, or the batch rename when several are selected. */
    internal fun requestRename(entries: List<FileEntry>) {
        if (entries.size > 1) {
            batchRenameEntries = entries
        } else {
            renameEntry = entries.firstOrNull()
        }
    }

    internal fun delete(context: Context, entries: List<FileEntry>) {
        deleteEntries = null
        if (entries.isEmpty() || deleteProgress != null) return
        val nodes = entries.map { entry -> listing.nodeFor(entry) }
        deleteProgress = DeleteProgress(0, 0, 0, 0, entries.first().name)
        lateinit var job: Job
        job = folderSession.scope.launch(start = CoroutineStart.LAZY) {
            var failure: Throwable? = null
            var cancelled = false
            try {
                val delete = listing.loadedCapabilities.delete ?: error("cannot delete here")
                val totals = withContext(Dispatchers.IO) {
                    entries.mapIndexed { index, entry ->
                        val node = nodes[index]
                        if (node != null) measureNode(node)
                        else NodeTotals(entry.size.coerceAtLeast(0L), 1L)
                    }
                }
                val totalBytes = totals.sumOf { it.bytes }
                val totalItems = totals.sumOf { it.items }
                var completedBytes = 0L
                var completedItems = 0L
                deleteProgress = DeleteProgress(
                    totalBytes,
                    completedBytes,
                    totalItems,
                    completedItems,
                    entries.first().name,
                )
                for ((index, entry) in entries.withIndex()) {
                    deleteProgress = DeleteProgress(
                        totalBytes,
                        completedBytes,
                        totalItems,
                        completedItems,
                        entry.name,
                    )
                    val result = withContext(Dispatchers.IO) {
                        runCatching { delete(entry.name).getOrThrow() }
                    }
                    if (result.isFailure) {
                        failure = result.exceptionOrNull()
                        break
                    }
                    completedBytes += totals[index].bytes
                    completedItems += totals[index].items
                    deleteProgress = DeleteProgress(
                        totalBytes,
                        completedBytes,
                        totalItems,
                        completedItems,
                        entry.name,
                    )
                }
            } catch (cancelledError: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw cancelledError
            } catch (error: Throwable) {
                failure = error
            } finally {
                if (deleteJob === job) {
                    deleteJob = null
                    deleteProgress = null
                    if (!cancelled) {
                        val error = failure
                        Toast.makeText(
                            context,
                            when {
                                error != null -> error.errorText()
                                entries.size == 1 -> context.folderText("toast_deleted", entries.first().name)
                                else -> context.folderText("toast_deleted_count", entries.size)
                            },
                            Toast.LENGTH_SHORT,
                        ).show()
                        listing.clearSelection()
                    }
                    listing.refresh(animate = true)
                }
            }
        }
        deleteJob = job
        job.start()
    }

    internal fun cancelDelete() {
        deleteJob?.cancel()
    }

    internal fun rename(context: Context, entry: FileEntry, newName: String) {
        renameEntry = null
        folderSession.scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rename = listing.loadedCapabilities.rename ?: error("cannot rename here")
                    rename(entry.name, newName).getOrThrow()
                }
            }
            Toast.makeText(
                context,
                if (result.isSuccess) context.folderText("toast_renamed", newName)
                else result.exceptionOrNull()?.errorText().orEmpty(),
                Toast.LENGTH_SHORT,
            ).show()
            listing.refresh(animate = true)
        }
    }

    internal fun batchRename(context: Context, entries: List<FileEntry>, pattern: String, replacement: String) {
        batchRenameEntries = null
        val regex = runCatching { Regex(pattern) }.getOrNull()
        folderSession.scope.launch {
            val failures = if (regex == null) {
                listOf(IllegalArgumentException(context.folderText("toast_failed")))
            } else {
                withContext(Dispatchers.IO) {
                    val rename = listing.loadedCapabilities.rename ?: error("cannot rename here")
                    entries.mapNotNull { entry ->
                        val newName = regex.replace(entry.name, replacement)
                        if (newName.isBlank() || newName == entry.name) {
                            null
                        } else {
                            runCatching { rename(entry.name, newName).getOrThrow() }
                                .exceptionOrNull()
                        }
                    }
                }
            }
            Toast.makeText(
                context,
                if (failures.isEmpty()) context.folderText("toast_renamed", entries.size.toString())
                else failures.first().errorText(),
                Toast.LENGTH_SHORT,
            ).show()
            if (failures.isEmpty()) listing.clearSelection()
            listing.refresh(animate = true)
        }
    }

    override val clipboardSink: ClipboardSink? = object : ClipboardSink {
        override fun accepts(state: ClipboardState): Boolean {
            val folder = listing.loadedFolder ?: return false
            val caps = listing.loadedCapabilities
            if (!state.inTransfer) return false
            val operation = state.operation
            if (operation != null) return operation.accepts(folder, caps)
            return caps.createFile != null || caps.createDirectory != null
        }

        override fun destinationFolder(): VFolder? = listing.loadedFolder
    }

    override fun blur() {
        entered = false
        hereMenuJob?.cancel()
        showCreateDialog = false
        showSortDialog = false
        listing.clearDisplayedSelection()
    }

    override fun leave() {
        if (listing.loadedPath != null) {
            refreshOnEnter = true
            listing.prepareRefreshAnimation()
        }
    }

    override fun dispose() = folderSession.dispose()

    override fun reset() {
        entered = false
        folderSession.reset()
    }
}

/** View half of the directory renderer; all state stays in the renderer. */
internal class FolderSessionView(
    private val renderer: FolderRenderer,
) : SessionView {
    @Composable
    override fun Content(host: RendererContext, darkTheme: Boolean, modifier: Modifier) {
        val listing = renderer.listing
        renderer.bindHost(host)
        val path = renderer.state.path.toString()
        renderer.syncPath(path)
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val selectionMode = (host as? EntrySelectionHost)?.entrySelectionMode
        Box(modifier) {
            FolderContent(
                listing = listing,
                path = path,
                worldId = host.worldId,
                committedPath = path,
                inTransfer = host.clipboardInTransfer,
                folderOverride = renderer.folderNode(),
                singleSelection = selectionMode?.multiple == false,
                entryFilter = selectionMode?.filter ?: { true },
                navigateFoldersInSelection = selectionMode != null,
                rangeSelectionEnabled = selectionMode == null,
                errorContent = { error, retry -> host.ErrorContent(error, retry) },
                scrollToPath = host.listingScrollToPath,
                highlightPath = host.listingHighlightPath,
                highlightDirectory = host.listingHighlightDirectory,
                onNavigationCancelled = host::onFolderCancelled,
                onScrollConsumed = host::onScrollConsumed,
                onHighlightConsumed = host::onHighlightConsumed,
                onOpenEntry = { entry, node ->
                    if (selectionMode != null || node == null) {
                        host.openEntry(entry, node)
                    } else {
                        scope.launch {
                            try {
                                val opened = host.opener.route(node)
                                seedVolumeFacts(opened, listing)
                                host.open(opened)
                            } catch (error: kotlinx.coroutines.CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                host.reportError(error)
                            }
                        }
                    }
                },
                onLongPress = { entry ->
                    if (selectionMode == null || selectionMode.longPressMenu) {
                        renderer.openEntryMenu(entry)
                    } else if (selectionMode.multiple && !entry.isDirectory) {
                        host.openEntry(entry, listing.nodeFor(entry))
                    }
                },
                onCancelOpening = host::cancelOpening,
                onFileDragStart = host::onFileDragStart,
                onFileDragEnd = host::onFileDragEnd,
            )
            if (renderer.showCreateDialog) {
                CreateDialog(
                    initialPath = listing.loadedPath ?: path,
                    onDismiss = { renderer.showCreateDialog = false },
                    onCreateFile = { name -> renderer.createEntry(context, name, directory = false) },
                    onCreateFolder = { name -> renderer.createEntry(context, name, directory = true) },
                )
            }
            if (renderer.showSortDialog) {
                SortDialog(
                    currentMode = listing.sortMode,
                    currentReverse = listing.sortReverse,
                    onDismiss = { renderer.showSortDialog = false },
                    onConfirm = { mode, reverse ->
                        listing.setSort(mode, reverse)
                        renderer.showSortDialog = false
                    },
                )
            }
            renderer.deleteEntries?.let { entries ->
                DeleteConfirmDialog(
                    entries = entries,
                    onDismiss = { renderer.deleteEntries = null },
                    onConfirm = { renderer.delete(context, entries) },
                )
            }
            renderer.deleteProgress?.let { progress ->
                DeleteProgressDialog(
                    progress = progress,
                    onCancel = { renderer.cancelDelete() },
                )
            }
            renderer.renameEntry?.let { entry ->
                RenameDialog(
                    entry = entry,
                    onDismiss = { renderer.renameEntry = null },
                    onConfirm = { newName -> renderer.rename(context, entry, newName) },
                )
            }
            renderer.batchRenameEntries?.let { entries ->
                BatchRenameDialog(
                    count = entries.size,
                    onDismiss = { renderer.batchRenameEntries = null },
                    onConfirm = { pattern, replacement ->
                        renderer.batchRename(context, entries, pattern, replacement)
                    },
                )
            }
        }
    }
}

private fun Throwable.errorText(): String = message ?: toString()
