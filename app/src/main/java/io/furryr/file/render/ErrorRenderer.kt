package io.furryr.file.render

import io.furryr.file.addon.api.PageSession
import io.furryr.file.addon.api.PageState
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererPath

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.furryr.file.core.Path
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.ui.icons.Icons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An address that could not be resolved stays a page, not a toast. */
internal class ErrorPageState : PageState()

internal class ErrorRendererSession(
    private val path: String,
    private val locationPage: Boolean,
    initialState: ErrorPageState? = null,
) : PageSession<ErrorPageState>(initialState) {
    override val title: String get() = path
    override val isLocationRenderer: Boolean get() = locationPage
    override fun dispose() = Unit
}

/**
 * The page for a failed address open. Retry resolves the same address again and
 * replaces this page when it succeeds.
 */
internal class ErrorRenderer(
    private val path: String,
    failure: Throwable,
    private val locationPage: Boolean = false,
    initialState: ErrorPageState? = null,
) : RendererBase<ErrorPageState>(initialState) {
    private var failure by mutableStateOf(failure)

    /** The failure this page shows; the open-with route inspects it for a retry. */
    internal val shownFailure: Throwable get() = failure

    override val pagePath: String = path
    override val pageIcon: PageIcon get() = PageIcon.Vector(Icons.Default.Language)

    override fun createSession(state: ErrorPageState?): PageSession<ErrorPageState> =
        ErrorRendererSession(path, locationPage, state)

    override suspend fun enter(host: RendererContext) {
        host.commit { ctx, _, modifier ->
            Box(modifier) {
                DefaultRendererErrorView.Content(failure, ctx) { retry(ctx) }
            }
        }
    }

    override fun pathBar(context: Context): RendererPath =
        RendererPath(title = path, editText = path)

    private fun retry(host: RendererContext) {
        host.scope.launch {
            val result = withContext(Dispatchers.IO) {
                host.vfs.node(Path.parse(path))
            }
            result.fold(
                onSuccess = { node ->
                    runCatching { host.opener.route(node) }
                        .onSuccess(host::replace)
                        .onFailure { failure = it }
                },
                onFailure = { failure = it },
            )
        }
    }
}
