package com.mediaviewer.desktop

import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.layout.ContentScale
import com.mediaviewer.domain.SmartCrop
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.ui.browser.LocalTileConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.input.key.KeyEvent
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.abandonable
import com.mediaviewer.data.tags.MediaTags
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.settings.MouseMode
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.platform.Log
import com.mediaviewer.platform.OtherApps
import com.mediaviewer.ui.DroppedFiles
import com.mediaviewer.ui.UiPlatform
import com.mediaviewer.ui.FileManagerChoice
import com.mediaviewer.data.pdf.PdfRendering
import com.mediaviewer.ui.pdf.PdfPlatform
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.image.BufferedImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Typeface
import java.awt.Cursor
import java.util.Date
import java.text.DateFormat
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.dnd.DnDConstants
import java.awt.dnd.DragGestureEvent
import java.awt.dnd.DragGestureRecognizer
import java.awt.dnd.DragSource
import java.awt.dnd.InvalidDnDOperationException
import java.awt.AWTEvent
import java.awt.dnd.DragSourceAdapter
import java.awt.dnd.DragSourceDropEvent
import java.awt.MouseInfo
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.io.IOException
import java.net.URI
import com.mediaviewer.ui.VideoControls
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull

/** The last left-button press and drag AWT delivered to any window of the app, for [DesktopUiPlatform.startFileDrag]. */
private object MouseTrail {
    @Volatile var press: MouseEvent? = null
    @Volatile var drag: MouseEvent? = null

    init {
        Toolkit.getDefaultToolkit().addAWTEventListener({ ev ->
            val m = ev as? MouseEvent ?: return@addAWTEventListener
            when {
                m.id == MouseEvent.MOUSE_PRESSED && m.button == MouseEvent.BUTTON1 -> {
                    press = m
                    drag = null
                }
                m.id == MouseEvent.MOUSE_DRAGGED && m.modifiersEx and InputEvent.BUTTON1_DOWN_MASK != 0 -> drag = m
            }
        }, AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK)
    }

    /** Starts listening; call once before the first press that may become a drag. */
    fun start() = Unit
}

/** [UiPlatform] of the Linux window: always mouse and keyboard, never a TV. */
class DesktopUiPlatform(private val thumbnails: ThumbnailSource<*, Typeface>, private val onNewWindow: (String) -> Unit) : UiPlatform {
    private class BackEntry(var enabled: Boolean, val onBack: () -> Unit)

    private val backStack = ArrayList<BackEntry>()

    init {
        MouseTrail.start()
    }

    override val isTelevision: Boolean = false

