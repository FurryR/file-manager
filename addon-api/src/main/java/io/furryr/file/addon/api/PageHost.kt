package io.furryr.file.addon.api

import android.app.Activity
import android.content.Context
import android.content.Intent

/** Activity-backed navigation, available even before a world has a live shell. */
object HostPages {
    const val EXTRA_OPEN_PATH = "open_path"
    const val EXTRA_OPEN_NEW_TAB = "open_path_new_tab"
    const val EXTRA_REVEAL_PATH = "reveal_path"
    const val ACTION_REVEAL = "io.furryr.file.action.REVEAL"

    /** Bring the manager forward and open [address]; launch failures propagate. */
    fun open(context: Context, address: String, newTab: Boolean = false) {
        context.startActivity(intent(context).apply {
            putExtra(EXTRA_OPEN_PATH, address)
            putExtra(EXTRA_OPEN_NEW_TAB, newTab)
        })
    }

    /** Reveal [selectedPath] in [directory], keeping the active tab's leave guard. */
    fun reveal(context: Context, directory: String, selectedPath: String?) {
        context.startActivity(intent(context).apply {
            action = ACTION_REVEAL
            putExtra(EXTRA_OPEN_PATH, directory)
            putExtra(EXTRA_REVEAL_PATH, selectedPath)
        })
    }

    private fun intent(context: Context): Intent =
        Intent().setClassName(context.applicationInfo.packageName, "io.furryr.file.MainActivity").apply {
            // singleTask handles reuse; do not add CLEAR_TOP or clear the caller's task.
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}

/**
 * One page the shell is showing.
 *
 * Handles are snapshots: the shell mints a fresh one on each read. [context]
 * is the shell façade for this page and becomes null once the page is closed.
 */
interface PageHandle {
    val id: String
    val tabId: String
    val worldId: String
    val address: String
    val isCurrent: Boolean

    /** The page's renderer façade; null after the page is released. */
    val context: RendererContext?

    /** Bring this page's tab and history stop to the front. */
    fun focus()
}

/**
 * The shell side of one [AppWorld].
 *
 * Renderers navigate through their own `RendererContext`. Activities and
 * background callbacks use [HostPages], which starts the manager instead of
 * mutating a shell that may be hidden or absent.
 */
interface PageHost {
    /** Every page of every tab in this world. Main thread. */
    fun pages(): List<PageHandle>

    /** The active tab's current page. Main thread. */
    fun current(): PageHandle?

}
