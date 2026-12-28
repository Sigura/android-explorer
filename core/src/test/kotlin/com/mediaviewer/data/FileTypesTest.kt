package com.mediaviewer.data

import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import org.junit.Assert.assertEquals
import org.junit.Test

class FileTypesTest {
    @Test fun otherFilesGetPreciseMime() {
        assertEquals("application/pdf", FileTypes.mimeType("Book.PDF", MediaType.OTHER))
        assertEquals("audio/mpeg", FileTypes.mimeType("01 - Intro.mp3", MediaType.OTHER))
        assertEquals("text/csv", FileTypes.mimeType("data.csv", MediaType.OTHER))
        assertEquals("application/vnd.android.package-archive", FileTypes.mimeType("app.apk", MediaType.OTHER))
        assertEquals("*/*", FileTypes.mimeType("unknown.xyz", MediaType.OTHER))
        assertEquals("*/*", FileTypes.mimeType("README", MediaType.OTHER))
    }

    @Test fun mediaMimeUnchanged() {
        assertEquals("video/x-matroska", FileTypes.mimeType("a.mkv", MediaType.VIDEO))
        assertEquals("image/gif", FileTypes.mimeType("a.gif", MediaType.ANIMATED))
    }

    @Test fun audiobooksAreAudio() {
        assertEquals(OtherKind.AUDIO, FileTypes.byExtension("Book 01.m4b")?.other)
        val noExt = java.io.File.createTempFile("book", "").apply {
            deleteOnExit()
            writeBytes(byteArrayOf(0, 0, 0, 0x20) + "ftypM4B ".toByteArray() + ByteArray(40))
        }
        assertEquals(OtherKind.AUDIO, FileTypes.detect(noExt).other)
    }

    @Test fun booksAndOfficeDocuments() {
        for (n in listOf("a.epub", "b.FB2", "c.fb2.zip", "d.cbz", "e.djvu")) {
            assertEquals(n, com.mediaviewer.domain.model.OtherKind.BOOK, FileTypes.byExtension(n)?.other)
        }
        for (n in listOf("a.xlsx", "b.ods", "c.pptx", "d.odp", "e.docx")) {
            assertEquals(n, com.mediaviewer.domain.model.OtherKind.DOCUMENT, FileTypes.byExtension(n)?.other)
        }
        assertEquals("a plain zip stays an archive", com.mediaviewer.domain.model.OtherKind.ARCHIVE, FileTypes.byExtension("photos.zip")?.other)
        assertEquals(com.mediaviewer.domain.model.OtherKind.VECTOR, FileTypes.byExtension("logo.SVG")?.other)
        assertEquals(com.mediaviewer.domain.model.OtherKind.VECTOR, FileTypes.byExtension("map.svgz")?.other)
    }

    @Test fun recheckFindsWhatTheExtensionHid() {
        fun file(ext: String, bytes: ByteArray) = java.io.File.createTempFile("misnamed", ".$ext").apply {
            deleteOnExit()
            writeBytes(bytes)
        }
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(40)
        val zip = "PK".toByteArray() + byteArrayOf(3, 4) + ByteArray(40)
        val txt = file("txt", jpeg)
        assertEquals(MediaType.IMAGE, FileTypes.recheck(txt, FileTypes.byExtension(txt.name)!!)?.type)
        val jpg = file("jpg", zip)
        assertEquals(OtherKind.ARCHIVE, FileTypes.recheck(jpg, FileTypes.byExtension(jpg.name)!!)?.other)
        // A JPEG that only failed to decode, an EPUB (a ZIP inside), a GIF named .png: their types stay.
        assertEquals(null, FileTypes.recheck(file("jpg", jpeg), FileTypes.Kind(MediaType.IMAGE)))
        val epub = file("epub", zip)
        assertEquals(null, FileTypes.recheck(epub, FileTypes.byExtension(epub.name)!!))
        assertEquals(null, FileTypes.recheck(file("png", "GIF89a".toByteArray() + ByteArray(40)), FileTypes.Kind(MediaType.IMAGE)))
        // Text inside says nothing new.
        assertEquals(null, FileTypes.recheck(file("jpg", "<html>".toByteArray()), FileTypes.Kind(MediaType.IMAGE)))
    }

    @Test fun fontsByNameAndByContent() {
        assertEquals(OtherKind.FONT, FileTypes.byExtension("Inter.TTF")?.other)
        assertEquals(OtherKind.FONT, FileTypes.byExtension("SourceSans.otf")?.other)
        assertEquals("font/otf", FileTypes.mimeType("SourceSans.otf", MediaType.OTHER))
        fun noExt(bytes: ByteArray) = java.io.File.createTempFile("font", "").apply {
            deleteOnExit()
            writeBytes(bytes + ByteArray(40))
        }
        assertEquals(OtherKind.FONT, FileTypes.detect(noExt(byteArrayOf(0, 1, 0, 0))).other)
        assertEquals(OtherKind.FONT, FileTypes.detect(noExt("OTTO".toByteArray())).other)
        assertEquals(OtherKind.FONT, FileTypes.detect(noExt("ttcf".toByteArray())).other)
    }
}
