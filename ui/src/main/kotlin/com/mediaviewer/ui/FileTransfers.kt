package com.mediaviewer.ui

import androidx.compose.runtime.getValue
import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.UiMessage
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.DropRules
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.model.FileEntry
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Copies, moves, drops and pastes, and changes inside archives (todo §14.12, §14.18), for [AppViewModel]. */
internal class FileTransfers(private val vm: AppViewModel) {
    private val errors get() = vm.errors
    private val mtp get() = vm.mtp

    /** Entries of one archive: it is written again without them at once, and *Undo* puts the old archive back. */
    fun deleteInArchive(entries: List<FileEntry>, onRestored: (List<FileEntry>) -> Unit) {
        val archive = archiveOf(entries[0].path) ?: return
        var job: Job? = null
        val op = FileOperations.start(
            FileOperations.Kind.DELETE,
            "Deleting ${if (entries.size == 1) entries[0].name else "${entries.size} items"} in ${archive.substringAfterLast('/')}",
            count = 1,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            var ok = false
            try {
                op.onDrive(archive) {
                    // What is left is written again.
                    op.total(bytesOrUnknown { Archives.contentSize(archive) - bytesIn(entries) })
                    val backup = try {
                        Archives.delete(entries.map { it.path }, archiveCheck(op)) { n -> op.addBytes(n) }
                    } catch (e: java.io.IOException) {
                        errors.notify("Couldn't delete: ${e.message}", entries[0].path, important = true)
                        return@onDrive
                    }
                    withContext(Dispatchers.Main) {
                        archiveUndo(if (entries.size == 1) "Deleted ${entries[0].name}" else "Deleted ${entries.size} items", backup) { onRestored(entries) }
                    }
                    ok = true
                }
            } finally {
                op.finish(ok)
            }
        }
    }

    private fun archiveOf(path: String): String? = Archives.split(path)?.first

    /** The message after a change in an archive: *Undo* within 5 s restores it as it was. */
    private fun archiveUndo(text: String, backup: Archives.Backup, onRestored: () -> Unit = {}) {
        errors.message(
            UiMessage(
                text,
                actionLabel = "Undo",
                durationMs = 5000,
                important = true,
                onAction = {
                    vm.viewModelScope.launch {
                        if (withContext(Dispatchers.IO) { Archives.restore(backup) }) onRestored()
                        else errors.notify("Can't undo: the archive changed since", backup.archive, log = false)
                    }
                },
                onDismiss = { vm.viewModelScope.launch(Dispatchers.IO) { Archives.discard(backup) } },
            ),
        )
    }

