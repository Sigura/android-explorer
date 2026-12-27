package com.mediaviewer.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.mediaviewer.platform.Log
import com.mediaviewer.platform.LogSink
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalCodeFont
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.SavedValues
import com.mediaviewer.ui.Screen
import com.mediaviewer.ui.ShowMessages
import com.mediaviewer.ui.browser.FolderScreen
import com.mediaviewer.ui.browser.LocalThumbnails
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.ui.common.formatSize
import com.mediaviewer.ui.settings.ErrorLogScreen
import com.mediaviewer.ui.settings.SettingsScreen
import com.mediaviewer.ui.theme.MediaViewerTheme
import kotlinx.coroutines.flow.first
import java.io.File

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

fun main(args: Array<String>) {
    Log.sink = StderrLog
    val services = DesktopServices()
    val vm = AppViewModel(services, MemoryValues())
    val start = args.firstOrNull()?.let { File(it).absoluteFile }
    val platform = DesktopUiPlatform(services.thumbnails)
    val apps = DesktopOtherApps(services.errors)
    application {
        // `media-viewer PATH` (spec §5.1): a folder, or a file's folder with the file selected, once the start screen is chosen.
        LaunchedEffect(Unit) {
            val f = start ?: return@LaunchedEffect
            vm.ready.first { it }
            vm.openFolder(if (f.isDirectory) f.path else f.parent, focus = f.path.takeIf { f.isFile })
        }
        val listing by vm.listing.collectAsState()
        val title = listing?.path?.let { File(it).name.ifEmpty { it } }
        Window(
            onCloseRequest = ::exitApplication,
            title = if (title != null) "$title — Media Viewer" else "Media Viewer",
            state = rememberWindowState(width = 1200.dp, height = 800.dp),
        ) {
            val settings by vm.settings.collectAsState()
            MediaViewerTheme(settings.theme) {
                CompositionLocalProvider(
                    LocalThumbnails provides vm.thumbnails,
                    LocalOtherApps provides apps,
                    LocalCodeFont provides { _: Boolean -> FontFamily.Monospace },
                    LocalUiPlatform provides platform,
                ) {
                    DesktopRoot(vm, platform)
                }
            }
        }
    }
}

@Composable
private fun DesktopRoot(vm: AppViewModel, platform: DesktopUiPlatform) {
    val screen by vm.screen.collectAsState()
    val overlay by vm.overlay.collectAsState()
    val listing by vm.listing.collectAsState()
    val busy by vm.busy.collectAsState()
    val snackbar = remember { SnackbarHostState() }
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
            }
            // Keys the screens left alone: Escape and Alt + ← go back, as the Back button does on Android.
            .onKeyEvent { ev ->
                val back = ev.type == KeyEventType.KeyDown && (ev.key == Key.Escape || ev.key == Key.DirectionLeft && ev.isAltPressed)
                if (back && !platform.back()) vm.back()
                back
            },
    ) {
        when (val s = screen) {
            Screen.Loading, Screen.Permission -> Unit
            Screen.Root -> Home(vm)
            is Screen.Folder -> listing?.let { l -> key(l) { FolderScreen(vm, l) } }
            else -> NotYet(s, vm)
        }
        when (overlay) {
            Overlay.SETTINGS -> SettingsScreen(vm)
            Overlay.ERROR_LOG -> ErrorLogScreen(vm)
            Overlay.PLAYER, Overlay.SEARCH -> NotYet(null, vm)
            null -> Unit
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/** The home screen until the shared side panel (spec §5.2): drives, and Settings. */
@Composable
private fun Home(vm: AppViewModel) {
    val volumes by vm.volumes.collectAsState()
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        IconButton(onClick = { vm.showOverlay(Overlay.SETTINGS) }, modifier = Modifier.align(Alignment.End)) {
            Icon(Icons.Rounded.Settings, contentDescription = "Settings")
        }
        Text("Storage", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn {
            items(volumes, key = { it.path }) { v ->
                Column(Modifier.fillMaxWidth().clickable { vm.openFolder(v.path) }.padding(vertical = 10.dp)) {
                    Text(v.label, style = MaterialTheme.typography.bodyLarge)
                    Text("${v.path} · ${formatSize(v.freeBytes)} free of ${formatSize(v.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** The slideshow, editor, PDF viewer, player and search come to Linux in milestones 3 to 5. */
@Composable
private fun NotYet(screen: Screen?, vm: AppViewModel) {
    val what = when (screen) {
        is Screen.Slideshow -> "The slideshow"
        is Screen.Editor -> "The text editor"
        is Screen.Pdf -> "The PDF viewer"
        else -> "This screen"
    }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$what isn't on Linux yet.")
            TextButton(onClick = { vm.back() }) { Text("Back") }
        }
    }
}