    @Composable
    override fun desktopClicks(mode: MouseMode): Boolean = mode != MouseMode.GALLERY

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        val current by rememberUpdatedState(onBack)
        val entry = remember { BackEntry(enabled) { current() } }
        entry.enabled = enabled
        DisposableEffect(entry) {
            backStack.add(entry)
            onDispose { backStack.remove(entry) }
        }
    }

    /** Back (Escape, Alt + ←): the newest enabled [BackHandler] takes it; false when none does. */
    fun back(): Boolean {
        val entry = backStack.lastOrNull { it.enabled } ?: return false
        entry.onBack()
        return true
    }

    @Composable
    override fun OnBackground(action: () -> Unit) {
        val current by rememberUpdatedState(action)
        val window = LocalWindowInfo.current
        LaunchedEffect(window) {
            snapshotFlow { window.isWindowFocused }.drop(1).collect { focused -> if (!focused) current() }
        }
    }

    override fun setThumbnailFont(bundled: Boolean) {
        // The bundled code font is an Android resource; the desktop uses the system's monospace either way.
        thumbnails.monoTypeface = MONO
    }

    override fun copyPath(path: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(path), null)
    }

    override val copiesFoldersAndArchived: Boolean get() = true

    override fun copyFiles(entries: List<FileEntry>) {
        archived(entries)?.let { return Toolkit.getDefaultToolkit().systemClipboard.setContents(it, null) }
        val files = entries.map { File(it.path) }.filter { it.exists() }
        if (files.isEmpty()) return
        Toolkit.getDefaultToolkit().systemClipboard.setContents(FileSelection(files), null)
    }

    override fun cutFiles(entries: List<FileEntry>, onLost: () -> Unit) {
        val files = entries.map { File(it.path) }.filter { it.exists() }
        if (files.isEmpty()) return
        Toolkit.getDefaultToolkit().systemClipboard.setContents(FileSelection(files, cut = true)) { _, _ -> onLost() }
    }

    /**
     * Compose has no drag source for other apps, and AWT starts drags only from its own gesture events: so a
     * recognizer that listens to nothing, and the press and drag AWT really delivered ([MouseTrail]) as its
     * gesture: drags started from made-up events on the window were refused by Dolphin and by the app's other
     * windows. Folders go too; entries in archives are unpacked where they're dropped ([ArchivedSelection]);
     * entries on devices and in recent folders' groups have no file here and are left out.
     */
    override fun startFileDrag(entries: List<FileEntry>) {
        val files = entries.map { File(it.path) }.filter { it.exists() }
        val selection: Transferable = archived(entries) ?: FileSelection(files).takeIf { files.isNotEmpty() } ?: return
        val press = MouseTrail.press ?: return
        val component = press.component
        val moved = MouseTrail.drag?.takeIf { it.component === component && it.`when` >= press.`when` } ?: run {
            val screen = MouseInfo.getPointerInfo()?.location ?: return
            val at = Point(screen).also { SwingUtilities.convertPointFromScreen(it, component) }
            MouseEvent(component, MouseEvent.MOUSE_DRAGGED, press.`when`, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y, 1, false, MouseEvent.BUTTON1)
        }
        val recognizer = object : DragGestureRecognizer(DragSource.getDefaultDragSource(), component, DnDConstants.ACTION_COPY_OR_MOVE) {
            // AWT takes the drag's trigger from the recognizer's own events, not from the DragGestureEvent's list:
            // without them startDrag throws "null trigger" and nothing is dragged.
            init {
                appendEvent(press)
                appendEvent(moved)
            }

            override fun registerListeners() = Unit
            override fun unregisterListeners() = Unit
        }
        val ended = object : DragSourceAdapter() {
            override fun dragDropEnd(e: DragSourceDropEvent) {
                Log.d(TAG, "Drag of ${entries.size} items ended:${if (e.dropSuccess) "dropped, action ${e.dropAction}" else "not dropped"}")
                // The drag took the button's release, so Compose still had the button down and waited for it before
                // any tile took a press again: drags and clicks stopped working until the next release.
                val at = (e.location ?: MouseInfo.getPointerInfo()?.location ?: Point()).let { Point(it) }
                    .also { SwingUtilities.convertPointFromScreen(it, component) }
                component.dispatchEvent(MouseEvent(component, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, at.x, at.y, 1, false, MouseEvent.BUTTON1))
            }
        }
        try {
            DragGestureEvent(recognizer, DnDConstants.ACTION_COPY, press.point, listOf(press, moved)).startDrag(null, selection, ended)
        } catch (e: InvalidDnDOperationException) {
            Log.w(TAG, "Can't drag ${entries.size} items out of the window", e)
        }
    }

    private fun archived(entries: List<FileEntry>): ArchivedSelection? =
        entries.takeIf { it.isNotEmpty() && it.all { e -> Archives.isInside(e.path) } }?.let { ArchivedSelection(it.map(FileEntry::path)) }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun fileDrop(onHover: (Boolean) -> Unit, onDrop: (files: DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit): DragAndDropTarget =
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) = onHover(true)

            override fun onExited(event: DragAndDropEvent) = onHover(false)

            override fun onEnded(event: DragAndDropEvent) = onHover(false)

            override fun onDrop(event: DragAndDropEvent): Boolean {
                onHover(false)
                // From this app's own archive: unpacked here with the copy's progress, not first into the cache.
                ArchivedSelection.pathsIn((event.nativeEvent as? DropTargetDropEvent)?.transferable)?.let {
                    onDrop(ArchivedFiles(it), false) {}
                    return true
                }
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty()
                    .mapNotNull(::pathOf)
                if (files.isEmpty()) return false
                // GNOME and KDE turn a Shift drag into a move.
                val move = (event.nativeEvent as? DropTargetDropEvent)?.dropAction == DnDConstants.ACTION_MOVE
                onDrop(LocalFiles(files), move) {}
                return true
            }
        }

    /** A `file:` URI's path; null for other schemes, which have no local file to copy. */
    private fun pathOf(uri: String): String? = try {
        File(URI(uri)).path
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Dropped item isn't a local file: $uri", e)
        null
    } catch (e: java.net.URISyntaxException) {
        Log.w(TAG, "Dropped item isn't a URI: $uri", e)
        null
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun acceptsDrop(event: DragAndDropEvent): Boolean = event.dragData() is DragData.FilesList

    // AWT reports no repeat count; a held Enter just repeats.
    override fun repeatCount(event: KeyEvent): Int = 0

    override fun isMenuKey(event: KeyEvent): Boolean =
        (event.nativeKeyEvent as? java.awt.event.KeyEvent)?.keyCode == java.awt.event.KeyEvent.VK_CONTEXT_MENU

    override val opensWindows: Boolean get() = true

    override fun newWindow(path: String): Boolean {
        onNewWindow(path)
        return true
    }

    override fun openTerminal(dir: String): Boolean = Terminals.open(dir)

    override fun announce(text: String) = Unit

    override val canBlur = true

    override val canShare = false

    override val canPickCodeFont = false

    override fun fileManager(): FileManagerChoice? = DesktopApps.fileManager()

    override fun setFileManager(on: Boolean): FileManagerChoice? = DesktopApps.setFileManager(on)

    /** Name, folder, size and date, the stream from GStreamer, then the file's tags ([MediaTags]). */
    override suspend fun fileInfo(path: String): List<Pair<String, String>> {
        val f = File(path)
        val out = mutableListOf("Name" to f.name, "Folder" to (f.parent ?: ""))
        abandonable(READ_MS) { if (f.exists()) f.length() to f.lastModified() else null }?.let { (size, time) ->
            out += "Size" to TextFormat.size(size)
            out += "Modified" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
        }
        abandonable(READ_MS) { GstAudio.streamInfo(f) }?.let { out += it }
        abandonable(READ_MS) { MediaTags.tags(f).fields }?.let { out += it }
        return out
    }

    override val resizeCursor = PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))
    override val resizeUpDownCursor = PointerIcon(Cursor(Cursor.S_RESIZE_CURSOR))

    override fun Modifier.noBackSwipe(): Modifier = this

    /**
     * A selected video tile plays inside the tile, muted and looped, as on Android: the first
     * [MAX_LIVE] tiles to ask play, the rest keep their strip until a slot frees up. Frames are
     * scaled by GStreamer to the size the tile shows. GIFs keep their strip.
     */
    @Composable
    override fun BoxScope.LivePreview(entry: FileEntry, srcW: Int, srcH: Int, controls: VideoControls?) {
        if (entry.type != MediaType.VIDEO || !GstRuntime.available) return
        DisposableEffect(entry.path) {
            liveSlots.add(entry.path)
            onDispose { liveSlots.remove(entry.path) }
        }
        if (liveSlots.indexOf(entry.path) !in 0 until MAX_LIVE) return
        val cfg = LocalTileConfig.current
        val tileW = cfg.sizePx.width
        val tileH = cfg.sizePx.height
        val crop = SmartCrop.shouldCrop(srcW, srcH, tileW.toFloat(), tileH.toFloat(), cfg.cropMode, cfg.cropThresholdPct)
        // Cropped tiles need frames that cover the tile; the long side may then exceed it.
        val (w, h) = if (crop && srcW > 0 && srcH > 0) {
            val s = maxOf(tileW.toFloat() / srcW, tileH.toFloat() / srcH)
            (srcW * s).roundToInt().coerceAtLeast(1) to (srcH * s).roundToInt().coerceAtLeast(1)
        } else tileW to tileH
        // Tiles decode no sound at all; the information panel's video can be unmuted.
        val player = remember(entry.path, w, h, controls != null) { GstVideo(w, h, audio = controls != null) }
        DisposableEffect(player) {
            val opened = scope.launch(Dispatchers.IO) {
                player.open(File(entry.path))
                // A new player for the same video (the panel was resized) carries on where the last one was.
                if (controls != null) {
                    player.volume = if (controls.muted) 0.0 else 1.0
                    if (controls.positionMs > 0) player.seekTo(controls.positionMs)
                }
                if (controls?.playing != false) player.play()
                player.ended.collect { if (it) { player.seekTo(0); player.play() } }
            }
            onDispose {
                // After the opening has stopped, so the two never run at once.
                scope.launch(Dispatchers.IO) {
                    opened.cancelAndJoin()
                    player.close()
                }
            }
        }
        if (controls != null) {
            LaunchedEffect(player) {
                while (true) {
                    val (pos, dur) = withContext(Dispatchers.IO) { player.positionMs() to player.durationMs() }
                    if (controls.seekTo == null) controls.positionMs = pos
                    controls.durationMs = dur
                    delay(250)
                }
            }
            // The first values were applied when the video opened.
            LaunchedEffect(player) {
                snapshotFlow { controls.playing }.drop(1).collect { play -> withContext(Dispatchers.IO) { if (play) player.play() else player.pause() } }
            }
            LaunchedEffect(player) {
                snapshotFlow { controls.muted }.drop(1).collect { m -> withContext(Dispatchers.IO) { player.volume = if (m) 0.0 else 1.0 } }
            }
            LaunchedEffect(player) {
                snapshotFlow { controls.seekTo }.filterNotNull().collect { ms ->
                    withContext(Dispatchers.IO) { player.seekTo(ms) }
                    controls.seekTo = null
                }
            }
        }
        val frame by player.frame.collectAsState()
        frame?.let { f ->
            Image(f, contentDescription = null, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
    }

    private val liveSlots = mutableStateListOf<String>()
    private val scope = CoroutineScope(SupervisorJob())

    companion object {
        /** As on Android (`TilePlayback`): decoders are the limit (docs/LINUX_DESKTOP_SPEC.md §4.2). */
        const val MAX_LIVE = 4
        private const val READ_MS = 8_000L

        val MONO: Typeface = FontMgr.default.matchFamilyStyle("monospace", FontStyle.NORMAL)
            ?: FontMgr.default.legacyMakeTypeface("", FontStyle.NORMAL)!!
    }
}

/** Shift + F4: the user's terminal in a folder. */
object Terminals {
    /** The first installed one wins; each gets its own way of being told the folder, and the folder is also its working directory. */
    private val known = listOf(
        "x-terminal-emulator" to emptyList(),
        "gnome-terminal" to listOf("--working-directory=%s"),
        "kgx" to listOf("--working-directory=%s"),
        "ptyxis" to listOf("--working-directory=%s"),
        "konsole" to listOf("--workdir", "%s"),
        "xfce4-terminal" to listOf("--working-directory=%s"),
        "mate-terminal" to listOf("--working-directory=%s"),
        "tilix" to listOf("--working-directory=%s"),
        "kitty" to listOf("--directory", "%s"),
        "alacritty" to listOf("--working-directory", "%s"),
        "wezterm" to listOf("start", "--cwd", "%s"),
        "foot" to listOf("--working-directory=%s"),
        "xterm" to emptyList(),
    )

    fun command(dir: String, installed: (String) -> Boolean): List<String>? {
        System.getenv("TERMINAL")?.takeIf { it.isNotBlank() && installed(it) }?.let { return listOf(it) }
        val (cmd, args) = known.firstOrNull { installed(it.first) } ?: return null
        return listOf(cmd) + args.map { it.replace("%s", dir) }
    }

    fun open(dir: String): Boolean {
        val path = System.getenv("PATH").orEmpty().split(':')
        val cmd = command(dir) { c -> path.any { File(it, c).canExecute() } } ?: return false
        return try {
            ProcessBuilder(cmd).directory(File(dir)).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            true
        } catch (e: IOException) {
            Log.w(TAG, "Can't start ${cmd[0]}", e)
            false
        }
    }
}

/**
 * Files on the clipboard as a file list and as `text/uri-list`, which file managers paste. A [cut] also carries
 * KDE's cut mark, so Dolphin moves them when it pastes.
 */
internal class FileSelection(val files: List<File>, val cut: Boolean = false) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> =
        if (cut) arrayOf(DataFlavor.javaFileListFlavor, URI_LIST, KDE_CUT) else arrayOf(DataFlavor.javaFileListFlavor, URI_LIST)

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in transferDataFlavors

    override fun getTransferData(flavor: DataFlavor): Any = when {
        flavor == DataFlavor.javaFileListFlavor -> files
        flavor == URI_LIST -> files.joinToString("\r\n") { it.toURI().toString() }
        flavor == KDE_CUT && cut -> java.io.ByteArrayInputStream("1".toByteArray())
        else -> throw UnsupportedFlavorException(flavor)
    }

    companion object {
        val URI_LIST = DataFlavor("text/uri-list;class=java.lang.String")
        val KDE_CUT = DataFlavor("application/x-kde-cutselection;class=java.io.InputStream").also {
            // AWT offers other apps, and reads from them, only the formats its flavour map names.
            (SystemFlavorMap.getDefaultFlavorMap() as? SystemFlavorMap)?.let { map ->
                map.addUnencodedNativeForFlavor(it, "application/x-kde-cutselection")
                map.addFlavorForUnencodedNative("application/x-kde-cutselection", it)
            }
        }

        /** Files Dolphin (or another KDE app) cut: it marks them with "1". */
        fun kdeCut(contents: Transferable?): Boolean =
            contents?.isDataFlavorSupported(KDE_CUT) == true &&
                (contents.getTransferData(KDE_CUT) as? java.io.InputStream)?.use { it.readBytes() }?.decodeToString()?.trim() == "1"
    }
}

