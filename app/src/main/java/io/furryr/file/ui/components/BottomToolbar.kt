package io.furryr.file.ui.components
import io.furryr.file.ui.theme.*
import io.furryr.file.ui.screens.*
import io.furryr.file.ui.components.*
import io.furryr.file.ui.util.*
import io.furryr.file.model.*

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.R

/** One explicit toolbar slot for shells that do not use the file modes. */
data class BottomToolbarAction(
    val icon: ImageVector,
    val contentDescription: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * The same slots as [BottomToolbar], stacked in a vertical rail for landscape.
 * A landscape shell has no room for a bottom bar, so this projects the identical
 * mode/selection/copy state into a right-hand column instead.
 */
@Composable
fun VerticalToolbar(
    modifier: Modifier = Modifier,
    canGoBack: Boolean,
    canGoForward: Boolean,
    canGoParent: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onCreate: () -> Unit,
    onTerminal: () -> Unit,
    onParent: () -> Unit,
    onTerminalDrag: (Float) -> Unit = {},
    onTerminalDragEnd: (Float) -> Unit = {},
    onPagesDrag: (Float) -> Unit = {},
    onPagesDragEnd: (Float) -> Unit = {},
    canOpenTerminal: Boolean = true,
    canCreate: Boolean = true,
    selectionMode: Boolean = false,
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
    onCancelSelection: () -> Unit = {},
    onSelectSameType: () -> Unit = {},
    onSelectionMenu: () -> Unit = {},
    copyActive: Boolean = false,
    canConfirmCopyMove: Boolean = true,
    onCopyMoveConfirm: () -> Unit = {},
    onCopyMoveCancel: () -> Unit = {},
    /** Explicit slots shared with picker-style bottom toolbars. */
    actions: List<BottomToolbarAction>? = null,
) {
    Row(modifier = modifier.background(MaterialTheme.colorScheme.surface)) {
        VerticalDivider()
        Column(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 6.dp)
                .then(if (actions != null) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
        if (actions != null) {
            actions.forEach { action ->
                IconButton(enabled = action.enabled, onClick = action.onClick) {
                    Icon(action.icon, contentDescription = action.contentDescription)
                }
            }
            return@Column
        }
        if (selectionMode && !copyActive) {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.menu_select_all))
            }
        } else {
            IconButton(enabled = canGoForward, onClick = onForward) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.cd_forward),
                    modifier = Modifier.rotate(-90f),
                )
            }
        }
        if (selectionMode && !copyActive) {
            IconButton(onClick = onInvertSelection) {
                Icon(Icons.Default.FlipToBack, contentDescription = stringResource(R.string.menu_invert_selection))
            }
        } else {
            IconButton(enabled = canGoBack, onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.cd_back),
                    modifier = Modifier.rotate(-90f),
                )
            }
        }
        when {
            copyActive -> IconButton(enabled = canConfirmCopyMove, onClick = onCopyMoveConfirm) {
                Icon(Icons.Default.Done, contentDescription = stringResource(R.string.cd_confirm))
            }
            selectionMode -> IconButton(onClick = onCancelSelection) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_cancel_selection))
            }
            else -> IconButton(enabled = canCreate, onClick = onCreate) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_create_file))
            }
        }
        when {
            copyActive -> IconButton(onClick = onCopyMoveCancel) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_cancel))
            }
            selectionMode -> IconButton(onClick = onSelectSameType) {
                Icon(Icons.Default.Flip, contentDescription = stringResource(R.string.menu_select_same_type))
            }
            else -> IconButton(
                enabled = canOpenTerminal,
                onClick = onTerminal,
                modifier = Modifier.pointerInput(canOpenTerminal) {
                    if (!canOpenTerminal) return@pointerInput
                    var revealed = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { revealed = 0f },
                        onHorizontalDrag = { change, amount ->
                            revealed = (revealed - amount).coerceAtLeast(0f)
                            change.consume()
                            onTerminalDrag(revealed)
                        },
                        onDragEnd = { onTerminalDragEnd(revealed) },
                        onDragCancel = { onTerminalDragEnd(0f) },
                    )
                },
            ) {
                Icon(Icons.Default.Terminal, contentDescription = stringResource(R.string.cd_terminal))
            }
        }
        if (selectionMode && !copyActive) {
            IconButton(onClick = onSelectionMenu) {
                Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.cd_more))
            }
        } else {
            IconButton(
                enabled = canGoParent,
                onClick = onParent,
                modifier = Modifier.pointerInput(Unit) {
                    var revealed = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { revealed = 0f },
                        onHorizontalDrag = { change, amount ->
                            revealed = (revealed - amount).coerceAtLeast(0f)
                            change.consume()
                            onPagesDrag(revealed)
                        },
                        onDragEnd = { onPagesDragEnd(revealed) },
                        onDragCancel = { onPagesDragEnd(0f) },
                    )
                },
            ) {
                Icon(
                    Icons.Default.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.cd_parent),
                    modifier = Modifier.rotate(-90f),
                )
            }
        }
    }
        }
}

