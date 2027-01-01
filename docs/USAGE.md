[← README](../README.md)

# 2. Using the app

## Root screen

**Opened from another app.** On Android the app is offered for pictures, videos, audio and PDFs that other apps open (Files, a browser's downloads, a chat). On Linux it is offered in *Open with* in the file manager, for folders too. The file shows selected in its own folder, then a picture or video starts the slideshow, a PDF opens in the viewer and audio plays, so Back leads to the rest of the folder. On Android this needs the file's real path: MediaStore's, a storage document's or a download's. A file that only exists inside the other app (a chat attachment it hasn't saved) can't open and says so.

Lists connected **Devices** (cameras and phones over USB, only while one is plugged in; §3.14), **Recent** folders (large tiles with previews; long press removes one; how many is a setting), **Favourites** (star a folder in its top bar; long press removes) and **Storage** volumes with free space. There is no back tile. Back exits after "Press again to exit".

**Recent files** shows two cards under *Continue listening*: **Mine** (camera, screenshots, screen and voice recordings, downloads, files made in this app) and **From apps** (Telegram and other messengers, other apps, files from an unknown source), each with the number of files and the age of the newest. Only files added or changed in the last 30 days count, at most 500 per group (both are settings). A card opens like a folder: first one folder per source (*Camera*, *Screenshots*, *Telegram*…), then all the group's files, newest first. Thumbnails, selection, the slideshow, sorting and favourites work as anywhere. **Open folder** (in the selection ⋮ with one file selected, or the right-click menu) goes to the folder the file is really in. A tap on an audio file plays the audio files listed there, in their order, from that one, not the whole folder the file is in; *Listen* plays them from the first (only videos when there is no audio). Each file keeps its position in its own folder's history, and reaching the end marks no book finished. Nothing can be made, pasted or dropped there. Back goes from a source to its group and then home.

Which group and source a file belongs to comes from a table under *Settings → Recent files: sources*: one rule per line, `package | <app package> | <source> | mine|apps` or `path | <folder>/ | <source> | mine|apps`, and the first matching line wins. A file written by an MCP server, for example, has no standard folder: add `path | Documents/mcp/ | MCP | apps` (with the folder yours writes to) above the other lines. *Reset* brings back the default table.

Folders on a camera or phone that has a serial number are remembered like any other: they appear in *Recent* and can be starred, and show the device's name. While it is unplugged they are dimmed, and a tap says to plug it in. Plugged in again while the app is open, the device asks for access by itself (Android asks once per plug), and its folders open as before.

Each section's title has a ⋮ menu: **Move up**, **Move down**, **Arrange sections** (the sections as rows with a ⠿ handle to drag, ↑ / ↓ buttons, and `Alt` + ↑ / ↓ on the focused row; *Done* ends it) and **Hide** (*Undo* in the message). Below a line the menu has **Show …** for each hidden section, and *Settings → Home screen* lists every section with a switch to show it again. In *Favourites* and *Storage* the menu also has **Arrange**, for their own rows. The order and the hidden sections are kept. A section with nothing in it (no recent folders, no favourites, no SSH hosts in the configuration, no device plugged in) isn't shown, and neither *Arrange sections*, *Move up* / *Move down* nor *Show …* count it, until it has something.

In wide windows (840 dp and up) the home screen is a panel at the left of the folder. Drag its edge to make it wider or narrower (240 dp to half the window); the width is kept. In the panel, *Recent* is a column of rows instead of a row of tiles.

On Linux, **Trash** under *Storage* opens the system trash as a folder, in tiles or the details view like any other: what is in it, whichever app deleted it (this app, Files, Dolphin), on the home drive and on mounted drives, newest deletion first. Nothing can be made, pasted or dropped there. Each item (the right-click menu, or ⋮ for the selection) can be put back where it was (its folder is made again if it is gone; an item whose name is taken stays in the trash and says so) or deleted for good, and *Empty trash* in the top bar deletes all of them; Delete deletes the focused or selected ones for good; deleting asks first.

On Linux, **SSH** lists the hosts named in the SSH client configuration and the files it includes (patterns with `*`, `?` or `!` are left out), each with its user, address and port. A tap mounts the host with sshfs and opens its home folder; keys and the SSH agent sign in without asking, and a password or passphrase is asked by the desktop's own askpass window (ksshaskpass on KDE), so the app keeps no secrets. A host this computer hasn't connected to before shows its host key fingerprint first, once; *Connect* adds it to known_hosts. A folder on a host works like a local one, with every preview, except that **Delete** always asks and deletes for good (there is no trash there) and the folder is read again every 3 s and when the window gets the focus. On a slow link, *Settings → Performance* leaves the heavy previews out by itself (below). The location bar starts at the host's name. A host that stops answering shows *not responding* instead of freezing the window. The terminal button on a host's row, or *Copy SSH command* in its right-click menu, copies an ssh command that works without this computer's SSH configuration, e.g. `ssh -p 2222 -J bastion sigura@192.168.1.10`: the user, the port off 22, ProxyJump or ProxyCommand and HostKeyAlias as `ssh -G` resolves them (identity files are left out, as they are paths on this computer); dimmed hosts have it too. ⏏ or *Disconnect* unmounts it; so do 10 minutes without use and quitting the app. Recent folders and favourites on a host stay, dimmed while it isn't connected, and a tap connects again. Hosts that don't answer (checked when the home screen opens and when the network changes) aren't listed; *Settings → Home screen → Show unavailable hosts* lists them dimmed. Hosts reached through a jump host always show. Each host has its own colour, taken from its host key: on its row, and as a tint of the folder view and the information panel while one of its folders is open, so a remote folder never looks like a local one. A host this computer has no key for yet is grey. *Settings → Home screen* can give a host another colour. Nothing is written to the SSH configuration. Needs the `sshfs` package (the section is hidden without it). **verify** on a real host: password and passphrase prompts through ksshaskpass, the fingerprint question, a dropped connection, the idle unmount.

On launch the app opens the first recent folder that is still available, at its saved scroll position. If the app was stopped during a slideshow, it goes straight back into it, with a 3 s *"Resumed slideshow — tap to go to folder"* message. This is configurable (§2.5).

## Folder view

A full-screen grid with a thin top bar: home, clickable breadcrumbs (the storage root is an icon, so long volume names never push the path off screen), thumbnail size, sort, ▶, `+` (new text file or folder), favourite star and settings. The bar hides when scrolling down. On narrow screens (< 600 dp) the size slider opens from a grid button, and sort, `+`, the star and settings share one ⋮ menu, so the breadcrumbs keep their room.

**Order.** Back tile (none in the top folder of a device or Recent, where Up would only go home; in the top folder of a storage only with *Up past the top of a storage* off), folders, media, other files; names always compare in natural order (`a1`, `a2`, `a10`), also as the tie-break for equal dates. A folder **without images or GIFs** (audio, documents, lectures, folders of folders) is sorted by **name, A to Z**; every other folder uses the sort from settings (default: date, newest first). A folder starts in name order while it is listed and switches once, as soon as the first image turns up, so a folder without images never reorders. The **sort menu** (⇅ in the top bar, or ⋮ → *Sort…* on phones) sets the folder's own order: **Name** or **Date modified**, **ascending or descending** (*A to Z* / *Z to A*, *Oldest first* / *Newest first*). It is kept for that folder between runs (up to 2,000 folders, oldest dropped first); *Default order* forgets it. *Folders first* stays a global setting. The slideshow and the fast-scroll bubble follow the folder's order.

