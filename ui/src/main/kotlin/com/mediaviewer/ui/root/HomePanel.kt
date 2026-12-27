package com.mediaviewer.ui.root

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.Screen

/** Windows at least this wide (Material's "expanded" width) keep the home view beside the folder. */
val HOME_PANEL_MIN_WIDTH = 840.dp

/**
 * The home view as a panel at the left of wide windows (spec §5.2): TVs, tablets, DeX, Chromebooks
 * and the Linux window alike. [content] shows [screen]; with the panel it is used only for a folder,
 * and the home screen itself leaves the right side empty. Other screens take the whole window.
 * The panel's edge drags it wider or narrower, from 240 dp to half the window, kept as a setting.
 */
@Composable
fun WithHomePanel(vm: AppViewModel, screen: Screen, content: @Composable () -> Unit) {
    val shown by vm.settings.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val hidden = !shown.homePanel && screen is Screen.Folder
        if (maxWidth < HOME_PANEL_MIN_WIDTH || hidden || !(screen == Screen.Root || screen is Screen.Folder)) {
            content()
            return@BoxWithConstraints
        }
        val widest = maxWidth / 2
        fun fit(w: Dp) = w.coerceIn(SettingsStorage.HOME_PANEL_MIN_DP.dp, widest)
        // While dragging, the width lives here; it is saved once, when the drag ends.
        var dragged by remember { mutableStateOf<Dp?>(null) }
        val width = fit(dragged ?: shown.homePanelDp.dp)
        val density = LocalDensity.current
        val drag = rememberDraggableState { px -> dragged = fit((dragged ?: width) + with(density) { px.toDp() }) }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(width).fillMaxHeight()) { RootScreen(vm, inPanel = true) }
            Box(
                Modifier
                    .width(PANEL_EDGE)
                    .fillMaxHeight()
                    .pointerHoverIcon(LocalUiPlatform.current.resizeCursor)
                    .semantics { contentDescription = "Drag to resize the side panel" }
                    .draggable(drag, Orientation.Horizontal, onDragStopped = {
                        dragged?.let { w -> vm.settingsStore.update { it.copy(homePanelDp = w.value.toInt()) } }
                        dragged = null
                    }),
                contentAlignment = Alignment.Center,
            ) { VerticalDivider() }
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (screen is Screen.Folder) {
                    content()
                } else {
                    Text("Choose a folder", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Wide enough to catch with a finger; the line drawn in it stays 1 dp. */
private val PANEL_EDGE = 12.dp