/**
 * One bottom bar, always five slots. Each mode has a fixed layout:
 * normal = Back, Forward, "+", Terminal, Parent;
 * selection = Select all, Invert, Clear, Same type, Share;
 * copy = Back, Forward, Confirm, Cancel, Parent.
 * An explicit [actions] list replaces those modes for picker-style shells.
 *
 * Renderers own what enters selection/copy and whether the action is enabled;
 * the shell only projects the current mode.
 */
@Composable
fun BottomToolbar(
    modifier: Modifier = Modifier,
    canGoBack: Boolean,
    canGoForward: Boolean,
    canGoParent: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onCreate: () -> Unit,
    onTerminal: () -> Unit,
    onParent: () -> Unit,
    /** Revealed pixels while the page panel is dragged up from the bar. */
    onPagesDrag: (Float) -> Unit = {},
    /** Final revealed pixels when the drag ends; the caller decides to open. */
    onPagesDragEnd: (Float) -> Unit = {},
    canOpenTerminal: Boolean = true,
    canCreate: Boolean = true,
    selectionMode: Boolean = false,
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
    onCancelSelection: () -> Unit = {},
    onSelectSameType: () -> Unit = {},
    onSelectionMenu: () -> Unit = {},
    copyActive: Boolean = false,
    canConfirmCopyMove: Boolean = true,
    onCopyMoveConfirm: () -> Unit = {},
    onCopyMoveCancel: () -> Unit = {},
    /** Explicit slots for a shell without the file-manager modes. */
    actions: List<BottomToolbarAction>? = null,
) {
    Column(modifier = modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        if (actions != null) {
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
            ) {
                actions.forEach { action ->
                    IconButton(enabled = action.enabled, onClick = action.onClick) {
                        Icon(action.icon, contentDescription = action.contentDescription)
                    }
                }
            }
            return@Column
        }
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
        ) {
            if (selectionMode && !copyActive) {
                IconButton(onClick = onSelectAll) {
                    Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.menu_select_all))
                }
            } else {
                IconButton(enabled = canGoBack, onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.cd_back))
                }
            }
            if (selectionMode && !copyActive) {
                IconButton(onClick = onInvertSelection) {
                    Icon(Icons.Default.FlipToBack, contentDescription = stringResource(R.string.menu_invert_selection))
                }
            } else {
                IconButton(enabled = canGoForward, onClick = onForward) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.cd_forward))
                }
            }
            when {
                copyActive -> IconButton(enabled = canConfirmCopyMove, onClick = onCopyMoveConfirm) {
                    Icon(Icons.Default.Done, contentDescription = stringResource(R.string.cd_confirm))
                }
                selectionMode -> IconButton(onClick = onCancelSelection) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_cancel_selection))
                }
                else -> IconButton(enabled = canCreate, onClick = onCreate) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_create_file))
                }
            }
            when {
                copyActive -> IconButton(onClick = onCopyMoveCancel) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_cancel))
                }
                selectionMode -> IconButton(onClick = onSelectSameType) {
                    Icon(Icons.Default.Flip, contentDescription = stringResource(R.string.menu_select_same_type))
                }
                else -> IconButton(enabled = canOpenTerminal, onClick = onTerminal) {
                    Icon(Icons.Default.Terminal, contentDescription = stringResource(R.string.cd_terminal))
                }
            }
            if (selectionMode && !copyActive) {
                IconButton(onClick = onSelectionMenu) {
                    Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.cd_more))
                }
            } else {
                IconButton(
                    enabled = canGoParent,
                    onClick = onParent,
                    modifier = Modifier.pointerInput(Unit) {
                        var revealed = 0f
                        detectVerticalDragGestures(
                            onDragStart = { revealed = 0f },
                            onVerticalDrag = { change, amount ->
                                revealed = (revealed - amount).coerceAtLeast(0f)
                                change.consume()
                                onPagesDrag(revealed)
                            },
                            onDragEnd = {
                                onPagesDragEnd(revealed)
                                revealed = 0f
                            },
                            onDragCancel = {
                                onPagesDragEnd(0f)
                                revealed = 0f
                            },
                        )
                    },
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.cd_parent))
                }
            }
        }
    }
}
