package io.furryr.file.terminal

import io.furryr.file.addon.api.TerminalContext

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.termux.terminal.TerminalSession
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.execution.TerminalProcess
import io.furryr.addon.container.api.ContainerApi
import io.furryr.addon.container.api.PathUnavailableException
import io.furryr.file.core.Path
import io.furryr.file.core.Vfs
import io.furryr.file.core.VFolder
import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException
import io.furryr.file.core.model.FileEntry
import io.furryr.file.addon.api.shellQuote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val TAG = "TermuxTerminal"

/** How a terminal tab is spawned; captured when the tab is created. */
private data class TerminalSpec(
    val label: String,
    val provider: ExecProvider,
    val cwd: VFolder,
    val vfs: Vfs,
    val create: suspend (rows: Int, cols: Int, terminalId: String) -> Result<TerminalProcess>,
)

private fun sanitizedTitle(raw: String?): String? =
    raw?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() }

private fun Context.terminalErrorText(error: Throwable): String {
    if (error is PresentableException) {
        val text = when (val presentation = error.presentation) {
            is ErrorPresentation.Message -> presentation.text?.takeIf { it.isNotBlank() }
            ErrorPresentation.PermissionDenied -> hostText("permission_denied")
            is ErrorPresentation.ServiceUnavailable ->
                hostText("service_not_started", presentation.endpoint)
            is ErrorPresentation.Keyed -> null
        }
        return text ?: hostText("terminal_failed")
    }
    return error.localizedMessage?.takeIf { it.isNotBlank() }
        ?: error::class.simpleName
        ?: hostText("terminal_failed")
}

/**
 * Termux's terminal view, extra-key row, IME ownership and drop target.
 *
 * One instance is owned by one tab and lives until [dispose]. It removes its
 * own tab on a normal shell exit; an abnormal end keeps the buffer and lets
 * the user close the tab explicitly.
 */
