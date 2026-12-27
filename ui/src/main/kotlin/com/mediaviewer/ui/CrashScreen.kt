package com.mediaviewer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** What the crash screen's buttons do; [clearCache] and [reset] are followed by [restart]. */
class CrashActions(
    val reset: () -> Unit,
    val clearCache: () -> Unit,
    val restart: () -> Unit,
    val copy: () -> Unit,
    val close: () -> Unit,
)

/** Crash screen (README §3.5): the report, and a way out when the app keeps stopping. */
@Composable
fun CrashScreen(report: String, actions: CrashActions) {
    // The first line after the header block is the exception itself.
    val summary = report.substringAfter("\n\n", report).lineSequence().firstOrNull().orEmpty()
    Column(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Media Viewer stopped", style = MaterialTheme.typography.headlineSmall)
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Text(
            "If it keeps happening, reset the settings and clear the cache. Settings, favourites and " +
                "recent folders go back to defaults; your files are not touched.",
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                actions.reset()
                actions.clearCache()
                actions.restart()
            }) { Text("Reset settings and clear cache") }
            OutlinedButton(onClick = {
                actions.clearCache()
                actions.restart()
            }) { Text("Clear cache only") }
            OutlinedButton(onClick = actions.restart) { Text("Restart") }
            TextButton(onClick = actions.copy) { Text("Copy details") }
            TextButton(onClick = actions.close) { Text("Close") }
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            Text(
                report,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            )
        }
    }
}
