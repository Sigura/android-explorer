package com.mediaviewer.data

import com.mediaviewer.data.fs.DriveReaders
import com.mediaviewer.data.fs.FolderSizes
import com.mediaviewer.data.fs.Heat
import com.mediaviewer.data.fs.ThermalSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FolderSizesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun FolderSizes.settle() {
        val until = System.currentTimeMillis() + 10_000
        while (!idle()) {
            check(System.currentTimeMillis() < until) { "still reading" }
            Thread.sleep(10)
        }
    }

    private fun file(dir: File, name: String, bytes: Int) = File(dir, name).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun tree(): File {
        val root = tmp.newFolder("root")
        file(root, "a.bin", 100)
        file(root, "Photos/1.jpg", 1_000)
        file(root, "Photos/2019/2.jpg", 2_000)
        file(root, "Photos/2019/Deep/3.jpg", 3_000)
        file(root, "Music/x.mp3", 500)
        File(root, "Empty").mkdirs()
        return root
    }

    @Test
    fun `a folder counts everything in it, its subfolders too`() {
        val root = tree()
        val sizes = FolderSizes(DriveReaders { 4 })
        sizes.enable(true)
        sizes.show(root.path)
        sizes.settle()
        assertEquals(FolderSizes.Size(6_600, 5, done = true), sizes.size(root.path))
        assertEquals(FolderSizes.Size(6_000, 3, done = true), sizes.size("${root.path}/Photos"))
        assertEquals(FolderSizes.Size(0, 0, done = true), sizes.size("${root.path}/Empty"))
    }

    @Test
    fun `nothing is read while it is off, and the counts wait for it`() {
        val root = tree()
        val sizes = FolderSizes()
        sizes.show(root.path)
        Thread.sleep(100)
        assertEquals(FolderSizes.Size(0, 0, done = false), sizes.size(root.path))
        sizes.enable(true)
        sizes.settle()
        assertEquals(6_600L, sizes.size(root.path)!!.bytes)
    }

    @Test
    fun `a folder read first joins its parent opened later, without being read again`() {
        val root = tree()
        val sizes = FolderSizes()
        sizes.enable(true)
        sizes.show("${root.path}/Photos")
        sizes.settle()
        assertEquals(6_000L, sizes.size("${root.path}/Photos")!!.bytes)
        assertNull(sizes.size(root.path))
        sizes.show(root.path)
        sizes.settle()
        assertEquals(FolderSizes.Size(6_600, 5, done = true), sizes.size(root.path))
    }

    @Test
    fun `symlinks aren't followed and hard links count once`() {
        val root = tree()
        Files.createSymbolicLink(File(root, "loop").toPath(), root.toPath())
        Files.createSymbolicLink(File(root, "link.bin").toPath(), File(root, "a.bin").toPath())
        Files.createLink(File(root, "Music/hard.bin").toPath(), File(root, "a.bin").toPath())
        val sizes = FolderSizes()
        sizes.enable(true)
        sizes.show(root.path)
        sizes.settle()
        assertEquals(FolderSizes.Size(6_600, 5, done = true), sizes.size(root.path))
    }

    @Test
    fun `a change reads only the folders it was in, and sizes change up the parents`() {
        val root = tree()
        val sizes = FolderSizes()
        sizes.enable(true)
        sizes.show(root.path)
        sizes.settle()
        val deep = File(root, "Photos/2019/Deep")
        file(deep, "4.jpg", 4_000)
        File(root, "Music").deleteRecursively()
        sizes.changed(listOf("${deep.path}/4.jpg", "${root.path}/Music"))
        sizes.settle()
        assertEquals(FolderSizes.Size(7_000, 2, done = true), sizes.size(deep.path))
        assertEquals(FolderSizes.Size(10_000, 4, done = true), sizes.size("${root.path}/Photos"))
        assertEquals(FolderSizes.Size(10_100, 5, done = true), sizes.size(root.path))
        assertNull(sizes.size("${root.path}/Music"))
    }

    @Test
    fun `showing a folder again reads the folders whose modified time changed`() {
        val root = tree()
        val sizes = FolderSizes()
        sizes.enable(true)
        sizes.show(root.path)
        sizes.settle()
        val music = File(root, "Music")
        file(music, "y.mp3", 700)
        music.setLastModified(music.lastModified() + 5_000)
        sizes.show(root.path)
        sizes.settle()
        assertEquals(1_200L, sizes.size(music.path)!!.bytes)
        assertEquals(7_300L, sizes.size(root.path)!!.bytes)
    }

    @Test
    fun `reading goes on while any window has the view on`() {
        val root = tree()
        val sizes = FolderSizes()
        sizes.use(true)
        sizes.use(true)
        sizes.use(false)
        sizes.show(root.path)
        sizes.settle()
        assertEquals(true, sizes.size(root.path)!!.done)
        sizes.use(false)
        file(root, "Music/late.mp3", 1)
        sizes.changed(listOf("${root.path}/Music/late.mp3"))
        Thread.sleep(200)
        assertEquals(6_600L, sizes.size(root.path)!!.bytes)
    }

    @Test
    fun `the version goes up as folders are read`() {
        val root = tree()
        val sizes = FolderSizes()
        val before = sizes.version.value
        sizes.enable(true)
        sizes.show(root.path)
        sizes.settle()
        assertTrue(sizes.version.value > before)
    }

    @Test
    fun `a drive past its heat limit isn't read until it cools down`() {
        val root = tree()
        val now = java.util.concurrent.atomic.AtomicLong(0)
        val celsius = java.util.concurrent.atomic.AtomicReference(60f)
        val sizes = FolderSizes(clock = { now.get() })
        sizes.thermal = object : ThermalSource {
            override fun read(root: String) = Heat("sda", celsius.get(), warn = 50f, limit = 55f, cool = 45f)
        }
        sizes.enable(true)
        sizes.show(root.path)
        Thread.sleep(1_200)
        assertEquals(FolderSizes.Size(0, 0, done = false), sizes.size(root.path))
        // Under the limit but not cool yet: still waits.
        celsius.set(50f)
        now.addAndGet(6_000)
        Thread.sleep(1_200)
        assertEquals(false, sizes.size(root.path)!!.done)
        celsius.set(40f)
        now.addAndGet(6_000)
        sizes.settle()
        assertEquals(FolderSizes.Size(6_600, 5, done = true), sizes.size(root.path))
    }

    @Test
    fun `counts kept in a file come back in the next run, and a changed folder is read again`() {
        val root = tree()
        val store = File(tmp.root, "sizes.bin")
        val first = FolderSizes()
        first.load(store)
        first.enable(true)
        first.show(root.path)
        first.settle()
        val until = System.currentTimeMillis() + 5_000
        while (!store.exists()) {
            check(System.currentTimeMillis() < until) { "not kept" }
            Thread.sleep(10)
        }
        Thread.sleep(100)

        val next = FolderSizes()
        next.load(store)
        assertEquals(FolderSizes.Size(6_600, 5, done = true), next.size(root.path))
        assertEquals(FolderSizes.Size(6_000, 3, done = true), next.size("${root.path}/Photos"))
        val music = File(root, "Music")
        file(music, "y.mp3", 700)
        music.setLastModified(music.lastModified() + 5_000)
        next.enable(true)
        next.show(root.path)
        next.settle()
        assertEquals(7_300L, next.size(root.path)!!.bytes)
    }
}
