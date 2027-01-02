# Media Viewer for Linux — task and specification

A Linux desktop build of the Android app ([README](../README.md), [original spec](SPEC.md)), made from the same Kotlin code with **Compose Multiplatform** (JetBrains' build of Jetpack Compose that also runs on a desktop JVM). The Android app keeps working after every step; the Linux app gets the same screens and rules, and installs from a `.deb`.

Written 2026-12-26. It replaces the plan of 2026-10-25, a separate app in Rust with GTK 4 that shared no code with Android. That text, with its full desktop UI design, is in the history: `git show 782fd7d:docs/LINUX_DESKTOP_SPEC.md`. §2.2 says what changed and what the change costs. Items marked **verify** still need a check during implementation; §9 lists what was checked and how.

## Contents

0. [Summary](#0-summary)
1. [Goals and non-goals](#1-goals-and-non-goals)
2. [Technology choice](#2-technology-choice)
3. [Architecture](#3-architecture)
4. [Platform services](#4-platform-services)
5. [Desktop behaviour](#5-desktop-behaviour)
6. [Build](#6-build)
7. [Packaging](#7-packaging)
8. [Milestones and testing](#8-milestones-and-testing)
9. [Findings and facts checked](#9-findings-and-facts-checked)
10. [Open questions](#10-open-questions)

---

## 0. Summary

| | |
| --- | --- |
| **Language** | Kotlin 2.1.20, the version the Android app uses |
| **UI** | Compose Multiplatform 1.8.2, desktop (JVM) target, Material 3: the Android app's screens |
| **Shared code** | `:core` (no Android imports) and the Compose screens; Android-only and Linux-only code sits behind interfaces (§3, §4) |
| **Runtime** | A Java runtime bundled into the package (made by `jlink`); users install no Java |
| **Images** | Skia, which ships inside Compose Multiplatform; the app's own GIF, APNG and WebP code from `:core` |
| **Video and audio** | Not chosen yet: libVLC, GStreamer or mpv bindings (§4.2). A new dependency, decided at milestone 4 |
| **Files** | `java.io` / `java.nio`, as on Android; Linux tools (`xdg-open`, `gio`) for the desktop integration |
| **Storage** | DataStore for settings, SQLite for `meta.db` and `history.db`: same keys and schemas as Android |
| **Target** | Ubuntu 24.04 LTS and newer, x86-64; X11 and Wayland (through XWayland, **verify**) |
| **Packages** | `.deb`, built by [`build-deb.sh`](../build-deb.sh) (§7) |
| **Cost** | Free: Compose Multiplatform, Kotlin, Gradle and OpenJDK are open source (Apache 2.0, GPL 2 with Classpath Exception for the JDK) |

---

## 1. Goals and non-goals

**Goals**

1. The Android app's features (README §1) on Linux, from one code base. A feature added to a shared screen appears on both platforms.
2. The same core principle: **never block, never repaint everything.** Folders stream in, only visible tiles decode, errors never interrupt, and every disk read, decode and database call runs off the UI thread under a watchdog.
3. The Android app is not disturbed: after each milestone it builds, passes its tests and behaves as before.
4. One command builds an installable package: `./build-deb.sh`.
5. Works with mouse and keyboard from the first desktop build. The app already supports both for Samsung DeX and Chromebooks (README §2).

**Non-goals (for now)**

- A GNOME-native look (header bars, libadwaita). The app keeps its Material 3 look. The desktop additions that matter most are listed in §5.2 and come after parity.
- Windows and macOS. Compose Multiplatform runs there, but the platform services in §4 are written for Linux first.
- Flatpak, Snap, AppImage and `.rpm` (§7.4).
- Android-only parts: permission screens, TV remote, DeX detection, the foreground service and its notification.

---

## 2. Technology choice

### 2.1 The stack

| Area | Choice | Why |
| --- | --- | --- |
| UI toolkit | **Compose Multiplatform 1.8.2** (`org.jetbrains.compose` Gradle plugin) | Same Compose API and package names (`androidx.compose.*`) as the Android app, which is on Compose 1.8 (BOM 2025.04.01). 1.8.2 builds with the project's Kotlin 2.1.20 and Gradle 8.12 (checked, §9). Newer versions exist; moving up means moving Kotlin and the Android Compose BOM with it, so it is a separate step. |
| Compose compiler | `org.jetbrains.kotlin.plugin.compose`, already in the project | One compiler plugin for both platforms. |
| Module for platform-free code | Kotlin JVM library (`org.jetbrains.kotlin.jvm`) | An Android app and a desktop app can both depend on a plain JVM library, and it may use the JDK (`java.io.File`). The patchbrush project already has this layout. |
| Images | Skia through `org.jetbrains.skia` (part of Compose Multiplatform) | Decodes JPEG, PNG, WebP, GIF, BMP and ICO with no extra library. HEIC and AVIF: **verify**, probably a helper tool. |
| Settings | `androidx.datastore:datastore-preferences` | Already used; it has a desktop JVM build (**verify** at 1.1.4). |
| Thumbnails in lists | Coil 3 | Already used; it has a desktop JVM build (**verify** which decoders it brings on desktop). |
| ViewModel, lifecycle | `org.jetbrains.androidx.lifecycle` artifacts | JetBrains' multiplatform builds of the same `androidx.lifecycle` API. Compose Multiplatform 1.8.2 already pulls in `lifecycle-common` 2.8.4. |
| Packaging | The Compose plugin's `nativeDistributions`, which runs `jlink` and `jpackage` | Makes a `.deb` with the app, a trimmed Java runtime and a menu entry (§7). |
| Release shrinking | ProGuard, built into the plugin's release tasks | A release package of an empty window is 36 MB instead of 50 MB (§9). |

New dependencies this plan needs, each to be approved when its milestone starts: the Compose Multiplatform plugin and its desktop artifacts (milestone 2), a SQLite driver for the JVM (milestone 3), a video and audio player (milestone 4), a PDF renderer and possibly a D-Bus library (milestone 5).

### 2.2 What changed since the Rust + GTK 4 plan, and what it costs

The earlier plan rejected Compose for Desktop. The reasons were real, and choosing Compose means accepting or solving each of them:

| Objection in the earlier plan | Status now |
| --- | --- |
| "The phone app in a window": the UI is built for touch | Accepted for the first versions. The app already has a mouse and keyboard mode for DeX. Desktop-only additions (§5.2) are built later, in Compose, where they help DeX and Chromebooks too. |
| Material look inside GNOME | Accepted. |
| Wayland only through XWayland, blurry fractional scaling | **verify** on Ubuntu 24.04 with a 125 % and a 150 % display. JetBrains Runtime has a native Wayland toolkit in preview; not planned for the first version. |
| Video only through vlcj, which copies frames through the CPU; heavy with several playing tiles | Open, and the largest technical risk (§4.2). Decided by a measurement at milestone 4, before the player is written. |
| No native trash, volumes, *Open with* or portals | Solved in our own code and with Linux command-line tools (§4.1). The app's own trash folder scheme (README §3.6) already works on any file system. |
| JVM start-up of about 1 s and 300+ MB of memory | Accepted, with targets in §8.3. Measured at milestone 2 on the reference folder. |
| A shared Android + JVM source set can't use the JDK, and 13 UI files use `java.io.File` | Still true as far as we know, now 18 UI files (§9). §3.3 gives two ways around it; the first task of milestone 2 picks one. |

What the change buys: one code base instead of two (about 29,000 lines of Kotlin, of which about 15,000 are UI), no port of the slideshow, sorting, book and editor rules to another language, and the existing JVM tests keep covering the logic on both platforms.

### 2.3 Other ways to run the app on Linux

| Option | Result |
| --- | --- |
| Waydroid (the unchanged APK in an Android container) | Works today with no code changes and can bind-mount host folders. Needs a Wayland session and kernel binder support, keeps the phone UI, and every user must set up Waydroid. Good for trying the Android app on a PC. |
| Android emulator | For testing the Android app only; it can't see host folders. |
| Rust + GTK 4 + libadwaita | The earlier plan: native look and behaviour, no shared code. Remains the alternative if the video measurement at milestone 4 fails (§10). |
| Qt, Electron or Tauri | Rejected earlier; nothing has changed. |

---

## 3. Architecture

### 3.1 Modules

```
core/      Kotlin JVM library. No android.* or androidx.* imports. Domain rules, file types, text decoding,
           GIF / APNG / WebP codecs, tag readers, the MTP protocol code, and the interfaces of §4.
           Unit tests run with ./gradlew :core:test and tools/pure-tests.sh.
ui/        The Compose screens shared by both apps (§3.3 decides whether this is a module or a source folder).
app/       The Android app: MainActivity, the service, permissions, and the Android side of every interface.
desktop/   The Linux app: main(), the window, and the Linux side of every interface. build-deb.sh packages it.
```

`core` never depends on `app` or `desktop`. `ui` depends on `core` and on Compose, never on `android.*` or on Linux-only code.

### 3.2 Where the code is today

Counted on 2026-12-26 in `app/src/main/java/com/mediaviewer` (109 files, about 29,100 lines):

| Files | Count | Goes to |
| --- | --- | --- |
| No `android.*` or `androidx.*` import | 40 (24 of them in `domain/`) | `core`, unchanged (milestone 0) |
| Only `androidx.*` imports (Compose, lifecycle, DataStore) | 13 | `ui`, mostly unchanged |
| Import `android.*` | 56 | Split: the Android calls stay in `app` behind an interface (§4); the rest moves to `core` or `ui` |

Inside `ui/` (40 files, about 14,900 lines): 27 files import `android.*`, 18 use `java.io.File`, 5 use Media3 and 2 use Coil. The most common Android types there are `Context` and `Uri` (11 files each), `SystemClock` (7), `Build`, `Intent` and `Activity` (6 each), `Log` and `Bitmap` (5 each).

Resources are light: no `stringResource` calls, three font files in `res/font` (JetBrains Mono), no drawables besides the launcher icon. The fonts move to Compose Multiplatform resources (`composeResources/font`).

### 3.3 Sharing the screens: the one structural decision

Kotlin Multiplatform compiles a source set shared by an Android target and a JVM target as *common* code, without the JDK and without JVM-only libraries such as `core`. The screens use both. Two ways around it; the **first task of milestone 2** is a small trial of each on one real screen (`SettingsScreen`), and the result is recorded here.

| | A. One source folder, compiled twice | B. Kotlin Multiplatform module |
| --- | --- | --- |
| How | `ui/src` is added as a source directory to both `:app` (against Jetpack Compose) and `:desktop` (against Compose Multiplatform's desktop artifacts). Both are JVM compilations, so the JDK and `core` are visible. It works because both Compose builds use the same package names. | `:ui` applies `org.jetbrains.kotlin.multiplatform` with `androidTarget()` and `jvm("desktop")`; screens live in `commonMain`. `core` becomes multiplatform too, or its types the screens need are wrapped. |
| For | No new plugin on the Android side; `core` stays a plain JVM library; smallest change. | The standard, documented layout; `expect` / `actual` for the few platform differences; the IDE understands it. |
| Against | Not a standard layout: the IDE attaches a folder to one module only (**verify** how Android Studio shows it); platform differences need interfaces instead of `expect` / `actual`. | `java.io.File` and other JDK types must leave the shared screens first (18 files), and `core` can't be used from `commonMain` as a plain JVM library (**verify**: the Kotlin issue for shared JVM + Android source sets). More build configuration on the Android side. |

Recommendation: try A first, because milestones 0 and 1 already put every platform difference behind an interface, which is all A needs. Choose B if the IDE handles A badly.

**Result of the trial (2026-12-27): A.** `SettingsScreen.kt` (with its error log screen) and `EditorColours.kt` moved to `ui/src/main/kotlin`, unchanged except for two things. They take a `SettingsHost` interface (settings, the settings store, the error log, the thumbnail cache, overlays, favourites), which `AppViewModel` implements. The code font comes from `LocalCodeFont`, because `CodeFonts` reads Android resources. The folder is a source directory of `:app` (`android.sourceSets["main"].java.srcDir`) and of `:desktop` (`kotlin.sourceSets["main"].kotlin.srcDir`, plus `compose.materialIconsExtended`). `./gradlew :app:compileDebugKotlin :desktop:compileKotlin` builds both, and the Android tests, `tools/pure-tests.sh` and `tools/typecheck/run.sh` (which now reads `ui/` too) pass. Not checked: how Android Studio shows a folder shared by two modules (**verify**).

### 3.4 Threads

Unchanged from Android: Compose runs on the main thread, everything else on coroutine dispatchers. On the desktop the main thread is the AWT event thread, and `Dispatchers.Main` needs `kotlinx-coroutines-swing` (**verify**: Compose Multiplatform's desktop artifact brings it in). `Blocking.kt` (calls on a hung drive that can be abandoned) is already platform-free.

### 3.5 Files on disk (Linux)

| What | Where |
| --- | --- |
| Settings (DataStore) | `$XDG_CONFIG_HOME/media-viewer/settings.preferences_pb` |
| Listening history | `$XDG_DATA_HOME/media-viewer/history.db` |
| Drafts (unsaved editor text) | `$XDG_DATA_HOME/media-viewer/drafts/` |
| Error log, crash report | `$XDG_STATE_HOME/media-viewer/` |
| Metadata cache | `$XDG_CACHE_HOME/media-viewer/meta.db` |

When a variable is not set, the defaults of the XDG Base Directory specification apply (`~/.config`, `~/.local/share`, `~/.local/state`, `~/.cache`).

---

## 4. Platform services

Each row is an interface in `core` (milestone 1), with the Android implementation that exists today and the planned Linux one.

### 4.1 Files and the desktop

| Concern | Android today | Linux |
| --- | --- | --- |
| Folder listing, file types, search | `java.io.File` (`FolderScanner`, `FolderListing`, `FileFinder`, `FileTypes`) | The same code |
| Live updates | `android.os.FileObserver` | `java.nio.file.WatchService` on the open folder only (inotify underneath) |
| Volumes and free space | `StorageManager`, `StatFs`, `Environment` | `LinuxVolumes`: Home, the file system, the partitions `lsblk -J -l` reports outside the system's mount points (USB drives and cards also when not mounted: opening one mounts it with `udisksctl mount`), other mounts under `/media/$USER`, `/run/media/$USER` and `/mnt`, and phones and cameras GNOME mounted under `$XDG_RUNTIME_DIR/gvfs` (`mtp:`, `gphoto2:`). ⏏ on a removable drive runs `udisksctl unmount`, then `power-off` for a USB drive once none of its partitions is mounted. gvfs devices have no ⏏. The list is read again when the mount table, gvfs or `/dev/disk/by-id` changes (polled every 2 s). KDE mounts no MTP folder, so phones there wait for the libmtp driver (milestone 5) |
| Trash and Undo | Own scheme: rename into `.mediaviewer-trash/`, purge when the snackbar closes (README §3.6) | `FreedesktopTrash` (§5.2 item 1, done): the freedesktop.org Trash specification written by hand, so Files and Dolphin show the files and restore them. Home files go to `$XDG_DATA_HOME/Trash`, others to their drive's `.Trash/$uid` (when sticky) or `.Trash-$uid`. The `.trashinfo` is created first, then the file is renamed, so it never leaves its drive. *Undo* moves it back, and when the message closes the file stays in the trash. `Shift` + Delete deletes for good after asking. The `directorysizes` cache isn't written, so Files computes folder sizes itself |
| SSH hosts | None | `SshHosts` (§5.2 item 8): each host mounted with the system's `sshfs` under `$XDG_RUNTIME_DIR/media-viewer/ssh/<alias>` and read through `java.io.File` like a gvfs phone; the listing and file code are the same. Live updates by listing again (`FolderPoll`), as inotify sees nothing on FUSE |
| Copy and move | `FileOps` | The same code (**verify** it has no Android calls left after milestone 1) |
| Open, *Open with* | `Intent` + `FileProvider` (`ExternalApps`) | `xdg-open` for the default app. *Open with* (milestone 3): `DesktopApps` reads the `.desktop` files and `mimeapps.list` files of the XDG data and config folders, as GLib does. The default app comes first, then added associations, then the apps that list the type, minus removed ones. The chosen app starts from its `Exec` line, so neither `gio` nor `gtk-launch` is needed. Terminal apps are left out |
| Media library refresh | `MediaScannerConnection`, `MediaStore` | Not needed |
| Clipboard, drag and drop | `ClipboardManager`, `ClipData`, Compose drag and drop | Compose Multiplatform's clipboard and drag-and-drop APIs, which hand over AWT `Transferable` objects on the desktop (**verify** file lists to and from Files) |
| Folder picker | Own screen (`FolderPicker`) | The same screen |
| Printing | `PrintManager` (`Printing.kt`) | Left out at first; later `java.awt.print` or a generated PDF opened in the system viewer |
| Keep the screen on during a slideshow | Window flag | `org.freedesktop.ScreenSaver.Inhibit` over D-Bus, or a `systemd-inhibit` child process (**verify**) |
| Logging, clock | `android.util.Log`, `SystemClock` | `java.util.logging` to stderr and the error log; `System.nanoTime()`. `tools/pure-tests.sh` already stubs both |
| Crash screen | A separate activity in its own process | `DesktopCrash` (milestone 3): an uncaught exception writes `$XDG_STATE_HOME/media-viewer/crash_pending.txt` and stops the process. The next start shows the shared `CrashScreen` in its own window before anything else starts |
| Permissions, DeX detection, sensors | Android APIs | None: the desktop mode is always on |

### 4.2 Media

| Concern | Android today | Linux |
| --- | --- | --- |
| Still thumbnails | `ImageDecoder`, `BitmapFactory` → `android.graphics.Bitmap` | Skia (`org.jetbrains.skia.Image.makeFromEncoded`) → `ImageBitmap`; a JPEG more than twice the tile's size is read subsampled by ImageIO (Skiko's `Codec` has no scaled decode), then turned as its EXIF orientation says. Shared code uses `ImageBitmap`; each platform converts |
| GIF, APNG, animated WebP strips | Own codecs (`GifCodec`, `ApngAnim`, `WebpAnim`), already platform-free | The same code |
| Text previews, document covers | `StaticLayout`, `TextPaint`, `Canvas` on a `Bitmap` | Skia paragraphs, or the tile drawn directly in Compose |
| Video frames, duration, tags | `MediaMetadataRetriever`, `MediaExtractor` | GStreamer (`GstFrames`, milestone 4): `playbin` paused into an `appsink`, key-frame seeks to the strip's fractions, rotation tags applied (`videoflip`). Each wait has a 2.5 s limit, so an abandoned decode can't block its thread for ever. Size and length go to `meta.db`. Width and height are read before any scaling: `playbin` runs with *native video*, because its own conversion would scale first. A description that fails to parse crashes the process in gst1-java-core 1.4 (it reads the freed error), so size ranges are never `[1,1]` |
| Video in tiles and the slideshow | Media3 ExoPlayer on a `TextureView` (`SlideVideoView`, `TilePlayback`) | **Chosen (milestone 4): the system GStreamer through `gst1-java-core` 1.4.0** (LGPL-3.0, on JNA 5.19.1, Apache 2.0 / LGPL-2.1). `GstVideo` runs `playbin` with an `appsink`: GStreamer converts and scales each frame to the size asked for, and it becomes an immutable Skia image off the UI thread. Without GStreamer (`GstRuntime.available` false) videos keep their icons. The candidates, checked on 2026-12-27: vlcj is GPL-3.0+ (or a paid licence), so shipping it makes the whole app GPL; Ubuntu builds libmpv as GPL; gst1-java-core is LGPL and its jar ships unchanged (`rules.pro` keeps it), so the app's own licence is free. GStreamer is on every Ubuntu desktop (Videos uses it); H.264 needs `gstreamer1.0-libav`, and hardware decoding the `va` elements of `gstreamer1.0-plugins-bad` |
| Listening (books, lectures) | `PlaybackService` + `BookPlayer` on Media3, media session, notification | The same player library, audio only. Media keys and the GNOME media widget need MPRIS over D-Bus (later, §5.2) |
| PDF pages | Android's PDF renderer (`PdfFile`, `PdfGuard`) | **Chosen (milestone 5): Apache PDFBox 3.0.8** (Apache 2.0, pure Java, with pdfbox-io, fontbox and commons-logging). `PdfBoxFile` renders pages into AWT images (`PDFRenderer.renderPageToGraphics`, on white), and gives text, Find, selection and links on every file, so Linux documents are always *extended*. Passwords work; encrypted, damaged and empty files give the same `PdfError` kinds as Android. Being pure Java, a bad file throws or runs into the viewer's watchdog instead of taking the process down, so there is no child process and no `PdfGuard`. Big streams go to temporary files (`IOUtils.createTempFileOnlyStreamCache`). Its font list is kept in `$XDG_CACHE_HOME/media-viewer/.pdfbox.cache` (`pdfbox.fontcache`). Tiles show page 1 and the page count |
| Databases | `SQLiteOpenHelper` (`MetaStore`, `HistoryStore`) | **Chosen: `org.xerial:sqlite-jdbc`** (Apache 2.0, SQLite and its native libraries in one jar, no required dependencies). The package runtime adds `java.sql`. `meta.db` (milestone 3) uses `MetaSchema` from `core`, which Android's `MetaStore` uses too, and keeps the schema version in `user_version` as `SQLiteOpenHelper` does. `history.db` (milestone 4) uses `HistorySchema` from `core` the same way: Android's tables, queries and migrations, never dropped. A database newer than the app is left alone and nothing is kept |
| Settings | DataStore on a `Context` path | DataStore on the path in §3.5 |
| MTP devices (phones, cameras) | `android.mtp` + USB host API behind `MtpDriver` | **Chosen (milestone 5): the folders GNOME mounts** under `$XDG_RUNTIME_DIR/gvfs/` (`mtp:`, `gphoto2:`), listed with the drives (§4.1) and read as files, so the app has no MTP driver of its own (`NoDevices`). **Verify** with a phone: speed of listing and thumbnails over gvfs, and the watchdogs. Later, if needed (KDE mounts no MTP folder): a `MtpDriver` on libmtp |

**The video measurement (start of milestone 4).** A test window with 12 tiles playing 720p clips and one full-window 1080p video, on the reference machine. Pass: no dropped frames in the full-window video and under 150 % of one CPU core for the 12 tiles. If it fails, the options are fewer playing tiles on Linux (first frame plus scrub strip only, which the tiles already do while a folder is listing) or the alternative in §10.

`tools/video-bench.sh [FOLDER]` runs it (`VideoBench.kt`, Gradle task `:desktop:videoBench`): without a folder it makes 20 s H.264 test clips (720p and 1080p, 30 fps) with ffmpeg; `COUNT=4` sets the number of tiles. It prints the process's CPU time in % of one core, the frames GStreamer delivered, the frames its sink dropped as late, and how often Compose redrew.

Measured on 2026-12-28 in the build container (GStreamer 1.24.2, software decoding, Xvfb with software rendering, not the reference machine):

| Phase | CPU (% of one core) | Delivered | Dropped |
| --- | --- | --- | --- |
| 12 tiles, 720p | 590 % | 355.9 fps of 360 | 0 |
| 4 tiles, 720p | 226 % | 119.2 fps of 120 | 0 |
| Full window, 1080p | 148–149 % | 29.8–29.9 fps of 30 | 0 |

Decoding alone (`gst-launch-1.0` to a `fakesink`, same clips) took 445 % for the 12 tiles and 63 % for the 1080p video, so the 12-tile target fails here because of software decoding, not the app. The full-window video passes. The Android app plays at most 4 tiles at once (`MAX_LIVE` in `TilePlayback`), and the Linux tiles keep that cap. **To run on the reference machine** with GPU rendering and VA-API decoding before the tiles are judged.

---

## 5. Desktop behaviour

### 5.1 What the shared screens already do

The Android app is used with a mouse and keyboard on DeX and Chromebooks, so the first Linux build starts in that mode with nothing to detect: resizable window, keyboard navigation, mouse clicks and wheel, hover, right-click, dropping files into the app, the mouse Back button (`MouseBack.kt`). README §2 describes each.

Differences on Linux from the first build on:

- The window title is `folder — Media Viewer`; size, position and maximised state are remembered.
- `media-viewer PATH` opens a folder, or a file's folder with the file selected.
- Closing the window quits. The Android "press Back again to exit" step is skipped.
- The permission screen, the "Maximise the window" hint and the TV layout never appear.

### 5.2 Desktop additions (after parity)

The earlier plan designed a full desktop interface (its §4, in the history). These parts are worth building in Compose once parity is reached, in this order. Each is a separate task with its own design.

1. System trash, so deleted files show in Files, with Undo. **Done** (§4.1).
2. A sidebar with favourites, recent folders and drives in wide windows, replacing the root screen there. The owner asked for it (2026-12-27) on every wide screen, Android TV, tablets, DeX and Chromebooks included, so it is decided by the window width in the shared screens, and it comes right after the folder grid is shared (milestone 2), before parity. With it, the owner asked (2026-12-27) for the home screen's items to be reordered within their section: by mouse drag, by keyboard, and by long-press and drag on touch and TV.
3. A path bar that turns into a location entry (`Ctrl` + L) with suggestions. **Done** as a bar over the breadcrumbs (`Ctrl` + L, F6, `Alt` + D).
4. Always-on multi-selection: `Ctrl` / `Shift` + click, `Ctrl` + A, rubber band.
5. MPRIS, so media keys and the GNOME media widget control listening. **Done** (2026-12-28) through **`dbus-java` 5.2.2** (MIT, on the JDK's own Unix sockets; it brings `slf4j-api`, which logs nothing without a provider). `Mpris` exports `/org/mpris/MediaPlayer2` as `org.mpris.MediaPlayer2.mediaviewer` (`…instanceN` for a second copy): play, pause, next, previous, seek, set position, the speed as *Rate*, *Raise*, and the title, folder, length and cover (a PNG under `$XDG_CACHE_HOME/media-viewer/mpris`). Signals: `PropertiesChanged` on every change but the position, `Seeked` on jumps. No session bus, no MPRIS. The .deb runtime adds `jdk.security.auth`, which dbus-java reads the user id from for the bus login.
6. Copy and paste of files to and from Files; drag out of the app.
7. Archives, batch rename, tabs and list view. List view **done** as the details view (`Ctrl` + 2) in wide windows.
8. SSH hosts (owner, 2027-01-01): file and folder browsing only, on Linux only. No terminal, remote commands, port forwarding or writes to the SSH configuration. Built in three steps, all **done**:
   - **Hosts, mount, browse.** The home screen's *SSH* section (`HomeOrder.SSH`, below *Storage*) lists the `Host` entries of `~/.ssh/config` and its `Include` files, without wildcard and negated patterns (`SshConfig`, in `core`). `ssh -G <alias>` gives the host name, user, port, HostKeyAlias and whether ProxyJump or ProxyCommand is set; like ssh itself, it runs the config's `Match exec` commands. A tap runs `sshfs <alias>: $XDG_RUNTIME_DIR/media-viewer/ssh/<alias> -o reconnect,ServerAliveInterval=15,ServerAliveCountMax=3,ConnectTimeout=10,idmap=user` and opens the mount, which is the remote home folder. Keys and the agent sign in silently; passwords and passphrases go to `SSH_ASKPASS` (else `ksshaskpass` or another installed askpass, with `SSH_ASKPASS_REQUIRE=prefer`). A host is known as ssh decides it: `ssh-keygen -F <name> -f <file>` (the name `SshConfig.knownHostsName` gives) over every file of `userknownhostsfile` and `globalknownhostsfile` from `ssh -G` (`SshHost.knownHostsFiles`; `none` is no file), so a key in `/etc/ssh/ssh_known_hosts`, in a file of the user's own choice, or a `@cert-authority` line that signs the host's certificate counts. When the configuration says `StrictHostKeyChecking no` or `off` (`ssh -G` prints `false`), the app neither asks nor passes its own `StrictHostKeyChecking`, as ssh then connects without a check. Any other host not found is scanned with `ssh-keyscan`, and its Ed25519 fingerprint (else ECDSA, else RSA) is shown in the app once; after *Connect* sshfs runs with `StrictHostKeyChecking=accept-new`, and the key ssh saved must have the fingerprint shown, or the mount is undone; when ssh saved it in none of the files (`UserKnownHostsFile /dev/null`), there is nothing to compare and the mount stays, with the host in neutral grey. **Verify** against real hosts: one signed by a certificate authority, one in the global file, and a dev VM with `UserKnownHostsFile /dev/null` and `StrictHostKeyChecking no` (ssh-keygen's and ssh -G's output was checked with OpenSSH 9.6). A host behind a proxy can't be scanned: ssh asks through askpass itself (`StrictHostKeyChecking=ask`). The section is hidden when `sshfs` or `ssh` isn't on `PATH`.
   - **What differs on a mounted host.** Delete always asks and deletes for good (no trash, no *Undo*), also in the slideshow; *Move to trash* isn't offered. A delete never follows a symbolic link (`FileOps.deleteTree`, a `Files.walkFileTree` walk): the link goes, what it points to stays. sshfs passes a link's target through unchanged, so an absolute link on the host would resolve on this computer, and `File.deleteRecursively()` walked into it. **Verify** on a host: a folder holding `link -> /tmp/x` and `link -> ../outside` is deleted while `/tmp/x` and `outside` on this computer and the host stay. The open folder is listed again every 3 s and when the window gets the focus. Everything else works as in a local folder, video thumbnails, folder collages, live video in selected tiles and disk usage included; on a slow link *Settings → Performance* (Auto, the default) leaves the heavy parts out by itself (USAGE.md, *Settings*; `HeavyWork`). The mounted hosts are volumes (`Volume.remoteHost`), so the location bar starts at the alias and Up stops at the home folder; *Storage* leaves them out. Opening a folder of a host that isn't mounted (location bar, Back) connects first; a start-up restore skips it instead, so the app never connects by itself. A second tap while a host connects does nothing.
   - **Timeouts.** A folder's first check when it opens (`SshHosts.guarded`, after `MtpConnection`'s) has 5 s: a call that doesn't answer marks the host *not responding*; its listings then fail at once, and the window never waits on it. A watchdog thread lists each mount's root every 5 s, marks the host when that doesn't answer in 5 s and clears the mark when one answers; a probe still stuck keeps it. The open folder's poll never marks the host: a poll listing that takes longer than 5 s (tens of thousands of files on a slow link) is left running and its answer taken at a later round, with no second listing meanwhile, and the first poll waits until the folder's own listing has finished, so a slow folder opens instead of failing as *not responding*. **Verify** on a slow link with a folder of tens of thousands of files. Deletes have 2 minutes each. Other file work on a host (copy, move, thumbnails) has the watchdogs it has on a local drive. **verify** how sshfs behaves on a dropped connection with `reconnect`: whether calls fail or hang until the 45 s keep-alive gives up.
   - **Unmounting.** `fusermount3 -u` (then `-u -z` when busy) at quit, from a shutdown hook too, and after 10 minutes without a folder of the host open. At start, sshfs mounts under the folder left by a crashed run are unmounted (`-u -z`), unless another copy of the app holds `.lock` there.
   - **Remembered folders.** Recent folders and favourites on a host keep their mount path, which has the alias in it, so they stay valid across runs. They are dimmed while the host isn't mounted or doesn't answer, as remembered MTP devices are, and a tap connects first.
   - Tested in `core` (`SshConfigTest`, `SshMountsTest`: config parsing with `Include`, `ssh -G` output, the known_hosts name, key fingerprints, the mount table, the idle rule, the poll diff) and in `desktop` with a fake `SshRunner` (`SshHostsTest`: the sshfs command line and askpass, the fingerprint question, a changed key, proxied hosts, stale mounts, the idle unmount, a hung call). **verify** on a real host: ksshaskpass prompts, the fingerprint dialog, a dropped connection, the idle unmount, and files owned by another uid (`idmap=user`).
   - **Availability.** Each host is probed with a TCP connect to its resolved host and port (2 s, all at once) when the home screen opens and when the network changes: `ip monitor address route` runs as a child process and prints a line per change, and a probe follows once the lines stop for 1.5 s, so nothing polls (without `ip`, only the home screen probes). Unreachable hosts are hidden; *Settings → Home screen → Show unavailable hosts* lists them dimmed and not tappable (`HostRows`). Hosts behind ProxyJump or ProxyCommand can't be probed and always show, as do mounted ones. **verify** `ip monitor` on Kubuntu after a Wi-Fi switch and a VPN coming up.
   - **Colour per host.** The host key fingerprint from the same files as the host key check (`ssh-keygen -l -F <name> -f <file>`) gives the colour; a certificate authority's key (the line under `# Host … found: line N CA`) is no host's own and gives none, so such a host stays grey. Of several keys the Ed25519 one is taken, else ECDSA, else RSA; its fingerprint is saved per alias (`host_keys`) and picked again only when known_hosts loses that key (`SshMounts.chooseKey`). `HostColors` hashes it to one of 10 hues, and a host whose hue another has takes the next free one, in config order. The hue a host is first given is saved per alias (`host_assigned_hues`) and kept, so adding a host above another with the same hue moves no colour; only a new host looks for a free hue, a colour chosen in Settings still wins, and a host gets a new hue only when its saved fingerprint is replaced (`HostColors.stillValid`, `HostColors.remember`). `HostPalette` draws them with one saturation and lightness: darker on the light theme, lighter on dark and AMOLED. The colour is on the host's home row, and tints the folder view's top bar and background and the information panel while a folder of that host is open (`HostTint`, over the colour scheme); local folders stay neutral. A host not yet in known_hosts is grey until its key is accepted. *Settings → Home screen* sets a host's colour by hand (*Auto* gives it back). **verify** the tint's contrast on all four themes.
9. Docker containers (owner, 2027-01-01): file and folder browsing of running containers only, on Linux only, building on item 8. No start, stop or restart, logs, terminal, images, volumes, networks or stopped containers, and nothing on Android. No new dependency: everything goes through the `docker`, `ssh` and `sshfs` programs. Two steps, in one pull request:
   - **Hosts, containers, reasons.** The home screen's *Docker* section (`HomeOrder.DOCKER`, below *SSH*) has one group per Docker host, *This computer* first and then SSH aliases in the configuration's order, and one row per running container that has a shell, `stat` and `dd`: name (the first of `Names`) and image. An SSH host's rows take its colour (item 8); this computer's stay neutral. This computer runs `docker …`; an SSH host runs `ssh -o BatchMode=yes -o ConnectTimeout=5 -o ControlMaster=auto -o ControlPath=$XDG_RUNTIME_DIR/media-viewer/ssh/cm-%C -o ControlPersist=60 -- <alias> 'docker …'` (`DockerCommands`, in `core`), so the local machine needs no Docker, the SSH configuration applies, a background check never prompts, and one connection per host is shared for a minute. Each call has a timeout (10 s here, 20 s through ssh) and goes through `DockerRunner` (desktop), which tests replace.
   - **Shown or not.** A host is shown when `docker version --format '{{.Server.Version}}'` answers (only the daemon's answer makes it exit 0) and `docker ps --format '{{json .}}'` lists at least one container (`DockerRules.shown`); the section is hidden when none is. *Settings → Home screen → Docker* is the only place that says why a host isn't shown (`DockerReasons`, from the exit code and standard error: ssh's 255 with *Permission denied* is a password sign-in, *Host key verification failed* an unaccepted key, any other 255 or a timeout an unreachable host; 127 or *command not found* no Docker; *permission denied … docker daemon / API / docker.sock* the docker group; *Cannot connect to the Docker daemon* / *failed to connect to the docker API* a stopped service). SSH hosts Docker was found on before but the probe didn't reach are listed there as not checked.
   - **When hosts are checked.** This computer: each time the home screen opens. An SSH host: after it is mounted in *SSH*, once per run, until Docker is found on it; it is then remembered (`docker_hosts`) and checked when the home screen opens, after the availability probe (item 8) and only if it answered (`DockerRules.toCheck`); a host behind ProxyJump or ProxyCommand, which the probe can't reach, is checked each time (ssh in BatchMode, so never a prompt). **Verify** with a remembered Docker host behind a jump host. The other hosts of the configuration are never signed in to in the background.
   - **Kept current.** While a home screen is visible (full screen or as the panel), each host whose daemon answered, with or without running containers, has one `docker events --filter type=container --format '{{.Action}}'` stream; no polling. An action that changes what runs (`start`, `die`, `stop`, `kill`, `destroy`, `rename`, `pause`, `unpause`, `restart`, `oom`) lists that host's containers again once the burst stops for 0.5 s; `exec_*` and `health_status` don't, as every `docker exec` of the next step makes them. A stream that ends by itself checks its host again after 5 s and starts again if it still answers. Hosts where the daemon answered but no container runs are watched too, so the first container that starts shows up without reopening the home screen.
   - Tested in `core` (`DockerTest`: `docker ps` lines, the flat JSON reader, the event filter, the failure reasons with real error texts, the ssh command and its quoting, which hosts show and which are checked) and in `desktop` with a fake `DockerRunner` (`DockerHostsTest`: the calls, reasons, the events stream, a burst listed once, a stream that ends, the file tools check, the mount, the unmount of a stopped container), `SshHostsTest` (the passive sshfs mount and its end at the unmount) and `ShellSessionTest` (the session, `ContainerFiles` and the scripts against this computer's own `sh`); `SftpServerTest` and `ContainerFilesTest` in `core` cover the protocol (handles, batches, reads from one block, writes sent at close, open flags, posix-rename) and the scripts with their quoting. `DockerTest` also covers the mount names. **verify** on a real host: a rootful and a rootless daemon on this computer and over ssh (rootless needs `DOCKER_HOST` in the non-interactive shell ssh starts), the shared connection under `$XDG_RUNTIME_DIR`, and whether closing an events stream through ssh ends the remote `docker events`.
   - **Browsing a container** (owner's choice, 2027-01-01: the SSH hosts' sshfs mounts, so no second file layer, and the app itself as the SFTP server, so nothing is needed in the container but a shell; this replaced the earlier plans of a Docker `MtpDriver`, of `/proc/<pid>/root` and of the container's own `sftp-server`). The first time a container is listed, one `docker exec <id> sh -c 'command -v stat >/dev/null && command -v dd >/dev/null'` checks for the file tools (`ContainerFiles.FIND_TOOLS`), kept per container id (a check that timed out is tried again at the next listing); a container without them, as distroless images, isn't listed, and Settings names it: *no file tools inside the container*. A tap runs `sshfs <mount>:/ $XDG_RUNTIME_DIR/media-viewer/ssh/<mount> -f -o passive,transform_symlinks,uid=<uid>,gid=<gid>` (`SshHosts.mountServed`): in passive mode sshfs speaks SFTP over its own input and output, and `SftpServer` (core) answers it on a thread of its own, the part of SFTP v3 sshfs uses: INIT (with `posix-rename@openssh.com`), REALPATH, STAT / LSTAT / FSTAT, READLINK, OPENDIR / READDIR in batches of 100, OPEN / READ / WRITE / CLOSE, SETSTAT (size and mode; times are left), REMOVE, MKDIR, RMDIR, RENAME; SYMLINK, `statvfs` and the rest are *unsupported*. A symbolic link is shown as the link (LSTAT and READDIR: `stat` without `-L`, mode type `0xA000`; STAT follows it; READLINK runs `readlink`), so Search, folder sizes and deletes, which don't follow links, stop at it (`/proc/self/root` points back at `/`), and a dangling link is listed and can be removed; `transform_symlinks` makes an absolute link point inside the mount, not at this computer's files. **Verify** in a BusyBox container (Alpine): links listed, opened and deleted as with GNU coreutils 9.4 (checked), and a folder of 120,000 files listed whole (`printf '%s\0'` and `xargs -0` in BusyBox). `ContainerFiles` (core) does each request as a short `sh` script that GNU coreutils and BusyBox both run: `stat -c '%f %s %Y %u %g %n'` for a folder, its names (`.[!.]* ..?* *`) handed over by `printf '%s\0' | xargs -0`, or 200 at a time by a shell loop where there is no xargs, never all as the arguments of one program (the names of 120,000 files are over the kernel's limit: stat printed nothing and the folder looked empty; 120,000 files list in 1.4 s with xargs and 9.3 s without, checked with dash and GNU coreutils 9.4; a stat or xargs that can't run fails the listing instead of showing it empty; a name with a line break is dropped), `dd bs=4096 skip= count=` for reads (at least 512 KB per request, the last block kept per open file, as sshfs reads in small pieces), `mv -f`, `rm -f`, `mkdir`, `rmdir`, `truncate -s`, `chmod`; exit codes 2, 3 and 4 give *no such file*, *permission denied* and *failure*. The scripts run in long-lived `docker exec -i <container> sh` sessions, up to 3 per mount (`ShellSession`, through the ssh command above for an SSH host, so it shares its connection), each in a subshell with nothing on its input, its output ended by a random marker line with the exit code, so binary output passes; a call over 10 s here (20 s through ssh) kills the session and the next call starts another. A file opened for writing is kept in `$XDG_CACHE_HOME/media-viewer/docker` and sent whole at close with one `docker exec -i <container> sh -c 'cat > <path>'` (the same timeout, plus a second per MB); an existing file opened without truncating is read in first. sshfs ends at the unmount, and the server and the session with it. The mount's name is `docker+<container>` here and `docker+<container>+<alias>` on an SSH host (`DockerMounts`; container names can't hold `+`), so it sits beside the hosts' mounts and gets everything item 8 gives them: the watchdog and *not responding*, the 3 s poll and the poll on focus, delete for good after asking, the idle unmount, the unmount at quit and after a crash, remembered folders dimmed while not connected, and a tap on one mounting again. The location bar shows `nas · web` (`DockerMounts.label`, the volume's label), and the folder view and information panel take the SSH host's tint; this computer's containers stay neutral. A container that is no longer in `docker ps` (an event, or the next check) is unmounted, so its open folder closes as an unplugged drive's does; a host that doesn't answer leaves its mounts to the watchdog. The scripts run as the container's default user (`USER` of the image, usually root). Without `sshfs` the rows still show, and a tap says it is needed. Lookups (stat, readlink, realpath, opening and reading folders and files for reading) are answered on 4 threads at once, so a slow listing doesn't hold up the watchdog or a read; any other request waits for the ones before it, and the ones after it wait for it, so a change is seen as when answered in order. A container has up to 3 shell sessions (`ShellSessions`; the one used last is taken first, so light browsing starts one), so a long listing holds one while stats and reads take the others; in a bucket the requests run at once. **verify** on a real host: Debian and Alpine (BusyBox) containers, thumbnails and video seeking speed here and through ssh, copy in and out, a container stopped while open.

10. AWS accounts (owner, 2027-01-01): EC2 instances and S3 buckets on the home screen, on Linux only. No new dependency: accounts go through the `aws` program (AWS CLI v2; 2.9 or later for buckets), one profile of its configuration at a time, so static keys, roles, credential helpers and SSO work as the CLI has them. The app reads none of the CLI's configuration or credential files itself and keeps no credentials on disk. Nothing on Android. Four stages, in one pull request:
   - **Profiles, instances, reasons.** `aws configure list-profiles` lists the profiles, and all of them are checked at once; at most 8 `aws` processes run together, as each is a Python process of 50-100 MB. `sts get-caller-identity` gives a profile's account. Its buckets come from `s3api list-buckets --page-size 1000`, and its running instances from every region enabled for the account: `ec2 describe-regions` in the profile's own region (else `us-east-1`), then `ec2 describe-instances` with a `running` filter in each region, all at once. Every call runs with its standard input closed and without a terminal (`setsid`), so a profile that wants an MFA code fails at once instead of waiting. Each call has a timeout: 10 s for one that reads the configuration, 30 s for one that reaches AWS. A failure is put in plain words from botocore's message templates (`AwsState`): AWS CLI not installed, no profiles, SSO session expired, needs an MFA code, no permission to list instances or buckets, no network, no answer within N s, or else the CLI's last error line. Profiles are checked when the home screen opens, at most every 5 minutes (`AwsRules.CHECK_EVERY_MS`), and by *Refresh*. The last result is kept between runs (`aws-instances.tsv` in the cache: names, ids, regions, addresses and bucket names, no credentials), so the sections show at once. A check that fails for want of a network or an answer keeps the earlier list, marked *not updated* (`AwsRules.merge`).
   - **Instances section** (`HomeOrder.INSTANCES`, below *Docker*). There is one group per profile with running instances, headed by the profile's name when there are several, and one row per instance with its Name tag (else its id) and region, sorted by name, region and id. When an entry of the SSH configuration points at the instance (`ssh -G`'s HostName is one of its public or private addresses or DNS names, `AwsSsh.entryFor`), its row opens through that entry as the *SSH* section does and shows whether it is connected. Any other row copies `ssh <address>` when clicked, the public address before the private one. Each account has a colour, as SSH hosts do (item 8): from the account id, or chosen in *Settings → AWS*. An SSO profile whose session expired gets a *Sign in to <profile>* row instead. It runs `aws sso login`, which opens the AWS page in the browser, and the row shows the code and the page until the sign-in ends (*Copy link*, *Copy code*, *Cancel*). The other expired profiles are checked again afterwards, as profiles of the same SSO session share the new token. *Settings → AWS* has a line per profile (its account, numbers of running instances and buckets, or why it failed), *Sign in* and *Cancel* for an expired SSO profile, *Refresh*, and each account's colour.
   - **Buckets section** (`HomeOrder.BUCKETS`, below *Instances*). There is one group per profile with buckets, and one row per bucket with its region. A click mounts the bucket beside the SSH hosts (`s3+<bucket>+<profile>`, `AwsMounts`) and opens its top as `s3://<bucket>/`, in its account's colour. ⏏ and *Disconnect* unmount it; *Copy S3 URI* copies `s3://<bucket>`. As with a container (item 9), the bucket is mounted with `sshfs -o passive` and the app answers the SFTP requests itself (`SftpServer`), here from `S3Files`, which speaks S3's HTTP API: ListObjectsV2, HEAD and ranged GET. Each request is signed with AWS Signature Version 4 (`SigV4`, checked against botocore's copy of the AWS test suite). The profile's credentials come from `aws configure export-credentials`; they are kept in memory only and fetched again 5 minutes before they expire, or when S3 says they have. Keys split at `/` make the folders, as in the S3 console. A folder's listing is kept for 30 s, so the `stat` sshfs sends for each entry costs no request. The folder view doesn't list a bucket folder through sshfs, which reads a folder to its end before the app sees any of it: `PagedListing` asks `S3Files.page` for one ListObjectsV2 page (1,000 keys) at a time and shows each as it comes, with types from the names only (no file is read to find one). After *Settings → AWS → Big bucket folders* entries (10,000, 25,000 by default, 50,000, 100,000, or a number typed in, 1,000 to 10,000,000) it stops with *25,000 listed — tap to load more*, which lists the next as many. The keys of those pages answer sshfs's `stat`s for 30 s, but not a name they don't hold, as the listing isn't whole. A bucket folder of one page is polled with that page every 3 s; a bigger one isn't polled (each round would list it all again): F5 lists it again. When `list-buckets` didn't give a bucket's region, the first request asks S3 for it (`x-amz-bucket-region`). A bucket name with dots is addressed path-style, because it doesn't match S3's certificate.
   - **Changes in a bucket** (owner, 2027-01-02). A file goes to S3 when sshfs closes it. Up to 64 MiB it is one PUT. Above that it is a multipart upload in parts of 16 MiB (larger parts when it would need more than 10,000), and the upload is aborted when a part fails, so S3 keeps no parts. Each body's SHA-256 is signed. A new folder is the console's empty `name/` object, and a folder can be removed once only that marker is left in it. S3 has no rename, so a renamed file is copied (CopyObject, or in parts of 512 MiB above 5 GB) and then deleted. A folder moves page by page: 1000 keys are listed, copied and deleted (DeleteObjects) at a time. Any size therefore takes the same memory, and a move that stops partway leaves every object under one name or the other. Before the last entry of a folder is deleted, its marker is written, so the folder open in the app doesn't vanish. The kept listing says whether the entry is the last one, so this usually costs no extra request. Cutting a file to 0 bytes, or to any size up to 64 MiB, sends the object again. A mode change is accepted and does nothing, as S3 has no modes, and times can't be set. A request S3 couldn't answer (500, 503) is sent once more after 1 s. S3 can't be asked whether a write is allowed, so the first change it refuses (403) makes the bucket read-only until it is mounted again. The modes then say so, and with sshfs's `default_permissions` the kernel refuses further writes at once. The folder view offers no changes, its status line says *Read-only:* with S3's reason, and the bucket's home row says *read-only* (`AwsAccounts.readOnlyBuckets`). **Delete** asks first, naming `s3://<bucket>`, because there is no trash and no *Undo*, in a versioned bucket too. An upload is staged whole in the app's cache folder first (`aws-uploads`), so it needs that much free space.
   - Tested in `core` and in `desktop`. `AwsTest` covers the CLI's output, failure reasons from real error texts, the home screen rules, SSH matching and the kept list. `S3Test` covers SigV4 against the AWS test suite, ListObjectsV2 pages, folders from keys, and the region and credential retries. It also runs every change against `FakeS3`, an in-memory bucket that checks each signed body, including a file written through `SftpServer`. In `desktop`, `AwsProfilesTest` runs against a fake `AwsRunner`: parallel checks, timeouts, no terminal, SSO sign-in. **Verify** against a real account: an SSO sign-in, a profile that needs an MFA code, an upload over 64 MiB, a folder move, and a profile that may only read.

**Done at the owner's request (2026-12-27), after a review of Dolphin, Nautilus and Nemo:** Dolphin's keys in the folder view (USAGE.md lists them), with type-to-filter replacing the single-letter keys; new windows (`Ctrl` + N) and a terminal in the folder (`Shift` + F4) on Linux; drives as Dolphin's *Devices* (§4.1), with ⏏; the home panel shown or hidden with F9; the information panel (F11); `Shift` + Delete. A *Trash* place (milestone 4 leftovers): a row under *Storage* opens `TrashScreen`, which lists the `.trashinfo` entries of the home trash and of each mounted drive's `.Trash/$uid` and `.Trash-$uid`, with *Put back*, *Delete for good* and *Empty trash*. **Done at the owner's request (2026-12-27), the home panel round, in the shared screens (so wide Android screens have it too):** the panel's width dragged by its edge with the mouse or a finger, kept as a setting (`home_panel_dp`, 240 dp to half the window); *Recent* as a column in the panel, the row of tiles staying on the full-screen home; the sections themselves put in order by drag, keyboard and ↑ / ↓ like *Arrange* (`HomeOrder.SECTIONS`, saved under `sections` in `home_orders`); a ⋮ menu on each section title with *Move up / down*, *Arrange sections* and *Hide*, and a list in *Settings → Home screen* to show them again (`home_hidden`). **Verify** on a tablet or DeX: the edge drag with a finger, and the resize pointer.

Still open from that review: tabs, split view (F3), the terminal panel (F4). Rubber-band selection and dragging out of the window: done 2026-12-28 (PR #30).

---

## 6. Build

### 6.1 Development setup (Ubuntu 24.04)

```bash
sudo apt install openjdk-21-jdk fakeroot binutils
```

- **JDK 17 or newer, the full JDK**: packaging needs `jlink` and `jpackage`, which a JRE does not have. The project compiles for Java 17 (`jvmTarget`); JDK 21 builds it.
- **`fakeroot`** and `dpkg-deb` (always present on Ubuntu) are used by `jpackage` to write the `.deb`; **`binutils`** gives `objcopy`, which `jlink` uses to strip the bundled runtime.
- The Android SDK is needed only for the Android app. `core` and `desktop` build without it once `app` is not part of the task (**verify**: Gradle configures every module, and the Android plugin may ask for the SDK even for `:desktop:run`; if so, the fix is a `local.properties` with `sdk.dir` or building on a machine that has the SDK).

```bash
./gradlew :core:test                 # logic tests, no display needed
./gradlew :desktop:run               # start the Linux app from source
./gradlew :desktop:run --args="$HOME/Pictures"
./build-deb.sh                       # debug .deb in release/
./build-deb.sh --variant release --smoke-test
./build-apk.sh                       # the Android app, unchanged
```

### 6.2 Gradle configuration

`gradle/libs.versions.toml`, additions:

```toml
[versions]
compose-multiplatform = "1.8.2"

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
compose-multiplatform = { id = "org.jetbrains.compose", version.ref = "compose-multiplatform" }
```

Root `build.gradle.kts`: add both plugins with `apply false`. `settings.gradle.kts`: `include(":core", ":desktop")`. The repositories already listed (`google()`, `mavenCentral()`) are enough: Compose Multiplatform is on Maven Central, and it needs `androidx.annotation` and `androidx.lifecycle` from Google's repository.

`desktop/build.gradle.kts` (this file, with a one-window `main()`, was built and packaged on 2026-12-26; §9):

```kotlin
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
}

compose.desktop {
    application {
        mainClass = "com.mediaviewer.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "media-viewer"
            packageVersion = "0.1.0"
            description = "Browse folders of GIFs, videos and images"
            // jlink keeps only the listed Java modules. Defaults: java.base, java.desktop, java.logging,
            // jdk.crypto.ec. Run ./gradlew :desktop:suggestRuntimeModules after adding a library.
            // modules("java.sql")
            linux {
                debMaintainer = "name@example.com"
                debPackageVersion = "0.1.0+" + (project.findProperty("gitHash") as? String ?: "dev")
                menuGroup = "AudioVideo"
                appCategory = "video"
                shortcut = true
                // iconFile.set(project.file("icon.png"))
            }
        }
    }
}
```

Notes on this file:

- **No `jvmToolchain(17)`.** With it, Gradle refuses to build unless a JDK of exactly version 17 is installed (*"Cannot find a Java installation on your machine matching … languageVersion=17"*). Setting the target instead lets JDK 21 build Java 17 bytecode.
- **`compose.desktop.currentOs`** pulls the Skia binary for the machine that builds, so the package is for that machine's architecture only.
- **`packageVersion`** must be `MAJOR.MINOR.PATCH`. `debPackageVersion` may carry the git hash, as the APK's version name does; `build-deb.sh` passes `-PgitHash`.
- **`debMaintainer`** must be a real address before the package is published; `build-deb.sh` warns about a placeholder.

Minimal `desktop/src/main/kotlin/Main.kt` to start from:

```kotlin
package com.mediaviewer.desktop

import androidx.compose.material3.Text
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Media Viewer") {
        Text("Media Viewer")
    }
}
```

### 6.3 Gradle tasks of the desktop module

| Task | Does |
| --- | --- |
| `:desktop:run` | Starts the app from source |
| `:desktop:runRelease` | Starts the ProGuard-shrunk build, to find missing ProGuard rules without packaging |
| `:desktop:createDistributable` | The unpacked app with its runtime in `desktop/build/compose/binaries/main/app/`, without a package |
| `:desktop:runDistributable` | Starts that unpacked app |
| `:desktop:packageDeb` | Debug package in `desktop/build/compose/binaries/main/deb/` |
| `:desktop:packageReleaseDeb` | Release package (ProGuard shrinking, no optimisation) in `desktop/build/compose/binaries/main-release/deb/`; runs `verifyReleaseJars` first |
| `:desktop:verifyReleaseJars` | Links every class of the ProGuard output (`VerifyJars.kt`) and fails on bytecode the JVM rejects: ProGuard's optimiser once broke `FolderScreen` |
| `:desktop:packageUberJarForCurrentOS` | One runnable `.jar` (needs an installed Java) |
| `:desktop:suggestRuntimeModules` | Lists the Java modules the app needs, for `modules(...)` |

`build-deb.sh` runs `packageDeb` or `packageReleaseDeb` and checks the result; use it instead of calling the tasks directly.

---

## 7. Packaging

### 7.1 `build-deb.sh`

```bash
./build-deb.sh                                  # debug package
./build-deb.sh --variant release --smoke-test   # release package, started once to prove it runs
./build-deb.sh --clean --install                # rebuild and install on this machine
./build-deb.sh --help
```

| Step | What it does |
| --- | --- |
| Prerequisites | Checks for Linux with `dpkg`, the desktop module, a JDK 17+ that has `javac`, `jlink` and `jpackage` (it looks in `JAVA_HOME`, `PATH`, `/usr/lib/jvm`, SDKMAN and `~/.jdks`, and sets `JAVA_HOME` for the build), `fakeroot`, `dpkg-deb` and `objcopy`. Anything missing is listed with one `apt install` line. |
| Build | `./gradlew :desktop:packageDeb` or `:desktop:packageReleaseDeb`, with the git hash for the version. |
| Check | Reads the package: name, version, architecture equal to this machine's, the launcher, the menu entry and the bundled Java runtime must be there. |
| Collect | Copies it to `release/`, for example `release/media-viewer_0.1.0+782fd7d_amd64.deb`. The debug variant ends in `-debug.deb`. |
| `--smoke-test` | Unpacks the package into a temporary folder, starts the app for 10 s (under `xvfb-run` when there is no display) and fails if it exits or logs an exception. |
| `--install` | `apt-get install` of the new file, with `sudo` when not root. |
| `--refresh-deps` | Downloads dependencies again, for the case where a download failed and Gradle remembers the file as missing. |

### 7.2 What is in the package

Read from a package built on 2026-12-26 (§9):

- Everything installs under `/opt/media-viewer/`: the launcher `bin/media-viewer`, the app's `.jar` files and `libskiko-linux-x64.so` in `lib/app/`, and the Java runtime in `lib/runtime/`.
- The post-install script registers `media-viewer-media-viewer.desktop` in `/usr/share/applications` with `xdg-desktop-menu`, so the app shows in the applications menu. The launcher is **not** on `PATH`; a `media-viewer` command needs a link in `/usr/bin` (§10).
- `Depends:` is filled in by `jpackage` from the libraries the runtime links to **on the build machine**. Built on Ubuntu 24.04 it names `libasound2t64`, `libglib2.0-0t64` and `libpng16-16t64`, which older releases don't have. Build on the oldest release that must be supported.
- Size for an empty window: 50 MB (133 MB installed) for debug, 36 MB (118 MB installed) for release. Most of it is the Java runtime and Skia. At milestone 5 (2026-12-28): 104 MB (184 MB installed) for debug, 60 MB (134 MB installed) for release.
- Native libraries loaded at run time (GStreamer, §4.2) are not found by `jpackage`. The plugin has no `Depends` option, and a `jpackage` resource override doesn't work either: the plugin passes its own `--resource-dir` last and empties it before each run. So `desktop/deb/finish-deb.sh` opens the finished package after `packageDeb` and `packageReleaseDeb` (`dpkg-deb -R`, then `-b --root-owner-group`): `Depends` gains `libgstreamer1.0-0, libgstreamer-plugins-base1.0-0, gstreamer1.0-plugins-base, gstreamer1.0-plugins-good`, `Recommends` is `gstreamer1.0-libav` (H.264), `gvfs-backends` (phones), `udisks2` (mounting drives) and `sshfs` (SSH hosts, §5.2 item 8), the menu entry is `desktop/deb/media-viewer.desktop`, and `share/doc/copyright` gets the notices (`desktop/deb/copyright`). Values are in `desktop/deb/control`.

```bash
sudo apt install ./release/media-viewer_0.1.0+782fd7d_amd64.deb
sudo apt remove media-viewer
```

### 7.3 Before the first published package

- ~~App icon~~ (milestone 5): `desktop/icon.svg`, the Android launcher icon on a rounded square, rendered to the 512 px `desktop/icon.png` by `tools/desktop-icon.sh` (ffmpeg with librsvg). It is the package's `iconFile` and the window's icon.
- A real `debMaintainer`, a licence file, and the open-source notices the Android app keeps in `assets/licenses`. Milestone 5: the notices of every bundled library are in the package's `share/doc/copyright`; the app's own licence is still open (§10).
- ~~File associations~~ (milestone 5): not through the plugin's `fileAssociation(...)`. It needs an extension for each type, so `inode/directory` can't be registered, and it installs a shared-mime-info file that redefines the system's own types (`image/png` with our description). Instead the menu entry lists `MimeType=` folders, images, videos, audio and PDF, with `Exec=… %F` and `StartupWMClass=com-mediaviewer-desktop-MainKt`. The app shows in *Open with* for them and never becomes the default by itself. *Settings → General → Default file manager* (owner, 2026-12-29) makes it the default for `inode/directory` in `~/.config/mimeapps.list`, the file KDE's and GNOME's own settings write: its entry (the one whose `Exec` is the launcher in `jpackage.app-path`) goes first, the app before it (Dolphin) stays second, and switching off takes it out, then `kbuildsycoca6` (or 5) refreshes KDE's cache. Shown only in the installed app. Apps that ask the D-Bus `org.freedesktop.FileManager1` service (*Show in folder* in browsers) still get Dolphin. Started with files, the app opens a window for each: a folder opens, an image or video starts the slideshow, a PDF opens the viewer, audio plays, anything else is selected in its folder. **Verify** in GNOME: the dock icon matching the window (`StartupWMClass`), and *Open with* in Files.
- ProGuard rules for every library that uses reflection; `--variant release --smoke-test` after each new library. Milestone 5: PDFBox, fontbox and commons-logging are kept whole (`rules.pro`); the release package rendered a PDF under Xvfb exactly as the debug run did.
- Signing and an apt repository are not planned; the file is installed directly.

### 7.4 Other formats

`jpackage` builds only for the system and architecture it runs on: an arm64 package needs an arm64 machine. `TargetFormat.Rpm` (Fedora, needs `rpmbuild`) and `TargetFormat.AppImage` are one line each in `targetFormats(...)` but are not tested. Flatpak and Snap are not supported by the plugin.

---

## 8. Milestones and testing

### 8.1 Milestones

Work on one milestone at a time. Each ends with its gate passed, and with the Android app building and passing its tests.

| M | Scope | New dependencies | Gate |
| --- | --- | --- | --- |
| **0** | `:core` module; the 40 platform-free files and their tests move into it, package names unchanged; `tools/pure-tests.sh` and `tools/typecheck` follow the new paths | none | `./gradlew :core:test`, `:app:testDebugUnitTest`, `tools/pure-tests.sh`, `./build-apk.sh` |
| **1** | The interfaces of §4 in `core`; the Android classes implement them; callers use the interfaces; logic that needs no Android moves to `core` | none | As M0, plus a count of files in `app` that still import `android.*` (56 before) |
| **2** | The trial of §3.3; Compose Multiplatform plugin; `:desktop` with a window showing the shared folder grid on Linux: listing, sorting, still thumbnails, GIF strips, text previews, settings, favourites and recent folders | Compose Multiplatform | `./gradlew :desktop:run` on the reference folder; `./build-deb.sh --smoke-test`; start-up time and memory measured (§8.3) |
| **3** | File work: copy, move, trash with Undo, drag and drop in, live updates, volumes, *Open with*, the text editor, search, crash report | a SQLite driver | Everyday file work on Linux without opening Files; `meta.db` shared schema |
| **4** | The video measurement (§4.2), then video tiles, the slideshow with video, listening with `history.db` and resume | a player library | The Android slideshow and listening rules hold on Linux; a book survives quit and restart at the right position |
| **5** | PDF, MTP through mounted folders, icon, file associations, release package with ProGuard rules | a PDF renderer | `./build-deb.sh --variant release --smoke-test --install` on a clean Ubuntu 24.04; the package checklist of §7.3 |
| **6+** | Desktop additions (§5.2), one at a time | a D-Bus library for MPRIS | per task |

**Milestone 5 status (2026-12-28).** Done. The PDF viewer is in `ui/` (`PdfScreen`, `PdfState`); what differs is behind `PdfPlatform` (`ui/pdf/PdfPlatform.kt`): the renderer and its bitmaps, the clipboard, sharing text, links, editing in another app, start and stop, the system bars and the selection handles. `AndroidPdfPlatform` keeps `PdfFile`, the delayed bitmap recycling, the intents, the lifecycle and the theme's handles. On Linux, `DesktopPdfPlatform` renders with PDFBox (§4.2), copies with AWT, opens links with `xdg-open`, keeps the file open while the window is minimised, and has no Share for selected text, no *Edit in another app* (*Open with* lists editors) and no selection handles (a long press selects, as on a phone). Checked by `PdfBoxFileTest` (sizes, text, Find, word and range selection, web and page links, passwords, damaged files, the tile's page 1), and under Xvfb: `media-viewer sample.pdf` opened the viewer, End went to page 5 and `history.db` kept it, in the debug run and the release package alike. MTP stays on gvfs folders (§4.2). The icon, the file associations, the package's dependencies and notices and the ProGuard rules are in §7.2 and §7.3. `./build-deb.sh --ci --variant release --smoke-test` passes, and `apt-get install -s` of the release package resolves on Ubuntu 24.04. Still to do on a clean Ubuntu 24.04 desktop: the gate's `--install`, then the menu entry, *Open with* in Files, and the dock icon.

**Milestone 4 status (2026-12-28).** Done: the library choice and the measurement tool (§4.2), video tiles (first frame, strip, length, and up to 4 selected tiles playing live, as on Android), `history.db` (§4.2), and the leftovers (the error log under `$XDG_STATE_HOME`, the *Trash* place). The slideshow is in `ui/` now. `SlideshowScreen`, `SlideshowController`, `SlidePlayers`, `SlideGif`, the gestures and the menu are shared, and what differs sits behind `SlideshowPlatform` and `SlideVideo` (`ui/slideshow/SlideshowPlatform.kt`). `AndroidSlideshowPlatform` keeps ExoPlayer, the `TextureView` surface, Coil, the window flags and the activity lifecycle. `DesktopSlideshowPlatform` uses `GstSlideVideo` on `GstVideo`, which is ready once the first frame at the start position is there (`GstVideo` now also takes the paused preroll frame). Images are decoded by Skia with a 4-slide cache, the window goes full screen, an idle inhibitor runs as a child process, and minimising counts as leaving the screen. GIF frames come from `GifFrames`: two reused `Bitmap`s on Android, a new Skia image per frame on Linux. Checked by `GstSlideVideoTest` and `DesktopSlideshowTest`. The debug and release packages also ran under Xvfb on a folder of a GIF, a video and two images: the GIF and the video moved between screenshots, the stills held, and Esc went back to the folder. Listening is done too. `PlayerScreen` and `MiniPlayer` are in `ui/`, and `BookPlayback` gives covers as `ImageBitmap` on both platforms. Blur and *File info* come from `UiPlatform` (`canBlur`, `fileInfo`), and repeat values from `Repeat` in `core`. Chapters, lyrics and covers come from `TrackExtrasReader` in `core`, with `TrackPictures` per platform: `MediaMetadataRetriever` and `BitmapFactory` on Android, Skia and `GstFrames` on Linux. `GstBookPlayer` runs `playbin` audio only, with `scaletempo` for speed, on a thread of its own, and follows the Android player's rules: the queue and resume point from `BookFolder`, a save every 5 s and on pause, seek, speed and file change, smart rewind, files and books marked heard, music mode's shuffle and repeat, chapters, and the sleep timer with its fade. Closing the last window saves the position. File lengths for the book bar come from `GstAudio.durationOf` through `meta.db`. The gate is checked by `GstBookPlayerTest` (quit while playing, restart, resume within 0.6 s), and the release package played a book under Xvfb, killed while playing three times: each start went on from the position the last one saved (10.0 s, 20.0 s, 25.1 s). Pictures inside audio files and the tags come from `MediaTags.tags` in `core` (ID3v2 `APIC` and text frames, FLAC `PICTURE`, Vorbis / Opus `METADATA_BLOCK_PICTURE`, MP4 `ilst` and `covr`); *File info* adds the stream from GStreamer (duration, codec, bitrate, sample rate, channels). MPRIS: §5.2 item 5. **Verify** on a desktop: the inhibitor in GNOME and KDE, full screen on Wayland, and video and book sound. The gate (§4.2) still has to be run on the reference machine.

**Milestone 3 status (2026-12-27).** Copy, move, trash with Undo, drops, live updates and drives already ran through the shared view model from milestone 2. Milestone 3 added the editor and search (moved to `ui/`, with draft saving through `UiPlatform.OnBackground`: Android's stop, the window losing focus on Linux, and quitting), *Open with*, the crash report and `meta.db` (rows above). Checked by `./gradlew :desktop:test` (`DesktopAppsTest`, `SqliteMetaStoreTest`), and the release package was run under Xvfb on a folder of GIFs, which wrote their rows to `meta.db`. Still to check on a real desktop: everyday file work, editing and Find, *Open with* in a GNOME session. The error log moved to `$XDG_STATE_HOME` in milestone 4; Linux has no pending trash list, because `FreedesktopTrash` leaves files in the system trash.

### 8.2 Tests

1. **Unit tests in `core`**: the existing JVM tests, moved with their code. They are the reference for behaviour on both platforms.
2. **`tools/pure-tests.sh`** keeps running the same tests without Gradle or the Android SDK.
3. **Package smoke test**: `./build-deb.sh --smoke-test` in CI proves the package starts. It runs headless under `xvfb-run`.
4. **Real-folder check** on Linux: the same check `tools/check-media-folder.sh` runs for Android, started from the desktop module (**verify** what it needs).
5. **Screens**: Compose Multiplatform's desktop UI test API (`runComposeUiTest`) for the shared screens (**verify**), from milestone 3 on.

### 8.3 Performance targets

- The first tiles appear under 100 ms after a folder opens (names and icons first), and scrolling stays smooth while a 30,000-file folder streams in, as on Android.
- Cold start to the first frame under 1.5 s; memory under 600 MB with the reference folder open. Both are measured at milestone 2 and corrected here.
- No disk I/O on the main thread.

**Measured at milestone 2** (2026-12-27, container under Xvfb with software rendering, release package, first bright frame polled about every 100 ms, memory as resident size 15 s after start). The reference folder wasn't available there; the stand-in had 30,000 files, 95 % GIF:

| Folder | First frame | Memory |
| --- | --- | --- |
| 12 items | 1.68–1.70 s | 325–370 MB |
| 30,000 files | 1.70–2.53 s | 341–348 MB |

Memory is within the target. Start-up is about 0.2 s over it: thread dumps show the UI thread composing the first screens (class loading, first-time formatting), not reading disk. To check on a real desktop with GPU rendering and the reference folder before acting on it; class data sharing (AppCDS) is the first thing to try.

**Reference folder:** the real media folder of README §5 (about 29,150 files, 338 GB, 95 % GIF).

---

## 9. Findings and facts checked

Checked on 2026-12-26 on Ubuntu 24.04.5, x86-64, OpenJDK 21.0.13, by building scratch projects (not part of this repository):

- A one-window Compose app with **Kotlin 2.1.20, Gradle 8.12 and Compose Multiplatform 1.8.2** compiled and packaged with `:desktop:packageDeb` and `:desktop:packageReleaseDeb`. The package installed with `apt`, appeared in `/usr/share/applications`, and the app started under `xvfb-run` and stayed up for 10 s.
- The same with **Kotlin 2.2.10 and Gradle 9.3.1** in copies of the patchbrush and pagepatch projects, each with a desktop module that uses the project's real `core` module: the release packages built and started. A plain Kotlin JVM `core` works as a dependency of the desktop app.
- The same in a copy of media-cutter (Kotlin 2.1.20, Gradle 8.12), with its `domain/` folder compiled into the desktop module.
- `build-deb.sh` was run for both variants, with `--smoke-test`, `--install`, `--refresh-deps`, from the project root and from `scripts/`, with a missing desktop module, and with an app that throws on start (the smoke test failed with the stack trace, as it should). The script has no project-specific text: it reads the project name from `settings.gradle.kts` and the package name from the built package.
- `jlink` arguments used by the plugin: modules `java.base`, `java.desktop`, `java.logging`, `jdk.crypto.ec`, with `--strip-debug`.
- With `jvmToolchain(17)` and only JDK 21 installed, the build fails; see §6.2.
- Gradle's `google()` repository is `dl.google.com`. Compose Multiplatform 1.8.2 needs `androidx.lifecycle:lifecycle-common` 2.8.5 and `androidx.annotation:annotation` 1.8.0 from it, so a build machine must reach that host.
- Maven Central sometimes refuses downloads under load; Gradle then reports *"Could not find … .jar"* for files that exist. Running again, or `--refresh-deps`, fixes it.
- In a container without `/usr/share/desktop-directories`, installing the package fails in its post-install script (*"xdg-desktop-menu: No writable system menu directory found"*). Desktop systems have the directory; a CI container needs `mkdir -p /usr/share/desktop-directories` first.
- The file counts in §3.2 come from `grep` over the import lines.

Not checked, taken from the earlier plan or from general knowledge: everything marked **verify**, the Wayland behaviour, the desktop builds of Coil 3 and DataStore at the project's versions, every video library, start-up time and memory use with real content.

---

## 10. Open questions

1. **Video library** (§4.2): decided, GStreamer through `gst1-java-core` (LGPL), because it leaves the project's licence open. Still open: the project's own licence; the repository has no `LICENSE` file.
2. **If the video measurement fails:** fewer playing tiles on Linux, or go back to the native plan for the Linux app?
3. **Source layout A or B** (§3.3): decided by the trial at the start of milestone 2.
4. **A `media-viewer` command on `PATH`:** wanted? It needs a link in `/usr/bin`, which the plugin does not create.
5. **App ID and name:** *Media Viewer*, package `media-viewer`. The same name is used by other software; a more specific package name avoids a clash in apt.
6. **Minimum Ubuntu release:** 24.04 is assumed. Supporting 22.04 means building the package there (§7.2).
7. **State export and import** between phone and PC (same keys and schemas): wanted?
8. **Desktop additions** (§5.2): is the order right, and which are needed before the Linux app replaces Files for everyday use?

