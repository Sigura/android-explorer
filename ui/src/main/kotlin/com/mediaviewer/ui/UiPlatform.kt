package com.mediaviewer.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerIcon
import com.mediaviewer.data.settings.MouseMode
import com.mediaviewer.domain.model.FileEntry

/** What the shared screens need from the system they run on: Android, or the Linux desktop. */
interface UiPlatform {
    /** A TV: D-pad rules and the remote's long OK (README §3.8). */
    val isTelevision: Boolean

    /** Whether mouse clicks follow desktop rules (README §2, "Desktops"). */
    @Composable
    fun desktopClicks(mode: MouseMode): Boolean

    /** Back: the system's Back on Android; Escape or the mouse's back button on the desktop. */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)

    /** Calls [action] each time the app leaves the screen: Android's stop; the window losing focus on the desktop. */
    @Composable
    fun OnBackground(action: () -> Unit)

    /** The thumbnails' font for code previews: the bundled one, or the system's monospace. */
    fun setThumbnailFont(bundled: Boolean)

    /** *Copy path*: the full path as text. */
    fun copyPath(path: String)

    /** `Ctrl` + C: the files to the clipboard, for pasting into another app. */
    fun copyFiles(entries: List<FileEntry>)

    /**
     * Whether [copyFiles] and [startFileDrag] take entries inside an archive, folders too, as they are: they are
     * unpacked where they're pasted or dropped. Otherwise an archive's files are unpacked before the copy.
     */
    val copiesFoldersAndArchived: Boolean get() = false

    /** `Ctrl` + X: [entries] on the system clipboard as a cut; [onLost] runs once something else replaces them there. */
    fun cutFiles(entries: List<FileEntry>, onLost: () -> Unit) {}

    /** A drag of [entries] that other apps can accept; called while the mouse button is still down. */
    fun startFileDrag(entries: List<FileEntry>)

    /**
     * A drop target for files dragged in from other apps; [onDrop] gets whether `Shift` was held,
     * and `release` to call once the copy is over.
     */
    fun fileDrop(onHover: (Boolean) -> Unit, onDrop: (files: DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit): DragAndDropTarget

    /** Whether a drag may carry files (not only text). */
    fun acceptsDrop(event: DragAndDropEvent): Boolean

    /** How many times a held key has repeated (0 = the first press). */
    fun repeatCount(event: KeyEvent): Int

    /** The keyboard's context-menu key (≣), which Compose's `Key.Menu` doesn't match on the desktop. */
    fun isMenuKey(event: KeyEvent): Boolean

    /** `Ctrl` + N: a second window at [path]; false where there are no app windows (on Android it then makes a new file). */
    fun newWindow(path: String): Boolean

    /** Whether [newWindow] opens one: the folder menu's *Open in new window* and a middle click need it. */
    val opensWindows: Boolean get() = false

    /** `Shift` + F4: a terminal in [dir]; false when none could be started. */
    fun openTerminal(dir: String): Boolean

    /** Read out by the screen reader. */
    fun announce(text: String)

    /** Blur is drawn (Android 12 and later, the desktop); elsewhere a dim copy stands in. */
    val canBlur: Boolean

    /** Files can be shared with other apps (Android's share sheet); the desktop has no such thing. */
    val canShare: Boolean

    /** The bundled code font can be turned off for the system monospace (Android); the desktop has only the system's. */
    val canPickCodeFont: Boolean

    /** *Move to trash* where the screen does it ([AppServices.systemTrash] is null): whether [entries] can go. */
    fun canTrash(entries: List<FileEntry>): Boolean = false

    /** Moves [entries] to the system trash, asking first if the system wants to: the ones moved, and how many couldn't go. */
    suspend fun moveToTrash(entries: List<FileEntry>): Pair<List<FileEntry>, Int> = emptyList<FileEntry>() to entries.size

    /** Whether this app opens folders for other apps (Linux), and which app does otherwise; null where it can't be chosen. Blocking. */
    fun fileManager(): FileManagerChoice? = null

    /** Makes this app the one that opens folders ([on]), or gives them back to the one before; the choice afterwards. Blocking. */
    fun setFileManager(on: Boolean): FileManagerChoice? = null

    /** The player screen's *File info*: label and value pairs (name, size, duration, tags). */
    suspend fun fileInfo(path: String): List<Pair<String, String>>

    /** The mouse pointer over an edge that drags sideways (the home panel's). */
    val resizeCursor: PointerIcon

    /** The mouse pointer over an edge that drags up and down (the information panel's preview). */
    val resizeUpDownCursor: PointerIcon

    /** Keeps an area out of the system's Back swipe from the screen edge. */
    fun Modifier.noBackSwipe(): Modifier

    /**
     * A selected video or GIF playing inside its tile; nothing where there is no player. With [controls]
     * (the information panel's video, todo §14.7) the sound can be turned on, and the player follows
     * and reports [VideoControls].
     */
    @Composable
    fun BoxScope.LivePreview(entry: FileEntry, srcW: Int, srcH: Int, controls: VideoControls? = null)
}

/** *Default file manager*: whether this app is it, and the name of the app that opens folders when it isn't (Dolphin). */
data class FileManagerChoice(val isThis: Boolean, val other: String?)

/** What a live preview's controls ask for and what its player reports (todo §14.7). Starts playing, muted. */
@Stable
class VideoControls {
    var playing by mutableStateOf(true)
    var muted by mutableStateOf(true)
    /** Reported by the player, a few times a second. */
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    /** A seek the player hasn't made yet; it clears this once it has. */
    var seekTo by mutableStateOf<Long?>(null)

    fun skip(deltaMs: Long) = seek(positionMs + deltaMs)

    fun seek(ms: Long) {
        val to = ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
        seekTo = to
        positionMs = to
    }
}

val LocalUiPlatform = staticCompositionLocalOf<UiPlatform> { error("no UiPlatform") }
