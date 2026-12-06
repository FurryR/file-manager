package io.furryr.file.editor

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.furryr.addon.editor.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.furryr.file.addon.api.Factory
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.FactoryMetadata
import io.furryr.file.core.Path
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.Vfs
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.RenderCapabilities
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.TerminalFactory
import io.furryr.file.addon.api.TerminalAccess
import io.furryr.file.addon.api.TerminalSpawnSpec
import io.furryr.file.addon.api.PageSession
import io.furryr.file.addon.api.PageState
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererMenuItem
import io.furryr.file.addon.api.RendererPath
import io.furryr.file.addon.api.RendererSession
import io.furryr.file.addon.api.SessionView
import io.furryr.file.home.HomeEntry
import io.furryr.file.home.HomeEntryKind
import io.furryr.file.lsp.LspDiagnostic
import io.furryr.file.lsp.LspDocumentHandle
import io.furryr.file.lsp.LspRuntimeFacade
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.EditorKeyEvent
import io.github.rosemoe.sora.event.PublishSearchResultEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * One text buffer and its Sora view, owned by a tab. The view is created on
 * first composition and kept across tab switches, so undo history, cursor and
 * scroll position survive navigation exactly like the WebView does.
 */
class EditorPageState(
    initialLanguageId: String,
    initialText: String? = null,
    initialDirty: Boolean = false,
    initialCursorLine: Int = 0,
    initialCursorColumn: Int = 0,
    initialWrap: Boolean = false,
) : PageState() {
    var text: String? = initialText
    var dirty: Boolean = initialDirty
    var cursorLine: Int = initialCursorLine
    var cursorColumn: Int = initialCursorColumn
    var wrap: Boolean = initialWrap
    var languageId: String = initialLanguageId
}

private enum class EditorUnloadChoice { SAVE, DISCARD, CANCEL }

