package io.furryr.file.addon.api.terminal

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.furryr.file.addon.api.TerminalContent
import io.furryr.file.addon.api.TerminalContext
import io.furryr.file.addon.api.TerminalTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.joinAll

private const val TAG = "TerminalRegistry"

/**
 * The terminal tabs of one world.
 *
 * The registry owns the list, the active tab and each tab's committed body;
 * the shell only projects it. A tab owns its body and identity, so a page that
 * cannot host a terminal simply never contributes one. Nothing here knows
 * which addon minted a tab: Termux and DevTools tabs are the same contract.
 */
class TerminalRegistry {
    val tabs = mutableStateListOf<TerminalTab>()

    var activeId by mutableStateOf<String?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val enterJobs = mutableMapOf<String, Job>()
    private val contents = mutableStateMapOf<String, TerminalContent>()
    private var drawerOpener: (() -> Unit)? = null

    val active: TerminalTab?
        get() = tabs.firstOrNull { it.id == activeId }

    /** The shell installs the opener for its current drawer state. */
    fun setDrawerOpener(opener: (() -> Unit)?) {
        drawerOpener = opener
    }

    fun contentFor(id: String): TerminalContent? = contents[id]

    /** Reset each tab's non-persistable, Activity-bound resources. */
    fun resetTabs() {
        tabs.forEach { tab ->
            try {
                tab.reset()
            } catch (error: Throwable) {
                Log.w(TAG, "cannot reset terminal tab", error)
            }
        }
    }

    /** Drain enter jobs and close every tab; an empty registry can be reused on rollback. */
    suspend fun close() {
        val children = scope.coroutineContext[Job]?.children?.toList().orEmpty()
        scope.coroutineContext.cancelChildren()
        children.joinAll()
        enterJobs.clear()
        drawerOpener = null
        val closing = tabs.toList()
        tabs.clear()
        contents.clear()
        activeId = null
        var failure: Exception? = null
        closing.forEach { tab ->
            try {
                try { tab.blur() } finally { tab.dispose() }
            } catch (caught: Exception) {
                if (failure == null) failure = caught else failure!!.addSuppressed(caught)
            }
        }
        failure?.let { throw it }
    }

    fun open(tab: TerminalTab) {
        // A tab whose body is per-page (DevTools) is opened again to focus it,
        // not to start a second connection to the same target.
        val existing = tabs.firstOrNull { it.id == tab.id }
        if (existing != null) {
            switchTo(existing)
            return
        }
        tabs += tab
        switchTo(tab)
    }

    fun activate(id: String) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        switchTo(tab)
    }

    /** Ask [id] to close; false when the tab vetoed unloading. */
    fun unload(id: String): Boolean {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return false
        val tab = tabs[index]
        if (!tab.unload()) return false
        tabs.removeAt(index)
        enterJobs.remove(id)?.cancel()
        tab.blur()
        tab.dispose()
        contents.remove(id)
        if (activeId == id) {
            val next = tabs.getOrNull(index) ?: tabs.lastOrNull()
            activeId = next?.id
            next?.let(::launchEnter)
        }
        return true
    }

    /** Drop a tab whose backing resource ended on its own. */
    fun discard(id: String): Boolean = unload(id)

    private fun switchTo(tab: TerminalTab) {
        val previous = active
        if (previous?.id == tab.id) return
        previous?.let {
            enterJobs.remove(it.id)?.cancel()
            it.blur()
        }
        activeId = tab.id
        launchEnter(tab)
    }

    private fun launchEnter(tab: TerminalTab) {
        enterJobs.remove(tab.id)?.cancel()
        val job = scope.launch {
            // Commit is the tab's "I have a body" signal. A body that does not
            // commit (its page is gone) is discarded.
            var committed = false
            val context = object : TerminalContext {
                override fun commit(content: TerminalContent) {
                    committed = true
                    contents[tab.id] = content
                }

                override fun requestOpenDrawer() {
                    drawerOpener?.invoke()
                }

                override fun requestClose() {
                    unload(tab.id)
                }

                override fun discard() {
                    discard(tab.id)
                }
            }
            try {
                tab.enter(context)
                if (!committed) discard(tab.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Terminal tab enter failed", e)
            }
        }
        enterJobs[tab.id] = job
        job.invokeOnCompletion {
            if (enterJobs[tab.id] === job) enterJobs.remove(tab.id)
        }
    }
}
