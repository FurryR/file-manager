package io.furryr.file.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.furryr.file.model.FileTab
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererContent
import io.furryr.file.ui.components.OpeningOverlay
import io.furryr.file.shell.ShellRendererContext

/**
 * The pending renderer enters while the committed page stays visible. Address
 * resolution and pending preparation share the same delayed opening cover,
 * including the interval before routing has produced a renderer.
 */
@Composable
internal fun ShellContentHost(
    tab: FileTab,
    activeRenderer: RendererBase<*>?,
    pageContents: Map<String, RendererContent>,
    pending: FileTab?,
    opening: Boolean,
    darkTheme: Boolean,
    contextFor: (String, String?) -> ShellRendererContext,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Box(modifier.fillMaxSize()) {
        // Prepare the pending renderer without drawing it; the committed page
        // stays visible until the new renderer supplies its content.
        val pendingRenderer = pending?.currentPage?.renderer
        if (pending != null && pendingRenderer != null) {
            val pendingHost = contextFor(tab.id, pending.currentPage.id)
            pendingHost.bindPage(pending.currentPage.id)
            LaunchedEffect(pending.currentPage.id) {
                pendingRenderer.enter(pendingHost)
            }
        }
        when {
            // The live renderer owns the tab view. It decides how its
            // document/page is drawn; the shell only supplies the slot.
            activeRenderer != null -> {
                val pageId = tab.currentPage.id
                val renderHost = contextFor(tab.id, null)
                renderHost.bindPage(pageId)
                pageContents[pageId]?.let { content ->
                    content(renderHost, darkTheme, Modifier.fillMaxSize())
                    activeRenderer.pathBar(context)?.let { bar ->
                        SideEffect { renderHost.submitPath(bar) }
                    }
                    SideEffect { renderHost.submitTitle(activeRenderer.title) }
                }
                LaunchedEffect(pageId, activeRenderer) {
                    activeRenderer.enter(renderHost)
                }
            }
            // A page owns the location even before its renderer is
            // rebuilt; draw nothing rather than falling back to Home.
            !tab.currentPage.location && tab.currentPage.renderer == null -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            )
            // Every directory tab has a FolderRendererSession. This
            // branch only covers the frame between a location being
            // superseded and its next renderer being built.
            else -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            )
        }
        key(tab.id) {
            OpeningOverlay(opening = opening, onCancel = onCancel)
        }
    }
}
