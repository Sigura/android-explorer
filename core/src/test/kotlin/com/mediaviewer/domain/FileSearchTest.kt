package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSearchTest {
    private fun name(p: String, regex: Boolean = false, case: Boolean = false) = FileSearch.nameRegex(p, regex, case)!!

    @Test fun wildcardsMatchTheWholeName() {
        val re = name("*.cpp; *.h")
        assertTrue(re.containsMatchIn("main.cpp"))
        assertTrue(re.containsMatchIn("Main.CPP"))
        assertTrue(re.containsMatchIn("util.h"))
        assertFalse(re.containsMatchIn("main.cpp.bak"))
        assertFalse(re.containsMatchIn("util.hpp"))
        assertTrue(name("report_??.txt").containsMatchIn("report_01.txt"))
        assertFalse(name("report_??.txt").containsMatchIn("report_1.txt"))
    }

    @Test fun aWordAloneIsFoundAnywhere() {
        assertTrue(name("report").containsMatchIn("old_Report.txt"))
        assertFalse(name("report", case = true).containsMatchIn("old_Report.txt"))
    }

    @Test fun wildcardSpecialCharactersAreLiteral() {
        val re = name("a+b (1).txt")
        assertTrue(re.containsMatchIn("a+b (1).txt"))
        assertFalse(re.containsMatchIn("aab 1.txt"))
        assertTrue(name("[draft]*").containsMatchIn("[draft] plan.md"))
    }

    @Test fun folderFilterPlainTextOrRegex() {
        val files = listOf("IMG_0012.jpg", "a.b.txt", "axb.txt", "Notes.md").map { FileEntry("/f/$it", it, MediaType.IMAGE, 1, 0) }
        fun keep(text: String, regex: Boolean) = FileSearch.keepNames(files, FileSearch.contentRegex(text, regex, matchCase = false, wholeWord = false)!!).map { it.name }
        assertEquals(listOf("a.b.txt"), keep("a.b", regex = false))
        assertEquals(listOf("a.b.txt", "axb.txt"), keep("a.b", regex = true))
        assertEquals(listOf("IMG_0012.jpg"), keep("^img_\\d+\\.jpg$", regex = true))
        assertEquals(listOf("Notes.md"), keep("NOTES", regex = false))
    }

    @Test fun cyrillicIgnoresCase() {
        assertTrue(name("отчёт*").containsMatchIn("ОТЧЁТ 2024.docx"))
        assertTrue(FileSearch.contentRegex("привет", regex = false, matchCase = false, wholeWord = false)!!.containsMatchIn("ПРИВЕТ мир"))
    }

    @Test fun regexIsFoundAnywhereUnlessAnchored() {
        assertTrue(name("\\.(cpp|h)$", regex = true).containsMatchIn("x.h"))
        assertFalse(name("^main", regex = true).containsMatchIn("not_main.c"))
    }

    @Test fun emptyPatternsAreNull() {
        assertNull(FileSearch.nameRegex("  ", false, false))
        assertNull(FileSearch.nameRegex(" ; ,", false, false))
        assertNull(FileSearch.contentRegex("", true, false, false))
    }

    @Test fun badRegexNamesTheField() {
        val p = FileSearch.problem(SearchQuery(exclude = "(", nameRegex = true))
        assertEquals(FileSearch.Field.EXCLUDE, p?.first)
        assertEquals(FileSearch.Field.CONTENT, FileSearch.problem(SearchQuery(content = "[a", contentRegex = true))?.first)
        // The same text is fine as wildcards or plain text.
        assertNull(FileSearch.problem(SearchQuery(name = "(", exclude = "(", content = "[a")))
    }

    @Test fun wholeWord() {
        val re = FileSearch.contentRegex("cat", regex = false, matchCase = false, wholeWord = true)!!
        assertTrue(re.containsMatchIn("a cat."))
        assertFalse(re.containsMatchIn("concatenate"))
        assertFalse(re.containsMatchIn("cat_1"))
        // A plain query is literal even with whole words.
        assertTrue(FileSearch.contentRegex("a.b", regex = false, matchCase = false, wholeWord = true)!!.containsMatchIn("x a.b y"))
        assertFalse(FileSearch.contentRegex("a.b", regex = false, matchCase = false, wholeWord = true)!!.containsMatchIn("x axb y"))
    }

    @Test fun matchLinesNumbersAndCounts() {
        val text = "one\nfoo two\nthree\r\n  foo foo four\nfive foo\n"
        val hits = FileSearch.matchLines(text, FileSearch.contentRegex("foo", false, false, false)!!, shown = 2)!!
        assertEquals(3, hits.lineCount)
        assertEquals(listOf(2, 4), hits.lines.map { it.line })
        assertEquals("foo two", hits.lines[0].text)
        assertEquals(listOf(0..2), hits.lines[0].ranges)
        // Leading spaces are trimmed; both matches on the line are marked; the column is in the line itself.
        assertEquals("foo foo four", hits.lines[1].text)
        assertEquals(listOf(0..2, 4..6), hits.lines[1].ranges)
        assertEquals(2, hits.lines[1].column)
        assertEquals("foo", hits.lines[1].matched)
        assertNull(FileSearch.matchLines(text, FileSearch.contentRegex("bar", false, false, false)!!))
    }

    @Test fun matchedTextIsWhatTheRegexFound() {
        val hits = FileSearch.matchLines("let x = Value42;", FileSearch.contentRegex("value\\d+", true, false, false)!!)!!
        assertEquals("Value42", hits.lines[0].matched)
        assertEquals(8, hits.lines[0].column)
    }

    @Test fun longLinesAreClipped() {
        val line = "x".repeat(500) + "needle" + "y".repeat(500)
        val hit = FileSearch.matchLines(line, FileSearch.contentRegex("needle", false, false, false)!!)!!.lines[0]
        assertTrue(hit.text.startsWith("…"))
        assertTrue(hit.text.endsWith("…"))
        assertTrue(hit.text.length <= FileSearch.SNIPPET + 2)
        val r = hit.ranges.single()
        assertEquals("needle", hit.text.substring(r.first, r.last + 1))
        assertEquals(500, hit.column)
    }

    @Test fun emptyMatchesEnd() {
        val hits = FileSearch.matchLines("a\nb\n", FileSearch.contentRegex("^", true, false, false)!!)
        // Java's MULTILINE `^` doesn't match after the final line break.
        assertNotNull(hits)
        assertEquals(2, hits!!.lineCount)
    }

    @Test fun outermostRoots() {
        assertEquals(
            listOf("/s/0", "/s/1"),
            FileSearch.outermost(listOf("/s/0/Download", "/s/0", "/s/1/", "/s/0", "/s/0/a/b")),
        )
        assertEquals(listOf("/s/0", "/s/00"), FileSearch.outermost(listOf("/s/0", "/s/00")))
    }

    @Test fun prefsKeepTheLatestFirst() {
        val a = SearchQuery(name = "a", locations = listOf("/x"))
        val b = SearchQuery(name = "b", locations = listOf("/y", "/x"))
        val p = SearchPrefs().after(a).after(b).after(a)
        assertEquals(a, p.last)
        assertEquals(listOf(a, b), p.history)
        assertEquals(listOf("/x", "/y"), p.folders)
    }
}
