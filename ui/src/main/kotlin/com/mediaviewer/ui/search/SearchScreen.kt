package com.mediaviewer.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.ui.common.LocalOtherApps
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
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.FindAt
import com.mediaviewer.ui.browser.FolderPicker
import com.mediaviewer.ui.browser.LocalTileConfig
import com.mediaviewer.ui.browser.ScrollGate
import com.mediaviewer.ui.browser.rememberScrollGate
import com.mediaviewer.ui.browser.StillTileContent
import com.mediaviewer.ui.browser.TileConfig
import com.mediaviewer.ui.LocalUiPlatform
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlinx.coroutines.launch

/**
 * *Search files* (README §2): by name (wildcards or regular expressions) with names to skip, by
 * type, and by text in text files, in storage volumes or picked folders. The form folds into a
 * one-line summary once results come in; results stream in while the search runs.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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

    // Thumbnails as in the folder view; their work waits while the list scrolls.
    val gate = rememberScrollGate { st.list.isScrollInProgress }
    val settings by vm.settings.collectAsState()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val columns = max(2, (maxWidth / TILE_WIDTH).toInt())
    val tilePx = with(density) { (maxWidth / columns).roundToPx() }
    val cfg = TileConfig(IntSize(tilePx, tilePx * 3 / 4), settings.cropMode, settings.cropThresholdPct, isTv = false)
    CompositionLocalProvider(LocalTileConfig provides cfg) {
    LazyColumn(
        // Focusable itself, so keys reach this screen and not the folder grid under it.
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding().focusRequester(rootFocus).focusable(),
        state = st.list,
        contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp),
    ) {
        // Pinned, so Stop and the progress stay in reach while the results scroll.
        stickyHeader {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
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
                if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth())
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
                        Modifier.fillMaxWidth().clickable { st.rerun(h) }.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(summary(h, ::label), Modifier.weight(1f).padding(start = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { st.forgetSearch(h) }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Remove this search", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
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
            if (st.tiles) {
                items(st.shown.chunked(columns), key = { "r" + it.first().entry.path }) { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        for (hit in row) HitTile(vm, hit, gate, Modifier.weight(1f))
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                items(st.shown, key = { it.entry.path }) { hit -> HitRow(vm, hit, searched, gate, ::label) }
            }
        }
    }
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
    // Always shown while the search uses one of them, so nothing set is hidden.
    val inUse = q.exclude.isNotBlank() || q.nameRegex || q.nameCase || q.contentRegex || q.contentCase || q.wholeWord || !q.subfolders || q.hidden
    var opened by remember { mutableStateOf(false) }
    val more = opened || inUse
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
        if (more) OutlinedTextField(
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
        if (more) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
        if (more) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                FolderChip(
                    text = if (p == here) "This folder · ${p.substringAfterLast('/')}" else p.trimEnd('/').substringAfterLast('/').ifEmpty { p },
                    selected = p in q.locations,
                    onClick = { st.toggle(p) },
                    forget = if (p in earlier) "Forget ${label(p)}" else null,
                    onForget = { st.forget(p) },
                )
            }
            FilterChip(
                selected = false,
                onClick = onAddFolder,
                label = { Text("Add folder…") },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
        if (earlier.isNotEmpty()) {
            Text("Long-press a folder to forget it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            st.roots(q).joinToString(" · ") { label(it) }.ifEmpty { "No storage found" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (more) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Toggle("Subfolders", q.subfolders) { set { it.copy(subfolders = !it.subfolders) } }
            Toggle("Hidden files", q.hidden) { set { it.copy(hidden = !it.hidden) } }
        }
        if (!inUse) TextButton(onClick = { opened = !opened }) {
            Icon(if (more) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, Modifier.size(18.dp))
            Text(if (more) "Fewer options" else "More options", Modifier.padding(start = 6.dp))
        }
        Button(onClick = st::start, enabled = canSearch, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Icon(Icons.Rounded.Search, contentDescription = null)
            Text(if (q.isEmpty) "Type a name, a type or text to find" else "Search", Modifier.padding(start = 8.dp))
        }
    }
}

/**
 * A folder to search in, drawn like a [FilterChip]; a long press offers to forget a folder searched
 * before (a small close icon inside the chip was too easy to miss on a phone).
 */
