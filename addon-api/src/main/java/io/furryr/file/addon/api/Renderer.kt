package io.furryr.file.addon.api

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.furryr.file.addon.api.TerminalTab
import androidx.compose.ui.graphics.vector.ImageVector
import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.Vfs
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import kotlinx.coroutines.CoroutineScope
import io.furryr.file.home.HomeEntry

/**
 * One item in the tab overflow menu. A non-empty [children] list turns the
 * item into a submenu; [checked] draws the menu's tick for toggle rows.
 * Higher [priority] values appear first at each menu level; ties retain the
 * order returned by the renderer.
 * Renderers normally return only actionable items, but may keep a meaningful
 * action visible and disabled (for example Save in a read-only editor).
 */
data class RendererMenuItem(
    val title: String,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val children: List<RendererMenuItem>? = null,
    val priority: Int = 0,
    val onClick: () -> Unit = {},
)

/**
 * Top-bar path content owned by a renderer. The large line is the title, the
 * caption uses the old directory-summary slot, and [editText] is what a tap
 * puts into the inline editor (a page title is not a URL, and Home starts
 * empty so the user can type any location).
 */
data class RendererPath(
    val title: String,
    val caption: String? = null,
    val editText: String = title,
    val editable: Boolean = true,
)

/**
 * A renderer's own top-bar title content. Only the special modes (today the
 * filter field) provide one; null keeps the shell's default path title.
 */
typealias TitleSlot = @Composable (Modifier) -> Unit

/** The one Composable surface a renderer gives the shell at commit time. */
typealias RendererContent = @Composable (RendererContext, Boolean, Modifier) -> Unit

/** A host choosing entries instead of opening pages; the renderer keeps its normal view. */
data class EntrySelectionMode(
    val multiple: Boolean,
    val filter: (FileEntry) -> Boolean,
    /** A single tap still selects; long-press keeps the normal file menu. */
    val longPressMenu: Boolean = false,
)

/** Optional entry-choosing capability; normal renderer hosts keep their existing contract. */
interface EntrySelectionHost {
    val entrySelectionMode: EntrySelectionMode
}

/**
 * Renderer-owned page actions. A null callback means that action is not
 * available here; the shell only projects the ones the page supplies.
 */
data class RenderCapabilities(
    /** Null when this page cannot create here. */
    val create: (() -> Unit)? = null,
    /** Null unless entries can be renamed in place. */
    val rename: ((List<FileEntry>) -> Unit)? = null,
    /** Null unless entries can be deleted in place. */
    val delete: ((List<FileEntry>) -> Unit)? = null,
    /** Null when this page has no folder to go up to. */
    val up: (() -> Unit)? = null,
    /** Null when this page cannot host a terminal. */
    val terminal: TerminalFactory? = null,
    /** Null when this page has no list to select from. */
    val select: SelectCapabilities? = null,
)

/**
 * Which tab owns the page [RendererContext.open] is given. The mode never
 * changes what the page is; it only decides where the stop is installed.
 *
 * Not [io.furryr.file.core.source.OpenMode]: that one says how bytes are
 * opened, this one where a renderer is installed.
 */
enum class OpenMode {
    /** The calling tab: a new stop above the page that is showing. */
    Current,

    /**
     * A tab of its own, activated immediately. The calling tab keeps what it
     * shows, and the new tab starts at the calling tab's location, so Back and
     * Up still have a folder to return to.
     */
    NewTab,
}

/** Page-bound shell façade. History and bookmark persistence remain host-owned. */
interface RendererContext {
    // ── Navigation and lifecycle ────────────────────────────────────────────

    val scope: CoroutineScope
    fun navigate(node: VNode, rendererId: String? = null)
    fun updateTitle(title: String?)

    /**
     * The live page moved itself to [address]: a link the WebView followed, a
     * redirect, or the page's own back/forward. History belongs to the tab, so
     * the host decides whether this is a new stop, a stop it already made, or
     * a move it should ignore.
     *
     * [replacePrevious] is set when this navigation superseded that address
     * before it ever committed a page (a redirect). The tab drops that
     * provisional stop instead of pushing it into history.
     */
    fun onPageVisited(address: String, replacePrevious: String? = null) {}
    fun reportError(error: Throwable)

    /** Render a content-load failure in place; operation failures use [reportError]. */
    @Composable
    fun ErrorContent(error: Throwable, retry: () -> Unit)

    /** Report page load progress; null clears the indicator. */
    fun setProgress(progress: Int?) {}
    fun dismissPending()

    // ── Page ownership ──────────────────────────────────────────────────────

    /** The page this context currently serves; shell callbacks gate on it. */
    fun bindPage(pageId: String?) {}

