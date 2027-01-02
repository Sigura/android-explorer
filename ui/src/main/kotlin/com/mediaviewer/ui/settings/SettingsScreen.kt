package com.mediaviewer.ui.settings

import com.mediaviewer.ui.common.dialogKeys
import com.mediaviewer.ui.common.initialFocus
import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.aws.AwsRules
import com.mediaviewer.data.aws.AwsState
import com.mediaviewer.data.fs.PagedListing
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerState
import com.mediaviewer.data.ssh.HostColors
import kotlinx.coroutines.flow.MutableStateFlow
import com.mediaviewer.ui.theme.hostColor
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import com.mediaviewer.data.thumbs.Heavy
import com.mediaviewer.data.thumbs.HeavyMode
import com.mediaviewer.ui.root.homeSectionName
import com.mediaviewer.domain.HomeOrder
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import com.mediaviewer.ui.browser.DetailsColumn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.settings.AppSettings
import com.mediaviewer.data.settings.MouseMode
import com.mediaviewer.data.settings.RestoreMode
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.settings.ThemeMode
import com.mediaviewer.data.settings.Transition
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.CropMode
import com.mediaviewer.domain.RecentSources
import com.mediaviewer.domain.SortBy
import com.mediaviewer.ui.LocalCodeFont
import com.mediaviewer.ui.FileManagerChoice
import com.mediaviewer.ui.LocalUiPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.SettingsHost
import com.mediaviewer.ui.editor.EDITOR_TEXT_STEPS
import com.mediaviewer.ui.editor.EditorThemeDialog
import com.mediaviewer.ui.editor.editorThemeName
import java.text.DateFormat
import java.util.Date

