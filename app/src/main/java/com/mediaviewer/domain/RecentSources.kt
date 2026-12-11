package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry

/**
 * Who made a recent file (todo §12.3): rules in a table the user can edit, first match wins. A rule
 * is one line, `package | <pattern> | <source> | mine|apps` or `path | <pattern> | <source> | mine|apps`;
 * `#` starts a comment. `package` matches the file's owner package (MediaStore `OWNER_PACKAGE_NAME`,
 * API 29+): exactly, or as a prefix when it ends with `*`, or any package for a lone `*`. `path`
 * matches the start of the file's folder relative to its storage volume, ignoring case, with `*`
 * for one folder name. A source of `*` takes the matched package, or the folder the first `*` matched.
 */
object RecentSources {
    enum class Group { MINE, APPS }
    enum class Match { PACKAGE, PATH }

    data class Rule(val match: Match, val pattern: String, val source: String, val group: Group)

    data class Source(val name: String, val group: Group)

    /** [errors]: one message per wrong line, `line <n>: <why>`. */
    data class Parsed(val rules: List<Rule>, val errors: List<String>)

    val UNKNOWN = Source("Unknown", Group.APPS)

    // Which package writes where is an assumption until checked on devices (todo §12.3, verify).
    val DEFAULT_TABLE = """
        # kind | pattern | source | mine or apps — first match wins
        package | com.mediaviewer | This app | mine
        package | org.telegram.messenger* | Telegram | apps
        package | org.thunderdog.challegram | Telegram | apps
        package | com.whatsapp* | WhatsApp | apps
        package | org.thoughtcrime.securesms | Signal | apps
        package | com.viber.voip | Viber | apps
        package | com.facebook.orca | Messenger | apps
        package | com.discord | Discord | apps
        package | com.vkontakte.android | VK | apps
        package | com.tencent.mm | WeChat | apps
        package | jp.naver.line.android | LINE | apps
        path | Telegram/ | Telegram | apps
        path | */Telegram/ | Telegram | apps
        path | Android/media/org.telegram.messenger/ | Telegram | apps
        path | WhatsApp/ | WhatsApp | apps
        path | Android/media/com.whatsapp/ | WhatsApp | apps
        path | Android/media/com.whatsapp.w4b/ | WhatsApp | apps
        path | */Signal/ | Signal | apps
        path | Viber/ | Viber | apps
        path | */Viber/ | Viber | apps
        # An MCP server has no standard folder: add the one yours writes to, e.g.
        # path | Documents/mcp/ | MCP | apps
        path | DCIM/Screenshots/ | Screenshots | mine
        path | Pictures/Screenshots/ | Screenshots | mine
        path | DCIM/Screen recordings/ | Screen recordings | mine
        path | Movies/Screen recordings/ | Screen recordings | mine
        package | com.android.systemui | Screen recordings | mine
        path | DCIM/ | Camera | mine
        path | Recordings/ | Recordings | mine
        path | Music/Recordings/ | Recordings | mine
        path | Sounds/ | Recordings | mine
        path | Download/ | Downloads | mine
        path | Downloads/ | Downloads | mine
        path | Android/media/*/ | * | apps
        package | * | * | apps
    """.trimIndent()

    fun parse(text: String): Parsed {
        val rules = ArrayList<Rule>()
        val errors = ArrayList<String>()
        text.lines().forEachIndexed { i, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val parts = line.split('|').map { it.trim() }
            val error = when {
                parts.size != 4 -> "needs 4 parts separated by |"
                parts[0].lowercase() !in KINDS -> "starts with package or path"
                parts[1].isEmpty() -> "no pattern"
                parts[2].isEmpty() -> "no source name"
                parts[3].lowercase() !in GROUPS -> "ends with mine or apps"
                else -> null
            }
            if (error != null) {
                errors += "line ${i + 1}: $error"
                return@forEachIndexed
            }
            rules += Rule(KINDS.getValue(parts[0].lowercase()), parts[1], parts[2], GROUPS.getValue(parts[3].lowercase()))
        }
        return Parsed(rules, errors)
    }

    private val KINDS = mapOf("package" to Match.PACKAGE, "path" to Match.PATH)
    private val GROUPS = mapOf("mine" to Group.MINE, "apps" to Group.APPS)

    /** The rules of [text], or of the default table when it has none that parse. */
    fun rulesOf(text: String): List<Rule> = parse(text).rules.ifEmpty { parse(DEFAULT_TABLE).rules }

    /**
     * [folder]: the file's folder relative to its volume (see [relativeFolder]); [owner]: its owner
     * package, null or empty when unknown.
     */
    fun classify(folder: String, owner: String?, rules: List<Rule>): Source {
        val segments = folder.split('/').filter { it.isNotEmpty() }
        for (r in rules) {
            val captured = when (r.match) {
                Match.PACKAGE -> owner?.takeIf { it.isNotEmpty() && packageMatches(r.pattern, it) }
                Match.PATH -> pathMatch(r.pattern, segments)
            } ?: continue
            return Source(if (r.source == "*") captured else r.source, r.group)
        }
        return UNKNOWN
    }

    private fun packageMatches(pattern: String, pkg: String): Boolean = when {
        pattern == "*" -> true
        pattern.endsWith("*") -> pkg.startsWith(pattern.dropLast(1))
        else -> pkg == pattern
    }

