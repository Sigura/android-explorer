package com.mediaviewer.ui.root

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.TrashPlace
import com.mediaviewer.data.fs.TrashedFile
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.common.TipIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The system trash (Linux): what Files, Dolphin and this app deleted, to put back or delete for good. */
@Composable
fun TrashScreen(vm: AppViewModel) {
    val place = vm.services.trashPlace ?: return
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<TrashedFile>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<List<TrashedFile>?>(null) }
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val rootFocus = remember { FocusRequester() }

    fun reload() = scope.launch { items = withContext(Dispatchers.IO) { place.list() } }

    fun act(what: suspend TrashPlace.() -> String?) = scope.launch {
        status = withContext(Dispatchers.IO) { place.what() }
        reload()
    }

    LaunchedEffect(Unit) {
        runCatching { rootFocus.requestFocus() }
        reload()
    }
    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).focusRequester(rootFocus).focusable(),
        contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp),
    ) {
        item {
            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.showOverlay(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                Text("Trash", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(enabled = !items.isNullOrEmpty(), onClick = { confirm = items }) { Text("Empty trash") }
            }
        }
        status?.let { s -> item { Text(s, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) } }
        val list = items
        when {
            list == null -> item { Text("Reading the trash…", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            list.isEmpty() -> item { Text("The trash is empty", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(list.orEmpty(), key = { it.trashed }) { f ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (f.isDirectory) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null,
                    modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.secondary,
                )
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(f.original.substringBeforeLast('/'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val details = listOfNotNull(
                        f.deletedAt.takeIf { it > 0 }?.let { "Deleted " + fmt.format(Date(it)) },
                        if (f.isDirectory) "Folder" else TextFormat.size(f.size),
                    )
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TipIconButton("Put back in ${f.original.substringBeforeLast('/')}", onClick = { act { restore(f) } }) {
                    Icon(Icons.Rounded.RestoreFromTrash, contentDescription = null)
                }
                TipIconButton("Delete for good", onClick = { confirm = listOf(f) }) {
                    Icon(Icons.Rounded.DeleteForever, contentDescription = null)
                }
            }
        }
    }
    confirm?.let { doomed ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (doomed.size == 1) "Delete ${doomed[0].name} for good?" else "Delete all ${doomed.size} items for good?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    act {
                        val failed = doomed.count { !delete(it) }
                        if (failed > 0) "$failed of ${doomed.size} couldn't be deleted" else null
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}