/** README §9. Every change is stored at once; there is no Save button. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(vm: SettingsHost) {
    val s by vm.settings.collectAsState()
    val dockerHosts by (vm.dockerHosts ?: remember { MutableStateFlow(emptyList<DockerHost>()) }).collectAsState()
    val aws by (vm.awsAccounts ?: remember { MutableStateFlow(AwsAccounts()) }).collectAsState()
    val platform = LocalUiPlatform.current
    fun up(t: (AppSettings) -> AppSettings) = vm.settingsStore.update(t)
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    var themeDialog by remember { mutableStateOf(false) }
    var sourcesDialog by remember { mutableStateOf(false) }
    var fileManager by remember { mutableStateOf<FileManagerChoice?>(null) }
    LaunchedEffect(Unit) { fileManager = withContext(Dispatchers.IO) { platform.fileManager() } }
    val scope = rememberCoroutineScope()
    if (sourcesDialog) {
        RecentSourcesDialog(s.recentRules, onSave = { text -> up { it.copy(recentRules = text) } }, onDismiss = { sourcesDialog = false })
    }
    if (themeDialog) {
        EditorThemeDialog(s.editorTheme, LocalCodeFont.current(s.codeFontBundled), onSelect = { id -> up { it.copy(editorTheme = id) } }, onDismiss = { themeDialog = false })
    }

    // Focus on this screen, so keys don't reach the folder grid under it.
    val rootFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // The title and the tabs (todo §14.5) stay on top; only the page under them scrolls.
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(top = pad.calculateTopPadding()).focusRequester(rootFocus).focusable()) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.showOverlay(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background) {
            SETTINGS_TABS.forEachIndexed { i, name -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(name) }) }
        }
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f),
        contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 24.dp),
    ) {
        if (tab == 0) {
            item {
                SliderRow("Interval", s.intervalSec, 1..40, "${s.intervalSec} s") { v -> up { it.copy(intervalSec = v) } }
        }
        item { Choice("Transition", Transition.entries, s.transition, { it.name.lowercase() }) { v -> up { it.copy(transition = v) } } }
        item { SwitchRow("Invert swipe direction", "Swipe left = next, like most galleries", s.invertSwipe) { v -> up { it.copy(invertSwipe = v) } } }
        item { SwitchRow("Random order", null, s.random) { v -> up { it.copy(random = v) } } }
        item { SwitchRow("Video muted by default", null, s.muted) { v -> up { it.copy(muted = v) } } }
        item { SwitchRow("Full-screen slideshow", "Off: it plays inside its window", s.fullScreenSlideshow) { v -> up { it.copy(fullScreenSlideshow = v) } } }
        item { SwitchRow("Start paused", "The slideshow waits on the first picture until Play", s.slideshowStartPaused) { v -> up { it.copy(slideshowStartPaused = v) } } }
        item {
            Choice("Restore last session on launch", RestoreMode.entries, s.restore, {
                when (it) {
                    RestoreMode.OFF -> "off"
                    RestoreMode.FOLDER -> "folder only"
                    RestoreMode.FOLDER_AND_SLIDESHOW -> "folder and slideshow"
                }
            }) { v -> up { it.copy(restore = v) } }
        }
        }

        if (tab == 1) {
            item {
                SwitchRow("Automatic thumbnail size", "Picked from the window width until you change it", s.tileAuto) { v -> up { it.copy(tileAuto = v) } }
        }
        if (!s.tileAuto) {
            item {
                SliderRow("Thumbnail size", s.tileDp, 72..480, "${s.tileDp} dp", step = 8) { v -> up { it.copy(tileDp = v) } }
            }
        }
        item { Choice("Image tile mode", CropMode.entries, s.cropMode, { it.name.lowercase() }) { v -> up { it.copy(cropMode = v) } } }
        if (s.cropMode == CropMode.SMART) {
            item {
                SliderRow("Smart crop threshold", s.cropThresholdPct, 0..30, "${s.cropThresholdPct} %") { v -> up { it.copy(cropThresholdPct = v) } }
            }
        }
        item {
            SliderRow("Large-GIF threshold", s.largeGifMb, 5..200, "${s.largeGifMb} MB", step = 5) { v -> up { it.copy(largeGifMb = v) } }
        }
        item {
            SliderRow(
                "Long videos resume where you stopped",
                s.longVideoMin,
                0..30,
                if (s.longVideoMin == 0) "off" else "> ${s.longVideoMin} min",
            ) { v -> up { it.copy(longVideoMin = v) } }
        }
        item {
            Choice("Text files without encoding", TEXT_CHARSETS, s.textCharset, { if (it.isEmpty()) "auto (${TextDecode.defaultLegacyCharset()})" else it }) { v ->
                up { it.copy(textCharset = v) }
            }
        }
        item { Choice("Sort by", SortBy.entries, s.sort.by, { it.name.lowercase() }) { v -> up { it.copy(sort = it.sort.copy(by = v)) } } }
        item { SwitchRow("Descending", null, s.sort.descending) { v -> up { it.copy(sort = it.sort.copy(descending = v)) } } }
        item { SwitchRow("Folders first", null, s.sort.foldersFirst) { v -> up { it.copy(sort = it.sort.copy(foldersFirst = v)) } } }
        item { SwitchRow("Show hidden files", "Dot files and folders with .nomedia", s.showHidden) { v -> up { it.copy(showHidden = v) } } }
        item { SwitchRow("Up past the top of a storage", "From Home or a drive's top folder, Up goes to the folder above", s.upPastRoots) { v -> up { it.copy(upPastRoots = v) } } }
        item {
            Choice("Mouse clicks", MouseMode.entries, s.mouseMode, {
                when (it) {
                    MouseMode.AUTO -> "auto (desktop in DeX)"
                    MouseMode.GALLERY -> "gallery: click opens"
                    MouseMode.DESKTOP -> "desktop: double-click opens"
                }
            }) { v -> up { it.copy(mouseMode = v) } }
        }
        item { SwitchRow("Always show file names", "Otherwise names show on focus, hover and in selection mode", s.showNames) { v -> up { it.copy(showNames = v) } } }
        item { Header("Details view columns") }
        items(DetailsColumn.entries) { c ->
            SwitchRow(c.title, null, c.key !in s.detailsHidden) { v ->
                up { it.copy(detailsHidden = if (v) it.detailsHidden - c.key else it.detailsHidden + c.key) }
            }
        }
        }

        if (tab == 2) {
            item {
                SwitchRow("Open text files in the app", "Otherwise they open with other apps; Edit stays in the context menu", s.textInApp) { v ->
                    up { it.copy(textInApp = v) }
                }
        }
        item {
            SliderRow("Text size", s.editorTextSp, EDITOR_TEXT_STEPS.first()..EDITOR_TEXT_STEPS.last(), "${s.editorTextSp} sp", step = 2) { v ->
                up { it.copy(editorTextSp = v) }
            }
        }
        item { SwitchRow("Wrap lines", "Off: long lines scroll sideways", s.editorWrap) { v -> up { it.copy(editorWrap = v) } } }
        if (platform.canPickCodeFont) item {
            SwitchRow("JetBrains Mono for code", "Code, logs and tables in the editor and on tiles. Off: the system's monospaced font", s.codeFontBundled) { v ->
                up { it.copy(codeFontBundled = v) }
            }
        }
        item { ActionRow("Colour theme", editorThemeName(s.editorTheme)) { themeDialog = true } }
        item {
            SwitchRow("Line numbers", "In a gutter left of the text; also in read-only files", s.editorLineNumbers) { v ->
                up { it.copy(editorLineNumbers = v) }
            }
        }
        item {
            SwitchRow("Show tabs and trailing spaces", "Tabs as →, trailing spaces as ·", s.editorWhitespace) { v ->
                up { it.copy(editorWhitespace = v) }
            }
        }
        }

        if (tab == 3) {
            item {
                SliderRow("Skip in books", s.skipBookSec, 5..60, "${s.skipBookSec} s", step = 5) { v -> up { it.copy(skipBookSec = v) } }
        }
        item {
            SliderRow("Skip in music (shuffle)", s.skipMusicSec, 5..60, "${s.skipMusicSec} s", step = 5) { v -> up { it.copy(skipMusicSec = v) } }
        }
        item {
            SwitchRow("Skip silence", "Leaves out silent stretches; also in the speed dialog", s.skipSilence) { v -> up { it.copy(skipSilence = v) } }
        }
        item {
            SwitchRow("Go back after a pause", "Books replay 5 s after a pause of a minute, 20 s after an hour", s.smartRewind) { v -> up { it.copy(smartRewind = v) } }
        }
        }

        if (tab == 4) {
            // Sections hidden from their title's menu come back here (spec §5.2).
            items(vm.homeSections) { id ->
                SwitchRow("Show ${homeSectionName(id)}", null, id !in s.homeHidden) { v ->
                    up { it.copy(homeHidden = if (v) it.homeHidden - id else it.homeHidden + id) }
                }
        }
        item {
            SliderRow("Recent folders", s.recentCount, 1..SettingsStorage.MAX_RECENT, "${s.recentCount}") { v -> up { it.copy(recentCount = v) } }
        }
        if (HomeOrder.SSH in vm.homeSections) {
            item {
                SwitchRow("Show unavailable hosts", "SSH hosts that don't answer, dimmed; off: hidden", s.showUnavailableHosts) { v -> up { it.copy(showUnavailableHosts = v) } }
            }
            // Each host's colour (spec §5.2 item 8): Auto comes from its host key; grey until the key is accepted.
            items(vm.sshHostAliases()) { alias ->
                HostColorRow(alias, s.hostHues[alias]) { hue ->
                    up { it.copy(hostHues = if (hue == null) it.hostHues - alias else it.hostHues + (alias to hue)) }
                }
            }
        }
        // The only place that says why a Docker host isn't on the home screen (spec §5.2 item 9).
        if (HomeOrder.DOCKER in vm.homeSections) {
            item { Header("Docker") }
            val checked = dockerHosts.mapNotNullTo(HashSet()) { it.alias }
            val rows = dockerHosts.map { (it.alias ?: "This computer") to dockerStateText(it) } +
                (s.dockerHosts - checked).sorted().map { it to "not checked: the availability probe didn't reach it" }
            if (rows.isEmpty()) item { InfoRow("No host checked yet", "This computer is checked when the home screen opens, an SSH host the first time it is connected") }
            items(rows) { (name, text) -> InfoRow(name, text) }
        }
        // The only place that says why a profile isn't on the home screen (spec §5.2 item 10).
        if (HomeOrder.INSTANCES in vm.homeSections) {
            item { Header("AWS") }
            AwsRules.overall(aws)?.let { text -> item { InfoRow("AWS CLI", text) } }
            item { BucketLimitRow(s.bucketListLimit) { v -> up { it.copy(bucketListLimit = v) } } }
            items(aws.profiles, key = { "aws:" + it.name }) { p ->
                val signIn = aws.signIns[p.name]
                val text = if (!p.checking) AwsRules.text(p) else if (p.account == null && p.error == null) "checking…" else "checking… (last: ${AwsRules.text(p)})"
                Column {
                    InfoRow(p.name, signIn?.let { AwsRules.signInText(it) } ?: text)
                    // The same sign-in as the home screen's row, for a profile found here first.
                    if (p.error?.state == AwsState.SSO_EXPIRED) {
                        when {
                            signIn == null || signIn.error != null ->
                                TextButton(onClick = { vm.signInAws(p.name) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Sign in") }
                            !signIn.signedIn ->
                                TextButton(onClick = { vm.cancelAwsSignIn(p.name) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Cancel") }
                        }
                    }
                }
            }
            item {
                TextButton(onClick = { vm.refreshAws(true) }, enabled = !aws.checking, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(if (aws.checking) "Checking…" else "Refresh")
                }
            }
            // Each account's colour, as for SSH hosts: Auto comes from the account id.
            items(aws.profiles.mapNotNull { it.account }.distinct()) { account ->
                HostColorRow(awsAccountName(aws, account), s.awsHues[account]) { hue ->
                    up { it.copy(awsHues = if (hue == null) it.awsHues - account else it.awsHues + (account to hue)) }
                }
            }
        }
        if (HomeOrder.RECENT_FILES in vm.homeSections) item {
            SwitchRow("Recent files", "Files added or changed lately, in Mine and From apps", s.recentFiles) { v -> up { it.copy(recentFiles = v) } }
        }
        if (s.recentFiles && HomeOrder.RECENT_FILES in vm.homeSections) {
            item { SliderRow("Recent files: days back", s.recentDays, 1..90, "${s.recentDays}") { v -> up { it.copy(recentDays = v) } } }
            item {
                SliderRow("Recent files: files per group", s.recentPerGroup, 50..SettingsStorage.MAX_RECENT_FILES, "${s.recentPerGroup}", step = 50) { v ->
                    up { it.copy(recentPerGroup = v) }
                }
            }
            item {
                ActionRow("Recent files: sources", if (s.recentRules.isEmpty()) "Default table: which app or folder counts as yours" else "Your own table") { sourcesDialog = true }
            }
        }
        }

        if (tab == 6) {
            // Heavy work (HeavyWork): Auto follows each drive's or SSH host's read speed and the file's size.
            item {
                Text(
                    "Auto: on while a drive or SSH host reads at 2 MB/s or more; big pictures get a preview when it reads in about 2 s. Measured from the thumbnails themselves.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(Heavy.entries) { h ->
                Choice(h.title, HeavyMode.entries, s.heavyModes[h] ?: HeavyMode.AUTO, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { v ->
                    up { it.copy(heavyModes = it.heavyModes + (h to v)) }
                }
            }
        }

        if (tab == 5) {
            item { Header("Appearance") }
            item {
                Choice("Theme", ThemeMode.entries, s.theme, { if (it == ThemeMode.AMOLED) "AMOLED black" else it.name.lowercase() }) { v ->
                    up { it.copy(theme = v) }
                }
        }

        fileManager?.let { fm ->
            item { Header("System") }
            item {
                val back = fm.other ?: "the system's choice"
                SwitchRow("Default file manager", "Folders opened from the desktop and other apps open here. Off: $back", fm.isThis) { v ->
                    scope.launch { fileManager = withContext(Dispatchers.IO) { platform.setFileManager(v) } }
                }
            }
        }

        item { Header("Maintenance") }
        item {
            ActionRow("Clear thumbnail cache", "Frees memory; thumbnails are rebuilt when shown") { vm.thumbnails.clearMemory() }
        }
        item { ActionRow("Error log", "Files that couldn't be read") { vm.showOverlay(Overlay.ERROR_LOG) } }
        if (s.favourites.isNotEmpty()) {
            item { Header("Favourite folders") }
            items(s.favourites.sorted()) { p ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { vm.toggleFavourite(p) }) { Text("Remove") }
                }
            }
        }
        }
    }
    }
}

private val SETTINGS_TABS = listOf("Slideshow", "Folder view", "Editor", "Listening", "Home screen", "General", "Performance")

@Composable
private fun Header(text: String) {
    Column {
        HorizontalDivider(Modifier.padding(top = 12.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Legacy 8-bit charsets for text previews (README §3.10); "" = by device language. */
