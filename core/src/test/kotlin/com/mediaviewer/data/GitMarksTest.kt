package com.mediaviewer.data

import com.mediaviewer.data.fs.GitMark
import com.mediaviewer.data.fs.GitMarks
import org.junit.Assert.assertEquals
import org.junit.Test

// The outputs are git 2.43's, from a repository made for the test: src/deep/b.kt changed, old.txt renamed to new.txt,
// notes/ and two files untracked, build/ and *.log ignored.
class GitMarksTest {
    private val top = "R  new.txt\u0000old.txt\u0000 M src/deep/b.kt\u0000?? notes/\u0000?? scratch.txt\u0000?? sp ace.txt\u0000" +
        "!! build/\u0000!! src/x.log\u0000"

    @Test fun marksTheTopFolder() {
        assertEquals(
            mapOf(
                "new.txt" to GitMark.CHANGED,
                "src" to GitMark.CHANGED,
                "notes" to GitMark.UNTRACKED,
                "scratch.txt" to GitMark.UNTRACKED,
                "sp ace.txt" to GitMark.UNTRACKED,
                "build" to GitMark.IGNORED,
            ),
            GitMarks.parse(top, ""),
        )
    }

    @Test fun marksASubfolder() {
        assertEquals(
            mapOf("deep" to GitMark.CHANGED, "x.log" to GitMark.IGNORED),
            GitMarks.parse(" M src/deep/b.kt\u0000!! src/x.log\u0000", "src/"),
        )
    }

    @Test fun aFolderTakesItsStrongestMark() {
        val out = "?? a/new.txt\u0000 M a/old.txt\u0000!! a/tmp/\u0000?? b/c/\u0000"
        assertEquals(mapOf("a" to GitMark.CHANGED, "b" to GitMark.UNTRACKED), GitMarks.parse(out, ""))
    }

    @Test fun cleanOrOutsideMarksNothing() {
        assertEquals(emptyMap<String, GitMark>(), GitMarks.parse("", ""))
        assertEquals(emptyMap<String, GitMark>(), GitMarks.parse("?? other/x\u0000", "src/"))
    }

    @Test fun summaryCountsStrongestFirst() {
        assertEquals("", GitMarks.summary(emptyList()))
        assertEquals(
            "git: 1 changed, 2 untracked, 1 ignored",
            GitMarks.summary(listOf(GitMark.UNTRACKED, GitMark.IGNORED, GitMark.CHANGED, GitMark.UNTRACKED)),
        )
    }
}
