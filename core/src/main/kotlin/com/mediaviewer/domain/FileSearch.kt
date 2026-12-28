package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** File types *Search files* can be narrowed to; none picked = any. */
enum class SearchKind(val label: String) {
    FOLDER("Folders"), TEXT("Text & code"), IMAGE("Images"), VIDEO("Videos"), AUDIO("Audio");

    fun matches(e: FileEntry): Boolean = when (this) {
        FOLDER -> e.isFolder
        TEXT -> e.type == MediaType.OTHER && (e.other == OtherKind.TEXT || e.other == OtherKind.CODE)
        IMAGE -> e.type == MediaType.IMAGE || e.type == MediaType.ANIMATED
        VIDEO -> e.type == MediaType.VIDEO
        AUDIO -> e.type == MediaType.OTHER && e.other == OtherKind.AUDIO
    }
}

/** What *Search files* looks for (README §2, "Search files"). */
data class SearchQuery(
    val name: String = "",
    val exclude: String = "",
    /** [name] and [exclude] are regular expressions; otherwise wildcards. */
    val nameRegex: Boolean = false,
    val nameCase: Boolean = false,
    val kinds: Set<SearchKind> = emptySet(),
    val content: String = "",
    val contentRegex: Boolean = false,
    val contentCase: Boolean = false,
    val wholeWord: Boolean = false,
    val subfolders: Boolean = true,
    val hidden: Boolean = false,
    /** Folders to search in; empty = every storage volume. */
    val locations: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = name.isBlank() && content.isEmpty() && kinds.isEmpty()
}

/** The last search, the folders searched before and earlier searches, kept between visits. */
data class SearchPrefs(
    val last: SearchQuery = SearchQuery(),
    val folders: List<String> = emptyList(),
    val history: List<SearchQuery> = emptyList(),
) {
    /** [q] becomes the last search, first in [history], and its folders first in [folders]. */
    fun after(q: SearchQuery): SearchPrefs = SearchPrefs(
        last = q,
        folders = (q.locations + folders).distinct().take(MAX_FOLDERS),
        history = (listOf(q) + history.filter { it != q }).take(MAX_HISTORY),
    )

    companion object {
        const val MAX_FOLDERS = 20
        const val MAX_HISTORY = 10
    }
}

/** A line holding a match: [ranges] are the matches within [text], a clipped and trimmed copy of the line. */
data class LineHit(val line: Int, val text: String, val ranges: List<IntRange>, val column: Int, val matched: String)

/** Matching lines of a file: the first few, and how many lines match in all. */
data class ContentHits(val lines: List<LineHit>, val lineCount: Int)

/** Patterns of *Search files*. Pure Kotlin. */
object FileSearch {
    enum class Field { NAME, EXCLUDE, CONTENT }

    /** Lines kept per file, and the longest piece of a line shown. */
    const val SHOWN_LINES = 3
    const val SNIPPET = 160
    private const val BEFORE = 40

    /**
     * The name pattern, or null when [pattern] is empty. Wildcards: `*` any run, `?` one character,
     * several patterns split by `;` or `,`; a pattern with a wildcard must match the whole name,
     * one without matches anywhere in it (`report` finds `old_report.txt`). A regular expression
     * matches anywhere unless anchored. Throws [PatternSyntaxException] for a bad expression.
     */
    fun nameRegex(pattern: String, regex: Boolean, matchCase: Boolean): Regex? {
        val p = pattern.trim()
        if (p.isEmpty()) return null
        val source = if (regex) {
            p
        } else {
            val parts = p.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            parts.joinToString("|") { "(?:${wildcard(it)})" }
        }
        return compile(source, matchCase)
    }

    private fun wildcard(w: String): String {
        val whole = '*' in w || '?' in w
        val out = StringBuilder(if (whole) "^" else "")
        val literal = StringBuilder()
        fun flush() {
            if (literal.isNotEmpty()) out.append(Pattern.quote(literal.toString()))
            literal.clear()
        }
        for (c in w) {
            when (c) {
                '*' -> { flush(); out.append(".*") }
                '?' -> { flush(); out.append('.') }
                else -> literal.append(c)
            }
        }
        flush()
        if (whole) out.append('$')
        return out.toString()
    }