private val TEXT_CHARSETS = listOf("", "windows-1251", "koi8-r", "ibm866", "windows-1252", "windows-1250", "iso-8859-2", "windows-1253", "windows-1254")

@Composable
private fun SliderRow(title: String, value: Int, range: IntRange, label: String, step: Int = 1, onChange: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row {
            Text(title, Modifier.weight(1f))
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val steps = (range.last - range.first) / step - 1
        Slider(
            value = value.toFloat(),
            onValueChange = { v -> onChange((Math.round((v - range.first) / step) * step + range.first).coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps.coerceAtLeast(0),
        )
    }
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o ->
                FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) })
            }
        }
    }
}

/**
 * How many entries of a bucket folder are listed before Load more ([PagedListing]): a choice, or a number typed in,
 * taken once it is within [PagedListing.MIN_LIMIT]..[PagedListing.MAX_LIMIT].
 */
@Composable
private fun BucketLimitRow(value: Int, onChange: (Int) -> Unit) {
    var own by remember { mutableStateOf(if (value in PagedListing.LIMITS) "" else value.toString()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text("Big bucket folders: entries before Load more")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PagedListing.LIMITS.forEach { n ->
                FilterChip(selected = n == value, onClick = { own = ""; onChange(n) }, label = { Text("%,d".format(n)) })
            }
            OutlinedTextField(
                value = own,
                onValueChange = { v ->
                    own = v.filter(Char::isDigit).take(8)
                    own.toIntOrNull()?.takeIf { it in PagedListing.MIN_LIMIT..PagedListing.MAX_LIMIT }?.let(onChange)
                },
                placeholder = { Text("Other") },
                singleLine = true,
                isError = own.isNotEmpty() && own.toIntOrNull()?.let { it in PagedListing.MIN_LIMIT..PagedListing.MAX_LIMIT } != true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(140.dp),
            )
        }
    }
}

