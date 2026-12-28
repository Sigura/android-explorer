package com.mediaviewer.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import com.mediaviewer.ui.browser.TileInput
import com.mediaviewer.ui.browser.tileGestures
import com.mediaviewer.ui.browser.typedChar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mouse clicks on a tile with desktop clicks on (README §2, "Desktops"), in an offscreen Compose scene. */
@OptIn(ExperimentalComposeUiApi::class)
class TileGesturesTest {
    private val calls = mutableListOf<String>()
    private var selecting = false
    /** The tile is a folder: `BrowserState.desktopClick` opens it at once. */
    private var folder = false
    private val at = Offset(50f, 50f)

    private val scene = ImageComposeScene(400, 400) {
        Box(
            Modifier.size(200.dp).tileGestures(
                scrubbable = false,
                input = TileInput(),
                coords = { null },
                isSelectionMode = { selecting },
                onTap = { calls += "open" },
                onSelect = { calls += "select" },
                onDragSelect = {},
                onDragSelectEnd = {},
                desktop = { true },
                onDesktopClick = { ctrl, shift ->
                    calls += "click ctrl=$ctrl shift=$shift"
                    ctrl || shift || folder || selecting
                },
                onContextMenu = { calls += "menu" },
                onDragOut = { calls += "drag out" },
            ),
        )
    }

    private fun click(button: PointerButton = PointerButton.Primary, mods: PointerKeyboardModifiers = PointerKeyboardModifiers()) {
        val pressed = PointerButtons(isPrimaryPressed = button == PointerButton.Primary, isSecondaryPressed = button == PointerButton.Secondary)
        scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, buttons = pressed, button = button, keyboardModifiers = mods)
        scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, buttons = PointerButtons(), button = button, keyboardModifiers = mods)
    }

    private fun settle() {
        // Longer than the double-click timeout.
        Thread.sleep(700)
        scene.render(System.nanoTime())
    }

    init {
        // Clicks within the double-click timeout of an earlier test's are taken as its second click.
        Thread.sleep(400)
        scene.render(0)
        scene.sendPointerEvent(PointerEventType.Move, at, type = PointerType.Mouse)
    }

    @Test
    fun rightClickOpensTheMenu() {
        click(PointerButton.Secondary)
        assertEquals(listOf("menu"), calls)
    }

    @Test
    fun oneClickFocusesAFile() {
        click()
        settle()
        assertEquals(listOf("click ctrl=false shift=false"), calls)
    }

    @Test
    fun doubleClickOpensAFile() {
        click()
        click()
        settle()
        assertEquals(listOf("click ctrl=false shift=false", "open"), calls)
    }

    @Test
    fun longPressOpensAFile() {
        val pressed = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, buttons = pressed, button = PointerButton.Primary)
        Thread.sleep(700)
        scene.render(System.nanoTime())
        scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)
        settle()
        assertEquals(listOf("open"), calls)
    }

    /** Press and move: the file is dragged out to other apps (`DesktopUiPlatform.startFileDrag`), nothing opens or focuses. */
    @Test
    fun pressAndMoveDragsTheFileOut() {
        val pressed = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, buttons = pressed, button = PointerButton.Primary)
        repeat(5) { scene.sendPointerEvent(PointerEventType.Move, at + Offset(10f * (it + 1), 0f), type = PointerType.Mouse, buttons = pressed) }
        scene.sendPointerEvent(PointerEventType.Release, at + Offset(50f, 0f), type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)
        settle()
        assertEquals(listOf("drag out"), calls)
    }

    @Test
    fun doubleClickOnAFolderOpensItOnce() {
        folder = true
        click()
        click()
        settle()
        assertEquals(listOf("click ctrl=false shift=false"), calls)
    }

    @Test
    fun doubleClickInSelectionModeTogglesOnce() {
        selecting = true
        click()
        click()
        settle()
        assertEquals(listOf("click ctrl=false shift=false"), calls)
    }

    @Test
    fun leftThenRightClickFocusesThenOpensTheMenu() {
        click()
        click(PointerButton.Secondary)
        settle()
        assertEquals(listOf("click ctrl=false shift=false", "menu"), calls)
    }

    @Test
    fun shiftClickGoesToTheBrowser() {
        click(mods = PointerKeyboardModifiers(isShiftPressed = true))
        settle()
        assertEquals(listOf("click ctrl=false shift=true"), calls)
    }

    @Test
    fun onlyCharacterKeysFilter() {
        // AWT reports 0xFFFF (CHAR_UNDEFINED) for Shift, arrows and function keys.
        assertNull(typedChar(0xFFFF))
        assertNull(typedChar(0x1B))
        assertNull(typedChar(0x7F))
        assertEquals("a", typedChar('a'.code))
        assertEquals("Ж", typedChar('Ж'.code))
        assertEquals("-", typedChar('-'.code))
    }
}
