package com.mediaviewer.desktop

import com.mediaviewer.data.fs.TAG
import com.mediaviewer.platform.Log
import com.mediaviewer.ui.FileManagerChoice
import java.io.File
import java.io.IOException

/** An installed app, from its `.desktop` file (freedesktop Desktop Entry specification). */
data class DesktopApp(val id: String, val name: String, val exec: String, val mimeTypes: List<String>)

/** Which apps open which file types: `mimeapps.list` (freedesktop MIME Applications Associations). */
class MimeAssociations(
    val defaults: Map<String, List<String>> = emptyMap(),
    val added: Map<String, List<String>> = emptyMap(),
    val removed: Map<String, Set<String>> = emptyMap(),
)

/** The apps of *Open with*, read the way GLib reads them, and their command lines. */
object DesktopApps {
    private fun env(name: String, fallback: String) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: fallback
    private val home get() = System.getProperty("user.home")

    private fun dataDirs(): List<File> =
        listOf(File(env("XDG_DATA_HOME", "$home/.local/share"))) + env("XDG_DATA_DIRS", "/usr/local/share:/usr/share").split(':').map(::File)

    private fun configDirs(): List<File> =
        listOf(File(env("XDG_CONFIG_HOME", "$home/.config"))) + env("XDG_CONFIG_DIRS", "/etc/xdg").split(':').map(::File)

    private fun installedApps() = installed(dataDirs().map { File(it, "applications") })

    private fun associations(): MimeAssociations {
        val lists = configDirs().map { File(it, "mimeapps.list") } +
            dataDirs().flatMap { listOf(File(it, "applications/mimeapps.list"), File(it, "applications/defaults.list")) }
        return lists.filter { it.isFile }.fold(MimeAssociations()) { acc, f -> merge(acc, parseMimeApps(read(f))) }
    }

    /** The apps that can open [mime], the default first, and every other app that takes a file. Blocking. */
    fun forType(mime: String): Offer {
        val apps = installedApps()
        val matching = choose(mime, apps, associations())
        return Offer(matching, apps.values.filter { it !in matching }.sortedBy { it.name.lowercase() })
    }

    /** For several files at once: the apps that can open every one of [mimes], in the first type's order. Blocking. */
    fun forTypes(mimes: List<String>): Offer {
        val types = mimes.distinct()
        if (types.size <= 1) return forType(types.firstOrNull() ?: "application/octet-stream")
        val offers = types.map(::forType)
        val matching = offers[0].matching.filter { app -> offers.all { app in it.matching } }
        return Offer(matching, (offers[0].matching + offers[0].others).filter { it !in matching }.sortedBy { it.name.lowercase() })
    }

    class Offer(val matching: List<DesktopApp>, val others: List<DesktopApp>)

    /**
     * This app's entry: the one whose Exec starts the running launcher (jpackage sets `jpackage.app-path`).
     * Null when the app wasn't started from the installed package.
     */
    private fun ownId(apps: Map<String, DesktopApp>): String? {
        val launcher = System.getProperty("jpackage.app-path") ?: return null
        return apps.values.firstOrNull { splitExec(it.exec).firstOrNull() == launcher }?.id
    }

    /** Whether this app opens folders for the desktop and other apps, and which app does otherwise. Blocking. */
    fun fileManager(): FileManagerChoice? {
        val apps = installedApps()
        val own = ownId(apps) ?: return null
        val matching = choose(FOLDER, apps, associations())
        return FileManagerChoice(matching.firstOrNull()?.id == own, matching.firstOrNull { it.id != own }?.name)
    }

    /**
     * Puts this app first among the defaults for folders in the user's `mimeapps.list`, the file KDE's and GNOME's
     * settings write, keeping the app before it (Dolphin) second; [on] false takes it out again, so that app is back.
     */
    fun setFileManager(on: Boolean): FileManagerChoice? {
        val apps = installedApps()
        val own = ownId(apps) ?: return null
        val link = File(configDirs().first(), "mimeapps.list")
        try {
            // A dotfile manager's symlink stays a link: the file it points to is written.
            val file = if (link.exists()) link.toPath().toRealPath().toFile() else link
            val text = if (file.exists()) file.readText() else ""
            val assoc = parseMimeApps(text)
            val current = assoc.defaults[FOLDER].orEmpty().filter { it != own }
            val ids = if (!on) current else listOf(own) + current.ifEmpty {
                // Nothing chosen yet (the system's default): name the app it gives, so switching off brings it back.
                listOfNotNull(choose(FOLDER, apps, associations()).firstOrNull { it.id != own }?.id)
            }
            file.parentFile.mkdirs()
            val temp = File(file.parentFile, ".mimeapps.list.mediaviewer")
            var out = withEntry(text, DEFAULTS, FOLDER, ids)
            // A removed association outweighs the default, so turning on undoes one.
            if (on) assoc.removed[FOLDER]?.let { if (own in it) out = withEntry(out, REMOVED, FOLDER, it.filter { id -> id != own }) }
            temp.writeText(out)
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            Log.w(TAG, "Can't write $link", e)
        }
        rebuildKdeCache()
        return fileManager()
    }

