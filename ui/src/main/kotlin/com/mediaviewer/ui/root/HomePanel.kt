package com.mediaviewer.ui.root

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.ui.browser.OperationsBar
import com.mediaviewer.ui.browser.ReportPresses
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.Screen
import com.mediaviewer.ui.browser.typedText
import androidx.compose.runtime.SideEffect
import com.mediaviewer.ui.browser.DETAILS_FULL_WIDTH
import com.mediaviewer.ui.browser.LocalWindowShown
import com.mediaviewer.ui.settings.SettingsScreen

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
    // Under search, the player, the error log or Settings the screen is out of sight: its thumbnails and videos wait.
    val overlay by vm.overlay.collectAsState()
    val windowShown = LocalWindowShown.current
    val covered: @Composable () -> Unit = {
        CompositionLocalProvider(LocalWindowShown provides { windowShown() && overlay == null }) { content() }
    }
    var panelFocused by remember { mutableStateOf(false) }
    ReportPresses {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onKeyEvent { ev -> folderKeyFromOutside(vm, ev, arrows = !panelFocused) },
    ) {
        val widest = maxWidth / 2
        fun fit(w: Dp) = w.coerceIn(SettingsStorage.HOME_PANEL_MIN_DP.dp, widest.coerceAtLeast(SettingsStorage.HOME_PANEL_MIN_DP.dp))
        // While dragging, the width lives here; it is saved once, when the drag ends. [pulled] is where the
        // pointer is, also past the narrowest width: let go well past it, the panel hides.
        var dragged by remember { mutableStateOf<Dp?>(null) }
        var pulled by remember { mutableStateOf<Dp?>(null) }
        val width = fit(dragged ?: shown.homePanelDp.dp)
        // The folder beside the panel keeps room for the details view's main columns; in a narrower window
        // the panel gives way after them (owner, 2026-12-28). The panel button or F9 brings it back. A TV has
        // neither, and a 1080p one is only 960 dp wide: there the panel stays.
        val infoW = if (shown.infoPanel && screen is Screen.Folder) shown.infoPanelDp.dp else 0.dp
        val autoHidden = screen is Screen.Folder && !LocalUiPlatform.current.isTelevision && maxWidth - width - infoW < DETAILS_FULL_WIDTH
        SideEffect { vm.homePanelAutoHidden = autoHidden }
        val hidden = screen is Screen.Folder && (!shown.homePanel || autoHidden && !vm.homePanelForced)
        val settings = vm.overlay.collectAsState().value == Overlay.SETTINGS
        val besideFolder = !(maxWidth < HOME_PANEL_MIN_WIDTH || hidden || !(screen == Screen.Root || screen is Screen.Folder))
        SideEffect { vm.homePanelShown = besideFolder }
        if (!besideFolder) {
            covered()
            if (settings) SettingsScreen(vm)
            return@BoxWithConstraints
        }
        // A folder or Home chosen in the panel closes Settings beside it; the screen seen first is only noted.
        val before = remember { arrayOf(screen) }
        LaunchedEffect(screen) {
            if (before[0] != screen && vm.overlay.value == Overlay.SETTINGS) vm.showOverlay(null)
            before[0] = screen
        }
        val panelFocus = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        LaunchedEffect(Unit) {
            vm.panelFocus.collect { panelFocus.requestFocus() }
        }
        val density = LocalDensity.current
        val drag = rememberDraggableState { px ->
            pulled = (pulled ?: width) + with(density) { px.toDp() }
            dragged = fit(pulled!!)
        }
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .width(width)
                        .fillMaxHeight()
                        .onFocusChanged { panelFocused = it.hasFocus }
                        // Only ← and → change between the panel and the folder (owner, 2027-01-02): → goes back to the
                        // folder, ↑ ↓ ← move within the panel and are taken here even at its ends, or the window's own
                        // handler ([folderKeyFromOutside]) would hand them to the folder.
                        .onKeyEvent { ev ->
                            val plain = !ev.isCtrlPressed && !ev.isAltPressed && !ev.isShiftPressed && !ev.isMetaPressed
                            if (ev.type != KeyEventType.KeyDown || !plain) return@onKeyEvent false
                            when (ev.key) {
                                Key.DirectionRight -> if (screen is Screen.Folder) vm.focusFolder() else focusManager.moveFocus(FocusDirection.Right)
                                Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                                Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                                Key.DirectionLeft -> focusManager.moveFocus(FocusDirection.Left)
                                else -> return@onKeyEvent false
                            }
                            true
                        }
                        .focusRequester(panelFocus)
                        .focusRestorer()
                        .focusProperties {
                            onExit = { if (requestedFocusDirection in PANEL_ARROWS) cancelFocusChange() }
                        }
                        .focusGroup(),
                ) { RootScreen(vm, inPanel = true) }
                VerticalDivider(thickness = Dp.Hairline, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    if (screen is Screen.Folder) {
                        covered()
                    } else {
                        Text("Choose a folder", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // No folder status line here to show them.
                        val operations by FileOperations.ops.collectAsState()
                        OperationsBar(
                            operations,
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerHeight.current)
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    }
                    // Settings take the folder's place beside the panel; the folder stays under them, scrolled where it was.
                    if (settings) SettingsScreen(vm)
                }
            }
            // The grip lies over the line, half on each side, so it takes no room between the two.
            Box(
                Modifier
                    .offset(x = width - PANEL_EDGE / 2)
                    .width(PANEL_EDGE)
                    .fillMaxHeight()
                    .pointerHoverIcon(LocalUiPlatform.current.resizeCursor)
                    .semantics { contentDescription = "Drag to resize the side panel" }
                    .draggable(drag, Orientation.Horizontal, onDragStopped = {
                        val gone = (pulled ?: width) < SettingsStorage.HOME_PANEL_MIN_DP.dp - PANEL_HIDE_PAST
                        if (gone && screen is Screen.Folder) vm.hideHomePanel()
                        else dragged?.let { w -> vm.settingsStore.update { it.copy(homePanelDp = w.value.toInt()) } }
                        dragged = null
                        pulled = null
                    }),
            )
        }
    }
    }
}

/**
 * Keys the file list didn't get because the focus was elsewhere (side panel, toolbar, or none, from the
 * window): typing filters the open folder, F11 shows or hides the information panel, and with [arrows]
 * an arrow moves into the folder (README §2, "Desktops"). The file list takes its own keys first.
 */
fun folderKeyFromOutside(vm: AppViewModel, ev: KeyEvent, arrows: Boolean): Boolean {
    // Settings, search, trash and the player lie over the folder and keep their keys.
    if (ev.type != KeyEventType.KeyDown || vm.screen.value !is Screen.Folder || vm.overlay.value != null) return false
    val typed = typedText(ev)
    val plain = !ev.isCtrlPressed && !ev.isAltPressed && !ev.isShiftPressed && !ev.isMetaPressed
    when {
        typed != null && typed != " " -> vm.typeInFolder(typed)
        ev.key == Key.F11 && plain -> vm.settingsStore.update { it.copy(infoPanel = !it.infoPanel) }
        arrows && plain && ev.key in ARROWS && !vm.folderListFocused -> vm.focusFolder()
        else -> return false
    }
    return true
}

private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** Arrows that never take the focus out of the side panel; Tab still does. */
private val PANEL_ARROWS = setOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Left)

/** Wide enough to catch with a finger; the line under it is one pixel. */
private val PANEL_EDGE = 12.dp
/** How far past its narrowest width the panel's edge is dragged to hide the panel. */
private val PANEL_HIDE_PAST = 96.dp
