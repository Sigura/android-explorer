package com.mediaviewer.ui

import androidx.compose.ui.input.pointer.PointerIcon
import android.app.Activity
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.BoxScope
import com.mediaviewer.data.tags.FileInfo
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.input.key.KeyEvent
import com.mediaviewer.data.settings.MouseMode
import android.graphics.Typeface
import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.ui.browser.FileDrop
import com.mediaviewer.ui.browser.LivePreview as TileLivePreview
import com.mediaviewer.ui.common.CodeFonts
import com.mediaviewer.ui.common.copyFiles
import com.mediaviewer.ui.common.copyPath
import com.mediaviewer.ui.common.startFileDrag

/** [UiPlatform] of [activity], whose content is [view]. */
class AndroidUiPlatform(private val activity: Activity, private val view: View, private val thumbnails: ThumbnailSource<ImageBitmap, Typeface>) : UiPlatform {
    override val isTelevision: Boolean =
        activity.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

    @Composable
    override fun desktopClicks(mode: MouseMode): Boolean = com.mediaviewer.ui.desktopClicks(mode)

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

    @Composable
    override fun OnBackground(action: () -> Unit) {
        val current by rememberUpdatedState(action)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle) {
            val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) current() }
            lifecycle.addObserver(obs)
            onDispose { lifecycle.removeObserver(obs) }
        }
    }

    override fun setThumbnailFont(bundled: Boolean) {
        thumbnails.monoTypeface = CodeFonts.typeface(activity, bundled)
    }

    override fun copyPath(path: String) = copyPath(activity, path)

    override fun copyFiles(entries: List<FileEntry>) = copyFiles(activity, entries)

    override fun startFileDrag(entries: List<FileEntry>) = startFileDrag(view, entries)

    override fun fileDrop(onHover: (Boolean) -> Unit, onDrop: (files: DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit): DragAndDropTarget =
        FileDrop(activity, onHover, onDrop)

    override fun acceptsDrop(event: DragAndDropEvent): Boolean = FileDrop.accepts(event)

    override fun repeatCount(event: KeyEvent): Int = event.nativeKeyEvent.repeatCount

    override fun newWindow(path: String): Boolean = false

    override fun openTerminal(dir: String): Boolean = false

    override fun announce(text: String) = view.announceForAccessibility(text)

    override val canBlur = Build.VERSION.SDK_INT >= 31

    override val canShare = true

    override val canPickCodeFont = true

    override suspend fun fileInfo(path: String) = FileInfo.read(path)

    override val resizeCursor = PointerIcon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW)

    override fun Modifier.noBackSwipe(): Modifier = systemGestureExclusion()

    @Composable
    override fun BoxScope.LivePreview(entry: FileEntry, srcW: Int, srcH: Int) = TileLivePreview(entry, srcW, srcH)
}
