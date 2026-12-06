package io.furryr.file.ui.shell

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import io.furryr.file.addon.api.ClipboardState
import io.furryr.file.clipboard.ClipboardStore
import io.furryr.file.model.FileTab
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.ui.components.BottomToolbar
import io.furryr.file.ui.components.VerticalToolbar

/**
 * Bottom toolbar: navigation, selection and copy/move confirm. Selection
 * facts come from the active renderer's [SelectCapabilities]; the shell supplies
 * only the navigation capabilities and the page-drag gesture.
 */
@Composable
internal fun ShellBottomBar(
    tab: FileTab,
    renderer: RendererBase<*>?,
    clipboard: ClipboardState,
    canGoBack: Boolean,
    canGoForward: Boolean,
    canGoParent: Boolean,
    canOpenTerminal: Boolean,
    pagesVisible: Boolean,
    onHeight: (Int) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onParent: () -> Unit,
    onTerminal: () -> Unit,
    onPagesDrag: (Float) -> Unit,
    onPagesDragEnd: (Float) -> Unit,
    onSelectionMenu: () -> Unit,
    onCopyMoveConfirm: () -> Unit,
    onCopyMoveCancel: () -> Unit,
) {
    val selection = renderer?.capabilities?.select
    val selectionMode = clipboard.hasSelection && selection != null
    val copyActive = clipboard.inTransfer
    val canConfirmCopyMove = copyActive &&
        renderer?.clipboardSink?.accepts(clipboard) == true
    BottomToolbar(
        modifier = Modifier.onGloballyPositioned {
            onHeight(it.size.height)
        },
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        canGoParent = canGoParent,
        onBack = onBack,
        onForward = onForward,
        onCreate = { renderer?.capabilities?.create?.invoke() },
        canCreate = renderer?.capabilities?.create != null,
        onTerminal = onTerminal,
        onParent = onParent,
        onPagesDrag = { if (!pagesVisible) onPagesDrag(it) },
        onPagesDragEnd = onPagesDragEnd,
        canOpenTerminal = canOpenTerminal,
        selectionMode = selectionMode,
        onSelectAll = { selection?.selectAll() },
        onInvertSelection = { selection?.invertSelection() },
        onCancelSelection = {
            selection?.clearSelection()
            ClipboardStore.clear()
        },
        onSelectSameType = { selection?.selectSameType() },
        onSelectionMenu = onSelectionMenu,
        copyActive = copyActive,
        canConfirmCopyMove = canConfirmCopyMove,
        onCopyMoveConfirm = onCopyMoveConfirm,
        onCopyMoveCancel = onCopyMoveCancel,
    )
}

/**
 * Landscape counterpart of [ShellBottomBar], with leftward panel gestures on
 * the terminal and parent buttons.
 */
@Composable
internal fun ShellVerticalBar(
    renderer: RendererBase<*>?,
    clipboard: ClipboardState,
    canGoBack: Boolean,
    canGoForward: Boolean,
    canGoParent: Boolean,
    canOpenTerminal: Boolean,
    onWidth: (Int) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onParent: () -> Unit,
    onTerminal: () -> Unit,
    onTerminalDrag: (Float) -> Unit,
    onTerminalDragEnd: (Float) -> Unit,
    onPagesDrag: (Float) -> Unit,
    onPagesDragEnd: (Float) -> Unit,
    onSelectionMenu: () -> Unit,
    onCopyMoveConfirm: () -> Unit,
    onCopyMoveCancel: () -> Unit,
) {
    val selection = renderer?.capabilities?.select
    val selectionMode = clipboard.hasSelection && selection != null
    val copyActive = clipboard.inTransfer
    val canConfirmCopyMove = copyActive &&
        renderer?.clipboardSink?.accepts(clipboard) == true
    VerticalToolbar(
        modifier = Modifier.fillMaxHeight().onGloballyPositioned { onWidth(it.size.width) },
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        canGoParent = canGoParent,
        onBack = onBack,
        onForward = onForward,
        onCreate = { renderer?.capabilities?.create?.invoke() },
        canCreate = renderer?.capabilities?.create != null,
        onTerminal = onTerminal,
        onParent = onParent,
        onTerminalDrag = onTerminalDrag,
        onTerminalDragEnd = onTerminalDragEnd,
        onPagesDrag = onPagesDrag,
        onPagesDragEnd = onPagesDragEnd,
        canOpenTerminal = canOpenTerminal,
        selectionMode = selectionMode,
        onSelectAll = { selection?.selectAll() },
        onInvertSelection = { selection?.invertSelection() },
        onCancelSelection = {
            selection?.clearSelection()
            ClipboardStore.clear()
        },
        onSelectSameType = { selection?.selectSameType() },
        onSelectionMenu = onSelectionMenu,
        copyActive = copyActive,
        canConfirmCopyMove = canConfirmCopyMove,
        onCopyMoveConfirm = onCopyMoveConfirm,
        onCopyMoveCancel = onCopyMoveCancel,
    )
}