    /**
     * Bring this page to the front: select its tab, move to it in history and
     * cancel a pending close. A renderer calls it only when its own UI (for
     * example a save-conflict dialog) must become visible.
     */
    fun focus() {}

    /** Cache the renderer's path-bar projection on its page. */
    fun submitPath(path: RendererPath?) {}

    /** Cache the renderer's tab title on its page. */
    fun submitTitle(title: String?) {}

    /** Replace the page icon after loading reported a better image. */
    fun updatePageIcon(icon: PageIcon) {}

    /** Android context for renderers that hand off outside the app. */
    val context: Context? get() = null

    /** The world this page resolves through. Never a process-global router. */
    val vfs: Vfs

    /** Stable id of [vfs]'s world; forwarded URIs carry it. */
    val worldId: String

    /** The one open-with table of this world. */
    val opener: RendererRouter

    /** Optional when a shell does not offer persistent bookmarks (a picker). */
    val bookmarks: BookmarkAccess? get() = null

    /** Non-null in a picker world, where a file action selects a node instead of copying it. */
    val pickerSelection: PickerSelection? get() = null

    /**
     * Append and activate a page for an already-created renderer. The renderer
     * is created cheaply; its [RendererBase.enter] does the loading behind the
     * pending cover. [pushPage] false replaces the current stop in place; it
     * has no meaning for [OpenMode.NewTab], which always gets a fresh tab.
     */
    fun open(
        renderer: RendererBase<*>,
        mode: OpenMode = OpenMode.Current,
        pushPage: Boolean = true,
    ) {}

    /**
     * Replace the current page with [renderer] instead of appending a stop.
     * Used when a page turns out to be a different format and the tab must
     * stay on the same address.
     */
    fun replace(renderer: RendererBase<*>) {
        open(renderer, pushPage = false)
    }

    /**
     * Show [content] as the one global popup and suspend until it calls
     * `resolve(result)`. This is a one-shot promise: the popup settles once,
     * and returning null means no result (another popup owns the slot, the
     * page is gone, or the caller was cancelled).
     */
    suspend fun <T> popup(
        content: @Composable (resolve: (T) -> Unit) -> Unit,
    ): T? = null

    /**
     * Promote the pending renderer bound to this host into the tab's pages
     * and store [content] for the composition layer to execute. This is the
     * only step that replaces the visible page, its title and its path.
     */
    fun commit(content: RendererContent)

    // ── File actions ────────────────────────────────────────────────────────

    fun openFile(file: VFile, stat: ProviderStat? = null)
    fun copyFile(file: VFile, stat: ProviderStat? = null)
    fun shareFile(file: VFile, stat: ProviderStat? = null)

    /** Open a listed entry, with its node when the listing already has it. */
    fun openEntry(entry: FileEntry, node: VNode?) {}
    fun requestShare(entries: List<ClipboardEntry>) {}
    fun requestProperties(entry: FileEntry) {}
    fun putOnClipboard(
        entries: List<ClipboardEntry>,
        action: ClipboardAction,
        operation: ClipboardOperation? = null,
    ) {}

    /** One-shot reveal and scroll targets for the current directory listing. */
    val listingHighlightPath: String? get() = null
    val listingHighlightDirectory: String? get() = null
    val listingScrollToPath: String? get() = null

    /** Copy/move sources are frozen while the shell is choosing a destination. */
    val clipboardInTransfer: Boolean get() = false

    /**
     * Show the current selection's file menu, or use [entries] as temporary
     * targets when nothing is selected. Dismissal clears only temporary targets;
     * copy/move keeps its frozen payload. [onDismiss] runs after any action.
     */
    fun showFileMenu(entries: List<ClipboardEntry>, onDismiss: () -> Unit = {}) {}
    fun onSelectionChanged(paths: Set<String>, lastIndex: Int, entries: List<ClipboardEntry>) {}
    fun onFolderLoaded(path: String) {}
    fun onFolderCancelled() {}
    fun onScrollConsumed() {}
    fun onHighlightConsumed() {}
    fun onFileDragStart() {}
    fun onFileDragEnd() {}

    // ── Home ────────────────────────────────────────────────────────────────

    fun cancelOpening() {}
}

/** Creates the body of a new terminal tab; null when the page cannot host one. */
fun interface TerminalFactory {
    fun create(context: Context): TerminalTab?
}

/** One live session instance, owned privately by a [RendererBase]. */
abstract class PageSession<S : PageState>(
    initialState: S? = null,
) : RendererSession {
    /** The optional state supplied by the renderer, or null for a new page. */
    protected val seedState: S? = initialState
}

interface RendererSession {
    /** Callback handles the shared toolbar projects; null means unavailable. */
    val capabilities: RenderCapabilities get() = RenderCapabilities()

