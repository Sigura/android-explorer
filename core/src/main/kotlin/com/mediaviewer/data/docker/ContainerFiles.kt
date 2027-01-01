package com.mediaviewer.data.docker

import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import com.mediaviewer.data.ssh.SshConfig
import java.io.File
import java.io.IOException

/** A shell inside a container (`docker exec -i <container> sh`). Calls block; a session that fails throws [IOException]. */
interface ContainerShell {
    class Result(val exit: Int, val out: ByteArray)

    /** Runs [script] in a subshell of the session, with nothing on its standard input. */
    fun run(script: String): Result

    /** Runs [script] with [input]'s bytes on its standard input. */
    fun upload(script: String, input: File): Result
}

/**
 * A container's files as [RemoteFiles], for the [SftpServer] sshfs talks to (spec §5.2 item 9): each call is a short
 * script for `sh`, using only what GNU coreutils and BusyBox both have (`stat -c`, `readlink`, `dd`, `cat`, `mv`,
 * `rm`, `mkdir`, `rmdir`, `truncate`, `chmod`, `dirname`). Listings and [lstat] show a symbolic link as the link, so
 * walks that don't follow links stop there (`/proc/self/root` points back at `/`). Scripts end with exit 2 for a missing file, 3 for no
 * permission and 4 for another failure.
 */
class ContainerFiles(private val shell: ContainerShell) : RemoteFiles {
    override fun stat(path: String): RemoteFiles.Attrs {
        val p = q(path)
        val r = check(shell.run("[ -e $p ] || exit 2; stat -L -c '$FORMAT' -- $p"), path)
        return parseStat(String(r.out, Charsets.UTF_8).trim()) ?: throw IOException("stat of $path not understood")
    }

    override fun lstat(path: String): RemoteFiles.Attrs {
        val p = q(path)
        val r = check(shell.run("{ [ -e $p ] || [ -L $p ]; } || exit 2; stat -c '$FORMAT' -- $p"), path)
        return parseStat(String(r.out, Charsets.UTF_8).trim()) ?: throw IOException("stat of $path not understood")
    }

    override fun readlink(path: String): String {
        val p = q(path)
        val r = check(shell.run("[ -L $p ] || { [ -e $p ] && exit 4; exit 2; }; readlink -- $p || exit 3"), path)
        return String(r.out, Charsets.UTF_8).removeSuffix("\n")
    }

    override fun list(dir: String): List<RemoteFiles.Entry> {
        val d = q(dir)
        val r = check(shell.run("[ -d $d ] || exit 2; cd -- $d 2>/dev/null || exit 3; [ -r . ] || exit 3; $LIST"), dir)
        return parseList(String(r.out, Charsets.UTF_8))
    }

    override fun read(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val p = q(path)
        val skip = offset / BLOCK
        val lead = (offset % BLOCK).toInt()
        val count = (lead + length + BLOCK - 1) / BLOCK
        val r = check(shell.run("[ -e $p ] || exit 2; [ -r $p ] || exit 3; dd if=$p bs=$BLOCK skip=$skip count=$count 2>/dev/null"), path)
        if (r.out.size <= lead) return ByteArray(0)
        return r.out.copyOfRange(lead, minOf(r.out.size, lead + length))
    }

    override fun write(path: String, data: File) {
        val p = q(path)
        check(shell.upload("[ -d \"\$(dirname -- $p)\" ] || exit 2; [ -d $p ] && exit 4; cat > $p 2>/dev/null || exit 3", data), path)
    }

    override fun remove(path: String) {
        val p = q(path)
        run("{ [ -e $p ] || [ -L $p ]; } || exit 2; [ -d $p ] && [ ! -L $p ] && exit 4; rm -f -- $p 2>/dev/null || exit 3", path)
    }

    override fun mkdir(path: String) {
        val p = q(path)
        run("[ -e $p ] && exit 4; mkdir -- $p 2>/dev/null || exit 3", path)
    }

    override fun rmdir(path: String) {
        val p = q(path)
        run("[ -d $p ] || exit 2; rmdir -- $p 2>/dev/null || exit 4", path)
    }

