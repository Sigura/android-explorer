package com.mediaviewer.ui.pdf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.pdf.PdfRendering

/**
 * What the PDF viewer needs from the system it runs on (README §3.11): `PdfRenderer` and Android
 * bitmaps on Android, PDFBox and AWT images on Linux. [B] is the bitmap pages render into.
 */
interface PdfPlatform<B> {
    val rendering: PdfRendering<B>

    /** A blank bitmap of [width] × [height] px to render into. */
    fun bitmap(width: Int, height: Int): B

    /** [b] for drawing; called once per bitmap, after rendering, on the renderer's thread. */
    fun image(b: B): ImageBitmap

    /** Row [y] of [b] as `0xAARRGGBB` into [out]; false once [b] is freed. Main thread. */
    fun row(b: B, y: Int, out: IntArray): Boolean

    /** [b] is off the screen: freed once the frame drawn without it is out. Main thread. */
    fun free(b: B)

    fun copyText(label: String, text: String)

    /** Whether [shareText] can do anything here. */
    val canShareText: Boolean

    /** The system's share sheet for [text]; false when no app takes it. */
    fun shareText(text: String): Boolean

    /** A web or mail address from a link on a page. */
    fun openLink(uri: String)

    /** Whether [edit] can do anything here. */
    val canEdit: Boolean

    /** Another app to edit the PDF at [path] (README §3.11). */
    fun edit(path: String)

    /** Calls [onChange] with true when the app comes on screen and false when it leaves (Android's start and stop). */
    @Composable
    fun OnStartStop(onChange: (Boolean) -> Unit)

    /** Whether the app is on screen now. */
    @Composable
    fun isStarted(): Boolean

    /** While [hidden]: the system bars are hidden too, for reading. */
    @Composable
    fun HideSystemBars(hidden: Boolean)

    /** The system's text selection handles (start, end), or null where selection has none. */
    @Composable
    fun selectionHandles(): Pair<ImageBitmap, ImageBitmap>?
}

val LocalPdfPlatform = staticCompositionLocalOf<PdfPlatform<*>> { error("no PdfPlatform") }