internal class TermuxTerminalTab private constructor(
    private val context: Context,
    private val spec: TerminalSpec,
    private val containers: ContainerApi,
) : TerminalViewTab {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Completes when the current connect attempt succeeds or fails. */
    private var ready = CompletableDeferred<Unit>()

    /** One input state per tab; the shared terminal surface binds to it. */
    override val inputState = TerminalInputState()

    /** Installed by enter(): the shell context that owns the drawer. */
    private var terminalContext: TerminalContext? = null

    override val id: String = UUID.randomUUID().toString()

    private var displayTitle by mutableStateOf<String?>(null)

    override val title: String
        get() = displayTitle ?: spec.label

    private var sessionId by mutableStateOf<String?>(null)
    override var connecting by mutableStateOf(false)
        private set
    override var error by mutableStateOf<String?>(null)
        private set
    override var connectionLost by mutableStateOf(false)
        private set
    override var remote by mutableStateOf(false)
        private set
    override var session by mutableStateOf<TerminalSession?>(null)
        private set
    private var closed = false
    private var closing = false

    private val titleListener: (TerminalSession) -> Unit = { changed ->
        if (changed === session) displayTitle = sanitizedTitle(changed.title)
    }

    private val finishedListener: (TerminalSession) -> Unit = { finished ->
        if (finished === session && !closed) {
            if (finished.exitStatus == 0) {
                // A normal shell exit closes its own tab. Only an abnormal end
                // keeps the buffer and shows the connection-lost overlay.
                if (!closing) {
                    closing = true
                    scope.launch { requestClose() }
                }
            } else {
                connectionLost = true
                sessionId?.let { SessionManager.destroySession(it) }
            }
        }
    }

    /** Spawn [spec] in this tab. */
    private fun connect() {
        if (closed || connecting || session != null) return
        if (ready.isCompleted) ready = CompletableDeferred()
        connecting = true
        connectionLost = false
        error = null
        scope.launch {
            withContext(Dispatchers.IO) { spec.create(24, 80, id) }
                .mapCatching { process ->
                    remote = process.remote
                    SessionManager.createSession(process, context, id).getOrThrow()
                }
                .onSuccess {
                    bind(it)
                    ready.complete(Unit)
                }
                .onFailure { failure ->
                    Log.e(TAG, "Failed to create terminal", failure)
                    if (!closed) {
                        error = context.terminalErrorText(failure)
                        connecting = false
                    }
                    ready.complete(Unit)
                }
        }
    }

    private fun bind(created: TerminalSession) {
        session = created
        sessionId = SessionManager.sessionIdOf(created)
        displayTitle = sanitizedTitle(created.title)
        connecting = false
        connectionLost = false
        error = null
        if (closed) {
            // The tab was closed while it was connecting; do not leave an
            // untracked PTY behind.
            sessionId?.let { SessionManager.destroySession(it) }
            return
        }
        SessionManager.addTitleChangedListener(titleListener)
        SessionManager.addSessionFinishedListener(finishedListener)
    }

    private fun detach() {
        SessionManager.removeTitleChangedListener(titleListener)
        SessionManager.removeSessionFinishedListener(finishedListener)
    }

    override fun acceptDrop(entry: FileEntry): Boolean {
        val targetSession = session ?: return false
        val id = sessionId ?: return false
        if (!targetSession.isRunning) return false
        val override = SessionManager.terminalTarget(id)
        scope.launch {
            try {
                val path = withContext(Dispatchers.IO) {
                    if (override != null) {
                        // A nested hub exec currently owns input in this tab, so
                        // the tab's own provider no longer describes the target.
                        containers.terminalPath(entry.path, override, entry.isDirectory)
                    } else {
                        val node = spec.vfs.node(Path.parse(entry.path)).getOrThrow()
                        spec.provider.terminalPath(spec.cwd, node)
                            ?: throw IllegalArgumentException(
                                context.hostText("terminal_drop_wrong_location"),
                            )
                    }
                }
                check(path.none { it.code < 32 || it.code == 127 }) {
                    context.hostText("terminal_drop_invalid_path")
                }
                check(
                    session === targetSession && targetSession.isRunning &&
                        SessionManager.terminalTarget(id) == override,
                ) { context.hostText("terminal_drop_failed") }
                val completion = path + if (entry.isDirectory && !path.endsWith('/')) "/" else ""
                targetSession.emulator?.paste(shellQuote(completion) + " ")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot insert dropped path", e)
                val message = when (e) {
                    is PathUnavailableException -> context.hostText(
                        "terminal_drop_unreachable",
                        e.containerName,
                    )
                    else -> e.message ?: context.hostText("terminal_drop_failed")
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        return true
    }

    override suspend fun enter(ctx: TerminalContext) {
        terminalContext = ctx
        connect()
        ready.await()
        ctx.commit { enabled, modifier ->
            TerminalSurfaceBody(this, enabled, modifier)
        }
    }

    override fun retry() {
        connect()
    }

    override fun requestOpenDrawer() {
        terminalContext?.requestOpenDrawer()
    }

    override fun requestClose() {
        terminalContext?.requestClose()
    }

    override fun blur() {
        terminalContext = null
        inputState.blur()
    }

    override fun dispose() {
        if (closed) return
        closed = true
        blur()
        ready.complete(Unit)
        sessionId?.let { SessionManager.destroySession(it) }
        detach()
        scope.cancel()
    }

    companion object {
        /** Create a tab body that starts the provider backend on first enter. */
        internal fun start(
            context: Context,
            label: String,
            provider: ExecProvider,
            cwd: VFolder,
            vfs: Vfs,
            containers: ContainerApi,
            create: suspend (rows: Int, cols: Int, terminalId: String) -> Result<TerminalProcess>,
        ): TermuxTerminalTab =
            TermuxTerminalTab(
                context.applicationContext,
                TerminalSpec(
                    label = label,
                    provider = provider,
                    cwd = cwd,
                    vfs = vfs,
                    create = create,
                ),
                containers,
            )
    }
}
