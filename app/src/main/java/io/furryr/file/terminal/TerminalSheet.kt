package io.furryr.file.terminal

import io.furryr.file.addon.api.NativeTerminalTab
import io.furryr.file.addon.api.TerminalImeMode
import io.furryr.file.addon.api.TerminalTab
import io.furryr.file.addon.api.terminal.TerminalRegistry

import android.app.Activity
import android.content.Context
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.furryr.file.core.model.FileEntry
import io.furryr.file.ui.icons.Icons
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

private const val SmallRatio = 0.50f
private const val LargeRatio = 0.90f
private val MinimumSnapGap = 48.dp
internal val DrawerWidth = 180.dp
/** Sideways travel that opens the tab drawer; a deliberate swipe, not a wobble. */
private val DrawerDragThreshold = 80.dp

/**
 * Terminal sheet.
 *
 * The tab list belongs to a [TerminalRegistry]; this composable only renders
 * it, forwards activate/close/open and owns the bottom-sheet behaviour. A
 * tab's body is committed by the tab itself, so terminal pixels, the
 * extra-key row, IME focus and per-tab failures never live in the shell.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TerminalSheet(
    terminals: TerminalRegistry,
    visible: Boolean,
    dragPx: Float = 0f,
    landscape: Boolean = false,
    topInsetPx: Float = 0f,
    onDismiss: () -> Unit,
    onShow: () -> Unit,
    onDropAccepted: () -> Unit = {},
    /** Null when the active page cannot host a new terminal; existing tabs stay usable. */
    newTerminal: ((Context) -> TerminalTab?)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val drawerDragThresholdPx = with(density) { DrawerDragThreshold.toPx() }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    // A plain Box, never BoxWithConstraints: that is a SubcomposeLayout and
    // re-runs its content in the measure pass. This sheet rewrites its size
    // every animation frame, while opening a terminal also raises the IME and
    // switches the window to ADJUST_RESIZE, so the window measure and the
    // sheet measure interleave. The subtree then aborted with "LayoutNode
    // should be attached to an owner". Reporting the extent from the layout
    // callback keeps the content out of that re-entrant measure, exactly like
    // the page sheet.
    var layoutExtentPx by remember { mutableFloatStateOf(0f) }
    // The portrait window extent with the IME hidden. ADJUST_RESIZE shrinks this
    // parent while the keyboard is up, so the largest extent ever seen is the
    // keyboard-closed window: the keyboard can only make it smaller. Sizing the
    // resting sheet from the live parent instead made its height change on
    // every keyboard toggle.
    var stableExtentPx by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                if (!coordinates.isAttached) return@onGloballyPositioned
                val extent = (if (landscape) coordinates.size.width else coordinates.size.height).toFloat()
                layoutExtentPx = extent
                if (!landscape && extent > stableExtentPx) stableExtentPx = extent
            },
    ) {
    // ADJUST_RESIZE already puts this parent above the keyboard. Keep compact
    // at half the window extent, merging nearby snap heights after clamping.
    val windowExtentPx = if (landscape) layoutExtentPx else stableExtentPx.coerceAtLeast(layoutExtentPx)
    var expanded by remember { mutableStateOf(false) }
    val topInset = if (landscape) 0f else topInsetPx
    val toAddressBarPx = (layoutExtentPx - topInset).coerceAtLeast(0f)
    val sheetShape = if (landscape) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
        else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val sheetExtentPx = remember { Animatable(0f) }
    var handleDragging by remember { mutableStateOf(false) }
    val currentExtentPx by rememberUpdatedState(sheetExtentPx.value)
    val currentLandscape by rememberUpdatedState(landscape)

    val tabs = terminals.tabs
    var showDrawer by remember { mutableStateOf(false) }
    // Tabs may outlive this composition (activity recreate); the menu key must
    // always reach the drawer state that is visible now, never a stale one.
    SideEffect { terminals.setDrawerOpener { showDrawer = true } }
    var dropHovered by remember { mutableStateOf(false) }
    var dragDropped by remember { mutableStateOf(false) }
    var dragBounds by remember { mutableStateOf(Rect.Zero) }
    var currentToast by remember { mutableStateOf<Toast?>(null) }
    val maximumDragPx = minOf(windowExtentPx * LargeRatio, toAddressBarPx)
    val compactTargetPx = (windowExtentPx * SmallRatio).coerceAtMost(maximumDragPx)
    val mergeSnapTargets = maximumDragPx - compactTargetPx <= with(density) { MinimumSnapGap.toPx() }
    val smallTargetPx = if (mergeSnapTargets) maximumDragPx else compactTargetPx
    val minimumSnapPx = smallTargetPx
    val restingTargetPx = if (expanded) maximumDragPx else smallTargetPx
    val currentDropTab by rememberUpdatedState(terminals.active)
    val currentVisible by rememberUpdatedState(visible)
    val currentOnShow by rememberUpdatedState(onShow)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnDropAccepted by rememberUpdatedState(onDropAccepted)
    val currentCanCreateTerminal by rememberUpdatedState(newTerminal != null)

    fun inDropZone(position: Offset): Boolean {
        if (currentExtentPx <= 0f) return false
        return if (currentLandscape) {
            val left = (dragBounds.right - currentExtentPx).coerceAtLeast(dragBounds.left)
            position.x in left..dragBounds.right && position.y in dragBounds.top..dragBounds.bottom
        } else {
            val top = (dragBounds.bottom - currentExtentPx).coerceAtLeast(dragBounds.top)
            position.x in dragBounds.left..dragBounds.right && position.y in top..dragBounds.bottom
        }
    }

    val dropTarget = remember {
        object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) {
                dragDropped = false
                if (currentCanCreateTerminal && !currentVisible) currentOnShow()
            }

            override fun onEntered(event: DragAndDropEvent) {
                if (currentCanCreateTerminal && !currentVisible) currentOnShow()
            }

            override fun onMoved(event: DragAndDropEvent) {
                val drag = event.toAndroidDragEvent()
                dropHovered = currentVisible && inDropZone(Offset(drag.x, drag.y))
            }

            override fun onExited(event: DragAndDropEvent) { dropHovered = false }

            override fun onEnded(event: DragAndDropEvent) {
                dropHovered = false
                if (!dragDropped) currentOnDismiss()
                dragDropped = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                dropHovered = false
                val drag = event.toAndroidDragEvent()
                if (!inDropZone(Offset(drag.x, drag.y))) {
                    // A release outside the terminal is a cancelled drop.
                    currentOnDismiss()
                    return false
                }
                val entry = drag.localState as? FileEntry ?: return false
                val tab = currentDropTab?.takeIf { currentVisible } ?: return false
                dragDropped = true
                currentOnDropAccepted()
                return tab.acceptDrop(entry)
            }
        }
    }

    fun showTabToast(tab: TerminalTab) {
        val index = tabs.indexOfFirst { it.id == tab.id }
        if (index < 0) return
        val yOffset = with(density) { 96.dp.roundToPx() }
        currentToast?.cancel()
        currentToast = Toast.makeText(context, "[${index + 1}] ${tab.title}", Toast.LENGTH_SHORT).apply {
            setGravity(android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL, 0, yOffset)
        }
        currentToast?.show()
    }

    fun closeTab(tab: TerminalTab) {
        val wasActive = terminals.activeId == tab.id
        if (!terminals.unload(tab.id)) return
        if (tabs.isEmpty()) {
            onDismiss()
            return
        }
        if (wasActive) terminals.active?.let(::showTabToast)
    }

    fun newTab() {
        val create = newTerminal ?: return
        val tab = create(context) ?: return
        terminals.open(tab)
        showDrawer = false
        showTabToast(tab)
    }

    var wasVisible by remember { mutableStateOf(false) }
    var lastExtentPx by remember { mutableFloatStateOf(0f) }

    BackHandler(enabled = visible) { onDismiss() }

    LaunchedEffect(visible) {
        if (!visible) expanded = false
    }

    LaunchedEffect(visible, dragPx, restingTargetPx, maximumDragPx, handleDragging, landscape, layoutExtentPx) {
        val isClosing = wasVisible && !visible
        // The window itself resizing (IME shown or hidden, rotation, freeform)
        // changes the resting height with no user action. Snap so the height
        // change lands in the frame of the resize; animating it made the sheet
        // keep its old height against the new window for a frame, drop to the
        // bottom, then spring back up.
        val windowResized = lastExtentPx != 0f && lastExtentPx != layoutExtentPx
        lastExtentPx = layoutExtentPx
        wasVisible = visible
        if (dragPx > 0f && !visible) {
            sheetExtentPx.snapTo(dragPx.coerceAtMost(maximumDragPx))
        } else if (visible) {
            if (!handleDragging) {
                if (windowResized && sheetExtentPx.value > 0f) {
                    sheetExtentPx.snapTo(restingTargetPx)
                } else {
                    sheetExtentPx.animateTo(
                        restingTargetPx,
                        spring(dampingRatio = Spring.DampingRatioLowBouncy),
                    )
                }
            }
        } else {
            if (isClosing) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(view.windowToken, 0)
                focusManager.clearFocus(force = true)
                (context as? Activity)?.currentFocus?.clearFocus()
                showDrawer = false
            }
            sheetExtentPx.animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy))
        }
    }


    // Fill an empty sheet only on opening. Once it has hosted a tab, losing
    // the last one (including a tab closing itself) dismisses the sheet.
    var autoFillUsed by remember { mutableStateOf(false) }
    LaunchedEffect(visible, tabs.size) {
        if (!visible) {
            autoFillUsed = false
            return@LaunchedEffect
        }
        if (tabs.isNotEmpty()) {
            autoFillUsed = true
            return@LaunchedEffect
        }
        if (autoFillUsed) {
            onDismiss()
            return@LaunchedEffect
        }
        autoFillUsed = true
        if (newTerminal == null) return@LaunchedEffect
        newTab()
    }

    DisposableEffect(terminals) {
        onDispose {
            // These hooks live on the world's registry; leaving this
            // composition's lambdas installed would keep a disposed
            // composition (and its Activity) reachable.
            terminals.setDrawerOpener(null)
            terminals.resetTabs()
            currentToast?.cancel()
            currentToast = null
        }
    }

    // Observe the whole drag area even while the terminal is collapsed.
    Box(modifier = Modifier
        .fillMaxSize()
        .onGloballyPositioned { coordinates ->
            // The callback can run while the node is leaving its owner; asking
            // for root bounds there aborts with “LayoutNode should be attached
            // to an owner”, so keep the last known bounds instead.
            if (coordinates.isAttached) dragBounds = coordinates.boundsInRoot()
        }
        .dragAndDropTarget(
            shouldStartDragAndDrop = {
                (newTerminal != null || visible) &&
                    it.toAndroidDragEvent().localState is FileEntry
            },
            target = dropTarget,
        )
    ) {
        if (sheetExtentPx.value > 0f) {
            val alpha = ((sheetExtentPx.value / minimumSnapPx.coerceAtLeast(1f)).coerceIn(0f, 1f) * 0.4f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = alpha))
                    .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } },
            )
        }

        Box(
            modifier = Modifier
                .align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                .then(
                    if (landscape) Modifier.fillMaxHeight().width(with(density) { sheetExtentPx.value.toDp() })
                    else Modifier.fillMaxWidth().height(with(density) { sheetExtentPx.value.toDp() }),
                ),
        ) {
            Layout(
                modifier = Modifier
                    .fillMaxSize()
                    .shadow(elevation = 16.dp, shape = sheetShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer, sheetShape)
                    .then(
                        if (dropHovered) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, sheetShape)
                        else Modifier,
                    ),
                content = {
                // The handle follows the reveal edge: top in portrait, left in landscape.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .then(
                            if (landscape) Modifier.fillMaxHeight().width(32.dp)
                            else Modifier.fillMaxWidth().height(32.dp),
                        )
                        .pointerInput(landscape, smallTargetPx, maximumDragPx, drawerDragThresholdPx) {
                            var horizontalDrag = 0f
                            var verticalDrag = 0f
                            detectDragGestures(
                                onDragStart = {
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    handleDragging = true
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) { sheetExtentPx.stop() }
                                },
                                onDragEnd = {
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    handleDragging = false
                                    val current = sheetExtentPx.value
                                    val target = when {
                                        current < minimumSnapPx * 0.5f -> 0f
                                        current >= (smallTargetPx + maximumDragPx) / 2 -> maximumDragPx
                                        else -> smallTargetPx
                                    }
                                    if (target == 0f) {
                                        onDismiss()
                                    } else if (!mergeSnapTargets) {
                                        expanded = target == maximumDragPx
                                    }
                                },
                                onDragCancel = {
                                    horizontalDrag = 0f
                                    verticalDrag = 0f
                                    handleDragging = false
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    // Touch slop and frame deltas are small; the
                                    // gesture must accumulate before it counts.
                                    horizontalDrag += if (landscape) dragAmount.y else dragAmount.x
                                    verticalDrag += if (landscape) dragAmount.x else dragAmount.y
                                    // Resizing the sheet wobbles sideways by a few
                                    // pixels; only a sideways drag that clearly
                                    // dominates the resize axis opens the drawer.
                                    if (!showDrawer &&
                                        abs(horizontalDrag) > drawerDragThresholdPx &&
                                        abs(horizontalDrag) > abs(verticalDrag)
                                    ) {
                                        showDrawer = true
                                    }
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        val delta = if (landscape) dragAmount.x else dragAmount.y
                                        sheetExtentPx.snapTo((sheetExtentPx.value - delta).coerceIn(0f, maximumDragPx))
                                    }
                                },
                            )
                        },
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .then(if (landscape) Modifier.width(4.dp).height(32.dp)
                                    else Modifier.width(32.dp).height(4.dp))
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    RoundedCornerShape(2.dp),
                                ),
                        )
                    }
                }

                Box(Modifier.fillMaxSize()) {
                    val drawerGesture = terminals.active != null
                    val drawerDrag = Modifier.pointerInput(drawerDragThresholdPx) {
                        var dragged = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { dragged = 0f },
                            onDragEnd = { dragged = 0f },
                            onDragCancel = { dragged = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                // A drag is delivered as small per-frame deltas;
                                // only a long rightward swipe opens the drawer,
                                // and jitter towards the left never adds up.
                                dragged = (dragged + dragAmount).coerceAtLeast(0f)
                                if (!showDrawer && dragged > drawerDragThresholdPx) {
                                    change.consume()
                                    showDrawer = true
                                }
                            },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (drawerGesture) drawerDrag else Modifier),
                    ) {
                        val active = terminals.active
                        if (active != null) {
                            TerminalBodyHost(
                                terminals,
                                active,
                                visible,
                                Modifier.fillMaxSize(),
                            )
                        } else if (visible) {
                            // A closing sheet has no tabs to describe; showing
                            // the empty state here only flashes before it hides.
                            TerminalEmptyState(
                                canCreateTerminal = newTerminal != null,
                                onNewTab = ::newTab,
                            )
                        }
                    }

                    // Overlay to dismiss drawer when tapping right half
                    if (showDrawer) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) { detectTapGestures { showDrawer = false } }
                                .background(androidx.compose.ui.graphics.Color.Transparent),
                        )
                    }

                    TerminalDrawerOverlay(
                        visible = showDrawer,
                        tabs = tabs,
                        activeId = terminals.activeId,
                        canCreateTerminal = newTerminal != null,
                        onSwitchTab = { tab ->
                            terminals.activate(tab.id)
                            showDrawer = false
                            showTabToast(tab)
                        },
                        onCloseTab = ::closeTab,
                        onNewTab = ::newTab,
                        startInset = if (landscape) with(density) {
                            sheetExtentPx.value.coerceIn(0f, 32.dp.toPx()).toDp()
                        } else 0.dp,
                    )
                }
                },
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val handleSize = 32.dp.roundToPx().coerceAtMost(if (landscape) width else height)
                val handle = measurables[0].measure(Constraints.fixed(
                    if (landscape) handleSize else width,
                    if (landscape) height else handleSize,
                ))
                val body = measurables[1].measure(Constraints.fixed(
                    if (landscape) width - handleSize else width,
                    if (landscape) height else height - handleSize,
                ))
                layout(width, height) {
                    handle.place(0, 0)
                    body.place(if (landscape) handleSize else 0, if (landscape) 0 else handleSize)
                }
            }
        }
    }
    }
}

