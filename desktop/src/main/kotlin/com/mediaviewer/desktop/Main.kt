package com.mediaviewer.desktop

import com.mediaviewer.ui.common.dialogKeys
import com.mediaviewer.ui.common.initialFocus
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import com.mediaviewer.ui.common.BusyLine
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.platform.Log
import com.mediaviewer.platform.LogSink
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.CrashActions
import com.mediaviewer.ui.CrashScreen
import com.mediaviewer.ui.LocalCodeFont
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.slideshow.LocalSlideshowPlatform
import com.mediaviewer.ui.slideshow.SlideshowScreen
import com.mediaviewer.ui.Overlay
import androidx.compose.material3.AlertDialog
import com.mediaviewer.ui.playback.FULL_PLAYER_HEIGHT
import com.mediaviewer.ui.playback.MINI_PLAYER_HEIGHT
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import com.mediaviewer.ui.playback.PlayerScreen
import com.mediaviewer.ui.playback.MiniPlayer
import com.mediaviewer.ui.SavedValues
import com.mediaviewer.ui.Screen
import com.mediaviewer.ui.ShowMessages
import com.mediaviewer.ui.browser.FolderScreen
import com.mediaviewer.ui.editor.EditorScreen
import com.mediaviewer.ui.search.SearchScreen
import com.mediaviewer.ui.browser.LocalThumbnails
import com.mediaviewer.ui.browser.LocalWindowShown
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.ui.settings.ErrorLogScreen
import com.mediaviewer.ui.root.HostKeyDialog
import com.mediaviewer.ui.root.RootScreen
import com.mediaviewer.ui.pdf.LocalPdfPlatform
import com.mediaviewer.ui.pdf.PdfScreen
import com.mediaviewer.ui.root.WithHomePanel
import com.mediaviewer.ui.root.folderKeyFromOutside
import com.mediaviewer.ui.theme.MediaViewerTheme
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.mediaviewer.data.fs.Archives

private object StderrLog : LogSink {
    override fun d(tag: String, msg: String, t: Throwable?) = Unit
    override fun w(tag: String, msg: String, t: Throwable?) = line("W", tag, msg, t)
    override fun e(tag: String, msg: String, t: Throwable?) = line("E", tag, msg, t)

    private fun line(level: String, tag: String, msg: String, t: Throwable?) {
        System.err.println("$level/$tag: $msg")
        t?.printStackTrace()
    }
}

/** Kept for the window's lifetime only: the desktop app isn't killed and restored like an Android activity. */
private class MemoryValues : SavedValues {
    private val map = HashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    override fun <T> get(key: String): T? = map[key] as T?

    override fun set(key: String, value: Any?) {
        map[key] = value
    }
}

/** One window: its own view model, Back stack and *Open with* list; the services are the app's. */
private class AppWindow(services: DesktopServices, val start: File?, val cascade: Int, onNewWindow: (String) -> Unit) {
    private val store = ViewModelStore()
    val vm: AppViewModel = ViewModelProvider.create(store, viewModelFactory { initializer { AppViewModel(services, MemoryValues()) } })[AppViewModel::class]
    val platform = DesktopUiPlatform(services.thumbnails, onNewWindow)
    val apps = DesktopOtherApps(services.errors)

    fun close() {
        keepDraft(vm)
        store.clear()
    }
}

fun main(args: Array<String>) {
    Log.sink = StderrLog
    // PDFBox's list of system fonts, built on first use; it would go to ~/.pdfbox.cache.
    System.setProperty("pdfbox.fontcache", DesktopPaths.cache.apply { mkdirs() }.path)
    Archives.cacheDir = DesktopPaths.cache
    DesktopCrash.install()
    DesktopCrash.takePending()?.let(::crashWindow)
    val services = DesktopServices()
    val windows = mutableStateListOf<AppWindow>()
    fun open(start: File?) {
        windows += AppWindow(services, start, cascade = windows.size) { path -> open(File(path)) }
    }
    // Several files from the file manager: a window each.
    if (args.isEmpty()) open(null) else args.forEach { open(File(it).absoluteFile) }
    val mpris = Mpris.start(services.bookPlayer, File(DesktopPaths.cache, "mpris"), raise = ::raiseWindow)
    application {
        for (w in windows) {
            key(w) {
                AppWindowContent(w, last = { windows.size == 1 }) {
                    w.close()
                    windows -= w
                    if (windows.isEmpty()) {
                        mpris?.close()
                        // Where the book is goes to history.db before the process ends.
                        services.bookPlayer.close()
                        // Deleted files whose Undo still shows.
                        services.trash.purgePending()
                        services.ssh.unmountAll()
                        services.aws.close()
                        exitApplication()
                    }
                }
            }
        }
    }
}

