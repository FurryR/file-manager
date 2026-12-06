package io.furryr.file.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.model.Page
import io.furryr.file.addon.api.PageIcon

/**
 * One rendered row of the per-tab page sheet. The page model carries identity
 * and kind; labels and the current marker are the sheet's view of it.
 */
data class PageRow(
    val page: Page,
    /** Primary line: folder name or page title. */
    val label: String,
    /** Secondary line: the full path or URL this entry points at. */
    val detail: String,
    val current: Boolean,
)

/**
 * Per-tab page panel.
 *
 * [bottomInset] is the measured toolbar thickness: bottom in portrait, right
 * in landscape. [dragPx] is how far the reveal gesture has travelled, so the
 * panel tracks the finger instead of jumping open. Releasing decides [visible];
 * the remaining distance is animated.
 */
@Composable
fun PageSheet(
    visible: Boolean,
    dragPx: Float,
    pages: List<PageRow>,
    bottomInset: Dp,
    onSelect: (PageRow) -> Unit,
    landscape: Boolean = false,
    onDismiss: () -> Unit,
) {
    var panelExtentPx by remember { mutableFloatStateOf(0f) }
    var containerExtentPx by remember { mutableFloatStateOf(0f) }
    var widthFraction by remember { mutableFloatStateOf(0.5f) }
    val revealPx = remember { Animatable(0f) }
    val shown by remember { derivedStateOf { revealPx.value > 0.5f } }

    LaunchedEffect(visible, dragPx, panelExtentPx, landscape) {
        when {
            dragPx > 0f -> revealPx.snapTo(
                if (panelExtentPx > 0f) dragPx.coerceAtMost(panelExtentPx) else dragPx
            )
            visible && panelExtentPx > 0f ->
                revealPx.animateTo(panelExtentPx, spring(dampingRatio = Spring.DampingRatioNoBouncy))
            else -> revealPx.animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy))
        }
    }

    BackHandler(enabled = visible) { onDismiss() }

    Box(modifier = Modifier.fillMaxSize()) {
        if (shown) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = if (landscape) 0.dp else bottomInset, end = if (landscape) bottomInset else 0.dp)
                    .graphicsLayer {
                        alpha = 0.32f *
                            (revealPx.value / panelExtentPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    }
                    .background(MaterialTheme.colorScheme.scrim)
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } }
            )
        }
        // Clip at the toolbar line so a partially revealed panel emerges from
        // behind the bar instead of floating over it.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = if (landscape) 0.dp else bottomInset, end = if (landscape) bottomInset else 0.dp)
                .clipToBounds()
                .onGloballyPositioned {
                    containerExtentPx = (if (landscape) it.size.width else it.size.height).toFloat()
                }
        ) {
            Surface(
                shape = if (landscape) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
                    else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                    .then(
                        if (landscape) Modifier.fillMaxWidth(widthFraction).fillMaxHeight()
                        else Modifier.fillMaxWidth(),
                    )
                    .onGloballyPositioned {
                        panelExtentPx = (if (landscape) it.size.width else it.size.height).toFloat()
                    }
                    .graphicsLayer {
                        val hidden = if (panelExtentPx > 0f) panelExtentPx else containerExtentPx
                        val offset = (hidden - revealPx.value).coerceAtLeast(0f)
                        translationX = if (landscape) offset else 0f
                        translationY = if (landscape) 0f else offset
                    },
            ) {
                Row {
                    if (landscape) {
                        Box(
                            modifier = Modifier
                                .width(32.dp)
                                .fillMaxHeight()
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures { change, amount ->
                                        change.consume()
                                        widthFraction = (widthFraction - amount / containerExtentPx.coerceAtLeast(1f))
                                            .coerceIn(0.25f, 0.9f)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(4.dp, 32.dp).background(
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                RoundedCornerShape(2.dp),
                            ))
                        }
                    }
                Column(modifier = Modifier.weight(1f).padding(bottom = 8.dp)) {
                    if (!landscape) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 32.dp, height = 2.dp)
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    RoundedCornerShape(2.dp),
                                )
                        )
                    }
                    }
                    Text(
                        text = stringResource(R.string.pages_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 8.dp),
                    )
                    if (pages.isEmpty()) {
                        Text(
                            text = stringResource(R.string.pages_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth().then(
                            if (landscape) Modifier.weight(1f) else Modifier.heightIn(max = 240.dp),
                        )) {
                            itemsIndexed(pages) { _, row ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelect(row) }
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                ) {
                                    when (val icon = row.page.icon) {
                                        is PageIcon.Vector -> Icon(
                                            imageVector = icon.image,
                                            contentDescription = null,
                                            tint = if (row.current) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        is PageIcon.Bitmap -> Image(
                                            bitmap = icon.image,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = row.label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (row.current) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface,
                                        )
                                        if (row.detail.isNotEmpty()) {
                                            Text(
                                                text = row.detail,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }
}