/**
 * Entries of one archive on the clipboard or in a drag. This app's windows read their paths ([pathsIn]) and unpack
 * them where they're pasted or dropped; other apps ask for the files, which are unpacked into the cache then.
 */
internal class ArchivedSelection(private val paths: List<String>) : Transferable {
    private val files by lazy { unpack() }

    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(ARCHIVED, DataFlavor.javaFileListFlavor, FileSelection.URI_LIST)

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in transferDataFlavors

    override fun getTransferData(flavor: DataFlavor): Any = when (flavor) {
        ARCHIVED -> paths
        DataFlavor.javaFileListFlavor -> files
        FileSelection.URI_LIST -> files.joinToString("\r\n") { it.toURI().toString() }
        else -> throw UnsupportedFlavorException(flavor)
    }

    private fun unpack(): List<File> {
        val root = File(Archives.cacheDir ?: throw IOException("No cache folder"), "outgoing")
        // The copies handed to other apps earlier: one selection's files are kept at a time.
        root.listFiles()?.forEach { it.deleteRecursively() }
        val dir = File(root, System.nanoTime().toString()).apply { mkdirs() }
        val out = ArrayList<File>()
        val r = runBlocking { Archives.unpack(paths, dir, { _, _, _ -> }) { _, target -> out += target } }
        r.failed.forEach { (p, why) -> Log.w(TAG, "Can't unpack $p for another app: $why") }
        return out
    }

