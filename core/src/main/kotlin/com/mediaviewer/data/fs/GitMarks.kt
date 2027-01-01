package com.mediaviewer.data.fs

/**
 * A folder entry's state in the git repository it is in (owner, 2027-01-02): only the exceptions are marked, so a
 * file that is committed and unchanged has none. A folder takes the strongest mark of what is inside it, but is
 * [IGNORED] only when git ignores the folder itself. The order is the strength, strongest first.
 */
enum class GitMark(val letter: String, val word: String) {
    CHANGED("M", "changed"),
    UNTRACKED("U", "untracked"),
    IGNORED("I", "ignored"),
}

/** Git marks of a folder's entries; null where there is no git (Android). */
fun interface GitStatusSource {
    /** The marks of [dir]'s entries by name; empty outside a repository, or when git fails or takes too long. Blocking. */
    fun marks(dir: String): Map<String, GitMark>
}

object GitMarks {
    /**
     * Marks by entry name from `git status --porcelain -z --ignored --untracked-files=normal -- .` run in a folder
     * that `git rev-parse --show-prefix` calls [prefix] (empty at the repository's top, else ending in `/`). Porcelain
     * paths are from the repository's top, whatever folder git runs in.
     */
    fun parse(porcelain: String, prefix: String): Map<String, GitMark> {
        val marks = HashMap<String, GitMark>()
        val fields = porcelain.split('\u0000')
        var i = 0
        while (i < fields.size) {
            val f = fields[i++]
            if (f.length < 4) continue
            val xy = f.substring(0, 2)
            // A rename or copy is followed by the path it came from, as a field of its own.
            if ('R' in xy || 'C' in xy) i++
            if (!f.startsWith(prefix, startIndex = 3)) continue
            val rest = f.substring(3 + prefix.length)
            val name = rest.substringBefore('/')
            if (name.isEmpty()) continue
            // An untracked or ignored folder as a whole ends in `/`.
            val itself = rest.length <= name.length + 1
            val mark = when (xy) {
                "??" -> GitMark.UNTRACKED
                "!!" -> if (itself) GitMark.IGNORED else continue
                else -> GitMark.CHANGED
            }
            val old = marks[name]
            if (old == null || mark < old) marks[name] = mark
        }
        return marks
    }

    /** The status line's words for [marks] of the entries shown: `git: 2 changed, 3 untracked`; empty without any. */
    fun summary(marks: Collection<GitMark>): String {
        if (marks.isEmpty()) return ""
        val counts = marks.groupingBy { it }.eachCount()
        return "git: " + GitMark.entries.mapNotNull { m -> counts[m]?.let { "$it ${m.word}" } }.joinToString(", ")
    }
}
