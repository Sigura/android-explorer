package com.mediaviewer.desktop

import com.mediaviewer.data.docker.ContainerShell
import com.mediaviewer.platform.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

private const val TAG = "ShellSession"

/**
 * One long-lived `sh` in a container ([open]: `docker exec -i <container> sh`, through ssh for an SSH host), so a
 * call costs a round trip instead of a new `docker exec` (spec §5.2 item 9). Each script runs in a subshell with
 * nothing on its input, and a random marker line with its exit code after its output ends it, so the output may be
 * binary. A call that takes longer than [timeoutMs] kills the session; the next call starts a new one. Uploads run as
 * a process of their own ([once]: `docker exec -i <container> sh -c <script>`), the file on its input.
 */
class ShellSession(
    private val open: () -> Process?,
    private val once: (script: String) -> Process?,
    private val timeoutMs: Long = 20_000L,
) : ContainerShell, AutoCloseable {
    private var process: Process? = null
    private val calls = Executors.newSingleThreadExecutor(com.mediaviewer.data.blockingThreads("container-shell"))

    @Synchronized
    override fun run(script: String): ContainerShell.Result {
        val p = process?.takeIf { it.isAlive } ?: start()
        val marker = UUID.randomUUID().toString().replace("-", "")
        val f = calls.submit<ContainerShell.Result> {
            p.outputStream.write("( $script\n) </dev/null; printf '\\n%s %d\\n' $marker \$?\n".toByteArray())
            p.outputStream.flush()
            readUntil(p.inputStream, marker)
        }
        return try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            f.cancel(true)
            kill()
            throw IOException("the container doesn't answer")
        } catch (e: ExecutionException) {
            kill()
            throw e.cause as? IOException ?: IOException("the container's shell failed", e.cause)
        }
    }

    private fun start(): Process {
        kill()
        val p = open() ?: throw IOException("can't start docker")
        drainErrors(p.errorStream)
        process = p
        return p
    }

    private fun kill() {
        process?.destroyForcibly()
        process = null
    }

    override fun upload(script: String, input: File): ContainerShell.Result {
        val p = once(script) ?: throw IOException("can't start docker")
        drainErrors(p.errorStream)
        val out = ByteArrayOutputStream()
        val reader = thread(isDaemon = true, name = "container-upload") {
            try {
                p.inputStream.copyTo(out)
            } catch (e: IOException) {
                // Killed.
            }
        }
        // The call timeout, and a second per MB, as for a copy to a slow drive.
        val limit = timeoutMs + input.length() / 1000
        try {
            try {
                p.outputStream.use { o -> input.inputStream().use { it.copyTo(o) } }
            } catch (e: IOException) {
                // It ended before reading everything; its exit code tells why.
            }
            if (!p.waitFor(limit, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly()
                throw IOException("the container doesn't answer")
            }
        } catch (e: InterruptedException) {
            p.destroyForcibly()
            throw e
        }
        reader.join(1_000)
        return ContainerShell.Result(p.exitValue(), out.toByteArray())
    }

    @Synchronized
    override fun close() {
        kill()
        calls.shutdownNow()
    }

    private fun drainErrors(stream: InputStream) = thread(isDaemon = true, name = "container-shell-errors") {
        try {
            stream.bufferedReader().forEachLine { Log.d(TAG, it) }
        } catch (e: IOException) {
            // Closed.
        }
    }

    companion object {
        /**
         * Reads [input] up to the line `<marker> <exit>` that follows the output; the newline printed before the
         * marker isn't part of the output.
         */
        fun readUntil(input: InputStream, marker: String): ContainerShell.Result {
            val buf = ByteArrayOutputStream()
            val tail = "\n$marker ".toByteArray()
            val chunk = ByteArray(64 * 1024)
            var searchFrom = 0
            while (true) {
                val n = input.read(chunk)
                if (n < 0) throw IOException("the container's shell ended")
                buf.write(chunk, 0, n)
                val bytes = buf.toByteArray()
                val at = indexOf(bytes, tail, searchFrom)
                if (at >= 0) {
                    val end = bytes.indexOfFrom('\n'.code.toByte(), at + tail.size)
                    if (end >= 0) {
                        val exit = String(bytes, at + tail.size, end - at - tail.size).trim().toIntOrNull()
                            ?: throw IOException("the container's shell answered something else")
                        return ContainerShell.Result(exit, bytes.copyOfRange(0, at))
                    }
                } else {
                    searchFrom = maxOf(0, bytes.size - tail.size)
                }
            }
        }

        private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
            outer@ for (i in from..haystack.size - needle.size) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }

        private fun ByteArray.indexOfFrom(b: Byte, from: Int): Int {
            for (i in from until size) if (this[i] == b) return i
            return -1
        }
    }
}

/**
 * [size] [ShellSession]s of one container, each call on one that is free: a listing of a big folder holds one while
 * the stats and reads the [com.mediaviewer.data.sftp.SftpServer] answers meanwhile take the others. A session starts
 * its shell at its first call, and the one used last is taken first, so a container browsed lightly runs one.
 */
class ShellSessions(size: Int, make: () -> ShellSession) : ContainerShell, AutoCloseable {
    private val all = List(size) { make() }
    private val free = LinkedBlockingDeque(all)

    override fun run(script: String): ContainerShell.Result {
        val s = free.takeFirst()
        try {
            return s.run(script)
        } finally {
            free.putFirst(s)
        }
    }

    override fun upload(script: String, input: File): ContainerShell.Result = all.first().upload(script, input)

    override fun close() = all.forEach { it.close() }
}
