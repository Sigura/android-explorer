package com.mediaviewer.desktop

import com.mediaviewer.data.docker.ContainerFiles
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerRules
import com.mediaviewer.data.docker.DockerState
import com.mediaviewer.data.ssh.SshConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class DockerHostsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val web = """{"ID":"a1b2c3d4e5f6","Image":"nginx:alpine","Names":"web","State":"running"}"""
    private val db = """{"ID":"3f2a1b9c8d7e","Image":"postgres:16","Names":"db","State":"running"}"""

    /** docker and ssh as answers, by host: "" for this computer, else the alias ssh was called with. */
    private inner class FakeRunner(val installed: Set<String> = setOf("docker", "ssh")) : DockerRunner {
        val calls: MutableList<List<String>> = Collections.synchronizedList(ArrayList())
        val answers = ConcurrentHashMap<String, MutableMap<String, SshRunner.Result>>()
        val watches = ConcurrentHashMap<String, Watch>()

        inner class Watch(val onLine: (String) -> Unit, val onEnd: () -> Unit) : AutoCloseable {
            @Volatile var closed = false
            override fun close() {
                closed = true
            }
        }

        fun host(cmd: List<String>) = if (cmd[0] == "ssh") cmd[cmd.size - 2] else ""
        /** `version`, `ps`, `events`, `exec:<container>`, or `context:current` / `context:<name>`; `--context <name>` left out. */
        fun verb(cmd: List<String>): String {
            val words = (if (cmd[0] == "ssh") cmd.last().split(' ') else cmd).let { if (it[1] == "--context") it.take(1) + it.drop(3) else it }
            return when (words[1]) {
                "exec" -> "exec:" + words[2]
                "context" -> "context:" + (if (words[3] == "--format") "current" else words[3])
                else -> words[1]
            }
        }

        fun answer(host: String, verb: String, r: SshRunner.Result) {
            answers.getOrPut(host) { ConcurrentHashMap() }[verb] = r
        }

        fun running(host: String, vararg containers: String) {
            answer(host, "version", SshRunner.Result(0, "28.1.1\n", ""))
            answer(host, "ps", SshRunner.Result(0, containers.joinToString("\n", postfix = "\n"), ""))
        }

        override fun run(cmd: List<String>, timeoutMs: Long): SshRunner.Result? {
            calls.add(cmd)
            return answers[host(cmd)]?.get(verb(cmd))
        }

        override fun has(program: String) = program in installed

        override fun watch(cmd: List<String>, onLine: (String) -> Unit, onEnd: () -> Unit): AutoCloseable =
            Watch(onLine, onEnd).also { watches[host(cmd)] = it; calls.add(cmd) }
    }

    private fun hosts(runner: FakeRunner) =
        DockerHosts(runner, tmp.root, DockerHosts.Timeouts(settle = 50, restart = 10))

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    @Test
    fun thisComputerWithContainers() {
        val r = FakeRunner().apply { running("", web, db) }
        val h = hosts(r).check(null)
        assertEquals(DockerState.RUNNING, h.state)
        assertEquals(listOf("db", "web"), h.containers.map { it.name })
        // Neither context answered (a docker without contexts): plain docker, after asking the current one, then default.
        assertEquals(listOf("docker", "context", "inspect", "--format", "{{.Name}} {{.Endpoints.docker.Host}}"), r.calls[0])
        assertEquals("context:default", r.verb(r.calls[1]))
        assertEquals(listOf("docker", "version", "--format", "{{.Server.Version}}"), r.calls[2])
        assertEquals(listOf("docker", "ps", "--format", "{{json .}}"), r.calls[3])
    }

    @Test
    fun aContextOnAnotherHostIsNotThisComputer() {
        // `docker context use anton`: this computer's containers come from the default context's socket.
        val r = FakeRunner().apply {
            answer("", "context:current", SshRunner.Result(0, "anton ssh://me@anton\n", ""))
            answer("", "context:default", SshRunner.Result(0, "default unix:///var/run/docker.sock\n", ""))
            running("", web)
        }
        val h = hosts(r).check(null)
        assertEquals(DockerState.RUNNING, h.state)
        assertEquals(listOf("docker", "--context", "default", "ps", "--format", "{{json .}}"), r.calls.single { r.verb(it) == "ps" })
        // Every call to this computer's daemon, the containers' file tools check too, goes to the default context.
        val calls = r.calls.filter { !r.verb(it).startsWith("context:") }
        assertTrue(calls.any { r.verb(it) == "exec:a1b2c3d4e5f6" })
        assertTrue(calls.all { it.take(3) == listOf("docker", "--context", "default") })

        // The current context is here (rootless, Docker Desktop): it is used as it is.
        val here = FakeRunner().apply {
            answer("", "context:current", SshRunner.Result(0, "rootless unix:///run/user/1000/docker.sock\n", ""))
            running("", web)
        }
        hosts(here).check(null)
        assertEquals(listOf("docker", "--context", "rootless", "ps", "--format", "{{json .}}"), here.calls.single { here.verb(it) == "ps" })
        assertTrue(here.calls.none { here.verb(it) == "context:default" })

        // Every context leads away (DOCKER_HOST=ssh://anton): no host of this computer's, and nothing else asked.
        val away = FakeRunner().apply {
            answer("", "context:current", SshRunner.Result(0, "default ssh://me@anton\n", ""))
            answer("", "context:default", SshRunner.Result(0, "default ssh://me@anton\n", ""))
            running("", web)
        }
        val d = hosts(away)
        assertEquals(DockerState.NOT_LOCAL, d.check(null).state)
        assertTrue(away.calls.none { away.verb(it) == "version" })
        assertEquals(emptyList<DockerHost>(), DockerRules.shown(d.hosts.value, emptyList()))
        // A remembered folder of this computer's container doesn't open anton's container of the same name.
        try {
            runBlocking { d.mount(null, "web") }
            fail("mounted through another host's daemon")
        } catch (e: IOException) {
            assertEquals(DockerState.NOT_LOCAL.text, e.message)
        }
        assertTrue(away.calls.none { it[0] == "docker" && !away.verb(it).startsWith("context:") })
    }

    @Test
    fun reasons() {
        val r = FakeRunner().apply {
            answer("", "version", SshRunner.Result(1, "", "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?\n"))
            answer("nas", "version", SshRunner.Result(255, "", "me@nas: Permission denied (publickey,password).\n"))
            running("pi")
        }
        val d = hosts(r)
        assertEquals(DockerState.DAEMON_DOWN, d.check(null).state)
        assertEquals(DockerState.NEEDS_PASSWORD, d.check("nas").state)
        assertEquals(DockerState.NO_CONTAINERS, d.check("pi").state)
        // Not ps after a failed version.
        assertTrue(r.calls.none { r.host(it) == "nas" && r.verb(it) == "ps" })
        assertEquals(listOf(null, "nas", "pi"), d.hosts.value.map { it.alias })
        assertEquals(DockerState.NOT_INSTALLED, hosts(FakeRunner(installed = setOf("ssh"))).check(null).state)
        // A call that timed out.
        assertEquals(DockerState.UNREACHABLE, hosts(FakeRunner()).check("gone").state)
    }

    @Test
    fun sshCallsNeverPromptAndShareOneConnection() {
        val r = FakeRunner().apply { running("nas", web) }
        hosts(r).check("nas")
        val cmd = r.calls[0]
        assertEquals("ssh", cmd[0])
        assertTrue("BatchMode=yes" in cmd)
        assertTrue("ControlPath=${tmp.root.path}/cm-%C" in cmd)
        assertEquals("docker version --format '{{.Server.Version}}'", cmd.last())
    }

    @Test
    fun eventsListTheContainersAgainWhileWatched() {
        val r = FakeRunner().apply { running("", web) }
        val d = hosts(r)
        d.check(null)
        assertTrue(r.watches.isEmpty())
        val watch = d.watch()
        val stream = r.watches.getValue("")
        assertEquals(listOf("docker", "events", "--filter", "type=container", "--format", "{{.Action}}"), r.calls.last())

        // A listing's exec makes events too; they don't count.
        val before = r.calls.size
        stream.onLine("exec_start: sh -c ls")
        Thread.sleep(100)
        assertEquals(before, r.calls.size)

        r.running("", web, db)
        stream.onLine("start")
        stream.onLine("start")
        waitFor("the new container") { d.hosts.value.single().containers.size == 2 }
        // The burst is listed once.
        assertEquals(1, r.calls.drop(before).count { r.verb(it) == "ps" })

        watch.close()
        assertTrue(stream.closed)
    }

    @Test
    fun aStreamThatEndsChecksItsHostAgain() {
        val r = FakeRunner().apply { running("nas", web) }
        val d = hosts(r)
        d.check("nas")
        d.watch()
        val first = r.watches.getValue("nas")
        r.answer("nas", "version", SshRunner.Result(255, "", "ssh: connect to host nas port 22: Connection refused\n"))
        first.onEnd()
        waitFor("the check") { d.hosts.value.single().state == DockerState.UNREACHABLE }
        // It doesn't answer, so no new stream.
        assertTrue(r.watches.getValue("nas") === first)

        r.running("nas", web)
        d.check("nas")
        assertTrue(r.watches.getValue("nas") !== first)
    }

    /** sshfs (passive) and fusermount3 for the container mounts: they change [mounts]. */
    private class FakeSsh : SshRunner {
        val calls: MutableList<List<String>> = Collections.synchronizedList(ArrayList())
        val mounts: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        private val served = ConcurrentHashMap<String, FakeSshfs>()

        override fun run(cmd: List<String>, timeoutMs: Long, env: Map<String, String>, input: String?): SshRunner.Result? {
            calls.add(cmd)
            if (cmd[0] != "fusermount3") return null
            mounts.remove(cmd.last())
            served.remove(cmd.last())?.destroy()
            return SshRunner.Result(0, "", "")
        }

        override fun has(program: String) = true

        override fun watch(cmd: List<String>, onLine: (String) -> Unit): AutoCloseable = AutoCloseable {}

        override fun start(cmd: List<String>): Process {
            calls.add(cmd)
            mounts.add(cmd[2])
            return FakeSshfs { mounts.remove(cmd[2]) }.also { served[cmd[2]] = it }
        }
    }

    @Test
    fun containersWithFileToolsAreMountedAndUnmountedWhenTheyStop() = runBlocking {
        val r = FakeRunner().apply {
            running("nas", web, db)
            answer("nas", "exec:a1b2c3d4e5f6", SshRunner.Result(0, "", ""))
            // Distroless: no sh to run.
            answer("nas", "exec:3f2a1b9c8d7e", SshRunner.Result(126, "", "OCI runtime exec failed: exec failed: unable to start container process: exec: \"sh\": executable file not found in \$PATH"))
        }
        val fs = FakeSsh()
        val ssh = SshHosts(fs, File(tmp.root, "ssh"), File(tmp.root, "config"), mountTable = { fs.mounts.joinToString("\n") { "x: $it fuse.sshfs rw 0 0" } })
        val d = DockerHosts(r, File(tmp.root, "ssh"), DockerHosts.Timeouts(settle = 50, restart = 10), mounts = ssh, uploads = File(tmp.root, "uploads"))

        val h = d.check("nas")
        assertTrue(h.containers.single { it.name == "web" }.browsable)
        assertFalse(h.containers.single { it.name == "db" }.browsable)
        assertEquals(listOf("web"), DockerRules.shown(d.hosts.value, listOf("nas")).single().containers.map { it.name })
        assertEquals("docker exec a1b2c3d4e5f6 sh -c " + SshConfig.shellWord(ContainerFiles.FIND_TOOLS), r.calls.first { r.verb(it) == "exec:a1b2c3d4e5f6" }.last())

        val dir = d.mount("nas", "web")
        assertEquals(File(tmp.root, "ssh/docker+web+nas").path, dir)
        assertEquals("docker+web+nas:/", fs.calls.single { it[0] == "sshfs" }[1])

        try {
            d.mount("nas", "db")
            fail("db has no file tools")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("no file tools"))
        }

        // Looked for once per container.
        d.check("nas")
        assertEquals(1, r.calls.count { r.verb(it) == "exec:3f2a1b9c8d7e" })

        // web stops: its folder is unmounted.
        r.running("nas", db)
        d.check("nas")
        waitFor("the unmount") { fs.mounts.isEmpty() }
    }

    @Test
    fun onlyHostsWhoseDaemonAnsweredAreWatched() {
        val r = FakeRunner().apply {
            running("")
            answer("nas", "version", SshRunner.Result(127, "", "bash: line 1: docker: command not found\n"))
        }
        val d = hosts(r)
        d.watch()
        d.check(null)
        d.check("nas")
        assertEquals(setOf(""), r.watches.keys)
    }
}
