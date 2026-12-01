package io.furryr.file.ui.shell

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.core.VNode
import io.furryr.file.core.model.FileEntry
import io.furryr.file.isHomePath
import io.furryr.file.model.FileTab
import io.furryr.file.model.OperationProgress
import io.furryr.file.render.TerminalFactory
import io.furryr.file.shell.ShellModal
import io.furryr.file.terminal.TerminalSheet
import io.furryr.file.terminal.TerminalTab
import io.furryr.file.ui.components.EntryPropertiesDialog
import io.furryr.file.ui.components.OperationProgressDialog
import io.furryr.file.ui.components.PageRow
import io.furryr.file.ui.components.PageSheet
import io.furryr.file.ui.components.SessionManagerDialog

/** Per-tab page panel, with the Home landing marker hidden from its rows. */
@Composable
internal fun PageSheetOverlay(
    visible: Boolean,
    dragPx: Float,
    rows: List<PageRow>,
    bottomInset: Dp,
    onSelect: (PageRow) -> Unit,
    onDismiss: () -> Unit,
) {
    PageSheet(
        visible = visible,
        dragPx = dragPx,
        pages = rows.filterNot { isHomePath(it.page.path) },
        bottomInset = bottomInset,
        landscape = isLandscape(),
        onSelect = onSelect,
        onDismiss = onDismiss,
    )
}

/** Terminal sheet whose create action is the active renderer's capability. */
@Composable
internal fun TerminalSheetOverlay(
    visible: Boolean,
    dragPx: Float,
    topInsetPx: Float,
    terminalFactory: TerminalFactory?,
    onDismiss: () -> Unit,
    onShow: () -> Unit,
    onDropAccepted: () -> Unit,
) {
    TerminalSheet(
        visible = visible,
        dragPx = dragPx,
        landscape = isLandscape(),
        topInsetPx = topInsetPx,
        onDismiss = onDismiss,
        onShow = onShow,
        onDropAccepted = onDropAccepted,
        // The factory is the capability: its absence disables creation while
        // existing terminals stay reachable.
        newTerminal = terminalFactory?.let { factory ->
            { terminalContext: Context -> factory.create(terminalContext) }
        },
    )
}

@Composable
internal fun SessionManagerOverlay(
    visible: Boolean,
    tabs: List<FileTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    SessionManagerDialog(
        tabs = tabs,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        onClose = onClose,
        onMove = onMove,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun ContainerErrorOverlay(
    reason: String?,
    onDismiss: () -> Unit,
) {
    if (reason == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.container_create_failed)) },
        text = { Text(reason) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.confirm))
            }
        },
    )
}

@Composable
internal fun EntryInfoOverlay(
    entry: FileEntry?,
    node: VNode?,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    if (entry == null) return
    EntryPropertiesDialog(
        entry = entry,
        node = node,
        onDismiss = onDismiss,
        onChanged = onChanged,
    )
}

@Composable
internal fun OperationProgressOverlay(
    progress: OperationProgress?,
    hidden: Boolean,
    sourceParent: String,
    targetPath: String,
    onHide: () -> Unit,
    onCancel: () -> Unit,
) {
    if (progress == null || hidden) return
    OperationProgressDialog(
        progress = progress,
        sourceParent = sourceParent,
        targetPath = targetPath,
        onHide = onHide,
        onCancel = onCancel,
    )
}

@Composable
internal fun ModalStackHost(modals: List<ShellModal>) {
    modals.lastOrNull()?.content?.invoke()
}

/** Dims everything below the measured top bar while the path field is edited. */
@Composable
internal fun PathEditScrim(
    visible: Boolean,
    topBarHeightPx: Float,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
) {
    if (!visible) return
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val topDp = with(density) { topBarHeightPx.toDp() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topDp, start = startInset, end = endInset)
            .imePadding()
            .background(Color.Black.copy(alpha = 0.32f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) { focusManager.clearFocus() },
    )
}
