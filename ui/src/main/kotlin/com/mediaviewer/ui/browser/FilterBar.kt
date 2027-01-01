package com.mediaviewer.ui.browser

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.mediaviewer.ui.common.TipIconButton

/**
 * Dolphin's filter bar (`Ctrl` + I, or typing in the folder): keeps the names that contain the text,
 * or that a regular expression finds a match in when `.*` is on; case is ignored. [focusTick] changes
 * to take the focus (`Ctrl` + I, the filter button); negative, the bar leaves the focus where it is, as
 * for letters typed in the grid. Enter or ↓ go back to the grid and keep the filter; Esc or ✕ clear it.
 */
@Composable
fun FilterBar(
    text: String,
    regex: Boolean,
    error: String?,
    shown: Int,
    total: Int,
    focusTick: Int,
    onText: (String) -> Unit,
    onRegex: (Boolean) -> Unit,
    /** The filter is pinned in this folder; [onPin] pins or unpins it, null while there is nothing to pin. */
    pinned: Boolean,
    onPin: (() -> Unit)?,
    onToGrid: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // Text added from outside (a key typed in the grid): the caret goes to its end.
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    val focus = remember { FocusRequester() }
    LaunchedEffect(focusTick) {
        if (focusTick < 0) return@LaunchedEffect
        // A bar shown in this frame isn't attached yet: the request is tried again on the next frames.
        repeat(3) {
            try {
                focus.requestFocus()
                return@LaunchedEffect
            } catch (e: IllegalStateException) {
                withFrameNanos { }
            }
        }
    }
    // Keys the field leaves (Backspace or Delete in an empty field, F2) must not reach the folder's keys
    // and go up or delete the selection; Tab still moves the focus, and Ctrl keys still work.
    val keep = Modifier.onKeyEvent { ev -> !ev.isCtrlPressed && ev.key != Key.Tab }
    Surface(shape = RoundedCornerShape(28.dp), tonalElevation = 6.dp, shadowElevation = 2.dp, modifier = modifier.widthIn(max = 560.dp).then(keep)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = it
                    if (it.text != text) onText(it.text)
                },
                singleLine = true,
                isError = error != null,
                placeholder = { Text("Filter names") },
                leadingIcon = { Icon(Icons.Rounded.FilterList, contentDescription = null) },
                supportingText = { Text(error ?: "$shown of $total") },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onToGrid() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.Escape -> onClear().let { true }
                            Key.Enter, Key.NumPadEnter, Key.DirectionDown -> onToGrid().let { true }
                            else -> false
                        }
                    },
            )
            TipIconButton(if (regex) "Plain text" else "Regular expression", onClick = { onRegex(!regex) }) {
                Text(
                    ".*",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (regex) FontWeight.Bold else FontWeight.Normal,
                    color = if (regex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onPin != null) {
                TipIconButton(if (pinned) "Unpin the filter" else "Pin the filter here for a day", onClick = onPin) {
                    Icon(
                        if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                        contentDescription = if (pinned) "Unpin the filter" else "Pin the filter",
                        tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TipIconButton("Clear the filter (Esc)", onClick = onClear) { Icon(Icons.Rounded.Close, contentDescription = "Clear the filter") }
        }
    }
}