/**
 * Where the last window was, and how large, in `$XDG_STATE_HOME/media-viewer/window.properties`: new windows
 * open there, or maximised. The slideshow's full screen isn't kept, and a maximised window keeps the size
 * it goes back to.
 */
private object WindowPlace {
    private val file get() = File(DesktopPaths.state, "window.properties")

    /** [cascade]: how many windows are open already; this one goes that many steps down and right of the kept place. */
    fun read(cascade: Int = 0): WindowState {
        val p = java.util.Properties()
        try {
            file.inputStream().use(p::load)
        } catch (e: IOException) {
            // First start, or unreadable: the default place.
        }
        fun dp(key: String) = p.getProperty(key)?.toFloatOrNull()?.dp
        val w = dp("width") ?: 1200.dp
        val h = dp("height") ?: 800.dp
        val x = dp("x")
        val y = dp("y")
        // Compose's dp are AWT's logical pixels here, so the screen's bounds compare directly (owner, 2027-01-02: a
        // new window from Ctrl + N lay exactly over the first, and could reach past the screen).
        val screen = screenAt(x?.value?.toInt() ?: 0, y?.value?.toInt() ?: 0)
        val size = if (screen == null) DpSize(w, h) else DpSize(w.coerceAtMost(screen.width.dp), h.coerceAtMost(screen.height.dp))
        val position = if (x != null && y != null) {
            val step = (CASCADE_DP * cascade).dp
            if (screen == null) {
                WindowPosition(x + step, y + step)
            } else {
                WindowPosition(
                    (x + step).coerceIn(screen.x.dp, (screen.x + screen.width).dp - size.width),
                    (y + step).coerceIn(screen.y.dp, (screen.y + screen.height).dp - size.height),
                )
            }
        } else {
            WindowPosition.PlatformDefault
        }
        return WindowState(
            placement = if (p.getProperty("maximized") == "true") WindowPlacement.Maximized else WindowPlacement.Floating,
            position = position,
            size = size,
        )
    }

    private const val CASCADE_DP = 32

    /** The usable part (without panels) of the screen that holds [x], [y], else of the main one; null without a display. */
    private fun screenAt(x: Int, y: Int): java.awt.Rectangle? {
        if (java.awt.GraphicsEnvironment.isHeadless()) return null
        val env = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
        val gc = env.screenDevices.map { it.defaultConfiguration }.firstOrNull { it.bounds.contains(x, y) } ?: env.defaultScreenDevice.defaultConfiguration
        val b = gc.bounds
        val i = Toolkit.getDefaultToolkit().getScreenInsets(gc)
        return java.awt.Rectangle(b.x + i.left, b.y + i.top, b.width - i.left - i.right, b.height - i.top - i.bottom)
    }

    fun write(state: WindowState) {
        if (state.placement == WindowPlacement.Fullscreen || state.isMinimized) return
        val p = java.util.Properties()
        try {
            file.inputStream().use(p::load)
        } catch (e: IOException) {
            // Nothing kept yet.
        }
        p["maximized"] = (state.placement == WindowPlacement.Maximized).toString()
        if (state.placement == WindowPlacement.Floating) {
            p["width"] = state.size.width.value.toString()
            p["height"] = state.size.height.value.toString()
            if (state.position.isSpecified) {
                p["x"] = state.position.x.value.toString()
                p["y"] = state.position.y.value.toString()
            }
        }
        try {
            file.parentFile.mkdirs()
            file.outputStream().use { p.store(it, null) }
        } catch (e: IOException) {
            Log.w("WindowPlace", "can't keep the window's place: ${e.message}")
        }
    }
}

/** MPRIS *Raise*: the app's front window, out of the minimised state. */
private fun raiseWindow() = java.awt.EventQueue.invokeLater {
    val f = java.awt.Frame.getFrames().firstOrNull { it.isShowing } ?: return@invokeLater
    if (f.extendedState and java.awt.Frame.ICONIFIED != 0) f.extendedState = f.extendedState and java.awt.Frame.ICONIFIED.inv()
    f.toFront()
    f.requestFocus()
}