    companion object {
        private val ARCHIVED = DataFlavor("${DataFlavor.javaJVMLocalObjectMimeType};class=java.util.List")

        /** The archive paths [t] carries when it comes from this app, else null. */
        fun pathsIn(t: Transferable?): List<String>? {
            if (t == null || !t.isDataFlavorSupported(ARCHIVED)) return null
            return (t.getTransferData(ARCHIVED) as? List<*>)?.filterIsInstance<String>()?.takeIf { it.isNotEmpty() }
        }
    }
}

/** *Open with*: the apps offered for [entry]; [pick] gets the chosen one, or null when cancelled. */
/** *Open with* on screen: [what] is the file's name, or "3 files". */
class AppChoice(val what: String, val apps: DesktopApps.Offer, val pick: (DesktopApp?) -> Unit)

/** Other apps through `xdg-open` (the desktop's default app), the apps' own command lines (*Open with*), and `lp` (CUPS). */
class DesktopOtherApps(private val errors: ErrorReporter) : OtherApps {
    /** The *Open with* list on screen, shown by the window. */
    val choice = MutableStateFlow<AppChoice?>(null)

    override suspend fun open(e: FileEntry, chooser: Boolean, positionMs: Long): Boolean {
        if (!chooser) return run("xdg-open", e.path)
        return openWithChosen(listOf(e), e.name)
    }