    /**
     * Files into the folder [destDir] of an archive: [local] files as they are, or what [stage] copies into a
     * temporary folder (files dropped from other apps). An entry of the same name is replaced, and then the
     * message offers *Undo*. A [move] deletes the [local] files once they are in, and offers no Undo, which
     * couldn't bring them back.
     */
    private fun addToArchive(
        destDir: String,
        local: List<File>?,
        stage: (suspend (String, (Int, Int, String) -> Unit) -> FileOps.Result)? = null,
        /** What [stage] copies, null when it isn't known. */
        stagedBytes: (suspend () -> Long?)? = null,
        move: Boolean = false,
        after: () -> Unit = {},
    ) {
        val listing = vm.listing.value
        val archiveName = Archives.split(destDir)?.first?.substringAfterLast('/') ?: destDir.substringAfterLast('/')
        var job: Job? = null
        val count = local?.size ?: 0
        val op = FileOperations.start(
            if (move) FileOperations.Kind.MOVE else FileOperations.Kind.ARCHIVE,
            "${if (move) "Moving" else "Adding"} ${if (count == 0) "files" else if (count == 1) "1 item" else "$count items"} to $archiveName",
            count = count,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "adding-${System.nanoTime()}")
            var ok = false
            try {
                op.onDrive(destDir) {
                    val files = local ?: run {
                        // Copied into the staging folder, then copied again into the archive with what it holds.
                        if (stagedBytes != null) {
                            op.progress(0, 0, "counting the size")
                            op.total(bytesOrUnknown { stagedBytes()?.let { 2 * it + (archiveOf(destDir)?.let(Archives::contentSize) ?: 0L) } })
                        }
                        staging.mkdirs()
                        val r = stage!!(staging.path) { i, n, name -> op.progress(i, n, name) }
                        r.failed.forEach { (p, why) -> errors.readError(p, why) }
                        staging.listFiles()?.toList().orEmpty()
                    }
                    if (files.isEmpty()) return@onDrive
                    op.progress(0, 1, "writing $archiveName")
                    // The rewrite copies what the archive holds and adds the files; a drop's staging copy is already counted.
                    val staged = FileOperations.ops.value.firstOrNull { it.id == op.id }?.bytesDone ?: 0L
                    op.total(staged + (archiveOf(destDir)?.let(Archives::contentSize) ?: 0L) + files.sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } })
                    val replaced = files.count { Archives.stat("$destDir/${it.name}") != null }
                    val backup = Archives.add(destDir, files, archiveCheck(op)) { n -> op.addBytes(n) }
                    if (move) {
                        Archives.discard(backup)
                        files.forEach { FileOps.deleteTree(it) }
                        FileChanges.changed(*files.map { it.path }.toTypedArray())
                    }
                    withContext(Dispatchers.Main) {
                        val text = "${if (move) "Moved" else "Added"} ${files.size} to $archiveName"
                        if (move) {
                            files.forEach { listing?.remove(it.path) }
                            errors.notify(text, log = false)
                        } else if (replaced == 0) {
                            Archives.discard(backup)
                            errors.notify(text, log = false)
                        } else {
                            archiveUndo("$text, $replaced replaced", backup)
                        }
                    }
                    ok = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errors.notify("Couldn't add to $archiveName: ${e.message}", destDir, important = true)
            } finally {
                op.finish(ok)
                staging.deleteRecursively()
                withContext(NonCancellable + Dispatchers.Main) { after() }
            }
        }
    }

    /** An archive that can't be read leaves the total unknown; the operation itself then reports why. */
    private inline fun bytesOrUnknown(count: () -> Long?): Long? = try {
        count()
    } catch (e: java.io.IOException) {
        null
    }

    /** The bytes of [entries]: local files and folders, archive entries, files and folders on a device (listed first). */
    private suspend fun bytesIn(entries: List<FileEntry>): Long = entries.sumOf { e ->
        when {
            Archives.isInside(e.path) -> Archives.sizeOf(e.path) ?: 0L
            MtpPaths.isMtp(e.path) -> deviceBytes(e)
            else -> File(e.path).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    private suspend fun deviceBytes(e: FileEntry): Long = if (e.isFolder) mtp.list(e.path).sumOf { deviceBytes(it) } else e.size

    /**
     * What an archive rewrite runs between entries for [op]: Stop throws, and a pause holds the
     * writing thread until it continues (the rewrite itself doesn't suspend).
     */
    private suspend fun archiveCheck(op: FileOperations.Handle): () -> Unit {
        val job = coroutineContext[Job]
        return {
            job?.ensureActive()
            op.holdWhilePaused(job)
            job?.ensureActive()
        }
    }

    // ------------------------------------------------------------------ move / copy

    /**
     * Move or copy to [destDir] (README §4.6) with a progress indicator and Stop. Stop keeps what
     * was already done. Failures are one snackbar, never a dialog.
     */
    fun transfer(entries: List<FileEntry>, destDir: String, move: Boolean) {
        if (entries.isEmpty()) return
        val listing = vm.listing.value
        if (Archives.isKnown(destDir) && entries.none { MtpPaths.isMtp(it.path) || Archives.isInside(it.path) }) {
            // Into an archive (todo §14.12): a move takes the files away once they are in it.
            return addToArchive(destDir, entries.map { File(it.path) }, move = move)
        }
        if (entries.any { Archives.isInside(it.path) }) return transferOutOfArchive(entries, destDir, move)
        if (MtpPaths.isMtp(destDir) || entries.any { MtpPaths.isMtp(it.path) }) {
            // A device on either side (todo §9.5, §9.8 item 2); moved files leave the listing.
            val moved = java.util.Collections.synchronizedList(ArrayList<String>())
            copyWithSummary(destDir, entries.size, move, after = { moved.forEach { listing?.remove(it) } }, bytes = { bytesIn(entries) }) { progress ->
                mtp.transfer(entries, destDir, move, progress) { moved.add(it) }
            }
            return
        }
        // A move within one drive is a rename, done at once: it doesn't wait behind a copy to that drive.
        val drive = destDir.takeUnless { move && entries.all { Volumes.driveOf(it.path) == Volumes.driveOf(destDir) } }
        copyWithSummary(destDir, entries.size, move, drive = drive, after = {
            if (move) entries.forEach { e -> if (!File(e.path).exists()) listing?.remove(e.path) }
        }, bytes = { bytesIn(entries) }) { progress -> FileOps.transfer(entries.map { it.path }, destDir, move, progress) }
    }

    /**
     * *Copy to…* and *Move to…* from an archive into a folder (todo §14.12): the entries are unpacked
     * there. A move then writes the archive again without them; its *Undo* puts the old archive back
     * and deletes the unpacked copies.
     */
    private fun transferOutOfArchive(entries: List<FileEntry>, destDir: String, move: Boolean) {
        if (Archives.isKnown(destDir)) return transferBetweenArchives(entries, destDir, move)
        if (MtpPaths.isMtp(destDir)) return transferArchivedToDevice(entries, destDir, move)
        val out = java.util.Collections.synchronizedList(ArrayList<Pair<String, File>>())
        var backup: Archives.Backup? = null
        // Merged into what was there already (FileOps.transfer): deleting the unpacked copies would take that too, so no Undo.
        val merged = entries.any { File(destDir, it.name).exists() }
        copyWithSummary(
            destDir, entries.size, move,
            bytes = { bytesIn(entries).let { b -> b + if (move) archiveOf(entries[0].path)!!.let(Archives::contentSize) - b else 0L } },
            undo = if (!move || merged) null else ({
                val b = backup
                if (b != null) vm.viewModelScope.launch {
                    val back = withContext(Dispatchers.IO) {
                        Archives.restore(b).also { ok ->
                            if (ok) out.forEach { it.second.deleteRecursively() }
                            if (ok) FileChanges.changed(*out.map { it.second.path }.toTypedArray())
                        }
                    }
                    if (!back) errors.notify("Can't undo: the archive changed since", b.archive, log = false)
                }
            }),
            undoDismissed = { backup?.let { b -> vm.viewModelScope.launch(Dispatchers.IO) { Archives.discard(b) } } },
        ) { progress ->
            val op = FileOperations.current()
            val check = archiveCheck(op!!)
            val r = Archives.unpack(entries.map { it.path }, File(destDir), progress) { s, t -> out += s to t }
            if (move && out.isNotEmpty()) {
                try {
                    val b = Archives.delete(out.map { it.first }, check) { n -> op?.addBytes(n) }
                    // Undo is offered only when all of it moved.
                    if (r.failed.isEmpty() && !merged) backup = b else Archives.discard(b)
                } catch (e: java.io.IOException) {
                    return@copyWithSummary FileOps.Result(0, out.map { it.first to "unpacked, but the archive couldn't be written: ${e.message}" } + r.failed)
                }
            }
            r
        }
    }

    /**
     * Entries of an archive into a folder of an archive (todo §14.12). A move within one archive renames
     * them in one rewrite; otherwise they are unpacked into a temporary folder and added, and a move then
     * writes the first archive again without them. *Undo* puts both archives back as they were.
     */
    private fun transferBetweenArchives(entries: List<FileEntry>, destDir: String, move: Boolean) {
        val listing = vm.listing.value
        val from = Archives.split(entries[0].path)?.first
        val backups = java.util.Collections.synchronizedList(ArrayList<Archives.Backup>())
        val moved = java.util.Collections.synchronizedList(ArrayList<String>())
        copyWithSummary(
            destDir, entries.size, move,
            after = { moved.forEach { listing?.remove(it) } },
            undo = {
                val bs = backups.toList()
                vm.viewModelScope.launch {
                    // The later change goes back first, so a failure leaves the earlier one untouched.
                    val back = withContext(Dispatchers.IO) { bs.reversed().all(Archives::restore) }
                    if (!back) errors.notify("Can't undo: the archive changed since", bs.last().archive, log = false)
                }
            },
            undoDismissed = { backups.toList().let { bs -> vm.viewModelScope.launch(Dispatchers.IO) { bs.forEach(Archives::discard) } } },
        ) { progress ->
            // Undo, and with it the backups, only when all of it went; Stop or a failure keeps what was done.
            var r: FileOps.Result? = null
            try {
                r = betweenArchives(entries, destDir, move, from, backups, moved, progress)
                r
            } finally {
                if (r == null || r.failed.isNotEmpty()) backups.toList().forEach(Archives::discard)
            }
        }
    }

    private suspend fun betweenArchives(
        entries: List<FileEntry>,
        destDir: String,
        move: Boolean,
        from: String?,
        backups: MutableList<Archives.Backup>,
        moved: MutableList<String>,
        progress: (Int, Int, String) -> Unit,
    ): FileOps.Result {
        val check = coroutineContext[FileOperations.Context]?.handle?.let { archiveCheck(it) } ?: coroutineContext[Job].let { j -> { j?.ensureActive(); Unit } }
        if (!Archives.isWritable(destDir)) return FileOps.Result(0, entries.map { it.path to "the archive can't be changed" })
        val op = FileOperations.current()
        if (move && from == Archives.split(destDir)?.first) {
            progress(0, 1, destDir.substringAfterLast('/'))
            op?.total(bytesOrUnknown { Archives.contentSize(from!!) })
            return try {
                backups += Archives.move(entries.map { it.path }, destDir, check) { n -> op?.addBytes(n) }
                moved += entries.map { it.path }
                FileOps.Result(entries.size, emptyList())
            } catch (e: java.io.IOException) {
                FileOps.Result(0, entries.map { it.path to (e.message ?: "can't be moved") })
            }
        }
        val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "moving-${System.nanoTime()}")
        return try {
            staging.mkdirs()
            // Unpacked, then the other archive written with them, then for a move this one without them.
            val size = bytesOrUnknown { bytesIn(entries) } ?: 0L
            op?.total(bytesOrUnknown { size + Archives.contentSize(archiveOf(destDir)!!) + size + if (move && from != null) Archives.contentSize(from) - size else 0L })
            val out = ArrayList<Pair<String, File>>()
            val r = Archives.unpack(entries.map { it.path }, staging, progress) { s, t -> out += s to t }
            if (out.isEmpty()) return r
            progress(out.size - 1, out.size, "writing ${destDir.substringAfterLast('/')}")
            try {
                backups += Archives.add(destDir, out.map { it.second }, check) { n -> op?.addBytes(n) }
            } catch (e: java.io.IOException) {
                return FileOps.Result(0, out.map { it.first to "the archive couldn't be written: ${e.message}" } + r.failed)
            }
            if (!move) return r
            try {
                backups += Archives.delete(out.map { it.first }, check) { n -> op?.addBytes(n) }
                moved += out.map { it.first }
            } catch (e: java.io.IOException) {
                return FileOps.Result(0, out.map { it.first to "copied, but it couldn't be taken out of its archive: ${e.message}" } + r.failed)
            }
            r
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * Entries of an archive onto a device (todo §14.12): unpacked into a temporary folder and sent from
     * there. A move then writes the archive again without them, with no *Undo*: the copies on the device stay.
     */
    private fun transferArchivedToDevice(entries: List<FileEntry>, destDir: String, move: Boolean) {
        val listing = vm.listing.value
        val moved = java.util.Collections.synchronizedList(ArrayList<String>())
        copyWithSummary(destDir, entries.size, move, after = { moved.forEach { listing?.remove(it) } }, bytes = { bytesIn(entries).let { b -> 2 * b + if (move) Archives.contentSize(archiveOf(entries[0].path)!!) - b else 0L } }) { progress ->
            val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "sending-${System.nanoTime()}")
            try {
                staging.mkdirs()
                val out = ArrayList<Pair<String, File>>()
                val r = Archives.unpack(entries.map { it.path }, staging, progress) { s, t -> out += s to t }
                if (out.isEmpty()) return@copyWithSummary r
                val bySource = entries.associateBy { it.path }
                val local = out.map { (s, t) -> bySource.getValue(s).copy(path = t.path) }
                val sourceOf = out.associate { (s, t) -> t.path to s }
                val sent = mtp.transfer(local, destDir, move = false, progress) {}
                val failed = sent.failed.map { (p, why) -> (sourceOf[p] ?: p) to why } + r.failed
                if (!move || sent.failed.isNotEmpty()) return@copyWithSummary FileOps.Result(sent.done, failed)
                try {
                    val op = coroutineContext[FileOperations.Context]!!.handle
                    Archives.discard(Archives.delete(out.map { it.first }, archiveCheck(op)) { n -> op.addBytes(n) })
                    moved += out.map { it.first }
                } catch (e: java.io.IOException) {
                    return@copyWithSummary FileOps.Result(0, out.map { it.first to "copied, but it couldn't be taken out of its archive: ${e.message}" } + failed)
                }
                FileOps.Result(sent.done, failed)
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /**
     * Files or folders dropped on the folder view, a folder tile or a home screen folder (todo
     * §10.5, §11.3): copied into [destDir] with the same progress, Stop and summary as *Copy to…*;
     * this app's own tiles with [shift] held are moved instead, with *Undo*. [release] gives up the
     * drag's read permission at the end.
     */
    fun importDropped(files: DroppedFiles, destDir: String, shift: Boolean, release: () -> Unit) {
        if (files.count == 0) return release()
        // Into an archive (todo §14.12): always copied in.
        if (Archives.isKnown(destDir)) return addToArchive(destDir, null, stage = { dir, progress -> files.copyIn(dir, progress) }, stagedBytes = { files.bytes(destDir) }, after = release)
        val own = if (shift) files.ownPaths() else null
        val plan = DropRules.plan(own, destDir, MtpPaths.isMtp(destDir), shift)
        when (plan.action) {
            DropRules.Action.REFUSE -> {
                errors.notify(plan.reason ?: "Can't drop here", destDir, log = false)
                release()
            }
            DropRules.Action.NOTHING -> {
                plan.refused.firstOrNull()?.let { (p, why) -> errors.notify("Can't move ${p.substringAfterLast('/')}: $why", p, log = false) }
                release()
            }
            DropRules.Action.MOVE -> moveDropped(plan, destDir, release)
            DropRules.Action.COPY -> copyWithSummary(destDir, files.count, move = files.moves, quietIfNothing = true, after = release, bytes = { files.bytes(destDir) }) { progress ->
                files.copyIn(destDir, progress)
            }
        }
    }

    /** Own tiles dropped with `Shift` (todo §11.3): the move of *Move to…*, then *Undo* moves them back. */
    private fun moveDropped(plan: DropRules.Plan, destDir: String, release: () -> Unit) {
        val listing = vm.listing.value
        val moved = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
        // Merged into what was there already: moving them back would take that along, so no Undo.
        val merged = plan.paths.any { File(destDir, File(it).name).exists() }
        copyWithSummary(
            destDir, plan.paths.size + plan.refused.size, move = true,
            bytes = { plan.paths.sumOf { p -> File(p).walkTopDown().filter { it.isFile }.sumOf { it.length() } } },
            after = {
                release()
                moved.forEach { (src, _) -> listing?.remove(src) }
            },
            undo = if (merged) null else ({ undoMove(moved.toList()) }),
        ) { progress ->
            val r = FileOps.transfer(plan.paths, destDir, move = true, progress) { src, target -> moved.add(src to target.path) }
            FileOps.Result(r.done, plan.refused + r.failed)
        }
    }

    /** Moves files back where a drop took them from: under their old name when it is still free. */
    private fun undoMove(moved: List<Pair<String, String>>) {
        if (moved.isEmpty()) return
        vm.viewModelScope.launch {
            val failed = withContext(Dispatchers.IO) {
                moved.filter { (src, now) ->
                    val back = File(src)
                    if (!back.exists() && File(now).renameTo(back)) return@filter false
                    val r = FileOps.transfer(listOf(now), back.parent ?: return@filter true, move = true, { _, _, _ -> })
                    r.done == 0
                }
            }
            if (failed.isEmpty()) errors.notify(if (moved.size == 1) "Moved back" else "Moved ${moved.size} back", log = false)
            else errors.notify("${failed.size} of ${moved.size} couldn't be moved back", failed[0].second)
        }
    }

    /**
     * `Ctrl` + V in the folder view (todo §10.10): files on the clipboard — `content://` and
     * `file://` URIs, our own `Ctrl` + C included — are copied into [destDir] like a drop.
     */
    fun pasteInto(destDir: String) {
        // A copy made in another app since the cut (Linux may tell of the lost clipboard late) wins over it.
        if (_cut.value.isNotEmpty() && !vm.services.clipboardHoldsCut(_cut.value.map { it.path })) _cut.value = emptyList()
        val cut = _cut.value
        if (cut.isNotEmpty()) {
            _cut.value = emptyList()
            transfer(cut.filter { File(it.path).parent != destDir }, destDir, move = true)
            return
        }
        val files = vm.services.clipboardFiles()
        if (files == null || files.count == 0) {
            errors.notify("Nothing to paste: copy files first", log = false)
            return
        }
        importDropped(files, destDir, shift = false) {}
    }

    /**
     * `Ctrl` + C on entries of an archive (todo §14.12): the files are unpacked into the cache, as for
     * *Open with…*, and [put] gets those copies for the clipboard. Folders stay behind, as they do outside archives.
     */
    fun copyArchived(entries: List<FileEntry>, put: (List<FileEntry>) -> Unit) {
        val files = entries.filter { !it.isFolder }
        if (files.isEmpty()) return
        _cut.value = emptyList()
        var job: Job? = null
        vm.setBusy("Copying…", onStop = { job?.cancel() }) {
            val id = vm.busy.value?.id ?: 0L
            job = vm.viewModelScope.launch(Dispatchers.IO) {
                val out = ArrayList<FileEntry>()
                for ((i, e) in files.withIndex()) {
                    ensureActive()
                    vm.viewModelScope.launch { vm.updateBusy(id, "Unpacking ${i + 1} / ${files.size}: ${e.name}", i.toFloat() / files.size) }
                    try {
                        out += e.copy(path = Archives.extract(e.path).path)
                    } catch (x: java.io.IOException) {
                        errors.readError(e.path, x.message ?: "can't be unpacked")
                    }
                }
                withContext(Dispatchers.Main) {
                    if (out.isNotEmpty()) put(out)
                    if (out.size < files.size) errors.notify("${files.size - out.size} of ${files.size} couldn't be copied", files[0].path)
                }
            }
            job?.join()
        }
    }

    private val _cut = MutableStateFlow<List<FileEntry>>(emptyList())

    /** Files cut with `Ctrl` + X: the next paste moves them instead of copying the clipboard. */
    val cut: StateFlow<List<FileEntry>> = _cut.asStateFlow()

    fun cut(entries: List<FileEntry>) {
        _cut.value = entries.filter { !MtpPaths.isMtp(it.path) && !RecentPaths.isRecent(it.path) }
        if (_cut.value.isNotEmpty()) errors.notify("Cut ${_cut.value.size}: paste with Ctrl+V to move", log = false)
    }

    fun clearCut() {
        _cut.value = emptyList()
    }

    /**
     * Runs a move or copy on IO behind the wait indicator with Stop and `n / total: name` progress,
     * then one snackbar: done, or the failures (each also in the error log). [after] runs on the
     * main thread at the end, also after Stop or a crash of [work].
     */
    private fun copyWithSummary(
        destDir: String,
        total: Int,
        move: Boolean,
        quietIfNothing: Boolean = false,
        /** The drive it waits for ([FileOperations.Handle.onDrive]); null: none. */
        drive: String? = destDir,
        after: () -> Unit = {},
        /** Offered as *Undo* on the summary when everything went (a drop moved with Shift). */
        undo: (() -> Unit)? = null,
        undoDismissed: () -> Unit = {},
        /** What the work will write, for the speed chart; null when it isn't known. */
        bytes: (suspend () -> Long?)? = null,
        work: suspend (onProgress: (index: Int, total: Int, name: String) -> Unit) -> FileOps.Result,
    ) {
        val verb = if (move) "Moving" else "Copying"
        val name = destDir.substringAfterLast('/')
        // In the list of operations (todo §14.18), in the app's scope: it goes on when this window closes.
        var job: Job? = null
        val op = FileOperations.start(
            if (move) FileOperations.Kind.MOVE else FileOperations.Kind.COPY,
            "$verb ${if (total == 1) "1 item" else "$total items"} to $name",
            count = total,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            var ok = false
            try {
                op.onDrive(drive) {
                    // Bytes make the bar move inside large files; counted for plain copies, which write them all.
                    if (bytes != null) {
                        // A device folder or a provider's folder can take a while to list.
                        op.progress(0, total, "counting the size")
                        op.total(bytesOrUnknown { bytes() })
                    }
                    val r = work { i, n, item -> op.progress(i, n, item) }
                    withContext(Dispatchers.Main) {
                        when {
                            r.failed.isEmpty() && undo != null && r.done > 0 ->
                                errors.message(UiMessage("${if (move) "Moved" else "Copied"} ${r.done} to $name", actionLabel = "Undo", durationMs = 5000, onAction = undo, onDismiss = undoDismissed, important = true))
                            r.failed.isEmpty() -> if (r.done > 0 || !quietIfNothing) errors.notify("${if (move) "Moved" else "Copied"} ${r.done} to $name", log = false)
                            else -> {
                                r.failed.forEach { (p, why) -> errors.readError(p, why) }
                                errors.notify("${r.failed.size} of $total couldn't be ${if (move) "moved" else "copied"}: ${r.failed[0].second}", r.failed[0].first)
                            }
                        }
                    }
                    ok = r.failed.isEmpty()
                }
            } finally {
                op.finish(ok)
                withContext(NonCancellable + Dispatchers.Main) { after() }
            }
        }
    }
}
