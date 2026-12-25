package com.mediaviewer.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileFinder
import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.FileSearch
import com.mediaviewer.domain.LineHit
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.SearchKind
import com.mediaviewer.domain.SearchQuery
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.FindAt
import com.mediaviewer.ui.browser.FolderPicker
import com.mediaviewer.ui.common.formatSize
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * *Search files* (README §2): by name (wildcards or regular expressions) with names to skip, by
 * type, and by text in text files, in storage volumes or picked folders. The form folds into a
 * one-line summary once results come in; results stream in while the search runs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(vm: AppViewModel) {
    val st = vm.search
    val prefs by vm.settingsStore.search.collectAsState()
    val volumes by vm.volumes.collectAsState()
    val listing by vm.listing.collectAsState()
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    var picker by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { vm.refreshVolumes() }
    DisposableEffect(Unit) { onDispose { st.keep() } }
    val q = st.query
    val problem = remember(q) { FileSearch.problem(q) }
    val canSearch = !q.isEmpty && problem == null && st.roots(q).isNotEmpty()

    fun label(path: String): String {
        if (MtpPaths.isMtp(path)) {
            val device = vm.mtp.nameOf(path) ?: "Device"
            val root = MtpPaths.rootOf(path) ?: return device
            return if (root == path) device else "$device/${path.removePrefix(root).trim('/')}"
        }
        val v = Volumes.rootOf(path, volumes) ?: return path
        return if (v.path == path) v.label else v.label + path.removePrefix(v.path)
    }

    if (picker) {
        FolderPicker(
            vm,
            start = q.locations.lastOrNull() ?: listing?.path?.takeUnless { RecentPaths.isRecent(it) } ?: volumes.firstOrNull()?.path ?: "/",
            move = false,
            from = "",
            title = "Search in…",
            confirm = "Search here",
            onPick = { st.add(it); picker = false },
            onDismiss = { picker = false },
        )
    }

    LazyColumn(
        // Focusable itself, so keys reach this screen and not the folder grid under it.
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding().focusRequester(rootFocus).focusable(),
        state = st.list,
        contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.showOverlay(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                Text("Search files", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (st.running) {
                    TextButton(onClick = st::stop) { Text("Stop") }
                } else if ((st.formOpen || st.searched == null) && canSearch) {
                    // On a phone the form's own button is below the keyboard.
                    TextButton(onClick = st::start) { Text("Search") }
                }
            }
        }
        if (st.formOpen || st.searched == null) {
            item {
                Form(st, q, problem, canSearch, focus, prefs.folders, listing?.path, ::label, onAddFolder = { picker = true })
            }
            if (st.searched == null && prefs.history.isNotEmpty()) {
                item { Section("Recent searches") }
                items(prefs.history) { h ->
                    Row(
                        Modifier.fillMaxWidth().clickable { st.query = h }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(summary(h, ::label), Modifier.padding(start = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else {
            item {
                Surface(
                    onClick = { st.formOpen = true },
                    shape = MaterialTheme.shapes.medium,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Text(summary(st.searched ?: q, ::label), Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Rounded.Edit, contentDescription = "Change the search")
                    }
                }
            }
        }
        if (st.searched != null) {
            item { Status(st) }
            val searched = st.searched
            items(st.hits, key = { it.entry.path }) { hit -> HitRow(vm, hit, searched, ::label) }
        }
    }
    LaunchedEffect(Unit) {
        runCatching { if (st.searched == null) focus.requestFocus() else rootFocus.requestFocus() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Form(
    st: SearchState,
    q: SearchQuery,
    problem: Pair<FileSearch.Field, String>?,
    canSearch: Boolean,
    focus: FocusRequester,
    earlier: List<String>,
    here: String?,
    label: (String) -> String,
    onAddFolder: () -> Unit,
) {
    fun set(t: (SearchQuery) -> SearchQuery) {
        st.query = t(st.query)
    }
    val go = KeyboardActions(onSearch = { if (canSearch) st.start() })
    val keys = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search)
    fun error(f: FileSearch.Field) = problem?.takeIf { it.first == f }?.second
    fun clear(v: String, onClear: () -> Unit): (@Composable () -> Unit)? =
        if (v.isEmpty()) null else { { IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, contentDescription = "Clear") } } }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = q.name,
            onValueChange = { v -> set { it.copy(name = v) } },
            label = { Text("File name") },
            trailingIcon = clear(q.name) { set { it.copy(name = "") } },
            placeholder = { Text(if (q.nameRegex) "\\.(cpp|h)$" else "*.cpp; *.h; report") },
            singleLine = true,
            isError = error(FileSearch.Field.NAME) != null,
            supportingText = {
                Text(
                    error(FileSearch.Field.NAME)
                        ?: if (q.nameRegex) "Regular expression, found anywhere in the name" else "* any characters, ? one; a word alone is found anywhere in the name",
                )
            },
            keyboardOptions = keys,
            keyboardActions = go,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        OutlinedTextField(
            value = q.exclude,
            onValueChange = { v -> set { it.copy(exclude = v) } },
            label = { Text("Skip names") },
            trailingIcon = clear(q.exclude) { set { it.copy(exclude = "") } },
            placeholder = { Text(if (q.nameRegex) "^(\\.git|build)$" else "build; node_modules; *.tmp") },
            singleLine = true,
            isError = error(FileSearch.Field.EXCLUDE) != null,
            supportingText = { Text(error(FileSearch.Field.EXCLUDE) ?: "Files and folders to leave out; a skipped folder isn't searched") },
            keyboardOptions = keys,
            keyboardActions = go,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Toggle(".*  Regex", q.nameRegex) { set { it.copy(nameRegex = !it.nameRegex) } }
            Toggle("Aa  Match case", q.nameCase) { set { it.copy(nameCase = !it.nameCase) } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in SearchKind.entries) {
                FilterChip(
                    selected = k in q.kinds,
                    onClick = { set { it.copy(kinds = if (k in it.kinds) it.kinds - k else it.kinds + k) } },
                    label = { Text(k.label) },
                    leadingIcon = { Icon(kindIcon(k), contentDescription = null, Modifier.size(18.dp)) },
                )
            }
        }
        OutlinedTextField(
            value = q.content,
            onValueChange = { v -> set { it.copy(content = v) } },
            label = { Text("Containing text") },
            trailingIcon = clear(q.content) { set { it.copy(content = "") } },
            singleLine = true,
            isError = error(FileSearch.Field.CONTENT) != null,
            supportingText = {
                Text(
                    error(FileSearch.Field.CONTENT) ?: buildString {
                        append("Text files up to ${TextFile.READ_LIMIT shr 20} MB: txt, md, code, logs…")
                        if (st.roots(q).any { MtpPaths.isMtp(it) }) append(" Not read on cameras and phones.")
                    },
                )
            },
            keyboardOptions = keys,
            keyboardActions = go,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Toggle(".*  Regex", q.contentRegex) { set { it.copy(contentRegex = !it.contentRegex) } }
            Toggle("Aa  Match case", q.contentCase) { set { it.copy(contentCase = !it.contentCase) } }
            Toggle("Whole word", q.wholeWord) { set { it.copy(wholeWord = !it.wholeWord) } }
        }
        Section("Look in", Modifier)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = q.locations.isEmpty(),
                onClick = { set { it.copy(locations = emptyList()) } },
                label = { Text("Everywhere") },
                leadingIcon = { Icon(Icons.Rounded.Public, contentDescription = null, Modifier.size(18.dp)) },
            )
            // Picked folders first, then this folder and folders searched before.
            val folders = (q.locations + listOfNotNull(here?.takeUnless { RecentPaths.isRecent(it) }) + earlier).distinct()
            for (p in folders) {
                FilterChip(
                    selected = p in q.locations,
                    onClick = { st.toggle(p) },
                    label = { Text(if (p == here) "This folder · ${p.substringAfterLast('/')}" else p.trimEnd('/').substringAfterLast('/').ifEmpty { p }, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Rounded.Folder, contentDescription = null, Modifier.size(18.dp)) },
                    trailingIcon = if (p in earlier) {
                        { Icon(Icons.Rounded.Close, contentDescription = "Forget ${label(p)}", Modifier.size(18.dp).clickable { st.forget(p) }) }
                    } else {
                        null
                    },
                )
            }
            FilterChip(
                selected = false,
                onClick = onAddFolder,
                label = { Text("Add folder…") },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
        Text(
            st.roots(q).joinToString(" · ") { label(it) }.ifEmpty { "No storage found" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Toggle("Subfolders", q.subfolders) { set { it.copy(subfolders = !it.subfolders) } }
            Toggle("Hidden files", q.hidden) { set { it.copy(hidden = !it.hidden) } }
        }
        Button(onClick = st::start, enabled = canSearch, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Icon(Icons.Rounded.Search, contentDescription = null)
            Text(if (q.isEmpty) "Type a name, a type or text to find" else "Search", Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) =
    FilterChip(selected = on, onClick = onClick, label = { Text(label) })

@Composable
private fun Section(text: String, modifier: Modifier = Modifier.padding(horizontal = 16.dp)) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = modifier.padding(top = 12.dp, bottom = 4.dp))

@Composable
private fun Status(st: SearchState) {
    val n = st.hits.size
    val found = when {
        n == 0 && !st.running -> "Nothing found"
        n == 1 -> "1 found"
        else -> "%,d found".format(n)
    }
    val checked = "%,d files in %,d folders".format(st.files, st.folders)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 6.dp))
        Text(
            when {
                st.running -> "$found · searching $checked"
                st.limited -> "$found: stopped at %,d. Narrow the search to see the rest.".format(FileFinder.LIMIT)
                st.stopped -> "$found · stopped after $checked"
                else -> "$found · $checked · %.1f s".format(st.tookMs / 1000.0)
            },
            style = MaterialTheme.typography.labelLarge,
        )
        if (st.running && st.dir.isNotEmpty()) {
            Text(st.dir, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        }
        if (!st.running && n == 0) {
            Text(
                "Check the spelling, turn off Match case or Whole word, or search Everywhere.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun HitRow(vm: AppViewModel, hit: FileFinder.Hit, q: SearchQuery?, label: (String) -> String) {
    val e = hit.entry
    val nameRe = remember(q) { q?.let { FileSearch.nameRegex(it.name, it.nameRegex, it.nameCase) } }
    val mark = SpanStyle(background = MaterialTheme.colorScheme.tertiaryContainer, color = MaterialTheme.colorScheme.onTertiaryContainer, fontWeight = FontWeight.Bold)
    Column(Modifier.fillMaxWidth().clickable { vm.openSearchHit(e) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(entryIcon(e), contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(marked(e.name, nameRe?.findAll(e.name)?.map { it.range }?.toList().orEmpty(), mark), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val parent = if (MtpPaths.isMtp(e.path)) MtpPaths.parent(e.path) else File(e.path).parent
                Text(
                    parent?.let(label) ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                if (!e.isFolder) Text(formatSize(e.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (e.mtime > 0) {
                    Text(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(e.mtime)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val c = hit.content ?: return@Column
        for (line in c.lines) LineRow(line, mark) { vm.openSearchHit(e, FindAt(line.matched, line.line, line.column)) }
        val more = c.lineCount - c.lines.size
        if (more > 0) {
            Text(
                if (more == 1) "1 more line" else "%,d more lines".format(more),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 36.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun LineRow(line: LineHit, mark: SpanStyle, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 36.dp, top = 4.dp, bottom = 4.dp)) {
        Text(
            line.line.toString(),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 40.dp).padding(end = 8.dp, top = 2.dp),
        )
        Text(
            marked(line.text, line.ranges, mark),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun marked(text: String, ranges: List<IntRange>, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(text)
    for (r in ranges) if (r.first >= 0 && r.last < text.length && r.first <= r.last) addStyle(style, r.first, r.last + 1)
}

/** One line for a search: `"*.cpp" · containing "main" · in Internal storage`. */
private fun summary(q: SearchQuery, label: (String) -> String): String = buildList {
    if (q.name.isNotBlank()) add("“${q.name.trim()}”")
    if (q.kinds.isNotEmpty()) add(q.kinds.joinToString(", ") { it.label.lowercase() })
    if (q.content.isNotEmpty()) add("containing “${q.content}”")
    if (q.exclude.isNotBlank()) add("skipping “${q.exclude.trim()}”")
    add(if (q.locations.isEmpty()) "everywhere" else "in " + q.locations.joinToString(", ") { label(it) })
}.joinToString(" · ")

private fun kindIcon(k: SearchKind): ImageVector = when (k) {
    SearchKind.FOLDER -> Icons.Rounded.Folder
    SearchKind.TEXT -> Icons.Rounded.Description
    SearchKind.IMAGE -> Icons.Rounded.Image
    SearchKind.VIDEO -> Icons.Rounded.Movie
    SearchKind.AUDIO -> Icons.Rounded.AudioFile
}

private fun entryIcon(e: FileEntry): ImageVector = when {
    e.isFolder -> Icons.Rounded.Folder
    e.type == MediaType.IMAGE || e.type == MediaType.ANIMATED -> Icons.Rounded.Image
    e.type == MediaType.VIDEO -> Icons.Rounded.Movie
    e.other == OtherKind.AUDIO -> Icons.Rounded.AudioFile
    e.other == OtherKind.CODE -> Icons.Rounded.Code
    e.other == OtherKind.TEXT -> Icons.Rounded.Description
    else -> Icons.AutoMirrored.Rounded.InsertDriveFile
}
