package com.mediaviewer.ui.playback

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/** Space the player takes at the bottom: grids and lists pad by it, so their last row stays visible. */
val LocalMiniPlayerHeight = staticCompositionLocalOf { 0.dp }