@Composable
private fun FolderChip(text: String, selected: Boolean, onClick: () -> Unit, forget: String?, onForget: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Box {
        Surface(
            shape = FilterChipDefaults.shape,
            color = if (selected) c.secondaryContainer else Color.Transparent,
            border = if (selected) null else BorderStroke(1.dp, c.outlineVariant),
            modifier = Modifier
                .height(32.dp)
                .clip(FilterChipDefaults.shape)
                .combinedClickable(onLongClick = if (forget != null) ({ menu = true }) else null, onClick = onClick),
        ) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (selected) Icons.Rounded.Check else Icons.Rounded.Folder, contentDescription = null, Modifier.size(18.dp), tint = if (selected) c.onSecondaryContainer else c.primary)
                Text(
                    text,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) c.onSecondaryContainer else c.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                )
            }
        }
        if (forget != null) {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(forget) }, leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) }, onClick = { menu = false; onForget() })
            }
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
        if (n > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                var sortMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { sortMenu = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, Modifier.size(18.dp))
                        Text(st.sort.label, Modifier.padding(start = 6.dp))
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        for (o in ResultSort.entries) {
                            DropdownMenuItem(
                                text = { Text(o.label) },
                                leadingIcon = { if (o == st.sort) Icon(Icons.Rounded.Check, contentDescription = null) },
                                onClick = { st.sort = o; sortMenu = false },
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { st.tiles = !st.tiles }) {
                    if (st.tiles) {
                        Icon(Icons.AutoMirrored.Rounded.ViewList, contentDescription = "Show as a list")
                    } else {
                        Icon(Icons.Rounded.GridView, contentDescription = "Show as thumbnails")
                    }
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun HitRow(vm: AppViewModel, hit: FileFinder.Hit, q: SearchQuery?, gate: ScrollGate, label: (String) -> String) {
    val e = hit.entry
    val nameRe = remember(q) { q?.let { FileSearch.nameRegex(it.name, it.nameRegex, it.nameCase) } }
    val mark = SpanStyle(background = MaterialTheme.colorScheme.tertiaryContainer, color = MaterialTheme.colorScheme.onTertiaryContainer, fontWeight = FontWeight.Bold)
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().combinedClickable(onLongClick = { menu = true }) { vm.openSearchHit(e) }.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 56.dp, height = 42.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                StillTileContent(e, gate, name = false)
            }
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
                if (!e.isFolder) Text(TextFormat.size(e.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (e.mtime > 0) {
                    Text(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(e.mtime)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More for ${e.name}") }
                HitMenu(vm, e, menu) { menu = false }
            }
        }
        val c = hit.content ?: return@Column
        for (line in c.lines) LineRow(line, mark) { vm.openSearchHit(e, FindAt(line.matched, line.line, line.column)) }
        val more = c.lineCount - c.lines.size
        val first = c.lines.firstOrNull()
        if (more > 0 && first != null) {
            // Opens at the first match: Find in the file steps on to the rest.
            Text(
                if (more == 1) "1 more line" else "%,d more lines".format(more),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clickable { vm.openSearchHit(e, FindAt(first.matched, first.line, first.column)) }
                    .wrapContentHeight(Alignment.CenterVertically)
                    .padding(start = 36.dp),
            )
        }
    }
}

/** Results as thumbnail tiles, as in the folder view: a tap opens, a long press shows the menu. */
@Composable
private fun HitTile(vm: AppViewModel, hit: FileFinder.Hit, gate: ScrollGate, modifier: Modifier) {
    val e = hit.entry
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier
            .padding(4.dp)
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onLongClick = { menu = true }) { vm.openSearchHit(e) },
    ) {
        StillTileContent(e, gate)
        Box(Modifier.align(Alignment.TopEnd)) { HitMenu(vm, e, menu) { menu = false } }
    }
}

/** Open folder (scrolled to the result, with it selected), Share, Open with…, Copy path. */
@Composable
private fun HitMenu(vm: AppViewModel, e: FileEntry, expanded: Boolean, onDismiss: () -> Unit) {
    val platform = LocalUiPlatform.current
    val apps = LocalOtherApps.current
    val scope = rememberCoroutineScope()
    // A device file isn't on this phone: no share, other apps or path.
    val local = !MtpPaths.isMtp(e.path)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        @Composable
        fun Item(label: String, action: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        Item("Open folder") { vm.openSearchHitFolder(e) }
        if (local && !e.isFolder) {
            if (platform.canShare) Item("Share") { apps.share(listOf(e)) }
            Item("Open with…") {
                scope.launch { if (!apps.open(e, chooser = true)) vm.errors.notify("No app can open ${e.name}", e.path, log = false) }
            }
        }
        if (local) Item("Copy path") { platform.copyPath(e.path) }
    }
}

@Composable
private fun LineRow(line: LineHit, mark: SpanStyle, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onClick).padding(start = 36.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            line.line.toString(),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 40.dp).padding(end = 8.dp),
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

private val TILE_WIDTH = 150.dp