**Favourite files.** *Add to favourites* in a file's right-click menu, or ☆ in the selection bar for the selected files, keeps them at the top of their folder, right after its folders (first of all with *Folders first* off), in the folder's order among themselves, or in an order of their own. A small ★ marks their tiles. The same button or menu item removes them again (when every chosen file is a favourite already). Files on a camera or phone can be favourites when the device is remembered by its serial number (§3.14). The slideshow shows favourites first too (see *Random order*).

Putting favourites in order works without dragging, so it suits phones, TV remotes and keyboards alike:
- **Select favourites** (only favourites): the selection bar shows **◀ Place earlier** and **▶ Place later** instead of *Select all*, one tap per step; ⋮ adds **Place first**, **Place last** and **Place before…** (then tap the favourite they should go in front of: it has a coloured left edge, the other tiles dim; Back or `Esc` cancels). The selection stays, so steps can follow, and the grid scrolls to the moved files.
- **Arrange favourites…** in the sort menu (⇅, or ⋮ → *Sort…* on phones) or in the selection bar's ⋮ shows the folder's favourites alone. Drag a tile by its **⠿** handle, which picks it up at once, or hold a tile and drag; a plain swipe still scrolls. The tile lifts and follows the finger, the others make room, the phone ticks at each new place, and the grid scrolls while the tile is held near the top or bottom. Dropped after the last tile, it goes last. **✓** (`Enter`) keeps the order, **✕** / Back / `Esc` leave without it (asking first when something moved). The handles are kept clear of the system's Back swipe. With TalkBack, each tile reads its place ("3 of 8") and has *Move earlier / later / first / last* actions.
- With desktop clicks (DeX, Chromebooks), a selected favourite can also be long-pressed and dragged onto another one: the selected favourites move there (after it when dragged down, before it when dragged up; the target gets an outline). On phones a long press always selects, since there the drag would fight the scrolling.

A change of the order shows no message; moving the files back undoes it. The order stays whatever the folder's sort, until **Favourites in folder order** in the sort menu or **Reset favourites order** in the selection bar's ⋮; favourites starred later follow the placed ones, and one no longer a favourite leaves the order.

The **thumbnail size** is automatic until you change it: about 3 columns on a phone, 4–5 on small tablets, and one column per ~200 dp on wide windows (DeX, Chromebooks, large tablets), snapped to the nearest size step. It follows the window, so it also adapts when the phone switches into or out of DeX. Pinch, `Ctrl` + wheel, `Ctrl` + `+` / `-` or the slider fix a size (`Ctrl` + 0 goes back to automatic); the "Automatic thumbnail size" setting turns it back on.

| Action                                                         | Touch                                         | Mouse (gallery clicks)             | Keyboard                                                             | TV remote      |
| -------------------------------------------------------------- | --------------------------------------------- | ---------------------------------- | -------------------------------------------------------------------- | -------------- |
| Open (folder → enter, media → slideshow, text → editor, other → external app) | Tap                          | Click                              | Enter                                                                | OK             |
| Open with another app (always asks)                            | Select it → ↗ in the selection bar            | Right-click → Open with…           | `Ctrl` + O (the focused or the one selected file)                    | —              |
| Enter selection mode with this item                            | Long press or two-finger tap                  | Double-click or right-click        | `Space`                                                              | Long-press OK  |
| Toggle selection (in selection mode)                           | Tap, double tap, long press or two-finger tap | Click, double-click or right-click | `Space` / Enter                                                      | OK             |
| Scroll                                                         | Drag                                          | Wheel                              | Arrows; PgUp/PgDn and Home/End move the focus a screen / to the ends | D-pad          |
| Thumbnail size                                                 | Pinch, size slider                            | `Ctrl` + wheel, size slider        | `Ctrl` + `+` / `-`; `Ctrl` + 0 back to automatic                     | Size slider    |
| Sort this folder                                               | ⇅ (⋮ → Sort… on phones)                       | ⇅                                  | —                                                                    | ⇅              |
| Scrub a video / GIF preview (folders cycle on their own)       | Horizontal swipe in the tile                  | Hover                              | —                                                                    | Long-press ←/→ |
| Go up a folder                                                 | Back tile, system Back                        | Back tile, mouse back button       | Backspace / `Alt` + ↑                                                | Back           |
| Back to the folder open before                                 | ← in the top bar                              | ← in the top bar                   | `Alt` + ←                                                            | ← in the top bar |
| Leave selection mode                                           | System Back, ✕                                | ✕                                  | Esc                                                                  | Back           |
| Settings                                                       | Gear                                          | Gear                               | `Ctrl` + `Shift` + `,`                                               | Gear           |
| Delete the selection (or the focused tile), with Undo          | Selection bar                                 | Selection bar                      | Delete or `Shift` + Delete                                           | Selection bar  |
| Copy files to the clipboard                                    | —                                             | —                                  | `Ctrl` + C                                                           | —              |
| Cut, then move them here                                       | —                                             | —                                  | `Ctrl` + X, then `Ctrl` + V in the folder they go to                 | —              |
| Undo the last delete, move or rename (while its message shows) | *Undo* in the message                         | *Undo* in the message              | `Ctrl` + Z                                                           | —              |
| Filter the folder by name (`.*` in the bar: regular expression) | *Filter names* in the ⋮ or top bar menu       | Filter icon in the top bar         | `Ctrl` + I, or type: names containing the text stay. Typed in the files, the focus stays there and their keys keep working (Backspace takes a letter off, Esc clears); in the bar, Enter or ↓ go back to the files; Esc or ✕ clear it. The pin in the bar keeps the filter in that folder for 24 hours, shown whenever it opens; one pin at a time, tap it again to unpin | Filter icon |
| Rename                                                         | —                                             | —                                  | F2                                                                   | —              |
| New folder / new text file                                     | `+` in the top bar                            | `+` in the top bar                 | F10 or `Ctrl` + `Shift` + N / `Ctrl` + `Alt` + N                     | —              |
| New window (Linux); new text file (Android)                    | —                                             | —                                  | `Ctrl` + N                                                           | —              |
| Type a path, with folder completions (Tab or → takes one)      | —                                             | —                                  | `Ctrl` + L, F6 or `Alt` + D; Enter opens, Esc closes                 | —              |
| Read the folder again                                          | —                                             | —                                  | F5                                                                   | —              |
| Details view (a table: name, size, modified, type; click a heading to sort) or tiles, in wide windows | —                    | ☰ / ▦ in the top bar               | `Ctrl` + 2 / `Ctrl` + 1                                              | —              |
| Hide or show the home panel beside the folder (wide windows). In a window too narrow for the details view's Name, Size, Modified and Type beside it, the panel gives way by itself; dragging its edge well past its narrowest width hides it | —                                             | ▯ (side panel) at the left of the top bar | F9                                                                   | —              |
| Information panel at the right: large preview and details (wide windows); a video plays in the preview, muted; with the mouse over it (a tap on touch screens), a timeline with a handle to drag, −10 s, pause / play, +10 s and the sound appear. Text and code files show their text, read a page at a time as it scrolls; `Ctrl` + wheel or a pinch zooms, and while it scrolls line numbers and a scroll bar show beside it. Markdown files show formatted. Videos and audio files have **Play**. Its left edge drags it wider or narrower, and the width is kept | —                                   | —                                  | F11 (`Alt` + Enter shows it)                                         | —              |
| Show or hide hidden files                                      | Settings                                      | Settings                           | `Ctrl` + H                                                           | Settings       |
| Home folder (Linux) or internal storage                        | Home screen                                   | Home screen                        | `Alt` + Home                                                         | —              |
| Terminal in this folder (Linux)                                | —                                             | —                                  | `Shift` + F4                                                         | —              |
| Play the folder (`Alt` too: show the player)                   | ▶ in the top bar                              | ▶ in the top bar                   | `Ctrl` + `Shift` + P                                                 | ▶              |

