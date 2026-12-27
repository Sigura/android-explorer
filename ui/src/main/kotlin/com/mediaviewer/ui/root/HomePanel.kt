package com.mediaviewer.ui.root

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.Screen

/** Windows at least this wide (Material's "expanded" width) keep the home view beside the folder. */
val HOME_PANEL_MIN_WIDTH = 840.dp
val HOME_PANEL_WIDTH = 320.dp

/**
 * The home view as a panel at the left of wide windows (spec §5.2): TVs, tablets, DeX, Chromebooks
 * and the Linux window alike. [content] shows [screen]; with the panel it is used only for a folder,
 * and the home screen itself leaves the right side empty. Other screens take the whole window.
 */
@Composable
fun WithHomePanel(vm: AppViewModel, screen: Screen, content: @Composable () -> Unit) {
    val shown by vm.settings.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val hidden = !shown.homePanel && screen is Screen.Folder
        if (maxWidth < HOME_PANEL_MIN_WIDTH || hidden || !(screen == Screen.Root || screen is Screen.Folder)) {
            content()
            return@BoxWithConstraints
        }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(HOME_PANEL_WIDTH).fillMaxHeight()) { RootScreen(vm) }
            VerticalDivider()
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (screen is Screen.Folder) {
                    content()
                } else {
                    Text("Choose a folder", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
