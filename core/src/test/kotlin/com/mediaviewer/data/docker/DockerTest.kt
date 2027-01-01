package com.mediaviewer.data.docker

import com.mediaviewer.data.ssh.RemoteHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DockerTest {
    // The shape of `docker ps --format '{{json .}}'` of Docker 24–28 (values made up).
    private val ps = """
        {"Command":"\"docker-entrypoint.s…\"","CreatedAt":"2026-12-30 10:11:12 +0100 CET","ID":"3f2a1b9c8d7e","Image":"postgres:16","Labels":"com.docker.compose.project=shop,com.docker.compose.service=db","LocalVolumes":"1","Mounts":"shop_db","Names":"shop-db-1","Networks":"shop_default","Ports":"5432/tcp","RunningFor":"2 days ago","Size":"0B","State":"running","Status":"Up 2 days"}
        {"Command":"\"/docker-entrypoint.…\"","CreatedAt":"2026-12-31 09:00:00 +0100 CET","ID":"a1b2c3d4e5f6","Image":"nginx:alpine","Labels":"","LocalVolumes":"0","Mounts":"","Names":"Web,shop-db-1/web","Networks":"bridge","Ports":"0.0.0.0:8080-\u003e80/tcp","RunningFor":"26 hours ago","Size":"0B","State":"running","Status":"Up 26 hours"}

    """.trimIndent()

    @Test
    fun psLinesBecomeContainersSortedByName() {
        val cs = DockerParse.ps(ps)
        assertEquals(listOf("shop-db-1", "Web"), cs.map { it.name })
        assertEquals(DockerContainer("3f2a1b9c8d7e", "shop-db-1", "postgres:16"), cs[0])
        // Linked containers list more names; the first is the container's own.
        assertEquals("nginx:alpine", cs[1].image)
    }

    @Test
    fun psSkipsLinesThatArentContainers() {
        assertEquals(emptyList<DockerContainer>(), DockerParse.ps(""))
        assertEquals(emptyList<DockerContainer>(), DockerParse.ps("WARNING: something\n{\"Names\":\"x\"}\n{broken"))
        assertEquals("abcdef123456", DockerParse.ps("""{"ID":"abcdef1234567890","Names":"","Image":"x"}""").single().name)
    }

    @Test
    fun flatJson() {
        assertEquals(mapOf("a" to "x\"y\\z\n", "b" to "12", "c" to "true"), FlatJson.parse("""{"a":"x\"y\\z\n","b":12,"c":true,"d":null}"""))
        assertEquals(mapOf("a" to "→", "c" to "1"), FlatJson.parse("""{ "a" : "\u2192", "b": {"x": [1, "}"]}, "c": 1 }"""))
        assertEquals(emptyMap<String, String>(), FlatJson.parse("{}"))
        assertNull(FlatJson.parse("""{"a":"x"} trailing"""))
        assertNull(FlatJson.parse("""{"a":}"""))
        assertNull(FlatJson.parse("""{"a":"open"""))
        assertNull(FlatJson.parse("not json"))
    }

    @Test
    fun onlyEventsThatChangeWhatRunsCount() {
        for (a in listOf("start", "die", "stop", "kill", "destroy", "rename", "pause", "unpause", "restart", "oom")) assertTrue(a, DockerParse.changesRunning(a))
        // Every docker exec (a folder listing, later) makes these; health checks run an exec too.
        for (a in listOf("exec_create: sh -c ls -la /", "exec_start: sh -c ls -la /", "exec_die", "health_status: healthy", "create", "attach", "resize", "top", "")) {
            assertFalse(a, DockerParse.changesRunning(a))
        }
    }

    @Test
    fun failuresOnThisComputer() {
        assertNull(DockerReasons.of(0, "", remote = false))
        // Docker 28 without a daemon (checked): its words for a missing socket.
        assertEquals(
            DockerState.DAEMON_DOWN,
            DockerReasons.of(1, "failed to connect to the docker API at unix:///var/run/docker.sock; check if the path is correct and if the daemon is running: dial unix /var/run/docker.sock: connect: no such file or directory", false),
        )
        assertEquals(DockerState.DAEMON_DOWN, DockerReasons.of(1, "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?", false))
        assertEquals(
            DockerState.NO_PERMISSION,
            DockerReasons.of(1, "permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: Get \"http://%2Fvar%2Frun%2Fdocker.sock/v1.24/version\": dial unix /var/run/docker.sock: connect: permission denied", false),
        )
        assertEquals(DockerState.NO_PERMISSION, DockerReasons.of(1, "permission denied while trying to connect to the docker API at unix:///var/run/docker.sock", false))
        assertEquals(DockerState.DAEMON_DOWN, DockerReasons.of(null, "", false))
        assertEquals(DockerState.FAILED, DockerReasons.of(1, "Error response from daemon: something else", false))
    }

    @Test
    fun failuresOnAnSshHost() {
        assertEquals(DockerState.NEEDS_PASSWORD, DockerReasons.of(255, "me@nas: Permission denied (publickey,password).\r\n", true))
        assertEquals(DockerState.HOST_KEY, DockerReasons.of(255, "Host key verification failed.\r\n", true))
        assertEquals(DockerState.UNREACHABLE, DockerReasons.of(255, "ssh: connect to host 192.168.1.10 port 22: Connection timed out\r\n", true))
        assertEquals(DockerState.UNREACHABLE, DockerReasons.of(255, "ssh: Could not resolve hostname nas: Name or service not known\r\n", true))
        assertEquals(DockerState.UNREACHABLE, DockerReasons.of(null, "", true))
        // The remote shell: bash, then dash.
        assertEquals(DockerState.NOT_INSTALLED, DockerReasons.of(127, "bash: line 1: docker: command not found\n", true))
        assertEquals(DockerState.NOT_INSTALLED, DockerReasons.of(127, "sh: 1: docker: not found\n", true))
        assertEquals(DockerState.NO_PERMISSION, DockerReasons.of(1, "permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: ...", true))
        assertEquals(DockerState.DAEMON_DOWN, DockerReasons.of(1, "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?", true))
    }

    @Test
    fun remoteCommandIsQuotedForTheRemoteShell() {
        val cmd = DockerCommands.remote("nas", "/run/user/1000/media-viewer/ssh", DockerCommands.PS)
        assertEquals("docker ps --format '{{json .}}'", cmd.last())
        assertEquals("nas", cmd[cmd.size - 2])
        assertEquals("--", cmd[cmd.size - 3])
        assertTrue("BatchMode=yes" in cmd)
        assertTrue("ControlMaster=auto" in cmd)
        assertTrue("ControlPath=/run/user/1000/media-viewer/ssh/cm-%C" in cmd)
        assertTrue(cmd.any { it.startsWith("ConnectTimeout=") })
        assertTrue(cmd.any { it.startsWith("ControlPersist=") })
        assertEquals(listOf("docker", "events", "--filter", "type=container", "--format", "{{.Action}}"), DockerCommands.local(DockerCommands.EVENTS))
    }

    @Test
    fun shownHostsHaveRunningContainersInConfigOrder() {
        val c = listOf(DockerContainer("1", "a", "i", "/usr/lib/openssh/sftp-server"))
        val hosts = listOf(
            DockerHost("b", DockerState.RUNNING, c),
            DockerHost("a", DockerState.RUNNING, c),
            DockerHost(null, DockerState.RUNNING, c),
            DockerHost("empty", DockerState.NO_CONTAINERS),
            DockerHost("down", DockerState.DAEMON_DOWN),
            DockerHost("gone", DockerState.RUNNING, c),
        )
        assertEquals(listOf(null, "a", "b", "gone"), DockerRules.shown(hosts, listOf("a", "empty", "b", "down")).map { it.alias })
        assertEquals(emptyList<DockerHost>(), DockerRules.shown(listOf(DockerHost(null, DockerState.NO_CONTAINERS)), emptyList()))
    }

    @Test
    fun onlyContainersWithAnSftpServerAreShown() {
        val open = DockerContainer("1", "dev", "debian", "/usr/lib/openssh/sftp-server")
        val closed = DockerContainer("2", "web", "nginx", null)
        val shown = DockerRules.shown(listOf(DockerHost(null, DockerState.RUNNING, listOf(open, closed)), DockerHost("nas", DockerState.RUNNING, listOf(closed))), listOf("nas"))
        assertEquals(listOf(DockerHost(null, DockerState.RUNNING, listOf(open))), shown)
    }

    @Test
    fun mountNames() {
        assertEquals("docker+web", DockerMounts.name(null, "web"))
        assertEquals("docker+web+nas", DockerMounts.name("nas", "web"))
        assertEquals(DockerMounts.Target(null, "web"), DockerMounts.parse("docker+web"))
        assertEquals(DockerMounts.Target("my+host", "web_1.x"), DockerMounts.parse("docker+web_1.x+my+host"))
        assertNull(DockerMounts.parse("nas"))
        assertNull(DockerMounts.parse("docker+"))
        assertEquals("nas · web", DockerMounts.label("docker+web+nas"))
        assertEquals("web", DockerMounts.label("docker+web"))
        assertEquals("nas", DockerMounts.label("nas"))
    }

    @Test
    fun sftpServerLookup() {
        assertEquals("/usr/lib/ssh/sftp-server", DockerMounts.sftpServer(0, "/usr/lib/ssh/sftp-server\n"))
        assertNull(DockerMounts.sftpServer(1, ""))
        // No shell: docker's own message, exit 126 or 127.
        assertNull(DockerMounts.sftpServer(127, "OCI runtime exec failed: exec: \"sh\": executable file not found in \$PATH"))
        assertNull(DockerMounts.sftpServer(0, "something else\n"))
        assertTrue(DockerMounts.FIND_SFTP.startsWith("for p in /usr/lib/openssh/sftp-server "))
        assertTrue("[ -x \"\$p\" ]" in DockerMounts.FIND_SFTP)
    }

    @Test
    fun transportScriptIgnoresWhatSshfsPasses() {
        val cmd = DockerCommands.remote("nas", "/run/user/1000/media-viewer/ssh", listOf("exec", "-i", "web", "/usr/lib/openssh/sftp-server"))
        val script = DockerMounts.transport(cmd)
        assertTrue(script.startsWith("#!/bin/sh\nexec ssh -o BatchMode=yes "))
        assertTrue(script.endsWith(" -- nas 'docker exec -i web /usr/lib/openssh/sftp-server'\n"))
        assertEquals("#!/bin/sh\nexec docker exec -i web /usr/lib/openssh/sftp-server\n", DockerMounts.transport(DockerCommands.local(listOf("exec", "-i", "web", "/usr/lib/openssh/sftp-server"))))
    }

    @Test
    fun onlyRememberedReachableHostsAreCheckedInTheBackground() {
        fun h(alias: String, reachable: Boolean?, proxied: Boolean = false) = RemoteHost(alias, alias, mounted = false, responding = true, proxied = proxied, reachable = reachable)
        val hosts = listOf(h("nas", true), h("pi", false), h("vps", null), h("inside", null, proxied = true), h("new", true))
        assertEquals(listOf("nas"), DockerRules.toCheck(setOf("nas", "pi", "vps", "inside"), hosts))
    }

    @Test
    fun statesSayWhetherTheDaemonAnswered() {
        assertTrue(DockerState.RUNNING.daemonAnswers)
        assertTrue(DockerState.NO_CONTAINERS.daemonAnswers)
        assertFalse(DockerState.NO_PERMISSION.daemonAnswers)
    }
}