    /** The chooser, then the picked app gets [entries] together. True also when the user closes the chooser. */
    private suspend fun openWithChosen(entries: List<FileEntry>, what: String): Boolean {
        val apps = withContext(Dispatchers.IO) { DesktopApps.forTypes(entries.map(::mimeOf)) }
        if (apps.matching.isEmpty() && apps.others.isEmpty()) return false
        val picked = CompletableDeferred<DesktopApp?>()
        choice.value = AppChoice(what, apps) { picked.complete(it) }
        val app = try {
            picked.await()
        } finally {
            choice.value = null
        }
        return app == null || DesktopApps.commands(app, entries.map { it.path }).all { launch(it) }
    }

    /** The app's own type, else the system's (`/etc/mime.types`, `~/.mime.types`). */
    private fun mimeOf(e: FileEntry): String {
        val m = FileTypes.mimeType(e.name, e.type)
        if (m != "*/*") return m
        return try {
            Files.probeContentType(Path.of(e.path))
        } catch (ex: IOException) {
            Log.w(TAG, "No type for ${e.path}", ex)
            null
        } ?: "application/octet-stream"
    }

    /** Started and left running: an app's lifetime isn't this call's. */
    private suspend fun launch(cmd: List<String>): Boolean = withContext(Dispatchers.IO) {
        try {
            ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            true
        } catch (ex: IOException) {
            Log.w(TAG, "Can't start ${cmd.firstOrNull()}", ex)
            false
        }
    }