Selection mode also ends once an action on the selection runs: favourites, share, move / copy or delete.

In the details view, names longer than 125 characters are shortened in the middle, keeping the extension. When the window is too narrow for the longest name, the Type column hides first, then Modified; after that, names are shortened further, still in the middle. Duration, Dimensions and Size hide only when the name would get less than 200 dp. Dimensions shows only in folders with pictures or videos, and Duration only in folders with videos or audio, so a folder of documents keeps that room for its names. Modified says how long ago a file changed for the first week (`12 s ago`, `5 min ago`, `3 h ago`, `4 days ago`) and keeps counting while the folder is open; older files show the date and time.

Focused tiles are scaled up with an outline, for keyboard and TV use. With gallery clicks (the default outside DeX and Chromebooks), a mouse click waits for the double-click timeout (~300 ms) before opening, because a double-click enters selection mode; right-click selects at once. Touch taps open at once, and a two-finger tap (both fingers down and up quickly, without moving) selects the tile under the first finger. It never opens anything, even when the fingers land on two different tiles.

**Tiles**

- **Folder:** up to 4 previews like photos on a table, picked without decoding anything: mid-size stills (50 KB–3 MB) first, then GIFs (the first frame is cheap whatever the file size), then videos. At most 2 levels deep, 20 candidates. Further groups of 4 cycle on their own every ~3 s while the grid is idle (staggered, so the tiles don't all change at once); hover or `Shift` + arrows pick a group by hand. A sideways swipe on a folder tile does nothing, so it never competes with the system Back gesture at the screen edge. A folder without media shows its item count.
- **Image:** shown with **smart crop**. If cropping to the tile would cut off at most 10 % of the image, it fills the tile; otherwise the whole image is fit, centered. For a 4:3 tile: a 1.4:1 image is cropped (5 % lost), a 3:2 photo is fit (11 %), a square or 16:9 image is fit (25 %). The mode (smart / crop / fit) and the threshold are settings.
- **GIF / video:** 5 frames at 10, 30, 50, 70 and 90 % (no black first frames), shown one at a time with the same smart crop. The hover position or a swipe picks a frame; resting the pointer or focusing the tile cycles them (~400 ms per frame). The badge shows `GIF` or the duration. GIFs above the large-GIF threshold (default 40 MB) show only their first frame until hovered or swiped; then a small ring shows while the strip is made. While the folder is still being listed, every GIF and video tile shows only its first frame (no strip, scrubbing or preview); the strips are made once the listing is complete. In selection mode, selected GIF and video tiles play the whole animation or video in the tile, looped and muted, whatever R is; at most 4 play at once (hardware video decoders are few), the others keep their frames until one is deselected or scrolls away.
- **Fonts** (`.ttf`, `.otf`, `.ttc`): *Aa Bb 123* drawn in the font itself, in the theme's text colour. A file that isn't a readable font keeps the icon.
- **Other files:** an icon for the type, with name and size. Partial downloads (`.crdownload`, `.part`) get a download icon and are never decoded. Broken files get a broken-image icon, and files whose decode timed out get an hourglass. Both can still be selected, deleted and shared.

Names of media tiles show on focus, hover and in selection mode, or always with the "Always show file names" setting. A media tile that has no thumbnail (broken-image or hourglass icon) always shows its name, so the file can still be told apart. Names are never truncated: a file or folder name wider than its tile scrolls sideways in a continuous loop, like a news ticker (1 s still, scroll, 1.5 s pause, again), so the whole name can be read; names that fit stay still.

**Selection mode** shows a bar with the count, **Select all** (◀ ▶ *Place earlier / later* when only favourites are selected, see *Favourite files*), ☆ / ★ favourites, ↗ **Open with…** (one file selected: the way to other apps by touch, also `Ctrl` + O) and ⋮ with **Invert selection**, **Share**, **Move to…**, **Copy to…**, **Copy path** (one path per line), **Compress…**, **Move to trash** and **Delete**, so it fits the narrowest phone. Dragging after a long press selects a range (with desktop clicks, from a selected favourite it moves the favourites instead), and the grid scrolls when the finger nears the top or bottom. Selection ends when nothing is selected, on Back, or when you change folder.

- **Delete** (also the Delete key) asks nothing and removes for good, on Android and Linux: an *Undo* snackbar stays for 5 s, and only after that, or when the app closes, is the file really removed (§3.6).
- On an SSH host (Linux) **Delete** asks first and deletes for good, with no *Undo*, in the folder view and the slideshow; *Move to trash* isn't offered there.
- Every dialog works from the keyboard: the arrows move between its buttons, chips and list rows (a text field keeps its own arrows), Enter presses the focused one, Esc closes it. A dialog without a text field opens with a button focused: the one that goes ahead (*Delete*, *Save*, *Start over*, *Close*), or *Cancel* where going ahead can't be undone or isn't possible yet (host key question, *Changed on disk*, the folder picker, *Discard the new order?*, recent sources). *Open with* opens with the first app focused. **verify** on Kubuntu.
- **Compress…** (⋮ menu and right-click menu) packs the items into a `.zip` or `.tar.gz` in the same folder; the name starts as the item's (or the folder's for several), and the wait indicator shows each file with Stop, which leaves no partial archive.
- **Move to trash**, in the ⋮ menu and the right-click menu, puts it where other apps can restore it: the system trash on Linux (with *Undo*, then *Trash* under *Storage*, Files or Dolphin), and on Android 11 and later the system's media trash, after Android asks (Files by Google or Photos restore it for 30 days; folders and files Android hasn't indexed can't go there).
- **Move / Copy to…** opens a folder picker (current folder, volumes, connected devices, favourites, recent). Moves within a volume are instant renames. Copies show progress and can be stopped; a half-copied file is removed. Existing files are never overwritten: the copy gets a `name (1).ext` name.
- **In an archive** (see *Archives* below) entries can be copied or moved to a folder, another archive or a device, copied to the clipboard and deleted (with *Undo*), but not shared or put in the trash. In a RAR they can only be copied out.
- **On a device folder** (camera or phone over USB, §3.14) the same bar has no **Share**; delete, move and copy work in both directions, and the top bar's `+` makes a new folder there (no text files).

