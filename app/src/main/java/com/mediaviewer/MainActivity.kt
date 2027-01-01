package com.mediaviewer

import com.mediaviewer.ui.common.dialogKeys
import com.mediaviewer.ui.common.initialFocus
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.mediaviewer.data.fs.ViewIntents
import com.mediaviewer.platform.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mediaviewer.ui.SavedValues
import com.mediaviewer.ui.ShowMessages
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.mediaviewer.ui.AndroidUiPlatform
import com.mediaviewer.ui.LocalUiPlatform
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.mediaviewer.data.CrashHandler
import com.mediaviewer.data.UiMessage
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.CrashActivity
import com.mediaviewer.ui.LocalCodeFont
import com.mediaviewer.ui.MouseBack
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.PermissionScreen
import com.mediaviewer.ui.Screen
import com.mediaviewer.ui.browser.FileDrop
import com.mediaviewer.ui.browser.FolderScreen
import com.mediaviewer.ui.browser.LocalThumbnails
import com.mediaviewer.ui.browser.LocalWindowShown
import com.mediaviewer.domain.PlayerReturn
import com.mediaviewer.ui.common.AndroidOtherApps
import com.mediaviewer.ui.common.CodeFonts
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.ui.common.WaitIndicator
import com.mediaviewer.ui.search.SearchScreen
import com.mediaviewer.ui.pdf.AndroidPdfPlatform
import com.mediaviewer.ui.pdf.LocalPdfPlatform
import com.mediaviewer.ui.pdf.PdfScreen
import com.mediaviewer.ui.editor.EditorScreen
import com.mediaviewer.ui.playback.FULL_PLAYER_HEIGHT
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import com.mediaviewer.ui.playback.MINI_PLAYER_HEIGHT
import com.mediaviewer.ui.playback.MiniPlayer
import com.mediaviewer.ui.playback.PlayerScreen
import com.mediaviewer.ui.root.RootScreen
import com.mediaviewer.ui.root.WithHomePanel
import com.mediaviewer.ui.settings.ErrorLogScreen
import com.mediaviewer.ui.slideshow.AndroidSlideshowPlatform
import com.mediaviewer.ui.slideshow.LocalSlideshowPlatform
import com.mediaviewer.ui.slideshow.SlideshowScreen
import com.mediaviewer.ui.theme.MediaViewerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private val backGuardEnd = Handler(Looper.getMainLooper())
    private val dropBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = Unit
    }
    private val endBackGuard = Runnable { dropBack.remove() }
    private val vm: AppViewModel by viewModels {
        viewModelFactory { initializer { AppViewModel(application as MediaViewerApp, HandleValues(createSavedStateHandle())) } }
    }
    /** The video an external player is playing (todo §13.4); kept across a recreated activity. */
    private var watching: String? = null
    private val playerResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val path = watching ?: return@registerForActivityResult
        watching = null
        val data = r.data?.extras ?: return@registerForActivityResult
        vm.externalPlayerReturned(path, playerExtras(data))
    }
    private val otherApps = AndroidOtherApps(this) { intent, e ->
        playerResult.launch(intent)
        watching = e.path
    }

    /** The result extras [PlayerReturn] reads; players put milliseconds as `Int` or `Long`. */
    private fun playerExtras(b: Bundle): Map<String, Any?> = buildMap {
        for (k in PlayerReturn.NUMBER_KEYS) {
            if (!b.containsKey(k)) continue
            val l = b.getLong(k, Long.MIN_VALUE)
            put(k, if (l != Long.MIN_VALUE) l else b.getInt(k, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE })
        }
        for (k in PlayerReturn.TEXT_KEYS) b.getString(k)?.let { put(k, it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        watching?.let { outState.putString(WATCHING, it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        watching = savedInstanceState?.getString(WATCHING)
        // A crash whose screen couldn't open (the app was in the background): show it now.
        if (CrashHandler.hasPending(this)) {
            startActivity(Intent(this, CrashActivity::class.java))
            finish()
            return
        }
        // README §7.1: settings are read before the first frame, so defaults never flash.
        if (savedInstanceState == null) {
            deviceAttached(intent)
            viewIntent(intent)
        }
        splash.setKeepOnScreenCondition { !vm.ready.value }
        enableEdgeToEdge()
        setContent {
            val settings by vm.settings.collectAsState()
            val view = LocalView.current
            // Android 11's trash request (*Move to trash*): one question at a time.
            var systemAnswer by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
            val systemQuestion = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
                systemAnswer?.invoke(r.resultCode == RESULT_OK)
                systemAnswer = null
            }
            // Most config changes don't recreate the activity (manifest), but a locale change does: then
            // the answer goes to the new one, so the waiting coroutine is let go (the folder watcher sees the result).
            DisposableEffect(Unit) { onDispose { systemAnswer?.invoke(false) } }
            val platform = remember(view) {
                AndroidUiPlatform(this, view, vm.app.thumbnails) { sender, answer ->
                    systemAnswer?.invoke(false)
                    systemAnswer = answer
                    systemQuestion.launch(IntentSenderRequest.Builder(sender).build())
                }
            }
            val slideshow = remember { AndroidSlideshowPlatform(this, vm) }
            val pdf = remember { AndroidPdfPlatform(this) }
            MediaViewerTheme(settings.theme, system = { systemColours(it) }) {
                CompositionLocalProvider(
                    LocalThumbnails provides vm.thumbnails,
                    LocalOtherApps provides otherApps,
                    LocalCodeFont provides CodeFonts::family,
                    LocalUiPlatform provides platform,
                    LocalSlideshowPlatform provides slideshow,
                    LocalPdfPlatform provides pdf,
                    LocalWindowShown provides { started },
                ) {
                    AppRoot(vm, onExit = ::finish)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deviceAttached(intent)
        viewIntent(intent)
    }

    /** Another app opens a file or folder here: a picture or video plays, a PDF opens, audio plays. */
    private fun viewIntent(intent: Intent?) {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        vm.viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { ViewIntents.pathOf(this@MainActivity, uri) }
            if (path != null) vm.openGiven(path)
            else vm.errors.notify("Can't open ${uri.lastPathSegment ?: uri}: it isn't a file on this device's storage", uri.toString(), important = true)
        }
    }

    /** Opened by Android for a camera just plugged in (todo §9.8 item 6). */
    @Suppress("DEPRECATION")
    private fun deviceAttached(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val dev = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        dev?.let { vm.deviceAttached(it.deviceId) }
    }

    /** Between onStart and onStop: thumbnail work pauses while the app is in the background ([LocalWindowShown]). */
    private var started by mutableStateOf(false)

    override fun onStart() {
        super.onStart()
        started = true
        // A remembered camera or phone plugged in now asks for access by itself (todo §11.4).
        vm.mtp.foreground = true
    }

    override fun onStop() {
        super.onStop()
        started = false
        vm.mtp.foreground = false
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Keys now go to another window, which would see Shift released, not this one.
        if (!hasFocus) FileDrop.shiftHeld = false
    }

    override fun onResume() {
        super.onResume()
        vm.onPermissionMaybeChanged()
        vm.connectPlayerIfRunning()
    }

    private fun rightPressed() {
        MouseBack.lastSecondaryPress = SystemClock.uptimeMillis()
        // From Android 13 on a Back can come only through the dispatcher, with no key event: for
        // that short while a callback takes it. The dispatcher asks the last one added first.
        backGuardEnd.removeCallbacks(endBackGuard)
        dropBack.remove()
        onBackPressedDispatcher.addCallback(dropBack)
        backGuardEnd.postDelayed(endBackGuard, MouseBack.RIGHT_CLICK_BACK_MS)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        FileDrop.shiftHeld = ev.metaState and KeyEvent.META_SHIFT_ON != 0
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.isFromSource(InputDevice.SOURCE_MOUSE) &&
            ev.buttonState and MotionEvent.BUTTON_SECONDARY != 0
        ) {
            rightPressed()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        // Mouse hover and wheel carry the keyboard's modifiers too (todo §11.3).
        FileDrop.shiftHeld = ev.metaState and KeyEvent.META_SHIFT_ON != 0
        if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && ev.actionButton == MotionEvent.BUTTON_SECONDARY) {
            rightPressed()
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    /** The mouse back button is "previous item" in the slideshow (README §5.2). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Shift held at a drop moves our own tiles instead of copying them (todo §11.3).
        FileDrop.shiftHeld = when (event.keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> event.action == KeyEvent.ACTION_DOWN
            else -> event.isShiftPressed
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && !event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            // Compose spends an unhandled Back on moving the focus out to the enclosing focusable
            // (FocusDirection.Exit), so with a TV remote every Back took two presses. Screens take Back
            // through BackHandler only, so it goes there straight away.
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            // DeX: an unconsumed right-click arrives as Back (README §3.9).
            if (SystemClock.uptimeMillis() - MouseBack.lastSecondaryPress < MouseBack.RIGHT_CLICK_BACK_MS) return true
            val h = MouseBack.handler
            if (h != null) {
                if (event.action == KeyEvent.ACTION_UP) h()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun AppRoot(vm: AppViewModel, onExit: () -> Unit) {
    val screen by vm.screen.collectAsState()
    val overlay by vm.overlay.collectAsState()
    val listing by vm.listing.collectAsState()
    val busy by vm.busy.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lastBack = remember { longArrayOf(0L) }

    // README §4 "Root": Back at the root exits, with "press again to exit".
    BackHandler {
        if (!vm.back()) {
            val now = SystemClock.uptimeMillis()
            if (now - lastBack[0] < 2000) {
                onExit()
            } else {
                lastBack[0] = now
                Toast.makeText(ctx, "Press again to exit", Toast.LENGTH_SHORT).show()
            }
        }
    }

    ShowMessages(vm, snackbar)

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
            },
    ) {
        // The mini player (todo §4.3) sits over the root and folder screens, never over the slideshow.
        val nowPlaying by vm.bookPlayer.state.collectAsState()
        val showMini = nowPlaying != null && (screen == Screen.Root || screen is Screen.Folder)
        val playerCompact = vm.settings.collectAsState().value.playerCompact
        val playerHeight = if (playerCompact) MINI_PLAYER_HEIGHT else FULL_PLAYER_HEIGHT
        CompositionLocalProvider(LocalMiniPlayerHeight provides if (showMini) playerHeight else 0.dp) {
            WithHomePanel(vm, screen) {
                when (val s = screen) {
                    Screen.Loading -> Unit
                    Screen.Permission -> PermissionScreen(vm)
                    Screen.Root -> RootScreen(vm)
                    is Screen.Folder -> listing?.let { l -> key(l) { FolderScreen(vm, l) } }
                    is Screen.Slideshow -> listing?.let { l ->
                        key(s.folder, s.start) { SlideshowScreen(vm, l, s.start, s.resume) }
                    }
                    is Screen.Editor -> key(s.doc.path) { EditorScreen(vm, s) }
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
            Overlay.PLAYER -> PlayerScreen(vm)
            Overlay.SEARCH -> SearchScreen(vm)
            // Settings: in the pane beside the side panel, or over the whole window (WithHomePanel).
            Overlay.SETTINGS, null -> Unit
        }
        val startOver by vm.startOver.collectAsState()
        startOver?.let { so ->
            AlertDialog(
                onDismissRequest = { vm.answerStartOver(false) },
                modifier = Modifier.dialogKeys { vm.answerStartOver(false) },
                title = { Text("Start over?") },
                text = { Text("You heard ${java.io.File(so.folder).name} to the end.") },
                confirmButton = { TextButton(onClick = { vm.answerStartOver(true) }, modifier = Modifier.initialFocus()) { Text("Start over") } },
                dismissButton = { TextButton(onClick = { vm.answerStartOver(false) }) { Text("Cancel") } },
            )
        }
        WaitIndicator(busy, onStop = vm::stopBusy)
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars),
        )
    }
}

private class HandleValues(private val handle: SavedStateHandle) : SavedValues {
    override fun <T> get(key: String): T? = handle[key]
    override fun set(key: String, value: Any?) {
        handle[key] = value
    }
}

/** Material You colours from the wallpaper, Android 12 and later. */
@Composable
private fun systemColours(dark: Boolean): ColorScheme? {
    if (Build.VERSION.SDK_INT < 31) return null
    val ctx = LocalContext.current
    return if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
}

/** Instance state key: the video an external player is playing. */
private const val WATCHING = "watchingExternal"