    // KDE apps read associations from the ksycoca cache; it notices the change by itself only later.
    private fun rebuildKdeCache() {
        val tool = listOf("kbuildsycoca6", "kbuildsycoca5").firstOrNull(::onPath) ?: return
        try {
            ProcessBuilder(tool).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't start $tool", e)
        }
    }

    /** [text] of a `mimeapps.list` with the apps of [mime] in [group] set to [ids] (removed when empty); other lines kept. */
    fun withEntry(text: String, group: String, mime: String, ids: List<String>): String {
        val lines = text.lines().toMutableList()
        if (lines.lastOrNull() == "") lines.removeAt(lines.lastIndex)
        val value = if (ids.isEmpty()) null else "$mime=" + ids.joinToString(";", postfix = ";")
        val header = lines.indexOfFirst { it.trim() == "[$group]" }
        if (header < 0) {
            if (value == null) return text
            if (lines.isNotEmpty()) lines += ""
            lines += "[$group]"
            lines += value
            return lines.joinToString("\n", postfix = "\n")
        }
        var end = header + 1
        while (end < lines.size && !lines[end].trim().startsWith("[")) end++
        val keyed = (header + 1 until end).filter { lines[it].substringBefore('=', "").trim() == mime }
        for (i in keyed.drop(1).reversed()) lines.removeAt(i)
        when {
            keyed.isNotEmpty() && value != null -> lines[keyed[0]] = value
            keyed.isNotEmpty() -> lines.removeAt(keyed[0])
            value != null -> lines.add(header + 1, value)
        }
        return lines.joinToString("\n", postfix = "\n")
    }

    private const val FOLDER = "inode/directory"
    private const val DEFAULTS = "Default Applications"
    private const val REMOVED = "Removed Associations"

    /** Installed apps by desktop file ID; the first data directory that has an ID wins. */
    fun installed(dirs: List<File>): Map<String, DesktopApp> {
        val out = LinkedHashMap<String, DesktopApp>()
        for (dir in dirs) {
            dir.walkTopDown().filter { it.isFile && it.name.endsWith(".desktop") }.forEach { f ->
                // A file in a subfolder has the ID `sub-name.desktop`.
                val id = f.relativeTo(dir).path.replace('/', '-')
                if (id !in out) parseEntry(id, read(f))?.let { out[id] = it }
            }
        }
        return out
    }

    private fun read(f: File): String = try {
        f.readText()
    } catch (e: IOException) {
        Log.w(TAG, "Can't read $f", e)
        ""
    }