## Search files

🔍 on the home screen and in the folder view's top bar (in the ⋮ menu on phones), or `Ctrl` + F in a folder, opens the search form:

- **File name:** wildcards (`*` any characters, `?` one), several patterns split by `;` or `,` (`*.cpp; *.h`). A pattern with a wildcard must match the whole name; a word alone is found anywhere in it (`report` finds `old_report.txt`). With **Regex** it is a regular expression, found anywhere unless anchored. **Match case** is off by default.
- **Skip names:** files and folders to leave out, in the same syntax; a skipped folder isn't searched (`build; node_modules`).
- **Types:** folders, text & code, images, videos, audio; none picked = any. A folder is found by its name or type, never by text.
- **Containing text:** plain or **Regex**, **Match case**, **Whole word**. Only text and code files up to 10 MB are read (files of unknown type too, if they turn out to be text), decoded like the editor does; files on cameras and phones are not read.
- **Look in:** *Everywhere* (every storage volume), this folder, folders searched before (a long press forgets one) and **Add folder…** (the folder picker); several can be picked. **Subfolders** (on) and **Hidden files** (off).

*Skip names*, the **Regex** / **Match case** / **Whole word** switches, **Subfolders** and **Hidden files** sit under **More options**, which opens by itself when one of them is set.

A field with a broken regular expression shows the reason, and Search stays off until it is fixed. Results stream in while the search runs, with the number found, the files and folders checked and the folder being read; **Stop** ends it; the title bar with Stop and the progress bar stays at the top while the results scroll. The form folds into a one-line summary (tap it to change the search). Each result shows its folder, size and date; a text match shows up to 3 matching lines with the matches marked and how many more lines match (a tap opens the file at its first match). A search stops at 5,000 results.