    override suspend fun openAll(entries: List<FileEntry>): Boolean = openWithChosen(entries, "${entries.size} files")

    /** Not offered: [DesktopUiPlatform.canShare] hides Share. */
    override fun share(entries: List<FileEntry>) = Unit

    override fun print(e: FileEntry, text: () -> String?) {
        Thread {
            val file = text()?.let { t -> File.createTempFile("print", ".txt").apply { writeText(t); deleteOnExit() } } ?: File(e.path)
            try {
                val code = ProcessBuilder("lp", file.path).redirectErrorStream(true).start().waitFor()
                if (code != 0) errors.notify("Printing ${e.name} failed (lp exited with $code)", e.path)
            } catch (ex: IOException) {
                Log.w(TAG, "No lp", ex)
                errors.notify("Printing needs CUPS (the lp command)", log = false)
            }
        }.start()
    }

    /** Started detached: `xdg-open` returns once the app is launched. */
    private suspend fun run(vararg cmd: String): Boolean = withContext(Dispatchers.IO) {
        try {
            ProcessBuilder(*cmd).redirectErrorStream(true).start().waitFor() == 0
        } catch (e: IOException) {
            Log.w(TAG, "Can't run ${cmd[0]}", e)
            false
        }
    }
}

/** The PDF viewer on Linux: PDFBox into AWT images, the AWT clipboard, and `xdg-open` for links. */
object DesktopPdfPlatform : PdfPlatform<BufferedImage> {
    override val rendering: PdfRendering<BufferedImage> = PdfBoxFile

    override fun bitmap(width: Int, height: Int) = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)

    override fun image(b: BufferedImage): ImageBitmap = b.toComposeImageBitmap()

    override fun row(b: BufferedImage, y: Int, out: IntArray): Boolean {
        b.getRGB(0, y, b.width, 1, out, 0, b.width)
        return true
    }

    // The drawn copy is Skia's: the AWT image goes with the garbage collector.
    override fun free(b: BufferedImage) = Unit

    override fun copyText(label: String, text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    override val canShareText: Boolean get() = false

    override fun shareText(text: String): Boolean = false

    override fun openLink(uri: String) {
        try {
            ProcessBuilder("xdg-open", uri).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't open $uri", e)
        }
    }

    // *Open with* lists the PDF editors too.
    override val canEdit: Boolean get() = false

    override fun edit(path: String) = Unit

    // The window keeps the file open while minimised: nothing to give back.
    @Composable
    override fun OnStartStop(onChange: (Boolean) -> Unit) = Unit

    @Composable
    override fun isStarted(): Boolean = true

    @Composable
    override fun HideSystemBars(hidden: Boolean) = Unit

    @Composable
    override fun selectionHandles(): Pair<ImageBitmap, ImageBitmap>? = null
}