    /** Keys of each `[group]` of an INI-style file; later duplicates are ignored. */
    private fun groups(text: String): Map<String, Map<String, String>> {
        val out = LinkedHashMap<String, LinkedHashMap<String, String>>()
        var current: LinkedHashMap<String, String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                current = out.getOrPut(line.substring(1, line.length - 1)) { LinkedHashMap() }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0 || current == null) continue
            current.putIfAbsent(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
        }
        return out
    }

    private fun list(value: String?): List<String> = value?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** Null for what *Open with* can't offer: hidden entries, links, terminal apps, and apps that take no file. */
    fun parseEntry(id: String, text: String): DesktopApp? {
        val g = groups(text)["Desktop Entry"] ?: return null
        if (g["Type"] != "Application" || g["Hidden"] == "true" || g["Terminal"] == "true") return null
        val exec = g["Exec"] ?: return null
        if (FILE_CODES.none { it in exec }) return null
        g["TryExec"]?.let { if (!onPath(it)) return null }
        return DesktopApp(id, g["Name"] ?: id.removeSuffix(".desktop"), exec, list(g["MimeType"]))
    }

    private fun onPath(cmd: String): Boolean =
        if (cmd.startsWith("/")) File(cmd).canExecute() else env("PATH", "/usr/bin:/bin").split(':').any { File(it, cmd).canExecute() }

    fun parseMimeApps(text: String): MimeAssociations {
        val g = groups(text)
        fun section(name: String) = g[name].orEmpty().mapValues { list(it.value) }
        return MimeAssociations(section("Default Applications"), section("Added Associations"), section("Removed Associations").mapValues { it.value.toSet() })
    }

    /** [a] read before [b]: its defaults come first, and a removal in either applies. */
    fun merge(a: MimeAssociations, b: MimeAssociations): MimeAssociations {
        fun join(x: Map<String, List<String>>, y: Map<String, List<String>>) =
            (x.keys + y.keys).associateWith { (x[it].orEmpty() + y[it].orEmpty()).distinct() }
        return MimeAssociations(
            join(a.defaults, b.defaults),
            join(a.added, b.added),
            (a.removed.keys + b.removed.keys).associateWith { a.removed[it].orEmpty() + b.removed[it].orEmpty() },
        )
    }

    /** Default, then added associations, then apps that list the type; text types also get `text/plain` apps. */
    fun choose(mime: String, apps: Map<String, DesktopApp>, assoc: MimeAssociations): List<DesktopApp> {
        val types = if (mime.startsWith("text/") && mime != "text/plain") listOf(mime, "text/plain") else listOf(mime)
        val ids = LinkedHashSet<String>()
        for (t in types) ids += assoc.defaults[t].orEmpty()
        for (t in types) ids += assoc.added[t].orEmpty()
        for (t in types) ids += apps.values.filter { t in it.mimeTypes }.map { it.id }
        val removed = types.flatMap { assoc.removed[it].orEmpty() }.toSet()
        return ids.filter { it !in removed }.mapNotNull { apps[it] }
    }

    /** The command line of [app] for one file: the Exec key's quoting and field codes, as GLib expands them. */
    fun command(app: DesktopApp, path: String): List<String> = expand(app, listOf(path))

    /**
     * The command lines that hand [paths] to [app]: one, when its Exec key takes a list (`%F`, `%U`); else one
     * per file, as the Desktop Entry specification says for `%f` and `%u`.
     */
    fun commands(app: DesktopApp, paths: List<String>): List<List<String>> {
        val words = splitExec(app.exec)
        return if ("%F" in words || "%U" in words) listOf(expand(app, paths)) else paths.map { expand(app, listOf(it)) }
    }

    private fun expand(app: DesktopApp, paths: List<String>): List<String> {
        val path = paths.first()
        // GLib and Qt expect `file:///`; java.net.URI writes `file:/`.
        fun uri(p: String) = "file://" + File(p).toURI().rawPath
        val uri = uri(path)
        val out = ArrayList<String>()
        for (arg in splitExec(app.exec)) {
            when (arg) {
                "%f" -> out += path
                "%F" -> out += paths
                "%u" -> out += uri
                "%U" -> out += paths.map(::uri)
                "%c" -> out += app.name
                "%i", "%k", "%d", "%D", "%n", "%N", "%v", "%m" -> Unit
                else -> out += arg.replace(Regex("%(.)")) { m ->
                    when (m.groupValues[1]) {
                        "%" -> "%"
                        "f", "F" -> path
                        "u", "U" -> uri
                        "c" -> app.name
                        else -> ""
                    }
                }
            }
        }
        return out
    }

    /** Words of an Exec value: spaces separate them, double quotes group them, and `\` escapes `"`, `` ` ``, `$` and `\` inside quotes. */
    fun splitExec(exec: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var started = false
        var i = 0
        while (i < exec.length) {
            val c = exec[i]
            when {
                quoted && c == '\\' && i + 1 < exec.length -> {
                    cur.append(exec[i + 1])
                    i++
                }
                c == '"' -> {
                    quoted = !quoted
                    started = true
                }
                !quoted && c.isWhitespace() -> {
                    if (started) out += cur.toString()
                    cur.clear()
                    started = false
                }
                else -> {
                    cur.append(c)
                    started = true
                }
            }
            i++
        }
        if (started) out += cur.toString()
        return out
    }

    private val FILE_CODES = listOf("%f", "%F", "%u", "%U")
}
