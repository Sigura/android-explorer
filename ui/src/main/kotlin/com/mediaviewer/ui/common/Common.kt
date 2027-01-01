package com.mediaviewer.ui.common

import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.platform.OtherApps
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.ui.Busy
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** True once [busy] has lasted ~300 ms, so quick operations show no indicator. */
@Composable
private fun rememberShownAfterDelay(busy: Busy?): Boolean {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(busy?.id) {
        visible = false
        if (busy == null) return@LaunchedEffect
        delay(300)
        visible = true
    }
    return visible
}

/**
 * Non-modal wait indicator (README §2.1): appears after ~300 ms, shows the elapsed time after 3 s,
 * and has a Stop button. Back / Esc also stop it (handled by the caller).
 */
/** [busy]'s label, with the elapsed time once it has lasted 3 s (README §2.1); counted only while [visible]. */
@Composable
private fun rememberBusyText(busy: Busy?, visible: Boolean): String {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(busy?.id, visible) {
        elapsed = 0L
        if (busy == null || !visible) return@LaunchedEffect
        while (true) {
            elapsed = com.mediaviewer.platform.SystemClock.uptimeMillis() - busy.startedAt
            delay(500)
        }
    }
    val label = busy?.label.orEmpty()
    return if (elapsed >= 3000) "$label  ${elapsed / 1000} s" else label
}

@Composable
fun WaitIndicator(busy: Busy?, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val visible = rememberShownAfterDelay(busy)
    val text = rememberBusyText(busy, visible)
    AnimatedVisibility(visible && busy != null, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 6.dp) {
                Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val p = busy?.progress
                    if (p != null) {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.width(80.dp))
                    } else {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    }
                    Text(
                        text,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 360.dp),
                    )
                    TextButton(onClick = onStop) { Text("Stop") }
                }
            }
        }
    }
}

/**
 * The desktop's wait indicator (owner, 2027-01-01): a thin line along the bottom of the window, as the slideshow's, with
 * the operation and Stop above its right end; after ~300 ms, like [WaitIndicator], so quick operations show nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BusyLine(busy: Busy?, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val visible = rememberShownAfterDelay(busy)
    val text = rememberBusyText(busy, visible)
    if (!visible || busy == null) return
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(shape = MaterialTheme.shapes.small, tonalElevation = 3.dp, modifier = Modifier.padding(8.dp)) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 360.dp),
                )
                // As TipIconButton: the tooltip after half a second of hover.
                val tip = rememberTooltipState()
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                LaunchedEffect(hovered) {
                    if (hovered) {
                        delay(500)
                        tip.show()
                    } else {
                        tip.dismiss()
                    }
                }
                TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text("Stop (Esc)") } }, state = tip) {
                    TextButton(onClick = onStop, interactionSource = interaction, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text("Stop") }
                }
            }
        }
        val p = busy.progress
        if (p != null) {
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(2.dp))
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        }
    }
}

/**
 * Top inset for screens with their own top bar: the status bar, or the title bar of a desktop
 * window (DeX, Chromebooks, desktop windowing), which is a caption bar, not a status bar (README §3.9).
 */
@Composable
fun topInset(): Dp = WindowInsets.statusBars.union(WindowInsets.captionBar).asPaddingValues().calculateTopPadding()

/** Icon button with a hand cursor and a tooltip on mouse hover or long press (README §3.9). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TipIconButton(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tip = rememberTooltipState()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(500)
            tip.show()
        } else {
            tip.dismiss()
        }
    }
    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = tip) {
        IconButton(onClick = onClick, enabled = enabled, interactionSource = interaction, modifier = modifier.pointerHoverIcon(PointerIcon.Hand)) { content() }
    }
}

/**
 * [TipIconButton] that also takes a long press (the folder ▶ button: long press opens the player
 * screen, todo §4.1). [longClickLabel] is read by TalkBack.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TipIconButton(
    label: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    longClickLabel: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val tip = rememberTooltipState()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(500)
            tip.show()
        } else {
            tip.dismiss()
        }
    }
    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = tip) {
        Box(
            modifier
                .minimumInteractiveComponentSize()
                .size(40.dp)
                .clip(CircleShape)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    role = Role.Button,
                    onClickLabel = label,
                    onLongClickLabel = longClickLabel,
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/**
 * A small slider over fixed [steps] with an [icon] in front: the thumbnail size in the folder
 * bar (README §4) and the text size in the editor (todo §6.6). [value] snaps to the nearest step.
 */
