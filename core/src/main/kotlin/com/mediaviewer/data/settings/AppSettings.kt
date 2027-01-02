package com.mediaviewer.data.settings

import com.mediaviewer.data.thumbs.Heavy
import com.mediaviewer.data.thumbs.HeavyMode
import com.mediaviewer.domain.CropMode
import com.mediaviewer.domain.SortSpec

enum class Transition { NONE, FADE, SLIDE }
enum class RestoreMode { OFF, FOLDER, FOLDER_AND_SLIDESHOW }
enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }

/** README §2, "Desktops": AUTO = desktop clicks in Samsung DeX and on Chromebooks, gallery clicks elsewhere. */
enum class MouseMode { AUTO, GALLERY, DESKTOP }

/** Every setting from README §9. Stored as soon as it changes (README §7.1). */
data class AppSettings(
    val intervalSec: Int = 14,
    val transition: Transition = Transition.FADE,
    val invertSwipe: Boolean = false,
    val random: Boolean = false,
    val restore: RestoreMode = RestoreMode.FOLDER_AND_SLIDESHOW,
    val largeGifMb: Int = 40,
    /** Entries of a bucket folder listed before "Load more" ([com.mediaviewer.data.fs.PagedListing]); 0 = all. */
    val bucketListLimit: Int = com.mediaviewer.data.fs.PagedListing.DEFAULT_LIMIT,
    /** Videos longer than this resume where the slideshow left them, and make lecture folders (README §3.11); 0 = off. */
    val longVideoMin: Int = 3,
    /** "Text files without encoding" (README §3.10); empty = by device language. */
    val textCharset: String = "",
    val muted: Boolean = true,
    /** Off: the slideshow plays inside the window it was started from (todo §14.20). */
    val fullScreenSlideshow: Boolean = true,
    /** The slideshow opens paused, on the picture tapped, until Play (owner, 2027-01-01); on by default on Android (MediaViewerApp). */
    val slideshowStartPaused: Boolean = false,
    val tileDp: Int = 160,
    /** The thumbnail size follows the window width until the user picks one (README §2, "Folder view"). */
    val tileAuto: Boolean = true,
    val cropMode: CropMode = CropMode.SMART,
    val cropThresholdPct: Int = 10,
    val sort: SortSpec = SortSpec(),
    val showHidden: Boolean = false,
    /** Up goes on past a storage's top folder (Home, a drive) to the folders above it (owner, 2027-01-01). */
    val upPastRoots: Boolean = true,
    /** The home view as a panel beside the folder in wide windows (F9 hides it). */
    val homePanel: Boolean = true,
    /** Its width in dp, dragged by its edge: from `SettingsStorage.HOME_PANEL_MIN_DP` to half the window. */
    val homePanelDp: Int = 320,
    /** Home screen sections hidden from their title's menu (`HomeOrder.SECTIONS`); Settings brings them back. */
    val homeHidden: Set<String> = emptySet(),
    /** Settings → Performance: heavy work left to the read speed ([HeavyMode.AUTO], the default), or turned on or off. */
    val heavyModes: Map<Heavy, HeavyMode> = emptyMap(),
    /** SSH hosts that don't answer the probe are listed dimmed instead of hidden (spec §5.2 item 8). */
    val showUnavailableHosts: Boolean = false,
    /** The host key fingerprint each SSH host's colour comes from, by alias; picked again only when known_hosts loses it. */
    val hostKeys: Map<String, String> = emptyMap(),
    /** Colours chosen in Settings for SSH hosts, by alias: a hue index (`HostColors.HUES`). */
    val hostHues: Map<String, Int> = emptyMap(),
    /** The hue each SSH host was first given by itself, by alias: kept so another host added to the configuration moves no colour. */
    val hostAssignedHues: Map<String, Int> = emptyMap(),
    /** SSH hosts where Docker was found (spec §5.2 item 9): checked when the home screen opens, if the probe reaches them. */
    val dockerHosts: Set<String> = emptySet(),
    /** Colours chosen in Settings for AWS accounts, by account id (spec §5.2 item 10): a hue index (`HostColors.HUES`). */
    val awsHues: Map<String, Int> = emptyMap(),
    /** The hue each AWS account was first given by itself, by account id, as [hostAssignedHues] for SSH hosts. */
    val awsAssignedHues: Map<String, Int> = emptyMap(),
    /** The information panel at the right of the folder in wide windows (F11). */
    val infoPanel: Boolean = false,
    /** Its width in dp, dragged by its edge: from `SettingsStorage.INFO_PANEL_MIN_DP` to half the window. */
    val infoPanelDp: Int = 340,
    /** The height in dp of its text or PDF preview, dragged by its bottom edge; 0 = 4:3 upright at the panel's width. */
    val infoPreviewDp: Int = 0,
    /** Details view columns turned off in Settings (`DetailsColumn.key`), todo §14.5. */
    val detailsHidden: Set<String> = emptySet(),
    /** The details view (a table) instead of tiles, in wide windows (Ctrl + 2; Ctrl + 1 back to tiles). */
    val detailsView: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val favourites: Set<String> = emptySet(),
    /** Files kept at the top of their folder, after its folders, and first in its slideshow (README §2, "Folder view"). */
    val favouriteFiles: Set<String> = emptySet(),
    /**
     * Cameras and phones seen before (todo §11.4), by device key (`MtpPaths.deviceKey`) → name:
     * recent folders and favourites on one show its name while it is unplugged.
     */
    val knownDevices: Map<String, String> = emptyMap(),
    /** How many recent folders the root screen shows (README §4 "Root"); up to MAX_RECENT are kept. */
    val recentCount: Int = 20,
    val showNames: Boolean = false,
    /** The tap-zone hint has been shown once in the slideshow (README §5.2). */
    val zonesHintShown: Boolean = false,
    val mouseMode: MouseMode = MouseMode.AUTO,
    /** The "maximise the window" hint has been shown once in a windowed slideshow (README §3.9). */
    val windowHintShown: Boolean = false,
    /** Editor text size in sp (todo §6.6), one of `EDITOR_TEXT_STEPS`. */
    val editorTextSp: Int = 14,
    /** Long lines wrap in the editor and in read-only files (todo §11.2). */
    val editorWrap: Boolean = true,
    /** Code, logs and tables in the bundled JetBrains Mono; false = the system monospace (todo §10.9). */
    val codeFontBundled: Boolean = true,
    /** Editor colour theme id (`EditorThemes`); "" = *Default*, by the app's day / night (todo §10.8). */
    val editorTheme: String = "",
    /** Line numbers in a gutter, and tabs / trailing spaces marked (todo §10.8). */
    val editorLineNumbers: Boolean = false,
    /** PDF viewer: pages drawn with their colours inverted, light text on dark. */
    val pdfNight: Boolean = false,
    val editorWhitespace: Boolean = false,
    /** A tap on a text file opens the editor; otherwise another app (todo §6.2). */
    val textInApp: Boolean = true,
    /** The player is collapsed to its slim bar (todo §4.3). */
    val playerCompact: Boolean = false,
    /** Skip back / forward in books and in music mode, seconds (todo §4.6). */
    val skipBookSec: Int = 30,
    val skipMusicSec: Int = 10,
    /** The player leaves out silent stretches (todo §4.6). */
    val skipSilence: Boolean = false,
    /** Books go back a little after a pause ([com.mediaviewer.domain.Book.rewindMs], todo §3.4). */
    val smartRewind: Boolean = true,
    /** The battery-optimisation hint has been shown once (todo §3.3). */
    val batteryHintShown: Boolean = false,
    /** *Recent files* on the home screen (todo §12): on, how many days back, files per group. */
    val recentFiles: Boolean = true,
    val recentDays: Int = 30,
    val recentPerGroup: Int = 500,
    /** The source table (domain/RecentSources); empty = the default table. */
    val recentRules: String = "",
    /** The folder filter pinned in its folder (owner, 2027-01-01); one at a time, a new pin replaces it. */
    val pinnedFilter: PinnedFilter? = null,
)

/** A folder filter that comes back whenever [folder] opens, until [untilMs] or until it is unpinned. */
data class PinnedFilter(val folder: String, val text: String, val regex: Boolean, val untilMs: Long) {
    fun appliesTo(path: String, now: Long): Boolean = folder == path && now < untilMs

    companion object {
        const val DURATION_MS = 24L * 60 * 60 * 1000
    }
}

/** README §7.2. The anchor is the key of the first visible item plus its pixel offset. */
data class RecentFolder(
    val path: String,
    val lastOpened: Long,
    val anchorKey: String? = null,
    val anchorOffset: Int = 0,
    val lastViewed: String? = null,
)

/** README §7.3. */
data class SlideshowSession(
    val active: Boolean,
    val folder: String,
    val current: String,
    val random: Boolean,
    val seed: Long,
    val pinnedFirst: String?,
    val positionMs: Long,
    val listCount: Int,
    val listHash: Int,
)
