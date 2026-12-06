package io.furryr.file.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.model.FileTab
import io.furryr.file.addon.api.PageIcon
import kotlin.math.roundToInt

@Composable
internal fun FileTabContent(
    index: Int,
    tab: FileTab,
    selected: Boolean,
    showClose: Boolean,
    showIcon: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        text = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(end = if (showClose) 18.dp else 0.dp),
                ) {
                    if (showIcon) {
                        val icon = tab.currentPage.icon
                        when (icon) {
                            is PageIcon.Vector -> Icon(
                                icon.image,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            is PageIcon.Bitmap -> Image(
                                bitmap = icon.image,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = tab.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(start = if (showIcon) 4.dp else 0.dp),
                    )
                }
                if (showClose) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.cd_close_tab),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(16.dp)
                            .clickable(onClick = onClose),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

/**
 * Tab with drag reordering. Dragging starts immediately; a plain tap still
 * selects the tab because the detector only claims the gesture past touch slop.
 *
 * The dragged tab id is snapshotted when the gesture starts: reordering reuses
 * this pointer node for whichever tab now occupies the slot, so reading the id
 * again mid-drag would move the neighbour instead. Displacement is measured in
 * whole tab widths and only the net distance is applied, which keeps a slot
 * from being skipped and stops the drag from drifting when it hits an edge.
 */
@Composable
internal fun DraggableFileTab(
    index: Int,
    tab: FileTab,
    selected: Boolean,
    showClose: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
    onMove: (tabId: String, direction: Int) -> Boolean,
    vertical: Boolean = false,
) {
    val latestTabId by rememberUpdatedState(tab.id)
    val haptics = LocalHapticFeedback.current
    var extentPx by remember { mutableFloatStateOf(0f) }
    Box(
        modifier = Modifier
            .then(if (vertical) Modifier.fillMaxWidth() else Modifier)
            .background(if (vertical && selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .onGloballyPositioned { extentPx = (if (vertical) it.size.height else it.size.width).toFloat() }
            .pointerInput(vertical) {
                var travelled = 0f
                var applied = 0
                var slot = 0f
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!awaitBriefHold(down)) return@awaitEachGesture

                    // Snapshot the identity: reordering reuses this pointer
                    // node for whichever tab now occupies the slot.
                    val draggedTabId = latestTabId
                    travelled = 0f
                    applied = 0
                    // Freeze the slot size: the node may host a different tab
                    // after the first swap, but the gesture keeps its scale.
                    slot = extentPx
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    var lastPosition = if (vertical) down.position.y else down.position.x
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        val position = if (vertical) change.position.y else change.position.x
                        travelled += position - lastPosition
                        lastPosition = position
                        val unit = slot.takeIf { it > 0f } ?: 72.dp.toPx()
                        while (true) {
                            val target = (travelled / unit).roundToInt()
                            if (target == applied) break
                            val direction = if (target > applied) 1 else -1
                            if (!onMove(draggedTabId, direction)) {
                                // At the end of the row: drop the surplus so
                                // dragging back does not need a double distance.
                                travelled = applied * unit
                                break
                            }
                            applied += direction
                        }
                    }
                }
            }
    ) {
        FileTabContent(
            index = index,
            tab = tab,
            selected = selected,
            showClose = showClose,
            showIcon = !vertical,
            onClick = onClick,
            onClose = onClose,
        )
    }
}