@Composable
private fun ActionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InfoRow(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** An account as Settings names it: its profiles, then its id. */
private fun awsAccountName(a: AwsAccounts, account: String): String =
    a.profiles.filter { it.account == account }.joinToString(", ") { it.name } + " ($account)"

private fun dockerStateText(h: DockerHost): String {
    if (h.state != DockerState.RUNNING) return h.state.text
    val n = h.containers.size
    val closed = h.containers.filter { !it.browsable }.map { it.name }
    return (if (n == 1) "1 running container" else "$n running containers") +
        if (closed.isEmpty()) "" else "; no file tools inside the container, so not shown: " + closed.joinToString(", ")
}

/** README §2.1: path, reason and time of the last 200 ignored errors. */
@Composable
fun ErrorLogScreen(vm: SettingsHost) {
    val log by vm.errors.log.collectAsState()
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    // Focus on this screen, so keys don't reach the folder grid under it.
    val rootFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    // The title stays on top; only the log under it scrolls.
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(top = pad.calculateTopPadding()).focusRequester(rootFocus).focusable()) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.showOverlay(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Text("Error log", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.errors.clear() }) { Text("Clear") }
        }
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f),
        contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 24.dp),
    ) {
        if (log.isEmpty()) {
            item { Text("No errors", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(log.asReversed()) { r ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(r.reason, style = MaterialTheme.typography.bodyMedium)
                if (r.path.isNotEmpty()) Text(r.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(fmt.format(Date(r.time)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    }
}

/**
 * The source table of the recent files (todo §12.3) as text: one rule per line. Lines that don't
 * parse are named and keep Save off. Saving the default table stores nothing, so it follows updates.
 */
@Composable
private fun RecentSourcesDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.ifEmpty { RecentSources.DEFAULT_TABLE }) }
    val errors = remember(text) { RecentSources.parse(text).errors }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dialogKeys(onDismiss),
        title = { Text("Recent files: sources") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "package | pattern | source | mine or apps, or path | folder/ | source | mine or apps. " +
                        "First match wins; * is one folder name or any package, and as the source the matched name.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    text, { text = it },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                for (e in errors) Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = errors.isEmpty(), onClick = {
                onSave(if (text.trim() == RecentSources.DEFAULT_TABLE.trim()) "" else text)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { text = RecentSources.DEFAULT_TABLE }) { Text("Reset") }
                TextButton(onClick = onDismiss, modifier = Modifier.initialFocus()) { Text("Cancel") }
            }
        },
    )
}

/** The colour of an SSH host or an AWS account ([name]): Auto (from its host key or account id) or one of the palette's hues. */
@Composable
private fun HostColorRow(name: String, chosen: Int?, onSelect: (Int?) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text("Colour of $name")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = chosen == null, onClick = { onSelect(null) }, label = { Text("Auto") })
            for (hue in 0 until HostColors.HUES) {
                val selected = chosen == hue
                Box(
                    Modifier
                        .size(if (selected) 32.dp else 26.dp)
                        .background(hostColor(hue), CircleShape)
                        .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onBackground, CircleShape) else Modifier)
                        .clickable { onSelect(hue) },
                )
            }
        }
    }
}
