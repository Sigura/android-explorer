package com.mediaviewer.data

import com.mediaviewer.data.pdf.PdfGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PdfGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun markers(files: File) = File(files, "pdf_guard").listFiles { f -> f.name.endsWith(".open") }.orEmpty().toList()

    @Test fun aCallThatReturnsLeavesNoMarker() {
        val files = tmp.newFolder("files")
        val pdf = tmp.newFile("a.pdf").apply { writeText("%PDF-1.4") }
        PdfGuard.init(files)
        val seen = PdfGuard.guard(pdf.path) { markers(files).map { it.readText() } }
        assertEquals(listOf(pdf.path), seen)
        assertTrue(markers(files).isEmpty())
        // An exception is not a crash either.
        runCatching { PdfGuard.guard(pdf.path) { throw IllegalStateException("bad page") } }
        assertTrue(markers(files).isEmpty())
        PdfGuard.init(files)
        assertFalse(PdfGuard.isCrashed(pdf))
    }

    @Test fun aMarkerLeftByAKilledProcessMarksTheFileUntilItChangesOrIsForgotten() {
        val files = tmp.newFolder("files")
        val pdf = tmp.newFile("b.pdf").apply { writeText("%PDF-1.4 broken") }
        // The process died inside a native call: its marker is still there at the next start.
        File(files, "pdf_guard").mkdirs()
        File(files, "pdf_guard/7-123.open").writeText(pdf.path)
        PdfGuard.init(files)
        assertTrue(PdfGuard.isCrashed(pdf))
        assertTrue(markers(files).isEmpty())
        // Kept across starts.
        PdfGuard.init(files)
        assertTrue(PdfGuard.isCrashed(pdf))
        // Try again.
        PdfGuard.forget(pdf)
        assertFalse(PdfGuard.isCrashed(pdf))
        PdfGuard.init(files)
        assertFalse(PdfGuard.isCrashed(pdf))
    }

    @Test fun aChangedFileIsTriedAgain() {
        val files = tmp.newFolder("files")
        val pdf = tmp.newFile("c.pdf").apply { writeText("%PDF-1.4 broken") }
        File(files, "pdf_guard").mkdirs()
        File(files, "pdf_guard/1-1.open").writeText(pdf.path)
        PdfGuard.init(files)
        assertTrue(PdfGuard.isCrashed(pdf))
        pdf.writeText("%PDF-1.7 fixed and longer")
        assertFalse(PdfGuard.isCrashed(pdf))
    }

    @Test fun withSeveralFilesOpenEachIsListedOnlyAtASecondCrash() {
        val files = tmp.newFolder("files")
        val a = tmp.newFile("d.pdf").apply { writeText("%PDF a") }
        val b = tmp.newFile("e.pdf").apply { writeText("%PDF b") }
        val c = tmp.newFile("f.pdf").apply { writeText("%PDF c") }
        File(files, "pdf_guard").mkdirs()
        File(files, "pdf_guard/1-1.open").writeText(a.path)
        File(files, "pdf_guard/2-1.open").writeText(b.path)
        PdfGuard.init(files)
        assertFalse(PdfGuard.isCrashed(a))
        assertFalse(PdfGuard.isCrashed(b))
        // The next crash has a and c open: a was open both times.
        File(files, "pdf_guard/3-2.open").writeText(a.path)
        File(files, "pdf_guard/4-2.open").writeText(c.path)
        PdfGuard.init(files)
        assertTrue(PdfGuard.isCrashed(a))
        assertFalse(PdfGuard.isCrashed(b))
        assertFalse(PdfGuard.isCrashed(c))
    }

    @Test fun aProcessThatWasKilledNotCrashedBlamesNothing() {
        val files = tmp.newFolder("files")
        val pdf = tmp.newFile("g.pdf").apply { writeText("%PDF g") }
        File(files, "pdf_guard").mkdirs()
        File(files, "pdf_guard/1-1.open").writeText(pdf.path)
        PdfGuard.init(files, lastExitNativeCrash = false)
        assertFalse(PdfGuard.isCrashed(pdf))
        assertTrue(markers(files).isEmpty())
    }
}