A tap on a result opens the file where the app can show it (a PDF in the viewer, a text or code file in the editor) and otherwise its folder with the file focused (a folder opens itself); a tap on a matching line opens the file in the editor with Find on that match. Back returns to the results. Each result has a thumbnail as in the folder view, and ⋮ (or a long press) offers *Open folder* (the folder scrolled to the file, with it selected), *Share*, *Open with…* and *Copy path*; files on a camera or phone get only *Open folder*. Over the results, the sort button orders them by name, newest first or largest first (or back to the order found; results found later go at the end until the search finishes, so the list doesn't move), and ▦ shows them as thumbnail tiles instead of rows. The form's fields have a ✕ to clear them, and *Search* is also in the top bar, above the keyboard. The last search, the last 10 searches (*Recent searches*: a tap runs it again, ✕ removes it) and 20 searched folders are kept between visits; the results stay until the app is closed.

## PDF viewer

A tap (or `Enter`) on a PDF opens it in the app; *Open with…* in the context menu still offers other apps. A PDF on a camera or phone over USB opens from a copy.

- Every page one under another on grey, fitted to the width. It opens where it was left: the same page, place and zoom.
- **Zoom:** pinch, double tap (2.5× and back, animated), `Ctrl` + wheel, `+` / `-`, the zoom buttons (not on phones), `Ctrl` + 0 or *Fit width*. From 0.25× to 20×; text stays sharp when zoomed in.
- **Move:** drag and fling, the wheel (`Shift` + wheel sideways), `Page Up` / `Page Down`, `Space` / `Shift` + `Space`, `Home` / `End`, arrows. On a TV remote: ↑ ↓ scroll (↑ at the top goes to the top bar), ← → previous / next page (sideways when zoomed in), the centre button zooms in and back.
- **Reading on a touch screen:** a tap on the page (not on a link) hides the top bar and the status and navigation bars (a swipe from the edge shows those for a moment), leaving the page number at the bottom; another tap brings it back. Find, the page grid, a selection and messages keep it shown. A spinner shows while a long file opens.
- **Scroll handle:** in a file of more than 2 pages, a handle shows on the right edge while the pages move; dragging it goes through the file, with the page number beside it. It takes the drag from the system Back gesture of that edge.
- **Page n / N** under the name in the top bar: a tap (or `G`, `Ctrl` + G) asks for a page number. The grid button shows every page as a thumbnail: a tap goes there (on phones the grid fills the screen and closes).
- **Top bar:** *Share*, *Open with…*, *Edit* (opens the file in a PDF editor), *Print* (`Ctrl` + P); on phones in ⋮.
- **Android 15, or Android 12–14 with the PDF module update** (Google Play system updates): 🔍 *Find* (`Ctrl` + F: `3 / 17`, `Enter` / `Shift` + `Enter`, `F3`, `Esc`), a long press selects a word and a drag extends it, and afterwards the handles at either end move it (*Copy* and *Share* float beside it, also *Copy* in the top bar and `Ctrl` + C), *Copy page text* in ⋮, links open (web addresses in the browser, pages of the file scroll there, with *Back to page n* at the bottom for 8 s), and protected files ask for their password. Older versions don't have these: the controls are hidden (⋮ says what they need), and a protected file shows a message. The password field has 👁 to show what was typed.
- **Night reading** in ⋮: pages with their colours inverted, light text on near-black, kept between visits. Photos keep their colours: the viewer finds them in the rendered page (mid-tones and colour, not ink on paper). The page thumbnails stay fully inverted.
- A file that can't be shown (protected, damaged, empty, too slow, a page too large for memory, or one that closed the app last time) shows why, with *Open with…* (and *Try again* where it may help).

## Printing

*Print* in the PDF viewer, in the editor's ⋮ (unsaved text included), in a file's context menu, in the selection bar's ⋮ for one selected file, and `Ctrl` + P on the focused or selected file, open the system print dialog (printer, *Save as PDF*, pages, copies, paper). PDFs print as they are; text and code are laid out on pages (code in monospace) with the name and page number at the foot; an image fills one page.

## Archives

A tap (on Linux, a double-click) on a ZIP, 7z, RAR or tar archive (also `.tar.gz`, `.tar.xz`, `.tar.bz2`) opens it like a folder. Its first bytes decide, not the name: a ZIP named `photos.bin` opens too, and a `.gz` that holds a single file opens with other apps. Inside, the breadcrumbs go on from the archive's name, Back and Up leave it, and its folders open as any other.

The archive's tile, and each folder in it, shows a collage of its first pictures. Pictures up to 24 MB get a thumbnail; other files keep their icon. A tap on a picture or video starts the slideshow over that folder of the archive. Each slide is unpacked as it comes up, the first one with the wait indicator and Stop. Other files open with other apps from an unpacked copy. Unpacked files stay in the app's cache for the 8 archives used last.

A file whose extension lies works too. When its preview fails, or a "text" file turns out to be binary, its first bytes are read once. If they give another type (a JPEG named `.txt`, a ZIP named `.jpg`), the tile switches to that type, and so do a tap and the slideshow. EPUB, DOCX and other formats that are ZIPs inside keep their own type.

ZIP, 7z and tar archives take changes as a folder does. You can make a new folder or text file inside (F10, `Ctrl` + Alt + N or the menus), paste or drop files and folders in, rename with F2 and delete with Del. A text file opens in the editor and *Save* writes it back. Each change writes the whole archive again, as a new file beside the old one that then takes its name, so a large archive takes a moment. Delete, and pasting a file over one of the same name (it is replaced), offer *Undo* for 5 s, which puts the old archive back. A drop from another app is always a copy. *Copy to…* unpacks entries, folders with what is in them, into a folder you pick (it starts beside the archive); *Move to…* then also takes them out of the archive, with *Undo* for 5 s. Entries also go into another archive, or into another folder of the same one, with *Undo* that puts both archives back, and onto a device, where a move has no *Undo*. `Ctrl` + X and `Ctrl` + V move them as files are moved; `Ctrl` + C (or *Copy* in the menu) unpacks the files, not folders, and puts them on the clipboard for other apps. *Stop* while an archive is written leaves it as it was. RAR archives stay read-only, and RAR 5 archives (made by WinRAR 5 and later) can't be read yet.

## Text editor

A tap on a text or code file opens it in the editor. Files without an extension, or with an unknown one, open there too if their content is text; binary files and files over 10 MB open with other apps, as before. **Open with…** in the context menu always offers other apps. With *Open text files in the app* off, a tap opens other apps and **Edit** is in the context menu.

**New text file** (`+` in the top bar, ⋮ on phones, or `Ctrl` + `Alt` + N) asks for a name. The name is used exactly as typed, extension included; nothing is added. The line under the field says what the name gives (*Kotlin — syntax colours*, *No extension — plain text*), or why it can't be used (empty, `/`, too long, already exists). The file is created at once, empty, so a read-only card is reported before any typing; closing the editor without saving removes it again. **New folder** (F10 or `Ctrl` + `Shift` + N) uses the same dialog and opens the new folder.

```
┌────────────────────────────────────────────────┐
│ ←  shopping.md •            ↶  A ━━●━━ A  💾 ⋮ │
│    Markdown · UTF-8                            │
├────────────────────────────────────────────────┤
│ # Saturday                                     │
│ - milk                                         │
└────────────────────────────────────────────────┘
```

The bar shows the name (`•` when changed), the language, the encoding and `CRLF` if the file uses it. On phones, redo and the text size move into ⋮. The file opens without the keyboard; a tap in the text places the cursor.

| Action                  | Touch                       | Keyboard                                      |
| ----------------------- | --------------------------- | --------------------------------------------- |
| Save                    | 💾                          | `Ctrl` + S                                    |
| Undo / redo             | ↶, ⋮ → Redo (on phones)     | `Ctrl` + Z / `Ctrl` + Y or `Ctrl` + Shift + Z |
| Text size               | Pinch, slider (⋮ on phones) | `Ctrl` + `+` / `-`, `Ctrl` + wheel            |
| Wrap lines on / off     | ⋮ (also in read-only files), Settings | —                                   |
| Save in UTF-8           | ⋮ (for legacy charsets)     | —                                             |
| Find                    | 🔍                          | `Ctrl` + F; next / previous: `Enter` / `Shift` + `Enter`, `F3` / `Shift` + `F3`; close: Esc |
| Replace                 | ⌄ in the find bar           | `Ctrl` + H; `Enter` in the replace field replaces and moves on |
| Rename                  | Tap the name, ⋮ → Rename…   | `F2`                                          |
| Theme, line numbers, whitespace marks | ⋮ → Theme…, Line numbers, Show tabs and trailing spaces | — |
| Back to the folder      | ←, Back                     | Esc                                           |

- Leaving with unsaved changes asks *Save / Discard / Cancel*. If another app changed the file meanwhile, saving asks *Overwrite / Reload / Cancel*. If a character doesn't exist in the file's charset (an emoji in a Windows-1251 file), saving offers UTF-8.
- If the app is stopped with unsaved changes, they are kept; the next time the file is opened they come back, with *Discard* in a snackbar.
- Back returns to the folder, scrolled to the file.
- **Find** opens a bar under the top bar: the text to find (a selected word is taken as the query), `3 / 17`, *Aa* (match case), ↑ / ↓ and ✕. Every match is marked, the current one stronger; it is selected and scrolled into view. Plain text, case-insensitive by default, up to 10,000 matches. Read-only files scroll to the line.
- **Replace** (⌄ in the find bar or `Ctrl` + H, not in read-only files): *Replace* changes the current match and moves to the next; *All* changes every match at once. Each is one undo step; a match is replaced only if the text there still matches.
- **Rename** keeps the unsaved text, undo history and kept draft; the new extension changes the colours. An existing name is refused, never overwritten.
- **Themes** (⋮ → *Theme…* or Settings → Editor): a list with a three-line sample in each theme. *Default* is the editor's original look and follows the app's day / night; any other theme stays as chosen. The theme sets the background, text, cursor, selection, current line, find marks and line numbers; the editor bar keeps the app's colours. Text previews on tiles are not themed.
- **Current line** is tinted. With the cursor next to `(`, `)`, `[`, `]`, `{` or `}` both brackets are marked; in HTML and XML, with the cursor in a tag name, the opening and closing tags too. Brackets in strings and comments don't count; the partner must be within 20,000 characters.
- **Wrap lines** is on by default for every file. Off, long lines scroll sideways; in read-only files (1–10 MB) the whole page scrolls sideways together, and lines longer than 2,000 characters are cut there.
- **Line numbers** (⋮ or Settings, off by default) show in a gutter, also in read-only files; a wrapped line has one number. **Tabs and trailing spaces** (off by default) are drawn as `→` and `·`.

## Listening: books, albums and lectures

The **▶ / 🎧 button** in the folder's top bar (or `P`) plays the folder:

- **Audio folder** (audio files, plus covers, subtitles and playlists), **mixed folder** (audio and video files: one queue) and **lecture folder** (two or more videos, every one longer than the long-video setting, plus `yt-dlp`-style thumbnails, subtitles and `.info.json`): 🎧 **Listen** starts the book, or continues where it stopped.
- Any other folder with media: ▶ starts the slideshow from the first item.
- Tapping a single video still watches it. The player never shows video: lectures are listened to.

A file that can't be played, or was deleted, is skipped with a message, and the next one plays. When the whole folder is gone (an SD card or drive removed), playback stops and keeps its place.

Playback continues in the background with the screen off. The **player** at the bottom of the root and folder screens shows, top to bottom: the book bar (one segment per file, as wide as the file is long, played ones filled; a tap starts that file), the title (without the extension) over the folder, `3 / 24` and where we are in the whole book (`2:13:05 / 9:41:00 · 7:28:10 left`, the time left at the playback speed, `≈` until every file's duration has been read in the background), a seek bar with the elapsed and remaining time (dragging previews the target and seeks on release), then the speed (0.75–2×, kept per book), ⏮ previous file, −30 s, play / pause (a ring while the file loads), +30 s, ⏭ next file and the sleep timer (15 / 30 / 60 min or at the end of this file). ✕ stops while paused. A tap on the title, or a swipe up on the full bar, opens the **player screen** (below). ⌄ or a swipe down collapses it to a one-row bar (title, position, −30 s, play / pause, +30 s); ⌃ or a swipe up expands it again; the choice is kept. ⏮ goes to the previous file within the first 3 s of one, later to the start of the current file; ⏭ is disabled on the last file. When the book's folder is open, the playing file's tile carries a *playing* mark, and it takes the focus (scrolled into view) when playback starts from the folder and on every change of file. The lock screen, the notification, Bluetooth and headset buttons control it too (the notification and the lock screen show the player screen's cover), and a headset Play after the app was killed continues the last book.

**Player screen.** Opened from the bar (above), by holding the folder's 🎧 button (or `Shift` + P), and by tapping an audio file — which plays its folder from that file (at its saved place; *Open with…* in the tile menu still offers other apps). Back or `Esc` returns where it was; the folder name at the top (or ⋮ → *Open the folder*) opens the folder playing. Top to bottom:

- the cover — the file's own picture, else the image named like the file (`yt-dlp` thumbnails), `cover` / `folder` / `front`, `AlbumArt…`, the only image of the folder, else the folder's initial on a colour from its name; the same picture blurred behind the screen. A tap plays or pauses, a double tap on the left / right half skips back / forward, a sideways swipe changes the file;
- the file name (cut in the middle, so the number and the extension stay), the title tag below it when it differs, `Track 7 / 42 · 3 h 12 min left`, and the chapter playing (`Chapter 3 / 12 · Title`; a tap lists the chapters);
- synced lyrics or subtitles: the line playing highlighted between the one before and the one after; a tap shows them all, and there a tap on a line plays from it;
- the seek bar, with a tick at every chapter start, and the book bar;
- ⏮ −30 s ▶ +30 s ⏭ — with chapters, ⏮ / ⏭ move by chapter inside the file (⏮ within 3 s of a chapter start goes to the one before) and past the first / last chapter to the other file;
- speed (presets, −/+ 0.05, a slider over 0.5–3×; kept per book), the sleep timer, 🔀 shuffle, chapters and lyrics;
- below, a list with tabs — *Files* (✓ heard, ◐ partly heard with a small bar, the one playing marked and kept in view; a tap plays a file at its saved place, a long press marks it heard or not), *Chapters*, *Lyrics* / *Subtitles*. Drag its handle up (or tap it) for the whole list. Wide windows (landscape tablets, DeX) show the controls and the list side by side.

⋮ also has *File info* (size, date, duration, format, codec, bitrate, sample rate, channels and the tags), *Share*, *Start over* (forgets the book's positions and plays from the first file), *Mark as finished* and *Stop*. While the seek bar is dragged, the target time shows above it. **CC** hides or shows the synced lines under the title for this folder; all lines stay in the list's *Lyrics* / *Subtitles* tab.

Keys: `Space` / `K` play / pause, `J` / `L` skip back / forward, `Shift` + `←` / `→` or `P` / `N` previous / next (chapter or file), `[` / `]` slower / faster, `Home` the start of the file, `End` the end of the chapter or file, `Esc` back; media keys work too. With a keyboard or a TV remote the cover takes the focus: `←` / `→` skip, holding one changes the file, `Enter` plays or pauses; `↑` / `↓` move through the buttons.

**Sleep timer:** 5–90 min or any number of minutes, the end of this file, or the end of this chapter. The sound fades out over the last 10 s; shaking the phone then (or tapping the timer) adds 5 minutes.

**Shuffle (music mode)**, kept per folder: the files play in a stable random order without repeats (the slideshow's random order, with the file playing first), and the queue stops after the last one unless **repeat** (🔁, music mode only: off / all / this file, kept per folder) says otherwise. Skips use the music length (10 s by default), there is no rewind on resume, a file picked from the list starts from its beginning, and the book bar is hidden. Turning shuffle off goes back to the playlist / name order from the file playing.

**Chapters** come from the file — M4B / MP4 chapter tracks and Nero `chpl` lists, MP3 `CHAP` frames, Matroska / WebM chapters — or from a `.cue` sheet beside one large `.flac` / `.mp3` / `.ape` (a sheet written for `.wav` matches the file of the same name). **Lyrics and subtitles:** a `.lrc` (synced; several times on one line, `[offset:]`), `.srt` or `.vtt` beside the file — the same name, or a language variant like `Talk.en.vtt`, the device language first, then English — else the lyrics inside the file (MP3 `SYLT` and `USLT`, MP4 `©lyr`, FLAC / Ogg / Opus `LYRICS`; text that looks like LRC is synced). FLAC / Ogg / Opus files can also carry chapters (`CHAPTER001=00:00:00.000`, `CHAPTER001NAME=…`). YouTube's rolling automatic captions are de-duplicated.

**Lectures.** A folder of videos without audio is a lecture folder when every video is longer than the long-video setting; ⋮ in the folder's top bar (on wide screens its own ⋮ button) overrides that: *Listen as audio (lectures)*, *Not a lecture folder*, *Decide automatically*, kept per folder. A video listened to halfway starts there in the slideshow and in the external player; leaving it in the slideshow, or in MX Player, VLC or Just Player, saves where it stopped back to the book (other players may not report it; then the position stays). Without a picture inside the file or an image named like it (`yt-dlp` thumbnails), the cover is a frame from 10 % into the video. Subtitles: a `.srt` / `.vtt` beside the video, else the video's own text subtitle track (Matroska SRT / ASS / WebVTT, MP4 `tx3g`; the device language first, then the default track).

**Moved books.** A book whose folder was renamed or moved keeps its history: when a folder without history is played, its files are compared (name and size) with the books whose folder is gone, and one clear match takes that history over. Books on an unplugged SD card are not taken.

**On Linux** books play through GStreamer, with the same player, rules and history as on Android. The cover is the picture inside the audio file, else an image beside it or in the folder, or a video's frame. Media keys and the desktop's media widget work through MPRIS. Closing the last window saves where the book is.

Order: the folder's `.m3u` / `.m3u8` playlist if there is one (the one named like the folder, otherwise the first), then files it doesn't list; without a playlist, natural file-name order (`2` before `10`), whatever the folder view's sort.

**Folder tiles** of books show where they stand: a pill over the collage with 🎧 (started), an equalizer (playing now) or ✓ (finished), and the longest label that fits the tile — `12/30` on a small tile, `12/30 · 4:05` on a medium one, `File 12 of 30 · 4:05 / 25:10` on a wide one (`Finished · 30 files` when done) — and a progress line along the bottom of the collage. Books last played before this version show only the position until they are played again.

Resume: the current file and position are saved; resuming after a pause goes back 5 s (pause over 1 min) or 20 s (over 1 h), except in music mode or with *Go back after a pause* off in Settings › Listening. Play on a finished book asks *Start over?* first.

**Skips** are 30 s in books and 10 s in music mode; Settings → *Listening* sets both (5–60 s), and the notification, the lock screen, Bluetooth and headsets skip the same. **Skip silence** (Settings, or the switch in the speed dialog) leaves out silent stretches in every book.

**Starting a book without opening it:** folder tiles of books already listened to, and of folders with audio files directly inside, have a round ▶ at the bottom right (⏸ while that book plays); holding it opens the player screen too. The home screen's ***Continue listening*** row shows the last 5 books — cover, name, the tile's status pill and progress line, and the same ▶; a tap on a card opens its folder at the current file. Phones whose battery savers are known to stop background playback (Samsung, Xiaomi, Huawei, Oppo, Vivo, OnePlus…) show a one-time hint with a way to the battery optimisation list.

## Slideshow

Opens on the tapped file and plays every media file in the folder.

The screen has three **tap zones** of equal width:

```
┌───────────┬───────────┬───────────┐
│  left ⅓  │ center ⅓ │  right ⅓ │
│ previous  │   menu    │   next    │
└───────────┴───────────┴───────────┘
```

| Action                                   | Touch                                         | Mouse / keyboard                                              | TV remote  |
| ---------------------------------------- | --------------------------------------------- | ------------------------------------------------------------- | ---------- |
| Previous item (nothing at the first one) | Tap the left ⅓, or two-finger swipe left      | Click the left ⅓, wheel up, ←, mouse back button              | ←          |
| Next item (wraps after the last one)     | Tap the right ⅓, or two-finger swipe right    | Click the right ⅓, wheel down, →, `Space`                     | →          |
| Open the menu                            | Tap, double tap or long press in the center ⅓ | Click, double-click or long click in the center ⅓, `M`, Enter | OK / Menu  |
| Close the menu                           | Tap outside it, Back                          | Esc / `M`                                                     | Back       |
| Zoom / pan an image                      | Pinch, then drag                              | `Ctrl` + wheel                                                | —          |
| Pause / resume                           | Menu                                          | `P`                                                           | Play/Pause |
| Back to the folder view                  | Back                                          | Esc / Backspace                                               | Back       |
| Full screen on / off                     | Menu (in a window, DeX)                       | `F` / F11, menu                                               | —          |

- Side-zone taps act at once. Double tap and long press only mean "menu", and only in the center zone. The second tap of a double tap is ignored, so it doesn't close the menu it just opened.
- The zones are always left = back, right = forward. "Invert swipe direction" (swipe left = next, as in most galleries) changes only swipes.
- Swipes use two fingers: a one-finger swipe from the screen edge is the system Back gesture, and the app would step as well. Two fingers that spread or pinch zoom instead; whichever happens first decides.
- The first time the slideshow opens, a short overlay explains the zones.

**Long videos** (longer than the "long videos resume" setting, default 3 min; none when it is off) get player controls over the picture, shown the way YouTube shows them: when the video opens and after each tap, key or seek, hidden 3 s later while it plays, kept while it is paused or the timeline is held. The bar has a timeline (drag it to a moment), play / pause, the time (`12:04 / 45:10`) and a ⋮ button for the menu. Shorter videos behave as above.

| Action in a long video             | Touch                                    | Mouse / keyboard                   | TV remote          |
| ---------------------------------- | ---------------------------------------- | ---------------------------------- | ------------------ |
| Pause / play (shows the controls)  | Tap the center ⅓, or ⏸ / ▶ in the bar    | Click the center ⅓, `Space`, `K`, `P` | Play/Pause      |
| Back / forward 10 s                | —                                        | ← / →, `J` / `L`                   | ← / →              |
| Go to a moment                     | Drag the timeline                        | Drag the timeline                  | —                  |
| Previous / next item               | Tap the left / right ⅓, two-finger swipe | ↑ / ↓, Page Up / Page Down         | ↑ / ↓              |
| Open the menu                      | Long press in the center ⅓, ⋮ in the bar | `M`, Enter, ⋮                      | OK / Menu          |

- ← / → pressed in a row (each within 1 s of the one before) stack into one jump, as YouTube's double-tap seek does: three presses are 30 s from where the first one found the video, and `+30 s` shows on that side. The other direction, or a press after a pause of over 1 s, starts a new jump.
- Pause in a long video stops the video itself, not only the item's time; after a jump the item's time follows the video, so it still moves on when the video ends.

**Timing.** Each item is shown for **R** seconds (1–40, default 14). Animations and videos with duration *d*:

| *d*              | Behaviour                                  | Example (R = 14 s)      |
| ---------------- | ------------------------------------------ | ----------------------- |
| *d* < 2R/3        | loops until R has passed | 7 s GIF → loops, 14 s   |
| 2R/3 ≤ *d* ≤ 3R/2 | plays once               | 20 s GIF → 20 s         |
| *d* > 3R/2        | plays to the end         | 152 s video → 152 s     |

Nothing is on screen for less than ⅔ R. A thin bar at the bottom shows how much of the item's time has passed; it stops while the slideshow is paused or the menu is open. Pause stops only the item's time, as the open menu does: a video or GIF keeps playing and looping, also a video that otherwise plays once, which goes on to the next item when it next ends after Play. While paused, a ⏸ mark shows in the top corner; a tap on it plays again and it goes away. **Previous** and **Next** go on where the item was left (the video or GIF position, for the last 15 items), so Back and then Next returns to the same moment, and the item gets its full time again (a video that would play once loops from its start if it reaches its end before that); a video or GIF left with less than 2 s of it to go starts over, and the item's time running out doesn't count. GIFs and APNGs play with the app's own decoder, which can start from a position and stop on a frame; GIFs above the large-GIF size, and files that aren't GIFs inside, use the platform decoder and start from their first frame. An APNG plays as many times as it says (most say forever) and then stays on its last frame; one larger than the large-GIF size or 4 megapixels shows its first frame.

A GIF's duration comes from a block scan, an APNG's from its chunks, not from decoding. Delays of 0–1 cs in a GIF, and of 0 in an APNG, count as 100 ms, as in browsers. Video sound is muted by default.

Changing R applies at once, also to the item on screen. The next and previous items are loaded ahead. Transitions: fade (default), slide or none.

**Stepping yourself** (tap zones, swipes, keys, wheel, remote): the item on screen stays, still playing, until the one you go to is loaded; then it changes with the transition. If that takes more than ~300 ms a small spinner shows in the bottom corner. Pressing the same way again while it waits moves on one more item (a held remote arrow skips ahead); the other way cancels and the item on screen stays. An item that can't be read is skipped with the usual message and the next one that way is tried. After 30 s the slide changes anyway and the wait indicator with Stop appears; Back and Esc leave the slideshow as always.

An item that can't be read is skipped. An item reached automatically that isn't ready within min(R, 3 s) is also skipped. If nothing in the folder can be shown, the app returns to the folder view with a message.

**Menu** (bottom sheet; while it is open the item timer stops, so the slideshow doesn't go on to the next item, but a video or GIF keeps playing and looping, also a video that otherwise plays once, which goes on to the next item when it next ends after the menu closes; the menu stays open until closed: by a tap anywhere outside it, also in the center of the image, Back, Esc, the star, delete, back to the folder, play / pause or share): the file name, cycle progress (e.g. `1,284 / 29,102`), a ☆ / ★ favourite toggle, the interval slider, **Random order**, then delete (with undo), back to the folder, play / pause, file info (path, resolution, size, date, duration, frames), share and mute.

**Random order** shows every file once per cycle, in a pseudo-random order, then starts a new cycle that never begins with the item just shown. Going back walks through the items as they were shown. Files added during a cycle are put somewhere in the not-yet-shown part; deleted ones are skipped. Turning random order on starts a cycle from the current item; turning it off continues in name order from it. Favourite files come first in every cycle, shuffled among themselves, then the rest (after the item a cycle was started from).

**On Linux** the slideshow makes the window full screen and puts it back as it was when the slideshow ends. While it runs, the screen is kept from blanking through GNOME's `gnome-session-inhibit`, or `systemd-inhibit` on other desktops. Videos play through GStreamer; without it they are skipped with a message. Minimising the window pauses the slideshow, as leaving the app does on Android.

## Desktops: Samsung DeX and Chromebooks

In DeX the app opens full screen; on Chromebooks and in Android desktop windowing its first window fills the screen. Windows can be resized freely: the grid reflows, and thumbnails that became too small are decoded again once the window stops changing size.

**Desktop clicks.** In DeX, on Chromebooks and in the Linux app, mouse clicks follow desktop rules ("Mouse clicks" setting: auto / gallery / desktop). Touch, keyboard and TV input don't change.

| Action                                                              | Desktop clicks                                                                                                      |
| ------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------- |
| Open                                                                | A folder (also ".." and folders in the side panel): click. A file: double-click, holding the button still for a moment, or Enter on the focused tile. In selection mode a click still opens a folder; the selection there is kept for a minute and comes back if you return within it |
| Focus a tile                                                        | Click a file                                                                                                        |
| Enter selection mode with this item                                 | `Ctrl` + click, or *Select* in the right-click menu                                                                  |
| Toggle selection                                                    | `Ctrl` + click; a plain click toggles a file while in selection mode                                                |
| Select a range                                                      | `Shift` + click, or `Shift` + Tab in selection mode: adds every item from the last selected one (with nothing selected, the last clicked one) to the clicked or focused one. `Shift` + arrows: the range from the last clicked or focused tile, added to what was selected before |
| Context menu: Open, Open with…, Select, Share, Copy, Copy path, Move to…, Copy to…, Delete | Right-click, the menu key (≣, beside the right `Ctrl`) or `Shift` + F10 on the focused tile; actions apply to the whole selection if the tile is part of it. *Open with…* hands one file or all the selected files to the app you pick (several go to it together) |
| The folder's own menu: New folder, New text file, Paste, Select all, Sort…, favourite, Copy path | Right-click on empty space in the folder, or ≣ / `Shift` + F10 with nothing focused or selected |
| Menu of a recent folder, favourite or drive in the side panel and on the home screen: Open, Copy path, Add to / Remove from favourites, Remove from recent, Eject | Right-click |
| Select with a rubber band                                           | Press on empty space in the folder and drag: every item the rectangle touches is selected, and the grid scrolls at its top and bottom edges. With `Ctrl` or `Shift` held, the selection there was stays |
| Hand files to another app (My Files, Dolphin, mail, chat)           | Press on a tile and drag it out of the window; drags the selection if the tile is selected. Android drags no folders; Linux drags folders too, but not items in archives or on devices |
| Bring files in from another app                                     | Drag them from My Files, a browser or mail onto the folder grid (it gets an outline): they are copied into the open folder, as with *Copy to…*; folders too when the other app shares them as a folder. Onto a folder tile, or onto a recent folder, favourite or volume on the home screen: into that folder |
| Move files between folders or windows of this app                   | Drag tiles onto a folder tile, another window's grid or a home screen folder: they are copied; hold `Shift` while dropping to move them (*Undo* in the message). Device folders take no drops |
| Scrub a preview                                                     | Hover (as with gallery clicks)                                                                                      |

In windows at least 840 dp wide, a status line under the folder counts its folders and files and adds up the files' sizes (*1 folder, 2 files (4.0 MB)*). While you select, it counts the selection instead (*2 of 3 selected: …*), and with a filter it says how many items are shown.

In the slideshow, the wheel steps through items (at most one step per 250 ms, so a trackpad fling doesn't skip a dozen), and a video keeps playing while another window has focus. If the slideshow runs in a window, a one-time hint says to maximise it: an app can't maximise its own window.

Icon buttons show a tooltip on hover (also on long press), and tiles, breadcrumbs and buttons show a hand cursor.

Other apps are opened only from the folder view: never from the slideshow, and never in selection mode. A long video reached inside a running slideshow plays there.

## Settings

Settings are split into tabs: Slideshow, Folder view, Editor, Listening, Home screen, General and Performance.

Slideshow: interval, transition, invert swipe direction, random order, video muted by default, full-screen slideshow, start paused (on by default on Android, off on Linux), restore on launch (off / folder only / folder and slideshow).
Folder view: automatic thumbnail size or a fixed size, image tile mode (smart / crop / fit) and smart-crop threshold (0–30 %), large-GIF threshold, long videos resume where you stopped (off / 1–30 min), text files without encoding (auto by device language / a fixed code page), default sort (for folders with images and without their own sort), descending, folders first, show hidden files, Up past the top of a storage (on: from Home or a drive's top folder Up goes on to the folders above), mouse clicks (auto / gallery / desktop), always show file names, and which details view columns show (Size, Dimensions, Duration, Modified, Type).
Editor: open text files in the app, text size (10–28 sp), wrap lines, JetBrains Mono for code, colour theme, line numbers, tabs and trailing spaces.
Home screen: which sections are shown; number of recent folders shown (1–50); recent files on / off, days back (1–90), files per group (50–2000), the source table.
General: theme (system / light / dark / AMOLED black); on Linux, *Default file manager* (folders opened from the desktop and other apps open here; off gives them back to the app before, Dolphin on Kubuntu); clear thumbnail cache, error log, favourite folders.
Performance: **Auto**, **On** or **Off** for each piece of heavy work: video thumbnails, folder collages, previews of big files, selected videos playing in their tile, and disk usage. Auto, the default, learns how fast each drive, card, phone folder or SSH host reads from the thumbnails it is already reading (no test reads) and keeps the rest while it reads at 2 MB/s or more; a big picture gets its preview when it would read in about 2 s, and otherwise keeps its icon until it is selected. On a computer's or phone's own storage nothing changes. Whatever the setting, thumbnails are decoded pictures first, then folders, then video frames, then covers and documents, smaller files first, so a screen fills from the quick ones. **verify** the 2 MB/s and 2 s thresholds on a slow USB stick and over SSH on Wi-Fi.
