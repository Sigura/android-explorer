package com.mediaviewer.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.domain.SortBy
import com.mediaviewer.domain.SortSpec
import com.mediaviewer.domain.Sorting
import com.mediaviewer.platform.Log
import com.mediaviewer.platform.LogSink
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

fun main() {
    Log.sink = StderrLog
    desktopApp()
}

private fun desktopApp() = application {
    Window(onCloseRequest = ::exitApplication, title = "Media Viewer") {
        MaterialTheme {
            Surface(Modifier.fillMaxSize()) {
                Browser(System.getProperty("user.home"))
            }
        }
    }
}

@Composable
private fun Browser(home: String) {
    var path by remember { mutableStateOf(home) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listing = remember(path) {
        FolderListing(
            path,
            scope,
            Sorting.comparator(SortSpec(by = SortBy.NAME, descending = false)),
            showHidden = false,
            onFailed = { _, reason -> failure = reason },
        )
    }
    DisposableEffect(listing) {
        failure = null
        listing.start()
        onDispose { listing.close() }
    }
    val entries by listing.entries.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val parent = File(path).parent
            TextButton(onClick = { parent?.let { path = it } }, enabled = parent != null) { Text("Up") }
            Text(path, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider()
        failure?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.path }) { e ->
                Text(
                    if (e.isFolder) "${e.name}/" else e.name,
                    Modifier.fillMaxWidth()
                        .clickable(enabled = e.isFolder) { path = e.path }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    fontWeight = if (e.isFolder) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
