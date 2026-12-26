package com.mediaviewer.data

import com.mediaviewer.data.fs.FileFinder
import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.SearchKind
import com.mediaviewer.domain.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileFinderTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File

    private val finder = FileFinder(
        lister = { FileFinder.listLocal(it) },
        reader = { e -> (TextFile.load(File(e.path), Charsets.ISO_8859_1, TextDecode.cyrillicDetector) as? TextFile.Load.Ok)?.doc?.text },
    )

    private fun file(rel: String, text: String = "") = File(root, rel).apply { parentFile.mkdirs(); writeText(text) }

    @Before fun tree() {
        root = tmp.newFolder("r")
        file("b10.txt", "nothing here")
        file("b2.txt", "one\nneedle two\n")
        file("sub/a.txt", "needle")
        file("sub/deep/c.md", "x\ny\nneedle")
        file("sub/pic.jpg")
        file(".hidden/needle.txt", "needle")
        file("build/needle.txt", "needle")
        file("aa/needle.txt", "no")
    }

    private fun run(q: SearchQuery, roots: List<String> = listOf(root.path), limit: Int = FileFinder.LIMIT) =
        runBlocking { finder.run(roots, q, limit).toList() }

    private fun names(u: List<FileFinder.Update>) = u.flatMap { it.hits }.map { it.entry.path.removePrefix(root.path + "/") }

    @Test fun depthFirstFilesBeforeSubfoldersInNaturalOrder() {
        val u = run(SearchQuery(name = "*.txt"))
        assertEquals(listOf("b2.txt", "b10.txt", "aa/needle.txt", "build/needle.txt", "sub/a.txt"), names(u))
        assertTrue(u.last().done)
        assertFalse(u.last().limited)
    }

    @Test fun hiddenOnlyWhenAsked() {
        assertFalse(names(run(SearchQuery(name = "needle"))).any { it.startsWith(".hidden") })
        assertTrue(".hidden/needle.txt" in names(run(SearchQuery(name = "needle", hidden = true))))
    }

    @Test fun skippedFolderIsNotSearched() {
        assertEquals(listOf("aa/needle.txt"), names(run(SearchQuery(name = "needle", exclude = "build"))))
    }

    @Test fun aPatternTooDeepForALongLineSkipsThatFileAndGoesOn() {
        file("min.js", "ab".repeat(1_000_000))
        file("x.txt", "c")
        val hits = run(SearchQuery(content = "(a|b)*c", contentRegex = true)).flatMap { it.hits }
        assertEquals(listOf("x.txt"), hits.map { it.entry.name })
    }

    @Test fun contentFindsTextFilesWithTheirLinesAndNeverFolders() {
        val hits = run(SearchQuery(content = "needle")).flatMap { it.hits }
        assertEquals(listOf("b2.txt", "build/needle.txt", "sub/a.txt", "sub/deep/c.md"), hits.map { it.entry.path.removePrefix(root.path + "/") })
        assertEquals(2, hits[0].content!!.lines.single().line)
        assertEquals(3, hits[3].content!!.lines.single().line)
    }

    @Test fun foldersByType() {
        assertEquals(listOf("aa", "build", "sub", "sub/deep"), names(run(SearchQuery(kinds = setOf(SearchKind.FOLDER)))))
    }

    @Test fun noSubfolders() {
        assertEquals(listOf("b2.txt", "b10.txt"), names(run(SearchQuery(name = "*.txt", subfolders = false))))
    }

    @Test fun stopsAtTheLimit() {
        val u = run(SearchQuery(name = "*.txt"), limit = 2)
        assertEquals(listOf("b2.txt", "b10.txt"), names(u))
        assertTrue(u.last().done && u.last().limited)
    }

    @Test fun aFolderInsideAnotherRootIsSearchedOnce() {
        assertEquals(listOf("sub/a.txt"), names(run(SearchQuery(name = "a.txt"), listOf(File(root, "sub").path, root.path))))
    }
}
