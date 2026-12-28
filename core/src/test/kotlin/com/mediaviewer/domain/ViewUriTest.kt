package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewUriTest {
    @Test
    fun fileUrisAreTheirPath() {
        assertEquals(listOf("/storage/emulated/0/DCIM/a b.jpg"), ViewUri.candidates("file", null, "/storage/emulated/0/DCIM/a b.jpg", null))
        assertEquals(emptyList<String>(), ViewUri.candidates("http", "example.org", "/a.jpg", null))
    }

    @Test
    fun externalStorageDocumentIds() {
        val docs = ViewUri.EXTERNAL_STORAGE_DOCS
        assertEquals(listOf("/storage/emulated/0/DCIM/Camera/a.jpg"), ViewUri.candidates("content", docs, "/document/primary:DCIM/Camera/a.jpg", "primary:DCIM/Camera/a.jpg"))
        assertEquals(listOf("/storage/1A2B-3C4D/Movies/b.mp4"), ViewUri.candidates("content", docs, "/document/1A2B-3C4D:Movies/b.mp4", "1A2B-3C4D:Movies/b.mp4"))
        assertEquals(listOf("/storage/emulated/0/Documents/c.pdf"), ViewUri.candidates("content", docs, "/document/home:c.pdf", "home:c.pdf"))
    }

    @Test
    fun downloadsRawIds() {
        assertEquals(
            listOf("/storage/emulated/0/Download/a.pdf"),
            ViewUri.candidates("content", "com.android.providers.downloads.documents", "/document/raw:/storage/emulated/0/Download/a.pdf", "raw:/storage/emulated/0/Download/a.pdf"),
        )
    }

    @Test
    fun fileProviderPaths() {
        assertEquals(listOf("/storage/emulated/0/DCIM/a.jpg"), ViewUri.candidates("content", "com.example.files", "/root/storage/emulated/0/DCIM/a.jpg", null))
        assertEquals(listOf("/storage/emulated/0/Pictures/x.png"), ViewUri.candidates("content", "com.example.provider", "/external_files/Pictures/x.png", null))
        assertEquals(emptyList<String>(), ViewUri.candidates("content", "media", "/external/images/media/42", null))
    }
}
