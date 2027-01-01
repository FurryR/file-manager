package io.furryr.file.picker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.AddonHost
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.DefaultPath
import io.furryr.file.R
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.Path
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.addon.api.ClipboardEntry
import io.furryr.file.addon.api.ContextMenu
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererContent
import io.furryr.file.addon.api.EntrySelectionMode
import io.furryr.file.addon.api.EntrySelectionHost
import io.furryr.file.addon.api.SelectCapabilities
import io.furryr.file.home.HomeStore
import io.furryr.file.ui.components.BottomToolbar
import io.furryr.file.ui.components.BottomToolbarAction
import io.furryr.file.ui.components.VerticalToolbar
import io.furryr.file.ui.components.FileDrawer
import io.furryr.file.ui.components.TitleBlock
import io.furryr.file.ui.shell.GenericLoaderDialog
import io.furryr.file.ui.shell.PathEditScrim
import io.furryr.file.ui.shell.windowIsLandscape
import io.furryr.file.ui.state.rememberLocationCollections
import io.furryr.file.ui.util.PathSuggestion
import io.furryr.file.ui.util.PathSuggestionSource
import io.furryr.file.ui.util.PathSuggestions
import io.furryr.file.ui.util.errorText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext

/**
 * The picker shell.
 *
 * It deliberately mirrors the file manager's one-folder view: the same drawer,
 * path bar, folder rows, selection backgrounds and bottom toolbar. It has no
 * tab strip, no terminal and no editor/browser opener; the bottom action is
 * the only destination for a routed file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePickerApp(
    world: AppWorld,
    request: PickerRequest,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onCancel: () -> Unit,
    onPickFiles: (List<VFile>) -> Unit,
    onPickFolder: (VFolder) -> Unit,
    onCreated: (VFile) -> Unit,
) {
    val context = LocalContext.current
    val landscape = windowIsLandscape()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var select by remember(world) { mutableStateOf<SelectCapabilities?>(null) }
    var activeRenderer by remember(world) { mutableStateOf<RendererBase<*>?>(null) }
    var rendererContent by remember(world) { mutableStateOf<RendererContent?>(null) }
    var rendererHost by remember(world) { mutableStateOf<RendererContext?>(null) }
    var popupContent by remember(world) { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var renderingJob by remember(world) { mutableStateOf<Job?>(null) }
    var path by rememberSaveable { mutableStateOf(request.initialPath) }
    var triedFallback by rememberSaveable { mutableStateOf(false) }
    var loadRevision by remember { mutableIntStateOf(0) }
    var createName by rememberSaveable { mutableStateOf(request.suggestedName) }
    var createBusy by remember { mutableStateOf(false) }
    var operationError by remember { mutableStateOf<String?>(null) }
    // A selection made from a renderer page (browser/archive/link) is a real
    // node rather than a folder row.
    var directFile by remember { mutableStateOf<VFile?>(null) }
    var forcedFactoryId by remember { mutableStateOf<String?>(null) }
    var fileMenu by remember(world) { mutableStateOf<PickerFileMenu?>(null) }
    var chooserFile by remember(world) { mutableStateOf<VFile?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val locations = rememberLocationCollections(world)

    // Back/Forward are the picker's folder history. It is deliberately kept
    // local to the shell: a picker is one folder view, not a tab.
    var history by remember { mutableStateOf(listOf(path)) }
    var historyIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        // An activity recreate restores the path but not this small stack.
        if (history.getOrNull(historyIndex) != path) {
            history = listOf(path)
            historyIndex = 0
        }
    }

    var titleEditing by remember { mutableStateOf(false) }
    var topBarBounds by remember { mutableStateOf<Rect?>(null) }
    var sideBarWidthPx by remember { mutableStateOf(0f) }
    val sideBarWidth = if (landscape) with(density) { sideBarWidthPx.toDp() } else 0.dp

    DisposableEffect(world) {
        // Picker results and edits capture nodes. Keep this activity's selection
        // intact instead of pretending those resources can migrate generations.
        val detach = io.furryr.file.AddonHost.attachShell(
            check = { throw io.furryr.file.AddonHostReloadRefused(context.getString(R.string.addon_reload_busy)) },
            stop = {
                locations.stop()
                renderingJob?.cancelAndJoin()
                scope.coroutineContext[Job]?.cancelAndJoin()
                activeRenderer?.dispose()
                activeRenderer = null
                rendererContent = null
                rendererHost = null
                select = null
                directFile = null
            },
        )
        onDispose {
            detach()
            activeRenderer?.dispose()
            activeRenderer = null
            rendererContent = null
            rendererHost = null
            directFile = null
            select = null
        }
    }

    val entryFilter: (FileEntry) -> Boolean = remember(request.mode, request.mimeTypes, world) {
        { entry ->
            when {
                entry.isDirectory -> true
                request.mode != PickerMode.OPEN -> false
                else -> {
                    val mime = ContentTypes.fromName(entry.name)
                    request.accepts(entry.name) ||
                        (mime != null && world.proxies.forMime(mime) != null)
                }
            }
        }
    }

    val loadedFolder = select?.loadedFolder?.takeIf { select?.loadedPath == path }
    val parentPath = (loadedFolder?.parent?.path
        ?: runCatching { Path.parse(path).parent() }.getOrNull())
        ?.toString()
    val selectedFiles = directFile?.let { listOf(it) }
        ?: select?.selectedEntries?.mapNotNull { select?.nodeFor(it) as? VFile }.orEmpty()

    fun clearTransient() {
        select?.clearSelection()
        directFile = null
        operationError = null
        forcedFactoryId = null
    }

    fun replacePath(next: String) {
        clearTransient()
        path = next
        history = listOf(next)
        historyIndex = 0
    }

    fun navigate(next: String) {
        if (next == path) return
        clearTransient()
        path = next
        history = history.take(historyIndex + 1) + next
        historyIndex = history.lastIndex
    }

    fun navigateToFile(file: VFile, factoryId: String? = null) {
        clearTransient()
        forcedFactoryId = factoryId
        val next = file.path.toString()
        if (next == path) {
            loadRevision++
        } else {
            path = next
            history = history.take(historyIndex + 1) + next
            historyIndex = history.lastIndex
        }
    }

    fun goBack() {
        if (historyIndex <= 0) return
        clearTransient()
        historyIndex--
        path = history[historyIndex]
    }

    fun goForward() {
        if (historyIndex >= history.lastIndex) return
        clearTransient()
        historyIndex++
        path = history[historyIndex]
    }

    fun goUp() {
        val parent = parentPath
        if (parent != null) navigate(parent) else onCancel()
    }

    fun closeDrawer() {
        scope.launch { drawerState.close() }
    }

    // Single-tap selection and browser/link selection share one callback.
    val selection = world.pickerSelection
    DisposableEffect(selection, select) {
        selection?.onSelect = { file ->
            scope.launch {
                val current = select
                val path = file.path.toString()
                val entry = current?.entries?.firstOrNull {
                    !it.isDirectory && (it.path == path || it.name == file.name)
                }
                if (current != null && entry != null) {
                    directFile = null
                    if (request.allowMultiple) {
                        current.toggleSelection(entry)
                    } else {
                        current.setSelection(
                            setOf(entry.path),
                            current.entries.indexOf(entry),
                        )
                    }
                } else {
                    current?.clearSelection()
                    directFile = file
                }
            }
        }
        onDispose { selection?.onSelect = null }
    }

    LaunchedEffect(select?.error, select?.loadedPath, path) {
        if (select?.error == null && select?.loadedPath == path) {
            triedFallback = true
            return@LaunchedEffect
        }
        if (select?.error is NodeNotFoundException && !triedFallback && path == request.initialPath && path != "/") {
            triedFallback = true
            replacePath("/")
        }
    }

    fun open(entry: FileEntry, node: VNode?) {
        directFile = null
        if (node is VFolder) {
            navigate(node.path.toString())
            return
        }
        if (node == null && entry.isDirectory) {
            navigate(entry.path)
            return
        }
        scope.launch {
            operationError = null
            runCatchingCancellable {
                val file = withContext(Dispatchers.IO) {
                    node as? VFile ?: world.vfs.file(entry.path).getOrThrow()
                }
                val proxied = withContext(Dispatchers.IO) {
                    val mime = file.stat().getOrNull()?.mime
                    mime != null && world.proxies.forMime(mime) != null
                }
                if (proxied) {
                    navigate(file.path.enterViewRoot().toString())
                } else {
                    // Single tap selects a regular file; open-with stays on the
                    // long-press menu.
                    selection?.select(file)
                }
            }.onFailure { operationError = context.errorText(it) }
        }
    }

    fun refresh() {
        val current = select
        if (current == null) loadRevision++ else current.refreshListing(animate = false)
    }

    // Compose the renderer's committed view, just like the main shell. Only
    // entry filtering and selection belong to the picker.
    LaunchedEffect(path, world, loadRevision) {
        val job = currentCoroutineContext()[Job]
        renderingJob = job
        job?.invokeOnCompletion {
            if (renderingJob === job) renderingJob = null
        }
        select = null
        rendererContent = null
        rendererHost = null
        activeRenderer?.dispose()
        activeRenderer = null
        val hostScope = scope
        val hostContext = context
        val host = object : RendererContext, EntrySelectionHost {
            override val scope = hostScope
            override val context = hostContext
            override val vfs = world.vfs
            override val worldId = world.id
            override val opener = world.opener
            override val pickerSelection = selection
            override val entrySelectionMode = EntrySelectionMode(
                multiple = request.allowMultiple,
                filter = entryFilter,
                longPressMenu = true,
            )
            override fun navigate(node: VNode, rendererId: String?) {
                navigate(node.path.toString())
            }
            override fun openEntry(entry: FileEntry, node: VNode?) = open(entry, node)
            override fun updateTitle(title: String?) = Unit
            override fun reportError(error: Throwable) {
                operationError = context.errorText(error)
            }
            @Composable
            override fun ErrorContent(error: Throwable, retry: () -> Unit) {
                io.furryr.file.render.DefaultRendererErrorView.Content(error, this, retry)
            }
            override fun dismissPending() = Unit
            override suspend fun <T> popup(content: @Composable ((T) -> Unit) -> Unit): T? {
                if (rendererHost !== this || popupContent != null) return null
                val result = CompletableDeferred<T?>()
                val popup: @Composable () -> Unit = { content { result.complete(it) } }
                popupContent = popup
                return try {
                    result.await()
                } finally {
                    if (popupContent === popup) popupContent = null
                }
            }
            override fun commit(content: RendererContent) {
                rendererHost = this
                rendererContent = content
            }
            override fun showFileMenu(entries: List<ClipboardEntry>, onDismiss: () -> Unit) {
                fileMenu = PickerFileMenu(entries, onDismiss)
            }
            override fun openFile(file: VFile, stat: ProviderStat?) {
                navigateToFile(file)
            }
            override fun copyFile(file: VFile, stat: ProviderStat?) = Unit
            override fun shareFile(file: VFile, stat: ProviderStat?) = Unit
        }
        runCatchingCancellable {
            val renderer = withContext(Dispatchers.IO) {
                val node = world.vfs.node(Path.parse(path)).getOrThrow()
                val forced = forcedFactoryId?.let { id ->
                    world.opener.options.firstOrNull { it.option.id == id }
                }
                if (forced != null) {
                    val file = node as? VFile ?: error("not a file: $path")
                    forced.create(file).getOrThrow()
                } else {
                    val mimeHint = (node as? VFile)
                        ?.takeIf { it.liveAddress != null }
                        ?.let { "text/html" }
                    world.opener.route(node, mimeHint)
                }
            }
            activeRenderer = renderer
            renderer.enter(host)
            select = renderer.capabilities.select
        }.onFailure { error ->
            activeRenderer?.dispose()
            activeRenderer = null
            select = null
            if (error is NodeNotFoundException && !triedFallback && path == request.initialPath && path != "/") {
                triedFallback = true
                replacePath("/")
            } else {
                host.commit { ctx, _, modifier ->
                    Box(modifier) {
                        ctx.ErrorContent(error) { loadRevision++ }
                    }
                }
            }
        }
    }

    fun save() {
        val name = createName.trim()
        if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\\' in name) {
            operationError = context.getString(R.string.picker_invalid_name)
            return
        }
        val folder = loadedFolder ?: return
        scope.launch {
            createBusy = true
            operationError = null
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatchingCancellable {
                        val existing = folder.child(name)
                        existing.exceptionOrNull()?.let { if (it !is NodeNotFoundException) throw it }
                        check(existing.isFailure) { context.getString(R.string.picker_name_exists) }
                        folder.destination(name).getOrThrow()
                    }
                }
                result.fold(
                    onSuccess = { onCreated(it) },
                    onFailure = { operationError = context.errorText(it) },
                )
            } finally {
                createBusy = false
            }
        }
    }

    BackHandler {
        when {
            historyIndex > 0 -> goBack()
            parentPath != null -> goUp()
            else -> onCancel()
        }
    }

    // The same address-bar rows as the manager; a picker never leaves the
    // device, so no internet completions.
    val homeRevision = HomeStore.revision()
    val homeRecent = remember(homeRevision) { HomeStore.recent() }
    val homeBookmarks = remember(homeRevision) { HomeStore.bookmarks() }
    val pathSuggestionSource = remember(homeBookmarks, homeRecent, world) {
        object : PathSuggestionSource {
            override fun local(query: String): List<PathSuggestion> =
                PathSuggestions.local(query, homeBookmarks, homeRecent)

            override suspend fun remote(query: String): List<PathSuggestion> =
                PathSuggestions.remote(query, AddonHost.runtime.registry.searchProviders())

            // A picker lands on folders; a typed file is not a browsable stop.
            override suspend fun listing(query: String): List<PathSuggestion> {
                val providers = AddonHost.runtime.registry.searchProviders()
                return PathSuggestions.listing(world.files, query, includeFiles = false) { candidate ->
                    providers.any { it.normalize(candidate) != null }
                }
            }
        }
    }

    fun submitAddress(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) {
            navigate(DefaultPath)
            return
        }
        scope.launch {
            val parsed = runCatching { Path.parse(input) }.getOrNull()
            val node = if (parsed != null) {
                withContext(Dispatchers.IO) { world.vfs.node(parsed) }.getOrNull()
            } else {
                null
            }
            if (node != null || input.startsWith("/") ||
                runCatching { parsed?.scheme }.getOrNull() != null
            ) {
                navigate(input)
                return@launch
            }
            val providers = AddonHost.runtime.registry.searchProviders()
            val target = providers.firstNotNullOfOrNull { it.normalize(input) }
                ?: providers.firstNotNullOfOrNull { it.resolve(input)?.target }
            navigate(target ?: input)
        }
    }

    fun chooseTitleSuggestion(suggestion: PathSuggestion) {
        navigate(suggestion.target)
    }

    val selectLabel = if (request.allowMultiple && selectedFiles.isNotEmpty()) {
        context.getString(R.string.picker_select_count, selectedFiles.size)
    } else {
        context.getString(R.string.picker_select)
    }
    val primaryEnabled = when (request.mode) {
        PickerMode.OPEN -> selectedFiles.isNotEmpty()
        PickerMode.CREATE -> loadedFolder != null && createName.isNotBlank() && !createBusy
        PickerMode.TREE -> loadedFolder != null
    }
    val bottomActions = listOf(
        BottomToolbarAction(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = stringResource(R.string.cd_back),
            enabled = historyIndex > 0,
            onClick = ::goBack,
        ),
        BottomToolbarAction(
            icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(R.string.cd_forward),
            enabled = historyIndex < history.lastIndex,
            onClick = ::goForward,
        ),
        BottomToolbarAction(
            icon = Icons.Default.Done,
            contentDescription = when (request.mode) {
                PickerMode.OPEN -> selectLabel
                PickerMode.CREATE -> stringResource(R.string.picker_save)
                PickerMode.TREE -> stringResource(R.string.picker_use_folder)
            },
            enabled = primaryEnabled,
            onClick = {
                when (request.mode) {
                    PickerMode.OPEN -> onPickFiles(selectedFiles)
                    PickerMode.CREATE -> save()
                    PickerMode.TREE -> loadedFolder?.let(onPickFolder)
                }
            },
        ),
        BottomToolbarAction(
            icon = Icons.Default.Close,
            contentDescription = stringResource(R.string.picker_cancel),
            onClick = onCancel,
        ),
        BottomToolbarAction(
            icon = Icons.Default.KeyboardArrowUp,
            contentDescription = stringResource(R.string.picker_up),
            enabled = parentPath != null,
            onClick = ::goUp,
        ),
    )

    ModalNavigationDrawer(
        drawerState = drawerState,
        // The path edit scrim dims everything below the top bar; letting the
        // drawer's edge gesture open over it leaves two overlays active.
        gesturesEnabled = !titleEditing,
        drawerContent = {
            FileDrawer(
                vfs = world.vfs,
                darkTheme = darkTheme,
                onToggleTheme = onToggleTheme,
                onSettingsClick = {},
                allowEdit = false,
                showTools = false,
                localOnly = request.localOnly,
                locationEntries = locations.locationEntries.mapValues { (_, entries) ->
                    entries.filter { !request.localOnly || it.local }
                },
                onOpenLocation = { entry ->
                    navigate(entry.root)
                    closeDrawer()
                },
            )
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.padding(end = sideBarWidth),
                topBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .onGloballyPositioned { topBarBounds = it.boundsInWindow() },
                    ) {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                scrolledContainerColor = Color.Transparent,
                            ),
                            title = {
                                val titleSlot = activeRenderer?.titleSlot()
                                if (titleSlot != null) {
                                    titleSlot(Modifier)
                                } else {
                                    val rendererPath = activeRenderer?.pathBar(context)
                                    val displayPath = rendererPath?.title ?: path
                                    TitleBlock(
                                        path = path,
                                        info = if (select?.loadedPath == path) {
                                            select?.directoryInfo ?: DirectoryStats()
                                        } else {
                                            DirectoryStats()
                                        },
                                        onNavigate = ::submitAddress,
                                        displayPath = displayPath,
                                        editText = rendererPath?.editText ?: displayPath,
                                        editable = rendererPath?.editable ?: true,
                                        detail = rendererPath?.caption
                                            ?: if (selectedFiles.isNotEmpty()) selectLabel else null,
                                        suggestionSource = pathSuggestionSource,
                                        suggestionAnchor = topBarBounds,
                                        suggestionRightInset = sideBarWidth,
                                        onSuggestion = ::chooseTitleSuggestion,
                                        onEditingChange = { titleEditing = it },
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = { scope.launch { drawerState.open() } },
                                    enabled = !titleEditing,
                                ) {
                                    Icon(
                                        Icons.Default.Menu,
                                        contentDescription = stringResource(R.string.cd_menu),
                                    )
                                }
                            },
                            actions = {
                                var showMenu by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { showMenu = true }) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = stringResource(R.string.cd_more),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.refresh)) },
                                            leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                            onClick = {
                                                refresh()
                                                showMenu = false
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    }
                },
                bottomBar = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface),
                    ) {
                        operationError?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        if (request.mode == PickerMode.CREATE) {
                            Surface(tonalElevation = 2.dp) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = createName,
                                        onValueChange = { createName = it },
                                        label = { Text(stringResource(R.string.picker_file_name)) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        if (!landscape) {
                            BottomToolbar(
                                canGoBack = false,
                                canGoForward = false,
                                canGoParent = false,
                                onBack = {},
                                onForward = {},
                                onCreate = {},
                                onTerminal = {},
                                onParent = {},
                                actions = bottomActions,
                            )
                        }
                    }
                },
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    val content = rendererContent
                    val host = rendererHost
                    if (content != null && host != null) {
                        content(host, darkTheme, Modifier.fillMaxSize())
                    }
                }
            }
            if (landscape) {
                VerticalToolbar(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .onGloballyPositioned { sideBarWidthPx = it.size.width.toFloat() }
                        .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical)),
                    canGoBack = false,
                    canGoForward = false,
                    canGoParent = false,
                    onBack = {},
                    onForward = {},
                    onCreate = {},
                    onTerminal = {},
                    onParent = {},
                    actions = bottomActions,
                )
            }
            PathEditScrim(
                visible = titleEditing,
                topBarHeightPx = topBarBounds?.height ?: 0f,
                endInset = sideBarWidth,
            )
        }
    }
    fileMenu?.let { menu ->
        val file = menu.entries.firstOrNull()?.node as? VFile
        if (file == null) {
            LaunchedEffect(menu) {
                menu.dismiss()
                fileMenu = null
            }
        } else {
            val entry = FileEntry(
                name = file.name,
                path = file.path.toString(),
                isDirectory = false,
                modifiedAt = 0L,
            )
            ContextMenu(
                entry = entry,
                onDismiss = {
                    fileMenu = null
                    menu.dismiss()
                },
                onCopy = {},
                onMove = {},
                onRename = {},
                onDelete = {},
                onProperties = {},
                onShare = {},
                onOpenWith = {
                    fileMenu = null
                    menu.dismiss()
                    chooserFile = file
                },
                onBookmark = {},
                canCopy = false,
                canMove = false,
                canShare = false,
                canModify = false,
                extensions = emptyList(),
                onExtension = {},
                openWithOnly = true,
            )
        }
    }
    chooserFile?.let { file ->
        val options = world.opener.options.map { it.option }
        GenericLoaderDialog(
            title = stringResource(R.string.open_with_title),
            options = options,
            onPick = { metadata ->
                chooserFile = null
                if (world.opener.options.any { it.option.id == metadata.id }) {
                    navigateToFile(file, metadata.id)
                }
            },
            onSystem = {
                chooserFile = null
                io.furryr.file.ui.util.openFile(
                    context,
                    FileEntry(
                        name = file.name,
                        path = file.path.toString(),
                        isDirectory = false,
                        modifiedAt = 0L,
                    ),
                    file,
                )
            },
            onDismiss = { chooserFile = null },
        )
    }
    popupContent?.invoke()
}

private data class PickerFileMenu(
    val entries: List<ClipboardEntry>,
    val dismiss: () -> Unit,
)