    /** What the first `*` matched (the pattern itself without one), or null when [pattern] doesn't match. */
    private fun pathMatch(pattern: String, segments: List<String>): String? {
        val want = pattern.split('/').filter { it.isNotEmpty() }
        if (want.isEmpty() || want.size > segments.size) return null
        var captured: String? = null
        for (i in want.indices) {
            when {
                want[i] == "*" -> if (captured == null) captured = segments[i]
                !want[i].equals(segments[i], ignoreCase = true) -> return null
            }
        }
        return captured ?: pattern
    }

    /**
     * The folder of [path] relative to the volume it is on, `DCIM/Camera/` for
     * `/storage/emulated/0/DCIM/Camera/a.jpg`; "" for a file at a volume's root. The longest of
     * [roots] that holds it; on none, the folder without its leading `/`.
     */
    fun relativeFolder(path: String, roots: List<String>): String {
        val parent = path.substringBeforeLast('/', "")
        val root = roots.map { it.trimEnd('/') }.filter { parent == it || parent.startsWith("$it/") }.maxByOrNull { it.length }
        val rest = (if (root != null) parent.removePrefix(root) else parent).trim('/')
        return if (rest.isEmpty()) "" else "$rest/"
    }

    /**
     * The deepest folder that holds all [files], `/storage/emulated/0/DCIM/Camera` for a camera
     * source: the real folder a source folder stands for. Null when it would be a volume root (of
     * [roots]), above one, or the file-system root, e.g. files on two volumes.
     */
    fun commonFolder(files: List<String>, roots: List<String>): String? {
        if (files.isEmpty()) return null
        var common = files[0].substringBeforeLast('/', "")
        for (f in files) {
            val parent = f.substringBeforeLast('/', "")
            while (parent != common && !parent.startsWith("$common/")) {
                if (common.isEmpty()) return null
                common = common.substringBeforeLast('/', "")
            }
        }
        return common.takeUnless { c -> c.isEmpty() || roots.any { r -> r.trimEnd('/').let { it == c || it.startsWith("$c/") } } }
    }

    /** What changed from [old] to [new] by path: entries new or different, and the paths gone. */
    fun changes(old: List<FileEntry>, new: List<FileEntry>): Pair<List<FileEntry>, List<String>> {
        val before = old.associateBy { it.path }
        val after = new.mapTo(HashSet()) { it.path }
        return new.filter { before[it.path] != it } to old.map { it.path }.filter { it !in after }
    }

    /** A file in or under a dot folder, or a dot file: left out, as in folder listings. */
    fun isHidden(path: String): Boolean = path.split('/').any { it.startsWith('.') && it != "." && it != ".." }

    /**
     * Per group, the first [limit] of [newestFirst] that [keep] accepts. [keep] (a file check) is
     * asked only while the item's group still has room, and the walk stops once every group is
     * full. Groups without items are left out.
     */
    fun <T> pick(newestFirst: Sequence<T>, groupOf: (T) -> Group, keep: (T) -> Boolean, limit: Int): Map<Group, List<T>> {
        val out = LinkedHashMap<Group, MutableList<T>>()
        var full = 0
        for (item in newestFirst) {
            val list = out.getOrPut(groupOf(item)) { ArrayList() }
            if (list.size >= limit || !keep(item)) continue
            list += item
            if (list.size == limit && ++full == Group.entries.size) break
        }
        return out.filterValues { it.isNotEmpty() }
    }

    /** How long ago [then] was, for the home screen cards: "just now", "5 min ago", "3 h ago", "2 days ago". */
    fun age(now: Long, then: Long): String {
        val min = (now - then).coerceAtLeast(0) / 60_000
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            min < 24 * 60 -> "${min / 60} h ago"
            min < 2 * 24 * 60 -> "yesterday"
            else -> "${min / (24 * 60)} days ago"
        }
    }

    /** The sources of [newestFirst], each once, in the order of their newest item. */
    fun <T> sourcesInOrder(newestFirst: List<T>, sourceOf: (T) -> String): List<String> =
        newestFirst.mapTo(LinkedHashSet(), sourceOf).toList()
}

/**
 * The virtual folders of recent files (todo §12.1): `recent://mine`, `recent://apps`, and one per
 * source below its group, `recent://mine/Camera`. A `/` in a source name becomes `_`.
 */
object RecentPaths {
    const val SCHEME = "recent://"

    fun isRecent(path: String?): Boolean = path != null && path.startsWith(SCHEME)

    fun of(group: RecentSources.Group): String = SCHEME + group.name.lowercase()

    fun of(group: RecentSources.Group, source: String): String = of(group) + "/" + source.replace('/', '_')

    fun groupOf(path: String): RecentSources.Group? {
        if (!isRecent(path)) return null
        val name = path.removePrefix(SCHEME).substringBefore('/')
        return RecentSources.Group.entries.firstOrNull { it.name.lowercase() == name }
    }

    /** The source of a source folder; null for a group or another path. */
    fun sourceOf(path: String): String? {
        if (groupOf(path) == null) return null
        return path.removePrefix(SCHEME).substringAfter('/', "").ifEmpty { null }
    }

    /** A source folder's group; null for a group (its parent is the home screen). */
    fun parent(path: String): String? = if (sourceOf(path) != null) groupOf(path)?.let(::of) else null
}
