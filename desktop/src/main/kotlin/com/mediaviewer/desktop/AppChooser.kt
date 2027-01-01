package com.mediaviewer.desktop

import com.mediaviewer.ui.common.dialogKeys
import com.mediaviewer.ui.common.initialFocus
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** *Open with* on Linux: the apps for the file's type, and the other installed apps on request. */
@Composable
fun AppChooser(choice: AppChoice) {
    var showAll by remember(choice) { mutableStateOf(choice.apps.matching.isEmpty()) }
    AlertDialog(
        onDismissRequest = { choice.pick(null) },
        modifier = Modifier.dialogKeys { choice.pick(null) },
        title = { Text("Open ${choice.what} with") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                // The first app has the focus, so Enter opens with it.
                itemsIndexed(choice.apps.matching, key = { _, a -> "m" + a.id }) { i, a -> AppRow(a, first = i == 0) { choice.pick(a) } }
                if (showAll) {
                    if (choice.apps.matching.isNotEmpty()) item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                    items(choice.apps.others, key = { "o" + it.id }) { AppRow(it) { choice.pick(it) } }
                }
            }
        },
        confirmButton = {
            if (!showAll && choice.apps.others.isNotEmpty()) TextButton(onClick = { showAll = true }) { Text("Other apps") }
        },
        dismissButton = { TextButton(onClick = { choice.pick(null) }, modifier = if (choice.apps.matching.isEmpty()) Modifier.initialFocus() else Modifier) { Text("Cancel") } },
    )
}

@Composable
private fun AppRow(app: DesktopApp, first: Boolean = false, onClick: () -> Unit) {
    Text(
        app.name,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().then(if (first) Modifier.initialFocus() else Modifier).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
    )
}