/**
 * The active tab's body. The tab committed it on enter, so the shell only
 * hands it the available space: terminal pixels, the extra-key row and IME
 * focus stay inside whichever addon minted the tab.
 */
@Composable
private fun TerminalBodyHost(
    terminals: TerminalRegistry,
    tab: TerminalTab,
    enabled: Boolean,
    modifier: Modifier,
) {
    // The sheet owns the window while a terminal is on screen; a native tab
    // says whether its IME needs the resized window.
    if (tab is NativeTerminalTab && enabled) TerminalImePolicy(tab)
    val content = terminals.contentFor(tab.id)
    if (content != null) content(enabled, modifier) else Box(modifier)
}

/**
 * Window soft-input policy for a tab that draws its own IME surface.
 *
 * The shell asks the tab instead of assuming a Termux body: a DevTools page
 * keeps the default mode, and the mode follows the active tab so it can never
 * leak to a tab that has no terminal.
 */
@Suppress("DEPRECATION") // ADJUST_RESIZE is the IME contract below API 30; targetSdk is 28.
@Composable
private fun TerminalImePolicy(tab: NativeTerminalTab) {
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity, tab.imeMode) {
        if (tab.imeMode == TerminalImeMode.Above) {
            activity?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        onDispose {
            if (tab.imeMode == TerminalImeMode.Above) {
                activity?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            }
        }
    }
}