@Composable
fun StepSlider(steps: IntArray, value: Int, icon: ImageVector, label: String, width: Dp = 112.dp, onChange: (Int) -> Unit) {
    val idx = steps.indexOfFirst { it >= value }.let { if (it < 0) steps.lastIndex else it }
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(
        value = idx.toFloat(),
        onValueChange = { v ->
            val step = steps[v.roundToInt().coerceIn(0, steps.lastIndex)]
            if (step != value) onChange(step)
        },
        valueRange = 0f..steps.lastIndex.toFloat(),
        steps = steps.size - 2,
        modifier = Modifier.width(width).padding(horizontal = 6.dp).semantics { contentDescription = label },
    )
}

/** One step up ([dir] > 0) or down from [current] in [steps]. */
fun stepIn(steps: IntArray, current: Int, dir: Int): Int {
    val i = steps.indexOfFirst { it >= current }.let { if (it < 0) steps.size - 1 else it }
    return steps[(i + dir).coerceIn(0, steps.size - 1)]
}

/** Icon for a storage root; `null` is the file-system root. */
fun volumeIcon(v: Volume?): ImageVector = when {
    v == null -> Icons.Rounded.Storage
    v.device -> Icons.Rounded.PhotoCamera
    v.remoteHost -> Icons.Rounded.Dns
    // Linux: the home folder and the file system; other fixed disks.
    !v.removable && v.path == System.getProperty("user.home") -> Icons.Rounded.Home
    !v.removable && v.path == "/" -> Icons.Rounded.Computer
    !v.removable && v.blockDevice != null -> Icons.Rounded.Storage
    !v.removable -> Icons.Rounded.PhoneAndroid
    v.blockDevice != null && !v.label.contains("SD", ignoreCase = true) -> Icons.Rounded.Usb
    v.label.contains("USB", ignoreCase = true) -> Icons.Rounded.Usb
    else -> Icons.Rounded.SdCard
}

/** Middle ellipsis so the extension stays visible (README §3, "File names"). */
fun middleEllipsis(name: String, max: Int): String {
    if (name.length <= max || max < 8) return name
    val dot = name.lastIndexOf('.')
    val tail = if (dot > 0 && name.length - dot <= 8) name.length - dot + 4 else max / 3
    val head = max - tail - 1
    return name.take(head) + "…" + name.takeLast(tail)
}

/** Local PDFs, text and code, and still images (README §3.11). */
fun canPrint(e: FileEntry): Boolean = !MtpPaths.isMtp(e.path) && !e.isFolder && when (e.type) {
    MediaType.IMAGE, MediaType.ANIMATED -> true
    MediaType.OTHER -> e.other == OtherKind.PDF || e.other == OtherKind.TEXT || e.other == OtherKind.CODE
    else -> false
}

val LocalOtherApps = staticCompositionLocalOf<OtherApps> { error("no OtherApps") }

/**
 * The keys of every dialog: the arrows move the focus between its buttons, chips and rows, Esc closes it ([onDismiss]).
 * Bubbling, not preview: a text field keeps its arrows, and a button or chip presses itself on Enter.
 */
fun Modifier.dialogKeys(onDismiss: () -> Unit): Modifier = composed {
    val focus = LocalFocusManager.current
    onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
            Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            Key.Escape -> onDismiss().let { true }
            else -> false
        }
    }
}

/** Takes the focus when it first shows: the button Enter presses in a dialog without a text field. */
fun Modifier.initialFocus(): Modifier = composed {
    val r = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { r.requestFocus() } }
    focusRequester(r)
}

/** A yes/no dialog with the [dialogKeys]; [confirm] has the focus when it opens ([focusConfirm] false: Cancel has it). */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    focusConfirm: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dialogKeys(onDismiss),
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = if (focusConfirm) Modifier.initialFocus() else Modifier) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = if (focusConfirm) Modifier else Modifier.initialFocus()) { Text("Cancel") } },
    )
}
