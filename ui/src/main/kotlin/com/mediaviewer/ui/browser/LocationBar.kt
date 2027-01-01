package com.mediaviewer.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.mediaviewer.domain.PathEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The editable location (`Ctrl` + L, F6, `Alt` + D, as in Dolphin): the folder's path, all selected,
 * with folders completing the typed name below. Enter opens the folder (a file opens its folder with
 * it focused), Tab or → at the end takes the highlighted completion, ↑ / ↓ move through them, Esc closes.
 * On an SSH host or in a container, paths read and are typed as there ([toDisplay], [toLocal]: `HostPaths`), not as
 * their mount folder; [toLocal] is null for a host path that would climb out of its mount.
 */
@OptIn(FlowPreview::class)
@Composable
fun LocationBar(
    current: String,
    onOpen: (path: String, focus: String?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    toDisplay: (String) -> String = { it },
    toLocal: (String) -> String? = { it },
    /** The host a path is on when that host isn't connected: Enter connects it, and the path may well be there. */
    notConnected: (String) -> String? = { null },
) {
    val home = remember { System.getProperty("user.home").orEmpty().ifEmpty { "/" } }
    fun shownFolder(path: String) = toDisplay(path).let { if (it.endsWith("/")) it else "$it/" }
    var field by remember {
        val shown = shownFolder(current)
        mutableStateOf(TextFieldValue(shown, TextRange(0, shown.length)))
    }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    var pick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    // The host the typed folder is on when it isn't connected: nothing to complete there until Enter connects it.
    var offline by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
    LaunchedEffect(Unit) {
        // The last folder listed: typing a name inside it filters that listing, so a folder on sshfs is listed once.
        var listed: Pair<String, List<String>>? = null
        snapshotFlow { field.text }.debounce(120).collect { text ->
            val local = toLocal(text)
            if (local == null) {
                suggestions = emptyList()
                offline = null
                return@collect
            }
            val (dir, prefix) = PathEntry.split(PathEntry.resolve(local, current, home))
            offline = notConnected(dir)
            // A listing that failed (a host not answering) isn't kept: the next pause tries again.
            val names = listed?.takeIf { it.first == dir }?.second
                ?: withContext(Dispatchers.IO) { File(dir).listFiles()?.filter { it.isDirectory }?.map { it.name } }?.also { listed = dir to it }
                ?: emptyList()
            suggestions = PathEntry.suggestions(dir, prefix, names)
            pick = 0
        }
    }

    fun complete(path: String) {
        val t = shownFolder(path)
        field = TextFieldValue(t, TextRange(t.length))
        error = null
    }

    fun submit() {
        val local = toLocal(field.text) ?: run {
            error = "Outside the host or container: ${field.text}"
            return
        }
        val path = PathEntry.resolve(local, current, home).trimEnd('/').ifEmpty { "/" }
        val f = File(path)
        when {
            f.isDirectory -> onOpen(path, null)
            f.isFile -> onOpen(f.parent ?: "/", path)
            // Opening a folder on a host that isn't connected connects it first (AppViewModel.openFolder).
            notConnected(path) != null -> onOpen(path, null)
            else -> error = "No such folder: ${toDisplay(path)}"
        }
    }

    Surface(tonalElevation = 6.dp, shadowElevation = 4.dp, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = it
                    error = null
                },
                singleLine = true,
                isError = error != null,
                supportingText = (error ?: offline?.let { "$it is not connected: Enter connects it" })?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val atEnd = field.selection.collapsed && field.selection.start == field.text.length
                        when {
                            ev.key == Key.Escape -> onClose().let { true }
                            ev.key == Key.Enter || ev.key == Key.NumPadEnter -> submit().let { true }
                            ev.key == Key.DirectionDown && suggestions.isNotEmpty() -> { pick = (pick + 1) % suggestions.size; true }
                            ev.key == Key.DirectionUp && suggestions.isNotEmpty() -> { pick = (pick - 1 + suggestions.size) % suggestions.size; true }
                            (ev.key == Key.Tab || ev.key == Key.DirectionRight && atEnd) && suggestions.isNotEmpty() -> complete(suggestions[pick]).let { true }
                            else -> false
                        }
                    },
            )
            suggestions.forEachIndexed { i, s ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (i == pick) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                        .clickable { onOpen(s, null) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Text(toDisplay(s), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}
