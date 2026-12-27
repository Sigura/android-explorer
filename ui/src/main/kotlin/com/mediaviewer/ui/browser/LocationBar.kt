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
 */
@OptIn(FlowPreview::class)
@Composable
fun LocationBar(current: String, onOpen: (path: String, focus: String?) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val home = remember { System.getProperty("user.home").orEmpty().ifEmpty { "/" } }
    var field by remember { mutableStateOf(TextFieldValue("$current/".replace("//", "/"), TextRange(0, current.length + 1))) }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    var pick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { field.text }.debounce(120).collect { text ->
            val (dir, prefix) = PathEntry.split(PathEntry.resolve(text, current, home))
            val names = withContext(Dispatchers.IO) { File(dir).listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty() }
            suggestions = PathEntry.suggestions(dir, prefix, names)
            pick = 0
        }
    }

    fun complete(path: String) {
        val t = "$path/"
        field = TextFieldValue(t, TextRange(t.length))
        error = null
    }

    fun submit() {
        val path = PathEntry.resolve(field.text, current, home).trimEnd('/').ifEmpty { "/" }
        val f = File(path)
        when {
            f.isDirectory -> onOpen(path, null)
            f.isFile -> onOpen(f.parent ?: "/", path)
            else -> error = "No such folder: $path"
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
                supportingText = error?.let { { Text(it) } },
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
                    Text(s, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}
