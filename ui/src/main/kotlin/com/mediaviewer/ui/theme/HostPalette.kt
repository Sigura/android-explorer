package com.mediaviewer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.mediaviewer.data.ssh.HostColors

/**
 * The colours of SSH hosts (spec §5.2 item 8): [HostColors.HUES] hues evenly round the wheel, all with one
 * saturation and lightness, a darker variant on light themes and a lighter one on dark and AMOLED themes.
 * Null is neutral grey: a host whose key isn't accepted yet.
 */
object HostPalette {
    private const val SATURATION = 0.55f

    fun color(hue: Int?, dark: Boolean): Color =
        if (hue == null) (if (dark) Color(0xFF9E9E9E) else Color(0xFF757575))
        else Color.hsl(360f * hue / HostColors.HUES, SATURATION, if (dark) 0.68f else 0.42f)
}

/** [HostPalette.color] for the current theme. */
@Composable
fun hostColor(hue: Int?): Color = HostPalette.color(hue, MaterialTheme.colorScheme.background.luminance() < 0.5f)

/**
 * The screen's backgrounds and surfaces tinted with a host's colour (the folder view's top bar and background,
 * the information panel), while a folder of that host is open. [tinted] false leaves the theme as it is.
 */
@Composable
fun HostTint(tinted: Boolean, hue: Int?, content: @Composable () -> Unit) {
    if (!tinted) return content()
    val c = hostColor(hue)
    val s = MaterialTheme.colorScheme
    // Enough to tell hosts apart at a glance; text keeps its contrast. On AMOLED black it stays dark.
    fun tint(base: Color, amount: Float) = lerp(base, c, amount)
    val scheme = s.copy(
        background = tint(s.background, 0.08f),
        surface = tint(s.surface, 0.14f),
        surfaceContainerLowest = tint(s.surfaceContainerLowest, 0.08f),
        surfaceContainerLow = tint(s.surfaceContainerLow, 0.12f),
        surfaceContainer = tint(s.surfaceContainer, 0.12f),
        surfaceContainerHigh = tint(s.surfaceContainerHigh, 0.14f),
    )
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes, content = content)
}
