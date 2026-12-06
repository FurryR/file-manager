package io.furryr.file.ui.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.TabRow
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.model.FileTab
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.ui.components.DraggableFileTab

/** Collapsed landscape rail: wide enough for one page icon. */
internal val LandscapeTabRailWidth = 56.dp

/** Expanded landscape panel: title column beside the rail. */
internal val LandscapeTabPanelWidth = 240.dp

/**
 * The controlled file-tab strip: reorder, select, close and add. It owns no
 * tab state; the shell passes the current list and receives the actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileTabStrip(
    tabs: List<FileTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onMove: (String, Int) -> Boolean,
    onNewTab: () -> Unit,
    onShowSessions: () -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    if (isLandscape()) {
        // Collapsed rail: every page is an icon. Expanding stretches the rail
        // itself into a full-height panel drawn over the center column, so the
        // content never resizes or shifts. The overlay only owns the panel
        // area; the rest of the window keeps its own hit testing, and the shell
        // collapses the panel from an initial-pass observer instead of
        // consuming the outside tap.
        val listState = rememberLazyListState()
        val panelState = rememberLazyListState()
        LaunchedEffect(selectedIndex, expanded) {
            if (selectedIndex in tabs.indices) {
                if (expanded) panelState.animateScrollToItem(selectedIndex)
                else listState.animateScrollToItem(selectedIndex)
            }
        }
        val rail: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .width(LandscapeTabRailWidth)
                    .fillMaxHeight(),
            ) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
                    itemsIndexed(tabs) { index, tab ->
                        PageIconRailItem(
                            tab = tab,
                            selected = index == selectedIndex,
                            onClick = {
                                onSelect(index)
                                onExpandedChange(true)
                            },
                            onLongClick = onShowSessions,
                        )
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth().size(48.dp).combinedClickable(
                        onClick = onNewTab,
                        onLongClick = onShowSessions,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_new_tab))
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            if (expanded) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .width(LandscapeTabRailWidth + LandscapeTabPanelWidth)
                        .fillMaxHeight(),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxSize()) {
                            rail()
                            LazyColumn(
                                modifier = Modifier
                                    .width(LandscapeTabPanelWidth)
                                    .fillMaxHeight(),
                                state = panelState,
                            ) {
                                itemsIndexed(tabs) { index, tab ->
                                    // Title rows keep hold-and-drag reorder and
                                    // the close action from the landscape list.
                                    DraggableFileTab(
                                        index = index,
                                        tab = tab,
                                        selected = index == selectedIndex,
                                        showClose = tabs.size > 1,
                                        onClick = {
                                            onSelect(index)
                                            onExpandedChange(false)
                                        },
                                        onClose = {
                                            onClose(index)
                                            if (tabs.size <= 1) onExpandedChange(false)
                                        },
                                        onMove = onMove,
                                        vertical = true,
                                    )
                                }
                            }
                        }
                        VerticalDivider(Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .width(LandscapeTabRailWidth)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    rail()
                    VerticalDivider(Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val showClose = tabs.size > 1
            if (maxWidth >= 90.dp * tabs.size.toFloat()) {
                TabRow(
                    selectedTabIndex = selectedIndex,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    tabs.forEachIndexed { index, tab ->
                        DraggableFileTab(
                            index = index,
                            tab = tab,
                            selected = index == selectedIndex,
                            showClose = showClose,
                            onClick = { onSelect(index) },
                            onClose = { onClose(index) },
                            onMove = onMove,
                        )
                    }
                }
            } else {
                ScrollableTabRow(
                    selectedTabIndex = selectedIndex,
                    modifier = Modifier.fillMaxWidth(),
                    edgePadding = 0.dp,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        DraggableFileTab(
                            index = index,
                            tab = tab,
                            selected = index == selectedIndex,
                            showClose = showClose,
                            onClick = { onSelect(index) },
                            onClose = { onClose(index) },
                            onMove = onMove,
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .combinedClickable(
                    onClick = onNewTab,
                    onLongClick = onShowSessions,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_new_tab))
        }
    }
}

/** One collapsed rail entry: the page's own icon, never an inferred one. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageIconRailItem(
    tab: FileTab,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .size(48.dp)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        val icon = tab.currentPage.icon
        val tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
        when (icon) {
            is PageIcon.Vector -> Icon(icon.image, contentDescription = tab.title, tint = tint)
            is PageIcon.Bitmap -> androidx.compose.foundation.Image(
                bitmap = icon.image,
                contentDescription = tab.title,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