    /** A directory/Home session is the tab location itself, not an overlay. */
    val isLocationRenderer: Boolean get() = false

    /** The page stopped being current; the session decides what to keep. */
    fun blur() {}

    /**
     * The page was navigated away from in its own tab. Unlike [blur], a tab
     * switch does not call this; the session may mark content for refresh on
     * its next enter.
     */
    fun leave() {}
    /**
     * Drop views, host references and view-bound jobs; keep model state.
     * The next render rebuilds the view. Idempotent.
     */
    fun reset() {}

    /**
     * Address this renderer represents as a tab location, when it is a stop
     * of its own. A directory or Home session reports null.
     */
    val address: String? get() = null

    /** Page URL while this renderer is a web page; null for every other kind. */
    val webAddress: String? get() = null

    /** Last title this renderer reported for [address]. */
    val title: String? get() = null

    /**
     * The successfully loaded, reopenable entry this renderer represents.
     * Null while loading, on failure, and for Home, choosers and pure popups.
     * Implementations expose observable state; the host records only committed
     * new pages, not a tab activation or a history restoration.
     */
    val visitEntry: HomeEntry? get() = null

    /** Directory summary this renderer's location reports, when it has one. */
    val locationInfo: DirectoryStats get() = DirectoryStats()

    /**
     * The renderer's own top-bar title, or null for the shell's generic path
     * fallback. A filter field or another title mode lives here, never in the
     * shell.
     */
    fun titleSlot(): TitleSlot? = null

    /** True when [address] is a live/remote resource rather than a stored file. */
    val isLive: Boolean get() = false

    /** Navigation must ask this renderer before it lets go. */
    val needsUnloadGuard: Boolean get() = false

    /**
     * Reuse this live session for a new open of the same kind. [next] is the
     * freshly created session; the receiver disposes it when it takes over.
     */
    fun adopt(address: String, next: RendererSession): Boolean = false

    /** Move to [address] when it is already in this renderer's own cache. */
    fun retrace(address: String): Boolean = false

    /** Hold the content cover while [address] is confirmed to be a page. */
    fun beginConfirmation() {}

    /** Confirmed as a page: the content cover may get out of the way. */
    fun settleConfirmation() {}

    /** True when this renderer is the right view for [path] without a rebuild. */
    fun matchesLocation(path: String): Boolean = false

    /** The content consumes horizontal gestures; the drawer must not. */
    val consumesEdgeGestures: Boolean get() = false

    /**
     * Ask this page to close. The renderer shows any prompt it needs and
     * returns true when the shell may release it, false to keep the page.
     */
    suspend fun close(context: RendererContext): Boolean = true

    /** Menu items this renderer contributes while it owns the tab. */
    fun menuItems(context: Context): List<RendererMenuItem> = emptyList()

    /**
     * Clipboard receiver. A renderer that returns non-null can be a paste
     * target; the shell still owns the payload and the transfer.
     */
    val clipboardSink: ClipboardSink? get() = null

    /** Final resource release; the renderer is not reusable afterwards. */
    fun dispose()

    /** Top-bar path content; null keeps the shell's directory fallback. */
    fun pathBar(context: Context): RendererPath? = null

    suspend fun save(): Result<Unit> = Result.success(Unit)
}


/**
 * The view half of a page: how its private session is drawn. RendererBase is
 * the only caller; a session never exposes this through the shell contract.
 */
interface SessionView {
    @Composable
    fun Content(host: RendererContext, darkTheme: Boolean, modifier: Modifier)
}

/**
 * The selection/listing operations a renderer offers through
 * [RenderCapabilities.select]. The shell never sees the session that backs it.
 */
interface SelectCapabilities {
    val entries: List<FileEntry>
    val selectedEntries: List<FileEntry>
    val selectedPaths: Set<String>
    /** The folder that produced [entries]; null before the first load. */
    val loadedFolder: VFolder?
    /** Address of [loadedFolder] when it is the one now loaded. */
    val loadedPath: String?
    /** Directory summary the loaded folder reported. */
    val directoryInfo: DirectoryStats
    val isLoading: Boolean
    val error: Throwable?
    fun toggleSelection(entry: FileEntry)
    /** The node for [entry] when the listing already resolved it. */
    fun nodeFor(entry: FileEntry): VNode?
    fun selectAll()
    fun invertSelection()
    fun selectSameType()
    fun setSelection(paths: Set<String>, index: Int)
    fun clearSelection()
    fun clearDisplayedSelection()
    fun refreshListing(
        animate: Boolean = true,
        highlightPath: String? = null,
        highlightDirectory: String? = null,
    )
}
