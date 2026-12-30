package com.mediaviewer.screenshots

import android.app.AppOpsManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import com.mediaviewer.ui.Overlay
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.mediaviewer.MainActivity
import com.mediaviewer.data.settings.AppSettings
import com.mediaviewer.data.settings.MouseMode
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.Screen
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment

/** README screenshots, rendered on the JVM. `./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*'` writes them to docs/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val out = File("../docs/screenshots")
    private var activity: android.app.Activity? = null
    private val storage by lazy { ShadowEnvironment.addExternalDir("emulated/0") }

    @Test
    fun folderGrid() {
        val root = File(storage, "Pictures").apply { mkdirs() }
        listOf("Lisbon 2026", "Alps", "Coast").forEachIndexed { i, name ->
            val dir = File(root, name).apply { mkdirs() }
            repeat(4) { j -> landscape(File(dir, "IMG_%04d.png".format(i * 10 + j)), seed = i * 4 + j) }
        }
        repeat(18) { landscape(File(root, "PXL_2026%04d.png".format(it)), seed = 20 + it) }
        launch { it.openFolder(root.path) }
        compose.onNodeWithText("Lisbon 2026").assertExists()
        capture("folder.png")
    }

    /** Font files show "Aa Bb 123" in their own font (todo §1b). */
    @Test
    fun fontTiles() {
        val root = File(storage, "Fonts").apply { mkdirs() }
        listOf("regular", "bold", "italic").forEach { File("src/main/res/font/jetbrains_mono_$it.ttf").copyTo(File(root, "JetBrains Mono ${it.replaceFirstChar(Char::uppercase)}.ttf")) }
        File(root, "Broken.ttf").writeBytes(ByteArray(64))
        launch { it.openFolder(root.path) }
        settle()
        compose.onNodeWithText("Broken.ttf").assertExists()
        capture("fonts.png")
    }

    /** The home panel beside a folder on a wide window, with recent and favourite folders' previews. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun homePanel() {
        val root = File(storage, "Pictures").apply { mkdirs() }
        val dirs = listOf("Lisbon 2026" to 4, "Alps" to 1, "Coast" to 4, "Empty" to 0).mapIndexed { i, (name, count) ->
            File(root, name).apply { mkdirs() }.also { dir -> repeat(count) { j -> landscape(File(dir, "IMG_%04d.png".format(i * 10 + j)), seed = i * 4 + j) } }
        }
        launch { vm ->
            dirs.forEach { vm.openFolder(it.path) }
            vm.toggleFavourite(dirs[2].path)
            vm.openFolder(dirs[0].path)
        }
        compose.onNodeWithText("Choose a folder").assertDoesNotExist()
        capture("home-panel.png")
    }

    /** Not a screenshot: arrow keys move the focus through the grid, a row at a time for ↑ / ↓. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun arrowsMoveTheFocus() {
        val root = File(storage, "Arrows").apply { mkdirs() }
        (1..20).forEach { File(root, "Dir%02d".format(it)).mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(detailsView = false, homePanel = false, infoPanel = false, tileAuto = true) }
            vm.openFolder(root.path)
        }
        fun press(key: Key) {
            compose.onAllNodes(isFocused())[0].performKeyInput { pressKey(key) }
            settle()
        }
        fun focused(): String {
            val n = compose.onAllNodes(isFocused())[0].fetchSemanticsNode()
            fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } + node.children.flatMap(::texts)
            return texts(n).joinToString()
        }
        press(Key.DirectionRight) // into the grid: the first visible item, the Back tile
        assertTrue(focused(), ".." in focused())
        press(Key.DirectionRight)
        assertTrue(focused(), "Dir01" in focused())
        press(Key.DirectionRight)
        assertTrue(focused(), "Dir02" in focused())
        press(Key.DirectionDown)
        press(Key.DirectionLeft)
        // The first row holds the Back tile and then the folders.
        val cols = 1 + compose.onAllNodes(hasText("Dir", substring = true)).fetchSemanticsNodes()
            .map { it.boundsInRoot.top }.let { tops -> tops.count { it == tops.first() } }
        assertTrue("${focused()} cols=$cols", "Dir%02d".format(cols + 1) in focused())
    }

    /** Not a screenshot: `Shift` + End selects from the focused item to the last, `Shift` + Home back to the first. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun shiftHomeEndSelectRanges() {
        val root = File(storage, "Ranges").apply { mkdirs() }
        (1..20).forEach { File(root, "Dir%02d".format(it)).mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(homePanel = false) }
            vm.openFolder(root.path)
        }
        fun press(key: Key, shift: Boolean = false) {
            compose.onAllNodes(isFocused())[0].performKeyInput {
                if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
            }
            settle()
        }
        press(Key.DirectionRight) // the Back tile
        repeat(3) { press(Key.DirectionRight) } // Dir03
        press(Key.MoveEnd, shift = true)
        compose.onNodeWithText("18 selected").assertExists()
        press(Key.MoveHome, shift = true)
        compose.onNodeWithText("3 selected").assertExists()
    }

    /** Not a screenshot: in selection mode `Shift` + Tab adds the items from the last selected one to the focused one (todo §14.8). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun shiftTabAddsARange() {
        val root = File(storage, "Spans").apply { mkdirs() }
        (1..20).forEach { File(root, "Dir%02d".format(it)).mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(homePanel = false) }
            vm.openFolder(root.path)
        }
        fun press(key: Key, shift: Boolean = false) {
            compose.onAllNodes(isFocused())[0].performKeyInput {
                if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
            }
            settle()
        }
        press(Key.DirectionRight) // the Back tile
        repeat(3) { press(Key.DirectionRight) } // Dir03
        press(Key.Spacebar)
        repeat(4) { press(Key.DirectionRight) } // Dir07
        press(Key.Tab, shift = true)
        compose.onNodeWithText("5 selected").assertExists()
        repeat(3) { press(Key.DirectionRight) } // Dir10
        press(Key.Tab, shift = true)
        compose.onNodeWithText("8 selected").assertExists()
    }

    /** Not a screenshot: `Shift` + F10 opens the folder's own menu with nothing focused, and the focused item's menu otherwise (todo §14.2). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun shiftF10OpensTheMenus() {
        val root = File(storage, "Menus").apply { mkdirs() }
        (1..3).forEach { File(root, "Dir%02d".format(it)).mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(homePanel = false) }
            vm.openFolder(root.path)
        }
        fun press(key: Key, shift: Boolean = false) {
            compose.onAllNodes(isFocused())[0].performKeyInput {
                if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
            }
            settle()
        }
        press(Key.F10, shift = true)
        compose.onNodeWithText("Sort…").assertExists()
        compose.onNodeWithText("Select all (Ctrl+A)").performClick()
        settle()
        compose.onNodeWithText("3 selected").assertExists()
        press(Key.DirectionRight) // the Back tile
        press(Key.DirectionRight) // Dir01
        press(Key.F10, shift = true)
        compose.onNodeWithText("Delete 3 items (Del)").assertExists()
    }

    /** Not a screenshot: a right-click on a favourite in the side panel, and on the folder's empty space, opens a menu (todo §14). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun rightClickMenus() {
        val root = File(storage, "Clicks").apply { mkdirs() }
        File(root, "Sub").mkdirs()
        val fav = File(storage, "Starred").apply { mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(homePanel = true) }
            vm.toggleFavourite(fav.path)
            vm.openFolder(root.path)
        }
        // The status line under the folder.
        compose.onNodeWithText("1 folder", substring = true).assertExists()
        compose.onNodeWithText("Starred").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Remove from favourites").assertExists()
        compose.onNodeWithText("Copy path").performClick()
        settle()
        compose.onNodeWithText("Remove from favourites").assertDoesNotExist()
        compose.onRoot().performMouseInput { rightClick(Offset(width * 0.8f, height * 0.8f)) }
        settle()
        compose.onNodeWithText("New folder (F10)").assertExists()
    }

    /** Not a screenshot: with desktop clicks, dragging over empty space selects what the band touches. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun rubberBandSelects() {
        val root = File(storage, "Band").apply { mkdirs() }
        (1..6).forEach { File(root, "Dir%02d".format(it)).mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, detailsView = false, homePanel = false, infoPanel = false) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithText("6 folders").assertExists()
        // From empty space at the bottom right to the top left corner: the band covers every folder.
        compose.onRoot().performMouseInput {
            val from = Offset(width * 0.9f, height * 0.85f)
            moveTo(from)
            press()
            repeat(10) { i -> moveTo(from * (1f - (i + 1) / 10f) + Offset(2f, 2f)) }
            release()
        }
        settle()
        compose.onNodeWithText("6 of 6 selected", substring = true).assertExists()
    }

    /** Not a screenshot: a ZIP opens as a folder, read-only (todo §14.1); its name doesn't matter, its content does. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun archiveOpensAsAFolder() {
        val root = File(storage, "Archives").apply { mkdirs() }
        java.util.zip.ZipOutputStream(File(root, "trip.bin").outputStream()).use { z ->
            for (n in listOf("Day 1/notes.txt", "readme.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(n.toByteArray())
                z.closeEntry()
            }
        }
        launch { vm -> vm.openFolder(root.path) }
        compose.onNodeWithText("trip.bin").performClick()
        settle()
        compose.onNodeWithText("Day 1").assertExists()
        compose.onNodeWithText("readme.txt").assertExists()
        compose.onRoot().performMouseInput { rightClick(Offset(width * 0.4f, height * 0.8f)) }
        settle()
        compose.onNodeWithText("Sort…").assertExists()
        // A ZIP takes changes (todo §14.12); only RAR stays read-only.
        compose.onNodeWithText("New folder (F10)").assertExists()
    }

    /** Not a screenshot: Delete in a ZIP writes it again without the entry, and Undo puts it back (todo §14.12). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun archiveTakesChanges() {
        val root = File(storage, "Changes").apply { mkdirs() }
        val zip = File(root, "trip.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("notes.txt", "readme.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(n.toByteArray())
                z.closeEntry()
            }
        }
        fun names() = java.util.zip.ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toSet() }
        launch { vm ->
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, homePanel = false, infoPanel = false) }
            vm.openFolder(zip.path)
        }
        compose.onNodeWithText("readme.txt").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Delete (Del)").performClick()
        // Well within the 5 s of the Undo message.
        repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(200)
            compose.waitForIdle()
        }
        compose.onNodeWithText("readme.txt").assertDoesNotExist()
        assertEquals(setOf("notes.txt"), names())
        compose.onNodeWithText("Undo").performClick()
        settle()
        compose.onNodeWithText("readme.txt").assertExists()
        assertEquals(setOf("notes.txt", "readme.txt"), names())
    }

    /** Not a screenshot: *Copy to…* and *Move to…* unpack entries beside the archive; Undo of the move puts them back (todo §14.12). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun archiveEntriesGoOut() {
        val root = File(storage, "Out").apply { mkdirs() }
        val zip = File(root, "trip.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("notes.txt", "readme.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(n.toByteArray())
                z.closeEntry()
            }
        }
        fun names() = java.util.zip.ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toSet() }
        fun waitShort() = repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(200)
            compose.waitForIdle()
        }
        launch { vm ->
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, homePanel = false, infoPanel = false) }
            vm.openFolder(zip.path)
        }
        compose.onNodeWithText("notes.txt").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Copy to…").performClick()
        settle()
        // The picker starts in the archive's folder.
        compose.onNodeWithText("Copy here").performClick()
        waitShort()
        assertEquals("notes.txt", File(root, "notes.txt").readText())
        assertEquals(setOf("notes.txt", "readme.txt"), names())

        compose.onNodeWithText("readme.txt").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Move to…").performClick()
        settle()
        compose.onNodeWithText("Move here").performClick()
        waitShort()
        assertEquals("readme.txt", File(root, "readme.txt").readText())
        assertEquals(setOf("notes.txt"), names())
        compose.onNodeWithText("Undo").performClick()
        settle()
        assertEquals(setOf("notes.txt", "readme.txt"), names())
        assertTrue(!File(root, "readme.txt").exists())
    }

    /** Not a screenshot: `Ctrl` + X, `Ctrl` + V moves an entry into another archive, Undo puts both back; `Ctrl` + C copies one (todo §14.12). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun archiveEntriesGoToAnotherArchive() {
        val root = File(storage, "Two").apply { mkdirs() }
        fun zip(name: String, vararg entries: String) = File(root, name).also { f ->
            java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
                for (n in entries) {
                    z.putNextEntry(java.util.zip.ZipEntry(n))
                    z.write(n.toByteArray())
                    z.closeEntry()
                }
            }
        }
        val a = zip("a.zip", "notes.txt", "readme.txt")
        val b = zip("b.zip", "other.txt")
        fun names(f: File) = java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.toSet() }
        fun waitShort() = repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(200)
            compose.waitForIdle()
        }
        lateinit var model: AppViewModel
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, homePanel = false, infoPanel = false) }
            vm.openFolder(a.path)
        }
        // No settle() after the key: it would run the clock past the 5 s of Undo.
        fun ctrl(key: Key) = compose.onAllNodes(isFocused())[0].performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(key) } }
        compose.onNodeWithText("readme.txt").performMouseInput { click() }
        settle()
        ctrl(Key.X)
        settle()
        compose.runOnUiThread { model.openFolder(b.path) }
        settle()
        compose.onNodeWithText("other.txt").performMouseInput { click() }
        settle()
        ctrl(Key.V)
        waitShort()
        assertEquals(setOf("other.txt", "readme.txt"), names(b))
        assertEquals(setOf("notes.txt"), names(a))
        assertEquals("readme.txt", String(com.mediaviewer.data.fs.Archives.read("${b.path}/readme.txt")!!))
        compose.onNodeWithText("Undo").performClick()
        waitShort()
        assertEquals(setOf("other.txt"), names(b))
        assertEquals(setOf("notes.txt", "readme.txt"), names(a))

        // Ctrl + C: the clipboard gets an unpacked copy.
        compose.runOnUiThread { model.openFolder(a.path) }
        settle()
        var copied: List<String>? = null
        compose.runOnUiThread { model.copyArchived(listOf(model.listing.value!!.entries.value.first { it.name == "notes.txt" })) { copied = it.map { e -> e.path } } }
        waitShort()
        assertEquals("notes.txt", File(copied!!.single()).readText())
    }

    /** Not a screenshot: a ZIP named `.jpg` fails as a picture, so its first bytes are read and it opens as a folder (todo §14.13). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun wrongExtensionGivesWayToTheContent() {
        val root = File(storage, "Misnamed").apply { mkdirs() }
        java.util.zip.ZipOutputStream(File(root, "holiday.jpg").outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("inside.txt"))
            z.write("hello".toByteArray())
            z.closeEntry()
        }
        launch { vm -> vm.openFolder(root.path) }
        compose.onNodeWithText("holiday.jpg").performClick()
        settle()
        compose.onNodeWithText("inside.txt").assertExists()
    }

    /** Not a screenshot: a long name hides Type, then Modified, before it is shortened further (todo §14.4). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun longNamesHideTypeThenModified() {
        val short = File(storage, "Short").apply { mkdirs() }
        File(short, "Notes.txt").writeText("")
        val long = File(storage, "Long").apply { mkdirs() }
        File(long, "A long recording of the evening lecture on the history of photography and film, part two, with questions from the audience and the notes read out at the end.mp4").writeText("")
        var model: AppViewModel? = null
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(detailsView = true, homePanel = false, infoPanel = false) }
            vm.openFolder(short.path)
        }
        compose.onNodeWithText("Type").assertExists()
        compose.onNodeWithText("Modified").assertExists()
        compose.runOnUiThread { model!!.openFolder(long.path) }
        settle()
        compose.onNodeWithText("Type").assertDoesNotExist()
        compose.onNodeWithText("Modified").assertDoesNotExist()
        compose.onNodeWithText("Size").assertExists()
    }

    /** Not a screenshot: the information panel's edge drags it wider, and the width is kept (todo §14.6). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun infoPanelResizes() {
        val root = File(storage, "Wide").apply { mkdirs() }
        var model: AppViewModel? = null
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(homePanel = false, infoPanel = true) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithContentDescription("Drag to resize the information panel").performTouchInput {
            down(centerLeft + Offset(4f, 0f))
            repeat(10) { moveBy(Offset(-10f, 0f)) }
            up()
        }
        settle()
        // Wider than the default 340 dp; the drag's first few pixels go to the touch slop.
        val width = model!!.settings.value.infoPanelDp
        assertTrue("width $width", width in 341..440)
    }

    /** The information panel's preview takes the picture's shape at the panel's full width; tall ones stop at 3:4 (todo §14.19). Images go to build/, not the README. */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun infoPanelPreviewFillsTheWidth() {
        val root = File(storage, "Shapes").apply { mkdirs() }
        landscape(File(root, "wide.png"), seed = 3, w = 1600, h = 900)
        landscape(File(root, "tall.png"), seed = 5, w = 900, h = 1600)
        lateinit var model: AppViewModel
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(homePanel = false, infoPanel = true) }
            vm.openFolder(root.path)
        }
        for (name in listOf("wide.png", "tall.png")) {
            compose.runOnUiThread { model.setFocusTarget(File(root, name).path) }
            settle()
            compose.onRoot().captureRoboImage(File("build/info-panel-$name").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
        }
    }

    /** Not a screenshot: the focus leaving the file (its video controls, the filter field) keeps it in the information panel. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun infoPanelKeepsTheFileWhenTheFocusLeaves() {
        val root = File(storage, "Kept").apply { mkdirs() }
        landscape(File(root, "kept.png"), seed = 3, w = 1600, h = 900)
        lateinit var model: AppViewModel
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(homePanel = false, infoPanel = true) }
            vm.openFolder(root.path)
        }
        compose.runOnUiThread { model.setFocusTarget(File(root, "kept.png").path) }
        settle()
        compose.onNodeWithText("Focus or select an item to see it here.").assertDoesNotExist()
        compose.onAllNodes(isFocused()).assertCountEquals(1)
        // The filter's field: unlike buttons, it takes the focus in touch mode.
        compose.onNodeWithContentDescription("Filter names").performClick()
        settle()
        compose.onAllNodes(isFocused()).assertCountEquals(1)
        compose.onNodeWithText("Focus or select an item to see it here.").assertDoesNotExist()
    }

    /** File operations under the information panel, and as one bar in the status line without it (todo §14.18). Images go to build/. */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun operationsShowInThePanelOrTheStatusLine() {
        val root = File(storage, "Trip").apply { mkdirs() }
        repeat(8) { landscape(File(root, "IMG_%04d.png".format(it)), seed = it) }
        var now = 0L
        com.mediaviewer.data.fs.FileOperations.clock = { now }
        val ops = com.mediaviewer.data.fs.FileOperations
        val copy = ops.start(com.mediaviewer.data.fs.FileOperations.Kind.COPY, "Copying 120 files to Photos", count = 120, bytesTotal = 1_288_490_188L) {}
        val move = ops.start(com.mediaviewer.data.fs.FileOperations.Kind.MOVE, "Moving 3 folders to Backup", count = 940, bytesTotal = 8_589_934_592L) {}
        val pack = ops.start(com.mediaviewer.data.fs.FileOperations.Kind.ARCHIVE, "Writing trip.zip", count = 1) {}
        // 20 s of a copy whose speed rises, dips while small files go, and settles.
        repeat(40) { k ->
            now += 500
            copy.addBytes((4_000_000 + 3_000_000 * kotlin.math.sin(k / 4.0) + 80_000L * k).toLong())
            // The move to another drive, at a steadier 90 MB/s or so, until it's paused.
            move.addBytes((45_000_000 + 6_000_000 * kotlin.math.cos(k / 3.0)).toLong())
        }
        copy.progress(41, 120, "IMG_0042.jpg")
        // Its disk is near its limit: slowed down to 21 MB/s.
        val heat = com.mediaviewer.data.fs.Heat("sda", 58f, warn = 55f, limit = 60f, cool = 50f)
        ops.throttle(copy.id, com.mediaviewer.data.fs.Throttle(heat, cap = 21L shl 20, normal = 100L shl 20))
        move.progress(212, 940, "DSC_1188.ARW")
        ops.pause(move.id)
        pack.progress(0, 1, "trip.zip")
        try {
            lateinit var model: AppViewModel
            launch { vm ->
                model = vm
                vm.settingsStore.update { it.copy(homePanel = false, infoPanel = true) }
                vm.openFolder(root.path)
            }
            compose.runOnUiThread { model.setFocusTarget(File(root, "IMG_0003.png").path) }
            settle()
            compose.onNodeWithText("3 operations").assertExists()
            // The words only in the tooltip: the ⚠ button carries them for screen readers.
            compose.onNodeWithText("Slowed down", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Slowed down: disk at 58 °C").assertExists()
            // Paused, the move keeps the chart of the speed it went at.
            compose.onNodeWithText("Paused · DSC_1188.ARW", substring = true).assertExists()
            org.junit.Assert.assertTrue(ops.ops.value.first { it.id == move.id }.samples.isNotEmpty())
            compose.onRoot().captureRoboImage(File("build/operations-panel.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            // A click on ⚠: full speed for this copy and the temperature alone; another click slows it down again.
            compose.onNodeWithContentDescription("Slowed down: disk at 58 °C").performClick()
            settle()
            org.junit.Assert.assertNull(ops.ops.value.first { it.id == copy.id }.cap)
            compose.onNodeWithContentDescription("Full speed: disk at 58 °C").assertExists()
            compose.onAllNodesWithText("58°").assertCountEquals(1)
            compose.onRoot().captureRoboImage(File("build/operations-panel-full-speed.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            compose.onNodeWithContentDescription("Full speed: disk at 58 °C").performClick()
            settle()
            org.junit.Assert.assertEquals(21L shl 20, ops.ops.value.first { it.id == copy.id }.cap)
            compose.runOnUiThread { model.settingsStore.update { it.copy(infoPanel = false) } }
            settle()
            compose.onNodeWithText("3 operations · ", substring = true).assertExists()
            compose.onNodeWithText("Slowed down", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Slowed down: disk at 58 °C").assertExists()
            compose.onRoot().captureRoboImage(File("build/operations-status.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            // The bar's buttons act on the first running one; paused, the next running one gets them.
            compose.onNodeWithContentDescription("Pause Copying 120 files to Photos").performClick()
            settle()
            // Paused, not stopped: ✕'s touch area once covered ⏸'s middle.
            org.junit.Assert.assertEquals(com.mediaviewer.data.fs.FileOperations.State.PAUSED, ops.ops.value.first { it.id == copy.id }.state)
            compose.onNodeWithContentDescription("Pause Writing trip.zip").assertExists()
            compose.onNodeWithContentDescription("Pause Copying 120 files to Photos").assertDoesNotExist()
            ops.resume(copy.id)
            settle()
            // One left: its speed chart, small, in the status line.
            move.finish()
            pack.finish()
            settle()
            compose.onNodeWithText("Copying 120 files to Photos", substring = true).assertExists()
            compose.onNodeWithContentDescription("Pause").assertExists()
            compose.onRoot().captureRoboImage(File("build/operations-status-one.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
        } finally {
            listOf(copy, move, pack).forEach { it.finish() }
            com.mediaviewer.data.fs.FileOperations.clock = { System.nanoTime() / 1_000_000 }
        }
    }

    /**
     * Operations as a bar on the home screen and in the editor; a tap opens their list, a tap elsewhere
     * closes it, and a ✓ shows for a moment when one ends well. Images go to build/.
     */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun operationsShowOnOtherScreens() {
        val dir = File(storage, "Documents").apply { mkdirs() }
        val file = File(dir, "Notes.txt").apply { writeText("Shopping list\n") }
        var now = 0L
        com.mediaviewer.data.fs.FileOperations.clock = { now }
        val copy = com.mediaviewer.data.fs.FileOperations.start(com.mediaviewer.data.fs.FileOperations.Kind.COPY, "Copying 2 items to Photos", count = 2, bytesTotal = 10_000_000L) {}
        copy.progress(0, 2, "IMG_0001.jpg")
        // 4 s of copying, so the bar has speeds to draw.
        repeat(8) { k ->
            now += 500
            copy.addBytes(300_000L + 60_000L * k)
        }
        try {
            lateinit var model: AppViewModel
            // An earlier test's last folder would open again; this one starts at home.
            launch { vm -> model = vm; vm.goRoot() }
            compose.onNodeWithText("Copying 2 items to Photos", substring = true).assertExists().performClick()
            settle()
            compose.onNodeWithText("1 operation").assertExists()
            compose.onRoot().captureRoboImage(File("build/operations-home.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            compose.onNodeWithText("Choose a folder").performClick()
            settle()
            compose.onNodeWithText("1 operation").assertDoesNotExist()
            compose.runOnUiThread {
                model.openFolder(dir.path)
                model.openText(FolderScanner.entryFor(file, showHidden = false)!!, orElse = { error("not text") })
            }
            settle()
            compose.onNode(hasText("Shopping list", substring = true)).assertExists()
            compose.onNodeWithText("1 operation").assertDoesNotExist()
            compose.onNodeWithText("Copying 2 items to Photos", substring = true).assertExists().performClick()
            settle()
            compose.onNodeWithText("1 operation").assertExists()
            compose.onRoot().captureRoboImage(File("build/operations-editor.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            copy.finish(ok = true)
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            compose.onNodeWithText("Done").assertExists()
            compose.onRoot().captureRoboImage(File("build/operations-done.png").path, RoborazziOptions(taskType = RoborazziTaskType.Record))
            compose.mainClock.advanceTimeBy(3000)
            compose.waitForIdle()
            compose.onNodeWithText("Done").assertDoesNotExist()
        } finally {
            copy.finish()
            com.mediaviewer.data.fs.FileOperations.clock = { System.nanoTime() / 1_000_000 }
        }
    }

    /** Not a screenshot: Settings has tabs, and its Folder view tab turns details view columns off (todo §14.5). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun settingsTurnColumnsOff() {
        val root = File(storage, "Columns").apply { mkdirs() }
        File(root, "Notes.txt").writeText("")
        var model: AppViewModel? = null
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(detailsView = true, homePanel = false, infoPanel = false) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithText("Type").assertExists()
        compose.runOnUiThread { model!!.showOverlay(Overlay.SETTINGS) }
        settle()
        compose.onNodeWithText("Interval").assertExists()
        compose.onNodeWithText("Folder view").performClick()
        settle()
        compose.onNodeWithText("Interval").assertDoesNotExist()
        // The settings list lies over the folder grid, so it is the last list on screen; the header's "Type" comes first too.
        compose.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText("Details view columns"))
        compose.onAllNodesWithText("Type").onLast().performClick()
        settle()
        compose.runOnUiThread { model!!.showOverlay(null) }
        settle()
        compose.onNodeWithText("Type").assertDoesNotExist()
        compose.onNodeWithText("Size").assertExists()
    }

    /** Settings beside the side panel take the folder's place; a folder chosen in the panel closes them (owner, 2026-12-29). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun settingsBesidePanel() {
        val holidays = File(storage, "Holidays").apply { mkdirs() }
        File(holidays, "Plan.txt").writeText("")
        val work = File(storage, "Work").apply { mkdirs() }
        var model: AppViewModel? = null
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(homePanel = true, infoPanel = false) }
            vm.openFolder(work.path)
            vm.openFolder(holidays.path)
        }
        compose.runOnUiThread { model!!.showOverlay(Overlay.SETTINGS) }
        settle()
        compose.onNodeWithText("Interval").assertExists()
        compose.onNodeWithText("Work").assertExists()
        capture("settings-pane.png")
        compose.onNodeWithText("Work").performClick()
        settle()
        compose.onNodeWithText("Interval").assertDoesNotExist()
        assertEquals(work.path, model!!.listing.value?.path)
    }

    /** The disk usage view: the pie button counts the folders, biggest first, sizes and bars; Delete then names how much goes. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun diskUsage() {
        val root = File(storage, "Cleanup").apply { mkdirs() }
        fun file(path: String, bytes: Int) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }
        file("Videos/a.mp4", 1_572_864)
        file("Videos/b.mp4", 1_572_864)
        file("Videos/2025/c.mp4", 2_097_152)
        file("Docs/notes.txt", 102_400)
        file("big.iso", 4_194_304)
        file("small.txt", 10)
        launch { vm ->
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, detailsView = false, homePanel = true, infoPanel = false) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithContentDescription("Disk usage").performClick()
        // Counted on the app's own threads, started from the screen: wait for the count, not for a number of frames (it failed once in the full run).
        val until = System.currentTimeMillis() + 30_000
        while (com.mediaviewer.data.fs.FolderSizes.shared.size(root.path)?.done != true) {
            check(System.currentTimeMillis() < until) { "still counting: ${com.mediaviewer.data.fs.FolderSizes.shared.size(root.path)}" }
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(50)
            compose.waitForIdle()
        }
        settle()
        compose.onNodeWithText("5.0 MB").assertExists()
        compose.onNodeWithText("100 KB").assertExists()
        // A file's name also shows in its small thumbnail, on the same row.
        fun top(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
        assertTrue(top("Videos") < top("big.iso"))
        assertTrue(top("big.iso") < top("Docs"))
        assertTrue(top("Docs") < top("small.txt"))
        compose.onNode(hasText("2 folders, 2 files: 9.1 MB", substring = true)).assertExists()
        capture("disk-usage.png")

        compose.onNodeWithText("Docs").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Delete (Del)").performClick()
        settle()
        compose.onNode(hasText("1 file, 100 KB", substring = true)).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.onNodeWithContentDescription("Disk usage").performClick()
        settle()
    }

    /** Not a screenshot: Delete asks first when folders are in it; files alone go at once, with Undo (owner, 2026-12-29). */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun deleteAsksForFolders() {
        val root = File(storage, "Tidy").apply { mkdirs() }
        val old = File(root, "Old").apply { mkdirs() }
        File(old, "inside.txt").writeText("x")
        File(root, "a.txt").writeText("a")
        launch { vm ->
            vm.settingsStore.update { it.copy(mouseMode = MouseMode.DESKTOP, detailsView = true, homePanel = false, infoPanel = false) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithText("a.txt").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Delete (Del)").performClick()
        settle()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("a.txt").assertDoesNotExist()

        compose.onNodeWithText("Old").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Delete (Del)").performClick()
        settle()
        compose.onNodeWithText("Delete Old?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.onNodeWithText("Old").assertExists()
        assertTrue(old.isDirectory)

        compose.onNodeWithText("Old").performMouseInput { rightClick() }
        settle()
        compose.onNodeWithText("Delete (Del)").performClick()
        settle()
        compose.onNodeWithText("Delete").performClick()
        settle()
        compose.onNodeWithText("Old").assertDoesNotExist()
    }

    /** Not a screenshot: too narrow for the folder's main columns, the home panel gives way; its button brings it back. */
    @Test
    @Config(qualifiers = "w1000dp-h800dp-mdpi")
    fun narrowWindowHidesThePanel() {
        val root = File(storage, "Narrow").apply { mkdirs() }
        val fav = File(storage, "Starred").apply { mkdirs() }
        launch { vm ->
            vm.settingsStore.update { it.copy(homePanel = true, infoPanel = true) }
            vm.toggleFavourite(fav.path)
            vm.openFolder(root.path)
        }
        compose.onNodeWithText("Starred").assertDoesNotExist()
        compose.onNodeWithContentDescription("Side panel").performClick()
        settle()
        compose.onNodeWithText("Starred").assertExists()
    }

    /** The details view (Ctrl + 2) with the pictures' dimensions. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun detailsView() {
        val root = File(storage, "Pictures").apply { mkdirs() }
        File(root, "Alps").mkdirs()
        repeat(6) { landscape(File(root, "PXL_2026%04d.png".format(it)), seed = it, w = 1200 + it * 160, h = 800 + it * 90) }
        launch { vm ->
            vm.settingsStore.update { it.copy(detailsView = true, homePanel = false) }
            vm.openFolder(root.path)
        }
        compose.onNodeWithText("1200 × 800").assertExists()
        capture("details.png")
    }

    /** Not a screenshot: Dimensions shows only with pictures or videos, Duration only with videos or audio (owner, 2026-12-28). */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun detailsColumnsFollowTheContent() {
        val pictures = File(storage, "Shots").apply { mkdirs() }
        landscape(File(pictures, "IMG_0001.png"), seed = 1)
        val notes = File(storage, "Notes").apply { mkdirs() }
        File(notes, "todo.txt").writeText("milk")
        var model: AppViewModel? = null
        launch { vm ->
            model = vm
            vm.settingsStore.update { it.copy(detailsView = true, homePanel = false, infoPanel = false) }
            vm.openFolder(pictures.path)
        }
        compose.onNodeWithText("Dimensions").assertExists()
        compose.onNodeWithText("Duration").assertDoesNotExist()
        compose.runOnUiThread { model!!.openFolder(notes.path) }
        settle()
        compose.onNodeWithText("todo.txt").assertExists()
        compose.onNodeWithText("Dimensions").assertDoesNotExist()
        compose.onNodeWithText("Modified").assertExists()
        // Written a few seconds ago: the words, not the date.
        compose.onNodeWithText(" s ago", substring = true).assertExists()
    }

    /** Not a screenshot: beside the home and information panels, the details view drops columns before names lose their room. */
    @Test
    @Config(qualifiers = "w1200dp-h800dp-mdpi")
    fun detailsNamesKeepTheirRoom() {
        val root = File(storage, "Trips").apply { mkdirs() }
        File(root, "Lisbon 2026").mkdirs()
        launch { vm ->
            vm.settingsStore.update { it.copy(detailsView = true, homePanel = true, infoPanel = true) }
            vm.openFolder(root.path)
        }
        val name = compose.onNodeWithText("Lisbon 2026").fetchSemanticsNode().boundsInRoot.width
        assertTrue("\"Lisbon 2026\" is $name px wide", name >= 150f)
    }

    /** The editor's Kotlin colouring, on one of the app's own files. */
    @Test
    fun editor() {
        val dir = File(storage, "Documents").apply { mkdirs() }
        val file = File("../core/src/main/kotlin/com/mediaviewer/domain/SlideNav.kt").copyTo(File(dir, "SlideNav.kt"))
        launch { vm ->
            vm.openFolder(dir.path)
            vm.openText(FolderScanner.entryFor(file, showHidden = false)!!, orElse = { error("not text") })
        }
        compose.onNode(hasText("class SlideNav", substring = true)).assertExists()
        capture("editor.png")
    }

    /** Not a screenshot: a TV remote (arrows, OK, Back) gets from the side panel into a folder, opens a picture and comes back. */
    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvRemoteGoesBetweenPanelAndFiles() {
        val root = File(storage, "TvRemote").apply { mkdirs() }
        val dirs = listOf("Alps", "Coast", "Lisbon").mapIndexed { i, name ->
            File(root, name).apply { mkdirs() }.also { d -> repeat(3) { j -> landscape(File(d, "IMG_%04d.png".format(i * 10 + j)), seed = i * 3 + j) } }
        }
        repeat(6) { landscape(File(root, "PXL_%04d.png".format(it)), seed = 20 + it) }
        lateinit var vm: AppViewModel
        launch(tv = true) {
            vm = it
            // More folders: with them ← from ".." landed on a hidden part of the path in the top bar, not in the panel.
            (1..8).forEach { k -> it.toggleFavourite(File(root, "Extra$k").apply { mkdirs() }.path) }
            it.toggleFavourite(dirs[1].path)
            it.openFolder(root.path)
        }
        // The panel is 320 dp wide by default, 2 px a dp at xhdpi.
        val panelRight = 320f * 2
        fun focused(): Pair<String, androidx.compose.ui.geometry.Rect> {
            val n = compose.onAllNodes(isFocused()).fetchSemanticsNodes().single()
            fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } + node.children.flatMap(::texts)
            return texts(n).joinToString() to n.boundsInRoot
        }
        fun inPanel() = focused().second.let { it.width > 0 && it.right <= panelRight }
        fun remote(code: Int) {
            compose.runOnUiThread {
                activity!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
                activity!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
            }
            settle()
        }
        fun remoteUntil(code: Int, done: () -> Boolean) {
            repeat(12) { if (done()) return; remote(code) }
            assertTrue("focus: ${focused()}", done())
        }
        // The panel stays beside the folder on a 1080p TV (960 dp): the remote has no F9 or panel button.
        compose.onAllNodesWithText("Coast").assertCountEquals(2)
        remote(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(focused().toString(), !inPanel())
        remote(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(focused().toString(), inPanel())
        remoteUntil(android.view.KeyEvent.KEYCODE_DPAD_DOWN) { inPanel() && focused().first.startsWith("Coast") }
        remote(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(Screen.Folder(dirs[1].path), vm.screen.value)
        remote(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(focused().toString(), !inPanel())
        remoteUntil(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) { "IMG_" in focused().first }
        remote(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(vm.screen.value.toString(), vm.screen.value is Screen.Slideshow)
        // One press of Back each: out of the slideshow, then up a folder.
        remote(android.view.KeyEvent.KEYCODE_BACK)
        assertEquals(Screen.Folder(dirs[1].path), vm.screen.value)
        remote(android.view.KeyEvent.KEYCODE_BACK)
        assertEquals(Screen.Folder(root.path), vm.screen.value)
        // ↑ from the first row reaches the top bar, ← from the first column the panel.
        remoteUntil(android.view.KeyEvent.KEYCODE_DPAD_UP) { focused().second.top < 64f * 2 }
        assertTrue(focused().toString(), !inPanel())
        remote(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        remoteUntil(android.view.KeyEvent.KEYCODE_DPAD_LEFT) { inPanel() }
    }

    /** Starts the app with all-files access granted, then [show]s a screen and lets thumbnails load. [tv]: as on Android TV. */
    private fun launch(tv: Boolean = false, show: (AppViewModel) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        storage.mkdirs()
        // The native graphics runtime looks up java.nio classes on first use; done first on a decoder thread, that lookup aborts the JVM.
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        val uid = app.applicationInfo.uid
        shadowOf(app.packageManager).setPackagesForUid(uid, app.packageName)
        shadowOf(app.getSystemService(AppOpsManager::class.java))
            .setMode(MANAGE_EXTERNAL_STORAGE, uid, app.packageName, AppOpsManager.MODE_ALLOWED)
        if (tv) shadowOf(app.getSystemService(android.app.UiModeManager::class.java)).setCurrentModeType(android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
        ActivityScenario.launch(MainActivity::class.java).onActivity {
            activity = it
            val vm = ViewModelProvider(it)[AppViewModel::class.java]
            // Settings and recent folders outlive a test in this JVM: each test starts from the defaults.
            vm.settingsStore.update { AppSettings() }
            vm.settingsStore.recent.value.forEach { r -> vm.removeRecent(r.path) }
            show(vm)
        }
        // A TV is never in touch mode, and only outside it do buttons take the focus. Key events sent to the
        // activity skip ViewRootImpl, which would leave touch mode on the first one, so it is left here (hidden API).
        if (tv) compose.runOnUiThread {
            val root = android.view.View::class.java.getMethod("getViewRootImpl").invoke(activity!!.window.decorView)!!
            root.javaClass.getDeclaredMethod("ensureTouchModeLocally", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, false)
        }
        settle()
    }

    // Always recorded: these are the README's images, not a comparison.
    @OptIn(ExperimentalRoborazziApi::class)
    private fun capture(name: String) =
        compose.onRoot().captureRoboImage(File(out, name).path, RoborazziOptions(taskType = RoborazziTaskType.Record))

    private fun settle() {
        repeat(20) {
            compose.mainClock.advanceTimeBy(500)
            Thread.sleep(200)
            compose.waitForIdle()
        }
    }

    private fun landscape(file: File, seed: Int, w: Int = 1200, h: Int = 800) {
        val skies = intArrayOf(0xFF1E3C72.toInt(), 0xFFFF7E5F.toInt(), 0xFF56CCF2.toInt(), 0xFF8E2DE2.toInt(), 0xFFF2994A.toInt(), 0xFF11998E.toInt())
        val horizons = intArrayOf(0xFFFFD194.toInt(), 0xFFFEB47B.toInt(), 0xFFE0F7FA.toInt(), 0xFFFF6A88.toInt(), 0xFFF2C94C.toInt(), 0xFF38EF7D.toInt())
        val lands = intArrayOf(0xFF2C3E50.toInt(), 0xFF3E2723.toInt(), 0xFF1B5E20.toInt(), 0xFF311B92.toInt(), 0xFF4E342E.toInt(), 0xFF004D40.toInt())
        val k = seed % skies.size
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.7f, skies[k], horizons[(k + seed / 6) % horizons.size], Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFF3C4.toInt()
        c.drawCircle(w * (0.2f + (seed * 37 % 60) / 100f), h * 0.35f, h * 0.08f, p)
        for (layer in 0..2) {
            val path = Path().apply {
                moveTo(0f, h.toFloat())
                var x = 0f
                var up = (seed + layer) % 2 == 0
                lineTo(0f, h * (0.6f + layer * 0.1f))
                while (x < w) {
                    x += w / (3f + layer + seed % 3)
                    lineTo(x, h * (if (up) 0.42f + layer * 0.12f else 0.62f + layer * 0.1f))
                    up = !up
                }
                lineTo(w.toFloat(), h.toFloat())
                close()
            }
            p.color = lands[(k + layer) % lands.size]
            p.alpha = 150 + layer * 50
            c.drawPath(path, p)
        }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        /** AppOpsManager.OPSTR_MANAGE_EXTERNAL_STORAGE, hidden from the SDK. */
        const val MANAGE_EXTERNAL_STORAGE = "android:manage_external_storage"
    }
}