    override fun rename(from: String, to: String, overwrite: Boolean) {
        val a = q(from)
        val b = q(to)
        // mv onto a folder would move into it, so a folder is never a target.
        val guard = if (overwrite) "[ -d $b ] && exit 4" else "{ [ -e $b ] || [ -L $b ]; } && exit 4"
        run("{ [ -e $a ] || [ -L $a ]; } || exit 2; $guard; mv -f -- $a $b 2>/dev/null || exit 3", from)
    }

    override fun truncate(path: String, size: Long) {
        val p = q(path)
        run("[ -e $p ] || exit 2; truncate -s $size -- $p 2>/dev/null || exit 3", path)
    }

    override fun chmod(path: String, mode: Int) {
        val p = q(path)
        run("[ -e $p ] || exit 2; chmod ${Integer.toOctalString(mode and 0xFFF)} -- $p 2>/dev/null || exit 3", path)
    }

    private fun run(script: String, path: String) {
        check(shell.run(script), path)
    }

    private fun check(r: ContainerShell.Result, path: String): ContainerShell.Result = when (r.exit) {
        0 -> r
        2 -> throw SftpException(SftpServer.NO_SUCH_FILE, "$path doesn't exist")
        3 -> throw SftpException(SftpServer.PERMISSION_DENIED, "no permission for $path")
        else -> throw SftpException(SftpServer.FAILURE, "failed on $path")
    }

    companion object {
        /** Raw mode in hex, size, modification time, owner and group: the same in GNU's and BusyBox's stat. */
        const val FORMAT = "%f %s %Y %u %g"

        /**
         * Stats every name of the current folder in batches, never all of them as the arguments of one program: the
         * names of 120,000 files are over the kernel's limit ("Argument list too long") and stat printed nothing. The
         * three patterns cover hidden names but not . and ..; one that matches nothing stays as it is and stat skips it
         * (exit 1, or 123 from xargs), as it does a file deleted meanwhile. Without xargs the shell hands stat 200
         * names at a time. A stat or xargs that can't run fails the listing (exit 4) rather than showing it empty.
         */
        const val LIST = "if command -v xargs >/dev/null; then " +
            "printf '%s\\0' .[!.]* ..?* * | xargs -0 stat -c '$FORMAT %n' -- 2>/dev/null; r=\$?; [ \$r -eq 0 ] || [ \$r -eq 123 ] || exit 4; " +
            "else set --; for f in .[!.]* ..?* *; do set -- \"\$@\" \"\$f\"; [ \$# -lt 200 ] && continue; " +
            "stat -c '$FORMAT %n' -- \"\$@\" 2>/dev/null; [ \$? -le 1 ] || exit 4; set --; done; " +
            "[ \$# -eq 0 ] || { stat -c '$FORMAT %n' -- \"\$@\" 2>/dev/null; [ \$? -le 1 ] || exit 4; }; fi"

        /** dd's block size: reads start at a multiple of it, and the bytes before the offset are dropped. */
        const val BLOCK = 4096

        /** `sh -c` of this exits 0 where the file tools are: a shell, stat and dd (not in distroless images). */
        const val FIND_TOOLS = "command -v stat >/dev/null && command -v dd >/dev/null"

        private fun q(path: String) = SshConfig.shellWord(path)

        /** One `stat -c '%f %s %Y %u %g'` line; a symbolic link has the type 0xA000 in its mode. */
        fun parseStat(line: String): RemoteFiles.Attrs? {
            val f = line.split(' ')
            if (f.size < 5) return null
            return RemoteFiles.Attrs(
                size = f[1].toLongOrNull() ?: return null,
                mode = f[0].toIntOrNull(16) ?: return null,
                mtime = f[2].toLongOrNull() ?: return null,
                uid = f[3].toIntOrNull() ?: 0,
                gid = f[4].toIntOrNull() ?: 0,
            )
        }

        /**
         * `stat -c '%f %s %Y %u %g %n'` lines: the name is the rest of the line, spaces included. A name with a line
         * break in it can't be told apart, so its pieces are dropped.
         */
        fun parseList(out: String): List<RemoteFiles.Entry> = out.lineSequence().mapNotNull { line ->
            val f = line.split(' ', limit = 6)
            if (f.size < 6 || f[5].isEmpty() || f[5] == "." || f[5] == "..") return@mapNotNull null
            parseStat(f.take(5).joinToString(" "))?.let { RemoteFiles.Entry(f[5], it) }
        }.toList()
    }
}