internal class EditorRendererSession(
    private val vfs: Vfs,
    val file: VFile,
    override val address: String,
    initialState: EditorPageState? = null,
) : PageSession<EditorPageState>(initialState) {
    private var host: RendererContext? = null
    internal val state: EditorPageState =
        seedState ?: EditorPageState(EditorLanguages.id(file.name))

    private var documentState by mutableStateOf<TextDocument?>(null)
    var document: TextDocument?
        get() = documentState
        private set(value) {
            documentState = value
            state.text = value?.text?.toString()
        }
    private var dirtyState by mutableStateOf(state.dirty)
    var dirty: Boolean
        get() = dirtyState
        private set(value) {
            dirtyState = value
            state.dirty = value
        }
    var saving by mutableStateOf(false)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
    var conflict by mutableStateOf(false)
        private set
    var showSearch by mutableStateOf(false)
    var query by mutableStateOf("")
    var replacement by mutableStateOf("")
    var matchCase by mutableStateOf(false)
    var regex by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)
        private set
    var matchCount by mutableIntStateOf(0)
        private set
    var showLanguagePicker by mutableStateOf(false)
    var showDiagnostics by mutableStateOf(false)
    var showGoto by mutableStateOf(false)
    var gotoLine by mutableStateOf("")
    var diagnostics by mutableStateOf<List<LspDiagnostic>>(emptyList())
        private set
    private var cursorLineState by mutableIntStateOf(state.cursorLine)
    var cursorLine: Int
        get() = cursorLineState
        private set(value) {
            cursorLineState = value
            state.cursorLine = value
        }
    private var cursorColumnState by mutableIntStateOf(state.cursorColumn)
    var cursorColumn: Int
        get() = cursorColumnState
        private set(value) {
            cursorColumnState = value
            state.cursorColumn = value
        }
    private var wrapState by mutableStateOf(state.wrap)
    var wrap: Boolean
        get() = wrapState
        private set(value) {
            wrapState = value
            state.wrap = value
        }
    var completionsEnabled by mutableStateOf(true)
        private set
    /** Bumped after every edit, so capability getters re-read undo state. */
    var revision by mutableIntStateOf(0)
        private set

    private var languageIdState by mutableStateOf(state.languageId)
    var languageId: String
        get() = languageIdState
        private set(value) {
            languageIdState = value
            state.languageId = value
        }
    /** Folder that owns this file; Up and the terminal action use it. */
    val parentFolder: VFolder? get() = file.parent
    /** Address of [parentFolder] in the same form the file bar uses. */
    val parentAddress: String?
        get() = parentFolder?.let { folder ->
            runCatching { folder.path.toString() }.getOrNull()
        }
    internal val terminalPath: String?
        get() {
            val folder = parentFolder ?: return null
            val exec = folder.provider as? ExecProvider ?: return null
            if (runCatching { exec.terminalPath(folder, folder) }.getOrNull() == null) return null
            return parentAddress
        }

    /** Up routes the folder that owns the edited file and appends it. */
    override val capabilities: RenderCapabilities
        get() {
            val folder = parentFolder
            val host = host
            val up = if (folder == null || host == null) {
                null
            } else {
                {
                    scope.launch {
                        try {
                            host.open(host.opener.route(folder))
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            host.reportError(error)
                        }
                    }
                    Unit
                }
            }
            val terminal = parentFolder?.let { folder ->
                (folder.provider as? ExecProvider)?.let { exec ->
                    TerminalFactory { ctx ->
                        TerminalAccess.api?.newTab(
                            TerminalSpawnSpec(
                                ctx,
                                folder.name,
                                exec,
                                folder,
                                vfs,
                            ) { rows, cols, terminalId ->
                                exec.terminal(folder, rows, cols, terminalId)
                            },
                        )
                    }
                }
            }
            return RenderCapabilities(up = up, terminal = terminal)
        }
    override val needsUnloadGuard: Boolean get() = true
    override val title: String get() = (if (dirty) "• " else "") + file.name
    override val visitEntry: HomeEntry?
        get() = if (document != null && error == null) {
            HomeEntry(HomeEntryKind.FILE, file.path.toString(), file.name, file.path.toString())
        } else null

    /**
     * A live resource and a view cannot commit bytes, and so can the providers
     * whose `open(WRITE)` is not implemented. The buffer stays viewable but
     * never pretends a save could succeed.
     */
    val readOnly: Boolean =
        file.path.isViewed ||
            !file.writable

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var appContext: Context? = null
    private var editorView: CodeEditor? = null
    private var lsp: LspDocumentHandle? = null
    private var lspJob: Job? = null
    private var lspGeneration = 0
    private var changeJob: Job? = null
    private var lastPublishedTitle: String? = null
    private var closed = false
    /** Continuation of a leave action waiting for the conflict dialog. */
    private var pendingSave: ((Boolean) -> Unit)? = null

    override val consumesEdgeGestures: Boolean get() = true

    internal fun useHost(host: RendererContext) {
        this.host = host
    }

    override suspend fun close(context: RendererContext): Boolean {
        if (saving) {
            appContext?.let { error = EditorText.get("editor_saving_wait") }
            return false
        }
        if (!dirty) return true
        val choice = context.popup<EditorUnloadChoice> { resolve ->
            AlertDialog(
                onDismissRequest = { resolve(EditorUnloadChoice.CANCEL) },
                title = { Text(EditorText.get("editor_unsaved")) },
                text = { Text(EditorText.get("editor_unsaved_message")) },
                confirmButton = {
                    TextButton(onClick = { resolve(EditorUnloadChoice.SAVE) }) {
                        Text(EditorText.get("editor_save"))
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { resolve(EditorUnloadChoice.CANCEL) }) {
                            Text(EditorText.get("cancel"))
                        }
                        TextButton(onClick = { resolve(EditorUnloadChoice.DISCARD) }) {
                            Text(EditorText.get("editor_discard"))
                        }
                    }
                },
            )
        }
        return when (choice) {
            EditorUnloadChoice.SAVE -> saveForUnload(context).isSuccess
            EditorUnloadChoice.DISCARD -> true
            EditorUnloadChoice.CANCEL, null -> false
        }
    }

    override fun pathBar(context: Context): RendererPath = RendererPath(
        title = address,
        caption = document?.let { document ->
            "${document.formatLabel} · ${cursorLine + 1}:${cursorColumn + 1}" +
                if (readOnly) " · ${EditorText.get("editor_read_only")}" else ""
        },
        editText = address,
    )

    override fun menuItems(context: Context): List<RendererMenuItem> = buildList {
        val entry = visitEntry
        val bookmarks = host?.bookmarks
        if (entry != null && bookmarks != null) {
            val bookmarked = bookmarks.isBookmarked(entry)
            add(
                RendererMenuItem(
                    title = EditorText.get(if (bookmarked) "bookmark_remove" else "bookmark_add"),
                    icon = if (bookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                    priority = 700,
                    onClick = { bookmarks.toggle(entry) },
                ),
            )
        }
        val view = editorView?.takeIf { !it.isReleased }
        val canSave = dirty && !saving && document != null && !readOnly
        val canUndo = view != null && !saving && view.text.canUndo()
        val canRedo = view != null && !saving && view.text.canRedo()
        add(
            RendererMenuItem(
                title = EditorText.get("editor_file"),
                icon = Icons.Default.Description,
                priority = 600,
                children = buildList {
                    add(
                        RendererMenuItem(
                            title = EditorText.get("editor_save"),
                            icon = Icons.Default.Save,
                            enabled = canSave,
                            priority = 500,
                        ) { requestSave() },
                    )
                    add(
                        RendererMenuItem(
                            title = EditorText.get("editor_save_as"),
                            icon = Icons.Default.SaveAs,
                            enabled = !saving,
                            priority = 400,
                        ) { saveAs() },
                    )
                    add(
                        RendererMenuItem(
                            title = EditorText.get("editor_undo"),
                            icon = Icons.AutoMirrored.Filled.Undo,
                            enabled = canUndo,
                            priority = 300,
                        ) { undo() },
                    )
                    add(
                        RendererMenuItem(
                            title = EditorText.get("editor_redo"),
                            icon = Icons.AutoMirrored.Filled.Redo,
                            enabled = canRedo,
                            priority = 200,
                        ) { redo() },
                    )
                    add(
                        RendererMenuItem(
                            title = EditorText.get("editor_file_type"),
                            icon = Icons.Default.Code,
                            priority = 100,
                        ) { showLanguagePicker = true },
                    )
                },
            ),
        )
        add(
            RendererMenuItem(
                title = EditorText.get("editor_search"),
                icon = Icons.Default.Search,
                priority = 500,
            ) { showSearch = !showSearch },
        )
        if (diagnostics.isNotEmpty()) {
            add(
                RendererMenuItem(
                    title = EditorText.get("editor_diagnostics", diagnostics.size),
                    icon = Icons.Default.Warning,
                    priority = 400,
                ) { showDiagnostics = true },
            )
        }
        add(
            RendererMenuItem(
                title = EditorText.get("editor_goto"),
                icon = Icons.Default.FormatListNumbered,
                priority = 300,
            ) {
                gotoLine = ""
                showGoto = true
            },
        )
        add(
            RendererMenuItem(
                title = EditorText.get("editor_wrap"),
                icon = Icons.AutoMirrored.Filled.WrapText,
                checked = wrap,
                priority = 200,
            ) { toggleWrap() },
        )
        add(
            RendererMenuItem(
                title = EditorText.get("editor_complete"),
                icon = Icons.Default.Lightbulb,
                checked = completionsEnabled,
                priority = 100,
            ) { toggleCompletions(context) },
        )
    }

    suspend fun load(): Result<Unit> = runCatching {
        val snapshot = state.text
        if (snapshot != null && document == null) {
            document = TextDocument(
                text = snapshot,
                charset = Charsets.UTF_8,
                bom = ByteArray(0),
                lineEnding = "\n",
                mixedLineEndings = false,
                originalBytes = snapshot.toByteArray(),
            )
            loading = false
            return@runCatching
        }
        val bytes = EditorFiles.read(file)
        document = withContext(Dispatchers.IO) { TextDocument.decode(bytes) }
        loading = false
    }.onFailure { failure ->
        if (failure is CancellationException) throw failure
        loading = false
        error = editorErrorText(failure)
    }

    /**
     * Create the Sora view once. The AndroidView holder may attach and detach
     * it on tab switches; the session keeps the editable buffer alive.
     */
    fun ensureEditor(context: Context, dark: Boolean = true): CodeEditor {
        appContext = context.applicationContext
        editorView?.let { return it }
        completionsEnabled = EditorPreferences.completionEnabled(context)
        val typeface = EditorPreferences.typeface(context)
        val editor = CodeEditor(EditorText.viewContext(context)).apply {
            setTextSize(EditorPreferences.fontSize(context).toFloat())
            typefaceText = typeface
            typefaceLineNumber = typeface
            isScalable = true
            isLineNumberEnabled = true
            isWordwrap = wrap
            tabWidth = 4
            isEditable = document != null && !readOnly
            document?.let { setText(it.text, true, null) }
            EditorLanguages.configure(context, this, languageId, dark) { lsp }
            getComponent(EditorAutoCompletion::class.java)?.setEnabled(completionsEnabled)
        }
        editorView = editor
        editor.subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
            editor.post {
                if (!editor.isReleased) {
                    updateState()
                    editor.diagnostics = null
                    diagnostics = emptyList()
                    changeJob?.cancel()
                    lsp?.let { server ->
                        val snapshot = editor.text.toString()
                        val version = editor.text.documentVersion
                        changeJob = scope.launch {
                            delay(180)
                            try {
                                server.changed(snapshot, version)
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                Log.d("Lsp", "Language server did not accept the change", failure)
                            }
                        }
                    }
                }
            }
        }
        editor.subscribeEvent(SelectionChangeEvent::class.java) { _, _ ->
            cursorLine = editor.cursor.leftLine
            cursorColumn = editor.cursor.leftColumn
        }
        editor.subscribeEvent(PublishSearchResultEvent::class.java) { _, _ ->
            // stopSearch() dispatches this event after clearing the pattern,
            // so the getter can legitimately throw "pattern not set".
            matchCount = runCatching { editor.searcher.matchedPositionCount }.getOrDefault(0)
        }
        editor.subscribeEvent(EditorKeyEvent::class.java) { event, _ ->
            if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_S -> {
                        requestSave()
                        event.intercept()
                        event.setResult(true)
                    }
                    KeyEvent.KEYCODE_F -> {
                        showSearch = true
                        event.intercept()
                        event.setResult(true)
                    }
                }
            }
        }
        connectLsp(context)
        return editor
    }

    /** Re-read display and completion keys after the settings screen changes them. */
    fun applyPreferences() {
        val context = appContext ?: return
        val editor = editorView?.takeIf { !it.isReleased } ?: return
        editor.setTextSize(EditorPreferences.fontSize(context).toFloat())
        val typeface = EditorPreferences.typeface(context)
        editor.typefaceText = typeface
        editor.typefaceLineNumber = typeface
        val enabled = EditorPreferences.completionEnabled(context)
        completionsEnabled = enabled
        editor.getComponent(EditorAutoCompletion::class.java)?.setEnabled(enabled)
        if (!enabled) editor.hideAutoCompleteWindow()
    }

    fun currentEditor(): CodeEditor? = editorView

    private fun updateState() {
        val editor = editorView ?: return
        val text = editor.text.toString()
        state.text = text
        dirty = document?.let { text != it.text } ?: false
        cursorLine = editor.cursor.leftLine
        cursorColumn = editor.cursor.leftColumn
        revision++
        val next = title
        if (next != lastPublishedTitle) {
            lastPublishedTitle = next
            host?.updateTitle(next)
        }
    }

    fun requestSave(overwrite: Boolean = false, onDone: ((Boolean) -> Unit)? = null) {
        if (saving) return
        scope.launch {
            val success = save(overwrite).isSuccess
            onDone?.invoke(success)
        }
    }

    /**
     * Save an immutable snapshot of the buffer. Conflicts are surfaced as a
     * dialog; only an explicit overwrite may replace a file changed elsewhere.
     */
    suspend fun save(overwrite: Boolean = false): Result<Unit> {
        if (readOnly) {
            val message = EditorText.get("editor_read_only")
            error = message
            return Result.failure(IllegalStateException(message))
        }
        if (saving) return Result.failure(IllegalStateException("A save is already in progress"))
        val original = document ?: return Result.failure(IllegalStateException("Document is not loaded"))
        val editor = editorView ?: return Result.failure(IllegalStateException("Editor is not attached"))
        val text = editor.text.toString()
        val documentRevision = editor.text.documentVersion
        saving = true
        editor.isEditable = false
        return try {
            val encoded = withContext(Dispatchers.IO) { original.encode(text) }
            if (!overwrite && !EditorFiles.isUnchanged(file, original.digest)) {
                conflict = true
                return Result.failure(EditorConflictException())
            }
            withContext(Dispatchers.IO) { EditorFiles.write(file, encoded) }
            val configChanged = appContext?.let { context ->
                withContext(Dispatchers.IO) { LspRuntimeFacade.refreshIfChanged(context, vfs) }
            } == true
            if (configChanged) {
                // Saving a file may follow a settings change that bumped the
                // config generation; this page reconnects with the new catalog.
                disconnectLsp()
                appContext?.let { connectLsp(it) }
            }
            val updated = withContext(Dispatchers.IO) { TextDocument.decode(encoded) }
            document = updated
            dirty = editor.text.toString() != updated.text
            revision++
            if (!dirty) {
                lastPublishedTitle = title
                host?.updateTitle(title)
            }
            lsp?.let { server ->
                try {
                    server.saved(updated.text, documentRevision)
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    Log.d("Lsp", "Language server did not accept the save", failure)
                }
            }
            appContext?.let { context ->
                Toast.makeText(context, EditorText.get("editor_saved"), Toast.LENGTH_SHORT).show()
            }
            Result.success(Unit)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = editorErrorText(failure)
            Result.failure(failure)
        } finally {
            saving = false
            if (!editor.isReleased) editor.isEditable = true
        }
    }

    /**
     * Save as part of leaving the editor. A conflict keeps this suspended until
     * the renderer's own conflict dialog is resolved.
     */
    suspend fun saveForUnload(context: RendererContext): Result<Unit> {
        val result = save()
        if (result.isSuccess || !conflict) return result
        // The conflict dialog lives in this page's own composition; ask the
        // shell to show it before the leave prompt is dismissed.
        context.focus()
        return suspendCancellableCoroutine { continuation ->
            pendingSave = { success ->
                if (success) {
                    continuation.resume(Result.success(Unit))
                } else {
                    continuation.resume(Result.failure(EditorConflictException()))
                }
            }
            continuation.invokeOnCancellation { pendingSave = null }
        }
    }

    /** Overwrite after the conflict dialog; resumes a pending leave on success. */
    fun overwrite() {
        scope.launch {
            val result = save(overwrite = true)
            if (result.isSuccess) {
                conflict = false
                val done = pendingSave
                pendingSave = null
                done?.invoke(true)
            }
        }
    }

    fun dismissConflict() {
        conflict = false
        val done = pendingSave
        pendingSave = null
        done?.invoke(false)
    }

    fun undo() {
        editorView?.takeIf { !it.isReleased }?.undo()
    }

    fun redo() {
        editorView?.takeIf { !it.isReleased }?.redo()
    }

    fun toggleWrap() {
        wrap = !wrap
        editorView?.isWordwrap = wrap
    }

    /** Enter the tab's copy flow so the user picks a destination for the file. */
    fun saveAs() {
        host?.copyFile(file)
    }

    fun toggleCompletions(context: Context) {
        val enabled = !completionsEnabled
        completionsEnabled = enabled
        EditorPreferences.setCompletionEnabled(context, enabled)
        val editor = editorView?.takeIf { !it.isReleased } ?: return
        editor.getComponent(EditorAutoCompletion::class.java)?.setEnabled(enabled)
        if (!enabled) editor.hideAutoCompleteWindow()
    }

    /** Re-highlight the buffer with another language without losing its text. */
    fun setLanguage(context: Context, id: String, dark: Boolean) {
        if (id == languageId) return
        languageId = id
        disconnectLsp()
        val editor = editorView?.takeIf { !it.isReleased } ?: return
        EditorLanguages.configure(context, editor, id, dark) { lsp }
        connectLsp(context)
    }

    fun applySearch() {
        val editor = editorView ?: return
        searchError = null
        if (!showSearch || query.isEmpty()) {
            editor.searcher.stopSearch()
            matchCount = 0
            return
        }
        try {
            editor.searcher.search(query, EditorSearcher.SearchOptions(!matchCase, regex))
        } catch (failure: Exception) {
            editor.searcher.stopSearch()
            searchError = failure.message
            matchCount = 0
        }
    }

    fun gotoPrevious() = editorView?.searcher?.gotoPrevious()

    fun gotoNext() = editorView?.searcher?.gotoNext()

    fun replaceCurrent() {
        val editor = editorView ?: return
        editor.searcher.replaceCurrentMatch(replacement)
    }

    fun replaceAll() {
        val editor = editorView ?: return
        editor.searcher.replaceAll(replacement)
    }

    private fun connectLsp(context: Context) {
        val editor = editorView ?: return
        if (document == null) return
        disconnectLsp()
        diagnostics = emptyList()
        editor.diagnostics = null
        val generation = ++lspGeneration
        val initialText = editor.text.toString()
        val initialRevision = editor.text.documentVersion
        val initialLanguage = languageId
        lspJob = scope.launch {
            val server = try {
                LspRuntimeFacade.attach(
                    context = context,
                    vfs = vfs,
                    file = file,
                    editorLanguageId = initialLanguage,
                    text = initialText,
                    revision = initialRevision,
                ) { items, serverRevision ->
                    scope.launch {
                        if (closed) return@launch
                        val view = editorView
                        if (view != null && !view.isReleased && view.text.documentVersion == serverRevision) {
                            diagnostics = items
                            val marks = DiagnosticsContainer()
                            items.forEach { item ->
                                val content = view.text
                                if (item.startLine in 0 until content.lineCount && item.endLine in 0 until content.lineCount) {
                                    val start = content.getCharIndex(
                                        item.startLine,
                                        item.startColumn.coerceIn(0, content.getColumnCount(item.startLine)),
                                    )
                                    val end = content.getCharIndex(
                                        item.endLine,
                                        item.endColumn.coerceIn(0, content.getColumnCount(item.endLine)),
                                    )
                                    if (end >= start) marks.addDiagnostic(DiagnosticRegion(start, end,
                                        when (item.severity) {
                                            1 -> DiagnosticRegion.SEVERITY_ERROR
                                            2 -> DiagnosticRegion.SEVERITY_WARNING
                                            else -> DiagnosticRegion.SEVERITY_TYPO
                                        },
                                        0, DiagnosticDetail(item.message)))
                                }
                            }
                            view.diagnostics = marks
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.d("Lsp", "Language server unavailable", failure)
                null
            }
            if (closed || generation != lspGeneration) {
                server?.close()
                return@launch
            }
            lsp = server
            if (server != null) {
                runCatching { server.changed(editor.text.toString(), editor.text.documentVersion) }
            }
        }
    }

    private fun disconnectLsp() {
        lspGeneration++
        lspJob?.cancel()
        lspJob = null
        lsp?.close()
        lsp = null
        editorView?.diagnostics = null
        diagnostics = emptyList()
    }

    fun openDiagnostic(diagnostic: LspDiagnostic) {
        val editor = editorView ?: return
        if (diagnostic.startLine !in 0 until editor.text.lineCount) return
        editor.setSelection(
            diagnostic.startLine,
            diagnostic.startColumn.coerceIn(0, editor.text.getColumnCount(diagnostic.startLine)),
        )
        showDiagnostics = false
    }

    override fun reset() {
        host = null
        changeJob?.cancel()
        changeJob = null
        editorView?.let { editor ->
            if (!editor.isReleased) editor.release()
        }
        editorView = null
    }

    override fun dispose() {
        if (closed) return
        closed = true
        pendingSave?.invoke(false)
        pendingSave = null
        reset()
        lspGeneration++
        lspJob?.cancel()
        lspJob = null
        lsp?.close()
        lsp = null
        scope.cancel()
    }
}

internal class EditorConflictException : Exception("The file changed outside the editor")

/** View half of an editor session; the session owns the document and view. */
internal class EditorSessionView(
    private val session: EditorRendererSession,
) : SessionView {
    @Composable
    override fun Content(host: RendererContext, darkTheme: Boolean, modifier: Modifier) {
        session.useHost(host)
        EditorContent(session, darkTheme, modifier)
    }
}

class EditorFactory(private val files: io.furryr.file.core.FileWorld, label: String) : Factory {
    override val option: FactoryMetadata = FactoryMetadata(id = "editor", label = label, icon = PageIcon.Vector(Icons.Default.Edit))

    override suspend fun create(file: VFile): Result<RendererBase<*>> = runCatchingCancellable {
        val address = runCatching { file.path.toString() }.getOrNull() ?: file.name
        EditorRenderer(files.vfs, file, address)
    }
}

/** Compose projection of an [EditorRendererSession]; the session owns all state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorContent(
    session: EditorRendererSession,
    darkTheme: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val background = scheme.surface.toArgb()
    val foreground = scheme.onSurface.toArgb()
    val accent = scheme.primary.toArgb()
    val bracketBackground = scheme.primary
        .copy(alpha = if (darkTheme) 0.32f else 0.18f)
        .toArgb()
    val lineNumberBackground = scheme.surfaceContainerHigh.toArgb()
    val lineHighlight = scheme.surfaceContainerHighest.toArgb()
    val muted = scheme.onSurfaceVariant.toArgb()
    val prefs = remember(context) { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var preferencesVersion by remember { mutableIntStateOf(0) }

    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == EditorPreferences.FONT_SIZE_KEY || key == EditorPreferences.FONT_KEY ||
                key == EditorPreferences.COMPLETION_KEY) {
                preferencesVersion++
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(preferencesVersion) {
        session.applyPreferences()
    }

    LaunchedEffect(session.query, session.matchCase, session.regex, session.showSearch) {
        session.applySearch()
    }

    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(session) {
                AndroidView(
                    factory = { context ->
                        val editor = session.ensureEditor(context, darkTheme)
                        // A tab switch may compose the new holder before the
                        // previous one releases the view.
                        (editor.parent as? ViewGroup)?.removeView(editor)
                        editor
                    },
                    onRelease = { editor ->
                        (editor.parent as? ViewGroup)?.removeView(editor)
                    },
                    update = { editor ->
                        editor.isEditable = session.document != null && !session.saving && !session.readOnly
                        editor.isWordwrap = session.wrap
                        editor.isScalable = true
                        editor.getComponent(EditorAutoCompletion::class.java)
                            ?.setEnabled(session.completionsEnabled)
                        EditorLanguages.applyColors(
                            editor = editor,
                            dark = darkTheme,
                            background = background,
                            foreground = foreground,
                            accent = accent,
                            bracketBackground = bracketBackground,
                            lineNumberBackground = lineNumberBackground,
                            lineHighlight = lineHighlight,
                            muted = muted,
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (session.loading || session.saving) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
        if (session.showSearch) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        EditorText.get("editor_search"),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { session.showSearch = false }) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = EditorText.get("cd_close_search"),
                        )
                    }
                }
                OutlinedTextField(
                    value = session.query,
                    onValueChange = { session.query = it },
                    label = { Text(EditorText.get("editor_find")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = session.replacement,
                    onValueChange = { session.replacement = it },
                    label = { Text(EditorText.get("editor_replace")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = session.matchCase, onCheckedChange = { session.matchCase = it })
                    Text("Aa")
                    Checkbox(checked = session.regex, onCheckedChange = { session.regex = it })
                    Text(".*")
                    TextButton(onClick = session::gotoPrevious, enabled = session.matchCount > 0) { Text("↑") }
                    TextButton(onClick = session::gotoNext, enabled = session.matchCount > 0) { Text("↓") }
                    TextButton(
                        onClick = session::replaceCurrent,
                        enabled = session.matchCount > 0 && !session.saving && !session.readOnly,
                    ) {
                        Text(EditorText.get("editor_replace"))
                    }
                    TextButton(
                        onClick = session::replaceAll,
                        enabled = session.matchCount > 0 && !session.saving && !session.readOnly,
                    ) {
                        Text(EditorText.get("editor_replace_all"))
                    }
                    Text("${session.matchCount}")
                }
                session.searchError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    session.error?.let { message ->
        AlertDialog(
            onDismissRequest = { session.error = null },
            title = { Text(EditorText.get("editor_error")) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { session.error = null }) { Text(EditorText.get("confirm")) }
            },
        )
    }
    if (session.conflict) {
        AlertDialog(
            onDismissRequest = session::dismissConflict,
            title = { Text(EditorText.get("editor_conflict")) },
            text = { Text(EditorText.get("editor_conflict_message")) },
            confirmButton = {
                TextButton(onClick = session::overwrite) {
                    Text(EditorText.get("editor_overwrite"))
                }
            },
            dismissButton = {
                TextButton(onClick = session::dismissConflict) {
                    Text(EditorText.get("cancel"))
                }
            },
        )
    }
    if (session.showLanguagePicker) {
        var languageExpanded by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { session.showLanguagePicker = false },
            title = { Text(EditorText.get("editor_file_type")) },
            text = {
                ExposedDropdownMenuBox(
                    expanded = languageExpanded,
                    onExpandedChange = { languageExpanded = it },
                ) {
                    OutlinedTextField(
                        value = EditorLanguages.label(context, session.languageId),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = languageExpanded)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(
                        expanded = languageExpanded,
                        onDismissRequest = { languageExpanded = false },
                    ) {
                        EditorLanguages.languageIds.forEach { id ->
                            DropdownMenuItem(
                                text = { Text(EditorLanguages.label(context, id)) },
                                leadingIcon = if (session.languageId == id) {
                                    { Icon(Icons.Default.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                onClick = {
                                    session.setLanguage(context, id, darkTheme)
                                    session.showLanguagePicker = false
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { session.showLanguagePicker = false }) {
                    Text(EditorText.get("cancel"))
                }
            },
        )
    }
    if (session.showDiagnostics) {
        AlertDialog(
            onDismissRequest = { session.showDiagnostics = false },
            title = { Text(EditorText.get("editor_diagnostics", session.diagnostics.size)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (session.diagnostics.isEmpty()) {
                        Text(EditorText.get("editor_no_diagnostics"))
                    }
                    session.diagnostics.forEach { item ->
                        TextButton(onClick = { session.openDiagnostic(item) }) {
                            Text("${item.startLine + 1}:${item.startColumn + 1} ${item.message}")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { session.showDiagnostics = false }) {
                    Text(EditorText.get("confirm"))
                }
            },
        )
    }
    if (session.showGoto) {
        val lineCount = session.currentEditor()?.text?.lineCount ?: 0
        AlertDialog(
            onDismissRequest = { session.showGoto = false },
            title = { Text(EditorText.get("editor_goto")) },
            text = {
                OutlinedTextField(
                    value = session.gotoLine,
                    onValueChange = { session.gotoLine = it.filter(Char::isDigit) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = session.gotoLine.toIntOrNull()?.let { it in 1..lineCount } == true,
                    onClick = {
                        session.gotoLine.toIntOrNull()?.let { line ->
                            session.currentEditor()?.setSelection(line - 1, 0)
                        }
                        session.showGoto = false
                    },
                ) { Text(EditorText.get("confirm")) }
            },
        )
    }
}