@Composable
private fun AppWindowContent(w: AppWindow, last: () -> Boolean, onClose: () -> Unit) {
    val vm = w.vm
    // The last window closing ends the process, and with it any copy still going: asked first.
    var askClose by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (last() && FileOperations.ops.value.isNotEmpty()) askClose = true else onClose()
    }
    // `media-viewer PATH` (spec §5.1): a folder, or a file's folder with the file selected, once the start screen is chosen.
    LaunchedEffect(Unit) { w.start?.let { vm.openGiven(it.path) } }
    val listing by vm.listing.collectAsState()
    val title = listing?.path?.let { File(it).name.ifEmpty { it } }
    val windowState = remember { WindowPlace.read(w.cascade) }
    LaunchedEffect(windowState) {
        snapshotFlow { Triple(windowState.placement, windowState.size, windowState.position) }.collectLatest {
            delay(500)
            WindowPlace.write(windowState)
        }
    }
    // SSH folder polls stop while every window is minimised.
    val ssh = (vm.services as? DesktopServices)?.ssh
    DisposableEffect(windowState) {
        onDispose { ssh?.windowShown(w, null) }
    }
    LaunchedEffect(windowState) {
        snapshotFlow { !windowState.isMinimized }.collect { ssh?.windowShown(w, it) }
    }
    val slideshow = remember(windowState) { DesktopSlideshowPlatform(windowState) }
    Window(
        onCloseRequest = close,
        title = if (title != null) "$title — Media Viewer" else "Media Viewer",
        state = windowState,
        icon = appIcon,
        // Ctrl + W closes this window, as in Dolphin; the others stay.
        onPreviewKeyEvent = { ev ->
            val ctrlW = ev.type == KeyEventType.KeyDown && ev.key == Key.W && ev.isCtrlPressed && !ev.isAltPressed && !ev.isShiftPressed
            if (ctrlW) close()
            ctrlW
        },
        // With nothing focused, keys reach only the window.
        onKeyEvent = { ev -> folderKeyFromOutside(vm, ev, arrows = true) },
    ) {
        val settings by vm.settings.collectAsState()
        MediaViewerTheme(settings.theme) {
            CompositionLocalProvider(
                LocalThumbnails provides vm.thumbnails,
                LocalOtherApps provides w.apps,
                LocalCodeFont provides { _: Boolean -> FontFamily.Monospace },
                LocalUiPlatform provides w.platform,
                LocalSlideshowPlatform provides slideshow,
                LocalPdfPlatform provides DesktopPdfPlatform,
                LocalWindowShown provides { !windowState.isMinimized },
            ) {
                DesktopRoot(vm, w.platform)
                w.apps.choice.collectAsState().value?.let { AppChooser(it) }
                if (askClose) {
                    val n = FileOperations.ops.collectAsState().value.size
                    AlertDialog(
                        onDismissRequest = { askClose = false },
                        modifier = Modifier.dialogKeys { askClose = false },
                        title = { Text("Stop and close?") },
                        text = { Text(if (n == 1) "A file operation is still running; closing stops it halfway." else "$n file operations are still running; closing stops them halfway.") },
                        confirmButton = { TextButton(onClick = { askClose = false; onClose() }) { Text("Stop and close") } },
                        dismissButton = { TextButton(onClick = { askClose = false }, modifier = Modifier.initialFocus()) { Text("Keep running") } },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopRoot(vm: AppViewModel, platform: DesktopUiPlatform) {
    val screen by vm.screen.collectAsState()
    val overlay by vm.overlay.collectAsState()
    val listing by vm.listing.collectAsState()
    val busy by vm.busy.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    ShowMessages(vm, snackbar)
    HostKeyDialog(vm)
    // Folders on SSH hosts are listed again when the window gets the focus (inotify sees nothing on sshfs).
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo) {
        snapshotFlow { windowInfo.isWindowFocused }.collect { focused -> if (focused) (vm.services as? DesktopServices)?.ssh?.pollNow() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                // README §2.1: Esc stops a slow operation.
                if (busy != null && ev.key == Key.Escape && ev.type == KeyEventType.KeyDown) {
                    vm.stopBusy()
                    true
                } else {
                    false
                }
            }
            // Keys the screens left alone. In a folder, as in Dolphin (owner, 2027-01-02): Alt + ← and → go back and
            // forward, and Escape only clears (selection, filter), it never goes up. Elsewhere both go back, as Android's Back.
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                val inFolder = vm.screen.value is Screen.Folder && vm.overlay.value == null && vm.busy.value == null
                when {
                    inFolder && ev.isAltPressed && ev.key == Key.DirectionLeft -> vm.goBack()
                    inFolder && ev.isAltPressed && ev.key == Key.DirectionRight -> vm.goForward()
                    ev.key == Key.Escape || ev.key == Key.DirectionLeft && ev.isAltPressed -> if (!platform.back() && !inFolder) vm.back()
                    else -> return@onKeyEvent false
                }
                true
            }
            // The mouse's back and forward buttons.
            .onPointerEvent(PointerEventType.Press) { ev ->
                if (vm.screen.value !is Screen.Folder || vm.overlay.value != null) return@onPointerEvent
                when (ev.button) {
                    PointerButton.Back -> vm.goBack()
                    PointerButton.Forward -> vm.goForward()
                    else -> Unit
                }
            },
    ) {
        // The mini player sits over the root and folder screens, never over the slideshow.
        val nowPlaying by vm.bookPlayer.state.collectAsState()
        val showMini = nowPlaying != null && (screen == Screen.Root || screen is Screen.Folder)
        val playerCompact = vm.settings.collectAsState().value.playerCompact
        val playerHeight = if (playerCompact) MINI_PLAYER_HEIGHT else FULL_PLAYER_HEIGHT
        CompositionLocalProvider(LocalMiniPlayerHeight provides if (showMini) playerHeight else 0.dp) {
            WithHomePanel(vm, screen) {
                when (val s = screen) {
                    Screen.Loading, Screen.Permission -> Unit
                    Screen.Root -> RootScreen(vm)
                    is Screen.Folder -> listing?.let { l -> key(l) { FolderScreen(vm, l) } }
                    is Screen.Editor -> key(s.doc.path) { EditorScreen(vm, s) }
                    is Screen.Slideshow -> listing?.let { l -> key(s.folder, s.start) { SlideshowScreen(vm, l, s.start, s.resume) } }
                    is Screen.Pdf -> key(s.entry.path) { PdfScreen(vm, s) }
                }
            }
        }
        val np = nowPlaying
        if (showMini && np != null && overlay == null) {
            MiniPlayer(
                np, vm.bookPlayer, playerCompact,
                onCompact = { c -> vm.settingsStore.update { it.copy(playerCompact = c) } },
                onOpenPlayer = { vm.showOverlay(Overlay.PLAYER) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        when (overlay) {
            Overlay.ERROR_LOG -> ErrorLogScreen(vm)
            Overlay.SEARCH -> SearchScreen(vm)
            Overlay.PLAYER -> PlayerScreen(vm)
            // In the pane beside the side panel, or over the whole window: WithHomePanel.
            Overlay.SETTINGS, null -> Unit
        }
        // Connecting to a host, mounting a drive and other waits with a Stop (README §2.1); Esc stops them too.
        // Over the overlays as well, so Esc never stops an operation the user can't see. Above the mini player and
        // the folder's status line or the operations bar, which would cover it.
        val busyBottom = (if (showMini && overlay == null) playerHeight else 0.dp) + BOTTOM_BARS_HEIGHT
        BusyLine(busy, onStop = vm::stopBusy, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = busyBottom))
        vm.startOver.collectAsState().value?.let { so ->
            AlertDialog(
                onDismissRequest = { vm.answerStartOver(false) },
                modifier = Modifier.dialogKeys { vm.answerStartOver(false) },
                title = { Text("Start over?") },
                text = { Text("You heard ${File(so.folder).name} to the end.") },
                confirmButton = { TextButton(onClick = { vm.answerStartOver(true) }, modifier = Modifier.initialFocus()) { Text("Start over") } },
                dismissButton = { TextButton(onClick = { vm.answerStartOver(false) }) { Text("Cancel") } },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/** The last crash's report, before anything that could crash again is started; returns when the app should start. */
private fun crashWindow(report: String) = application(exitProcessOnExit = false) {
    Window(onCloseRequest = { DesktopCrash.quit() }, title = "Media Viewer stopped", state = rememberWindowState(width = 900.dp, height = 640.dp)) {
        MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
            Surface(Modifier.fillMaxSize()) {
                CrashScreen(
                    report,
                    CrashActions(
                        reset = DesktopCrash::resetSettings,
                        clearCache = DesktopCrash::clearCache,
                        restart = ::exitApplication,
                        copy = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(report), null) },
                        close = { DesktopCrash.quit() },
                    ),
                )
            }
        }
    }
}

/**
 * Unsaved editor text on quit, written before the process ends: the editor's own save on stop runs
 * on a background thread that quitting would cut short.
 */
private fun keepDraft(vm: AppViewModel) {
    val state = vm.editorState?.takeIf { it.dirty } ?: return
    try {
        vm.drafts.put(state.doc.path, state.value.text)
    } catch (e: IOException) {
        Log.w(TAG, "Draft not kept: ${state.doc.path}", e)
    }
}

/** How long a file given at start may take to show up in its folder's listing. */

private val appIcon: Painter? by lazy {
    AppWindow::class.java.getResourceAsStream("/media-viewer.png")?.use { BitmapPainter(Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap()) }
}

/** The tallest bar at the bottom of a screen: the operations bar (32 dp), taller than the folder's status line (24 dp). */
private val BOTTOM_BARS_HEIGHT = 32.dp