    /** The content pattern, or null when [text] is empty; whole words are bounded by non-letters and non-digits. */
    fun contentRegex(text: String, regex: Boolean, matchCase: Boolean, wholeWord: Boolean): Regex? {
        if (text.isEmpty()) return null
        val p = if (regex) text else Pattern.quote(text)
        val source = if (wholeWord) "(?<![\\p{L}\\p{N}_])(?:$p)(?![\\p{L}\\p{N}_])" else p
        return compile(source, matchCase, Pattern.MULTILINE)
    }

    /** The folder filter: the entries [re] finds a match in the name of (a [contentRegex]), in order. */
    fun keepNames(entries: List<FileEntry>, re: Regex): List<FileEntry> = entries.filter { re.containsMatchIn(it.name) }

    private fun compile(source: String, matchCase: Boolean, extra: Int = 0): Regex {
        val flags = extra or if (matchCase) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        return Pattern.compile(source, flags).toRegex()
    }

    /** The first field of [q] that doesn't compile, with the reason, for the form; null when all do. */
    fun problem(q: SearchQuery): Pair<Field, String>? {
        fun check(field: Field, make: () -> Unit): Pair<Field, String>? = try {
            make()
            null
        } catch (e: PatternSyntaxException) {
            field to (e.description ?: "Invalid pattern") + if (e.index >= 0) " at character ${e.index + 1}" else ""
        }
        return check(Field.NAME) { nameRegex(q.name, q.nameRegex, q.nameCase) }
            ?: check(Field.EXCLUDE) { nameRegex(q.exclude, q.nameRegex, q.nameCase) }
            ?: check(Field.CONTENT) { contentRegex(q.content, q.contentRegex, q.contentCase, q.wholeWord) }
    }

    /**
     * The lines of [text] that [re] matches: the first [shown] as [LineHit]s, and the number of
     * matching lines up to [TextSearch.LIMIT] matches. Null when nothing matches.
     */
    fun matchLines(text: String, re: Regex, shown: Int = SHOWN_LINES): ContentHits? {
        val out = ArrayList<LineHit>()
        var lineCount = 0
        var lastLine = -1
        var lineNo = 0
        var lineStart = 0
        var scanned = 0
        var matches = 0
        val m = re.toPattern().matcher(text)
        var from = 0
        while (from <= text.length && m.find(from)) {
            val start = m.start()
            while (true) {
                val nl = text.indexOf('\n', scanned)
                if (nl < 0 || nl >= start) break
                lineNo++
                lineStart = nl + 1
                scanned = nl + 1
            }
            if (lineNo != lastLine) {
                lineCount++
                lastLine = lineNo
                if (out.size < shown) out += lineHit(text, lineNo, lineStart, m.start(), m.end(), re)
            }
            if (++matches >= TextSearch.LIMIT) break
            // An empty match (`^`, `a*`) moves on by one so the search ends.
            from = if (m.end() > start) m.end() else start + 1
        }
        return if (lineCount == 0) null else ContentHits(out, lineCount)
    }

    private fun lineHit(text: String, lineNo: Int, lineStart: Int, start: Int, end: Int, re: Regex): LineHit {
        var lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        if (lineEnd > lineStart && text[lineEnd - 1] == '\r') lineEnd--
        var from = maxOf(lineStart, start - BEFORE)
        while (from < start && text[from].isWhitespace()) from++
        val to = minOf(lineEnd, maxOf(from + SNIPPET, minOf(end, lineEnd)))
        // Only indentation before [from]: nothing was cut off.
        val lead = if ((lineStart until from).any { !text[it].isWhitespace() }) "…" else ""
        val tail = if (to < lineEnd) "…" else ""
        val piece = text.substring(from, to).trimEnd()
        val shown = lead + piece + tail
        val ranges = re.findAll(piece).filter { it.range.last >= it.range.first }
            .map { (it.range.first + lead.length)..(it.range.last + lead.length) }.toList()
        return LineHit(lineNo + 1, shown, ranges, start - lineStart, text.substring(start, minOf(end, lineEnd)))
    }

    /** [path] is [root] or inside it. */
    fun isUnder(path: String, root: String): Boolean =
        path == root || path.startsWith(if (root.endsWith('/')) root else "$root/")

    /** [roots] without those inside another one, so no folder is searched twice. */
    fun outermost(roots: List<String>): List<String> {
        val distinct = roots.map { if (it.length > 1) it.trimEnd('/') else it }.distinct()
        return distinct.filter { r -> distinct.none { o -> o != r && isUnder(r, o) } }
    }
}
