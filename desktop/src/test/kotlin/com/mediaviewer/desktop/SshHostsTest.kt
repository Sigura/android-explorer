package com.mediaviewer.desktop

import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.ssh.HostKeyDeclined
import com.mediaviewer.data.ssh.HostKeyQuestion
import com.mediaviewer.data.ssh.RemoteHost
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SshHostsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** ssh, sshfs, ssh-keygen, ssh-keyscan and fusermount3 as answers; sshfs and fusermount3 change [mounts]. */
    private inner class FakeRunner(val installed: Set<String> = setOf("ssh", "sshfs")) : SshRunner {
        val calls: MutableList<List<String>> = Collections.synchronizedList(ArrayList())
        val envs: MutableList<Map<String, String>> = Collections.synchronizedList(ArrayList())
        val mounts: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        /** Known hosts files by path: a fingerprint per name; one after `CA ` is a certificate authority's line. */
        val knownFiles = mutableMapOf<String, MutableMap<String, String>>()
        val known: MutableMap<String, String> get() = knownFiles.getOrPut(userKnownHosts) { mutableMapOf() }
        /** Where ssh writes a key it accepts: the first UserKnownHostsFile; null for /dev/null. */
        var acceptInto: String? = userKnownHosts
        var scanned = "nas ssh-ed25519 AAAA\n"
        var scanFingerprints = "3072 SHA256:rsa nas (RSA)\n256 SHA256:ed nas (ED25519)\n"
        var sshfsExit = 0
        var resolved = mapOf(
            "nas" to "hostname 192.168.1.10\nuser me\nport 22\n",
            "inside" to "hostname 10.0.0.5\nport 22\nproxyjump bastion\n",
        )

        override fun run(cmd: List<String>, timeoutMs: Long, env: Map<String, String>, input: String?): SshRunner.Result? {
            calls.add(cmd)
            envs.add(env)
            fun ok(out: String = "") = SshRunner.Result(0, out, "")
            return when (cmd[0]) {
                "ssh" -> resolved[cmd[2]]?.let { ok(it) } ?: SshRunner.Result(255, "", "no such host")
                "ssh-keygen" -> if ("-F" in cmd) {
                    // As OpenSSH 9.6 prints it: `# Host <name> found: line 1 CA` above a certificate authority's line.
                    val name = cmd[cmd.indexOf("-F") + 1]
                    val fp = knownFiles[cmd[cmd.indexOf("-f") + 1]]?.get(name) ?: return SshRunner.Result(1, "", "")
                    val ca = fp.startsWith("CA ")
                    val line = if ("-l" in cmd) "$name ED25519 ${fp.removePrefix("CA ")}" else (if (ca) "@cert-authority " else "") + "$name ssh-ed25519 AAAA"
                    ok("# Host $name found: line 1 ${if (ca) "CA" else ""}\n$line\n")
                } else {
                    ok(scanFingerprints)
                }
                "ssh-keyscan" -> ok(scanned)
                "sshfs" -> {
                    if (sshfsExit == 0) {
                        mounts.add(cmd[2])
                        // ssh adds the accepted key to its UserKnownHostsFile.
                        if ("StrictHostKeyChecking=accept-new" in cmd[4]) acceptInto?.let { knownFiles.getOrPut(it) { mutableMapOf() }["192.168.1.10"] = "SHA256:ed" }
                        ok()
                    } else {
                        SshRunner.Result(sshfsExit, "", "read: Connection reset by peer\n")
                    }
                }
                "fusermount3" -> {
                    mounts.remove(cmd.last())
                    served.remove(cmd.last())?.destroy()
                    ok()
                }
                else -> null
            }
        }

        override fun has(program: String) = program in installed

        /** `sshfs -f -o passive`, running until unmounted, by mount folder. */
        val served = java.util.concurrent.ConcurrentHashMap<String, FakeSshfs>()

        override fun start(cmd: List<String>): Process? {
            calls.add(cmd)
            if (cmd[0] != "sshfs") return null
            mounts.add(cmd[2])
            return FakeSshfs { mounts.remove(cmd[2]) }.also { served[cmd[2]] = it }
        }

        /** The `ip monitor` handler, to send it a network change. */
        var network: ((String) -> Unit)? = null

        override fun watch(cmd: List<String>, onLine: (String) -> Unit): AutoCloseable {
            calls.add(cmd)
            network = onLine
            return AutoCloseable { network = null }
        }
    }

    private val userKnownHosts = com.mediaviewer.data.ssh.SshHost.USER_KNOWN_HOSTS[0]

    private val root get() = File(tmp.root, "run/ssh")
    private var now = 0L

    /** Host names the fake network answers; each connect is logged. */
    private val up = Collections.synchronizedSet(HashSet<String>())
    private val connects: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** How long an open folder's poll listing takes, in ms; each listing is logged. */
    @Volatile private var listingMs = 0L
    private val listings: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun hosts(runner: FakeRunner, config: String = "Host nas inside\nHost *\n"): SshHosts {
        val file = File(tmp.root, "config").apply { writeText(config) }
        return SshHosts(
            runner, root, file,
            mountTable = { runner.mounts.joinToString("\n") { "x: $it fuse.sshfs rw 0 0" } },
            timeouts = SshHosts.Timeouts(probe = 300, tick = 60_000, poll = 60_000, idle = 10 * 60_000L, settle = 20),
            clock = { now },
            env = { if (it == "SSH_ASKPASS") "/usr/bin/ksshaskpass" else null },
            connect = { host, port, _ -> connects.add("$host:$port"); host in up },
            listFolder = { dir -> listings.add(dir.path); Thread.sleep(listingMs); dir.listFiles() },
        )
    }

    private val never: suspend (HostKeyQuestion) -> Boolean = { fail("asked about a known host"); false }

    @Test
    fun containerMountsWithPassiveSshfs() = runBlocking {
        val r = FakeRunner()
        val h = hosts(r)
        val served = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val dir = h.mountServed("docker+web+nas", serve = { input, _ -> served.countDown(); input.read() }, onEnd = { ended.countDown() })
        assertEquals(File(root, "docker+web+nas").path, dir)
        val sshfs = r.calls.single { it[0] == "sshfs" }
        // The container's /, spoken to over sshfs's own pipes; files show as the user's.
        assertEquals(listOf("sshfs", "docker+web+nas:/", dir, "-f", "-o"), sshfs.take(5))
        val options = sshfs[5].split(',')
        assertTrue("passive" in options)
        // An absolute link in the container points inside the mount, not at this computer's files.
        assertTrue("transform_symlinks" in options)
        assertTrue(options.any { it.startsWith("uid=") } && options.any { it.startsWith("gid=") })
        assertTrue(served.await(5, TimeUnit.SECONDS))
        assertEquals("docker+web+nas", h.hostOf("$dir/etc"))
        assertEquals(listOf("nas · web"), h.volumes().map { it.label })
        assertEquals(setOf("docker+web+nas"), h.connected.value)
        assertTrue(h.hosts.value.none { it.alias.startsWith("docker+") })
        // The unmount ends sshfs, and with it the server.
        h.unmount("docker+web+nas")
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        assertFalse(h.isMounted("docker+web+nas"))
        assertEquals(emptySet<String>(), h.connected.value)
    }

    @Test
    fun notAvailableWithoutSshfs() {
        val h = hosts(FakeRunner(installed = setOf("ssh")))
        assertFalse(h.available)
        h.reload()
        assertEquals(emptyList<RemoteHost>(), h.hosts.value)
    }

    @Test
    fun hostsFromTheConfigResolvedBySshG() {
        val h = hosts(FakeRunner())
        h.reload()
        assertEquals(
            listOf(RemoteHost("nas", "me@192.168.1.10", mounted = false, responding = true), RemoteHost("inside", "10.0.0.5", mounted = false, responding = true)),
            h.hosts.value,
        )
    }

    @Test
    fun knownHostMountsWithAskpass() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        h.reload()
        val dir = h.mount("nas", never)
        assertEquals(File(root, "nas").path, dir)
        assertTrue(File(dir).isDirectory)
        val sshfs = r.calls.single { it[0] == "sshfs" }
        // The host's `/` (owner, 2027-01-02); with no home folder to be found there, it opens at the top.
        assertEquals(listOf("sshfs", "nas:/", dir, "-o"), sshfs.take(4))
        for (o in listOf("reconnect", "ServerAliveInterval=15", "ServerAliveCountMax=3", "StrictHostKeyChecking=yes")) assertTrue(o, o in sshfs[4].split(','))
        assertEquals("/usr/bin/ksshaskpass", r.envs[r.calls.indexOf(sshfs)]["SSH_ASKPASS"])
        assertTrue(r.calls.none { it[0] == "ssh-keyscan" })
        assertTrue(h.isMounted("nas"))
        assertEquals("nas", h.hostOf("$dir/photos"))
        assertEquals(listOf(dir), h.volumes().map { it.path })
        assertTrue(h.hosts.value.first { it.alias == "nas" }.mounted)
        // Mounted already: no second sshfs.
        h.mount("nas", never)
        assertEquals(1, r.calls.count { it[0] == "sshfs" })
    }

    @Test
    fun aHostOpensAtTheHomeFolderItsPasswdNames() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        h.reload()
        File(root, "nas/etc").mkdirs()
        File(root, "nas/etc/passwd").writeText("root:x:0:0:root:/root:/bin/bash\nme:x:1000:1000:Me:/srv/me:/bin/bash\n")
        assertEquals(File(root, "nas").path + "/srv/me", h.mount("nas", never))
        assertEquals("/srv/me", h.homeOf("nas"))
    }

    @Test
    fun unknownHostKeyIsAskedOnceWithTheEd25519Fingerprint() = runBlocking {
        val r = FakeRunner()
        val h = hosts(r)
        h.reload()
        var asked: HostKeyQuestion? = null
        h.mount("nas") { q -> asked = q; true }
        assertEquals(HostKeyQuestion("nas", "me@192.168.1.10", "ED25519", "SHA256:ed"), asked)
        assertTrue(r.calls.single { it[0] == "sshfs" }[4].contains("StrictHostKeyChecking=accept-new"))
        h.unmount("nas")
        // Known now: not asked again.
        h.mount("nas", never)
        assertTrue(h.isMounted("nas"))
    }

    /** `ssh -G nas` with these extra lines, as OpenSSH 9.6 prints them. */
    private fun FakeRunner.nasWith(lines: String) {
        resolved = resolved + ("nas" to resolved.getValue("nas") + lines)
    }

    private fun sshfsOptions(r: FakeRunner) = r.calls.single { it[0] == "sshfs" }[4].split(',')

    @Test
    fun hostSignedByACertificateAuthorityMountsWithoutAsking() = runBlocking {
        val r = FakeRunner().apply { knownFiles["/etc/ssh/ssh_known_hosts"] = mutableMapOf("192.168.1.10" to "CA SHA256:ca") }
        val h = hosts(r)
        h.reload()
        h.mount("nas", never)
        assertTrue(h.isMounted("nas"))
        assertTrue("StrictHostKeyChecking=yes" in sshfsOptions(r))
        assertTrue(r.calls.none { it[0] == "ssh-keyscan" })
        // The authority's key is no host's own: no colour from it.
        assertEquals(emptyList<Any>(), h.hostKeys("nas"))
    }

    @Test
    fun hostInTheGlobalFileOrAnotherUserFileIsKnown() = runBlocking {
        val r = FakeRunner().apply {
            nasWith("userknownhostsfile /home/me/.ssh/vms\nglobalknownhostsfile /etc/ssh/ssh_known_hosts\n")
            knownFiles["/etc/ssh/ssh_known_hosts"] = mutableMapOf("192.168.1.10" to "SHA256:ed")
        }
        val h = hosts(r)
        h.reload()
        h.mount("nas", never)
        assertTrue(h.isMounted("nas"))
        assertTrue("StrictHostKeyChecking=yes" in sshfsOptions(r))
        assertEquals(listOf(com.mediaviewer.data.ssh.SshMounts.Key("ED25519", "SHA256:ed")), h.hostKeys("nas"))
        // Only the files ssh -G names are read.
        assertEquals(setOf("/home/me/.ssh/vms", "/etc/ssh/ssh_known_hosts"), r.calls.filter { it[0] == "ssh-keygen" && "-F" in it }.map { it.last() }.toSet())
    }

    @Test
    fun checkingTurnedOffInTheConfigIsLeftToSsh() = runBlocking {
        val r = FakeRunner().apply {
            nasWith("stricthostkeychecking false\nuserknownhostsfile /dev/null\n")
            acceptInto = null
        }
        val h = hosts(r)
        h.reload()
        h.mount("nas", never)
        assertTrue(h.isMounted("nas"))
        assertTrue(sshfsOptions(r).none { it.startsWith("StrictHostKeyChecking") })
        assertTrue(r.calls.none { it[0] == "ssh-keyscan" })
        assertEquals(emptyList<Any>(), h.hostKeys("nas"))
    }

    @Test
    fun aKeyAcceptedIntoDevNullStaysGreyAndIsNoError() = runBlocking {
        val r = FakeRunner().apply {
            nasWith("userknownhostsfile /dev/null\n")
            acceptInto = null
        }
        val h = hosts(r)
        h.reload()
        var asked = false
        h.mount("nas") { asked = true; true }
        assertTrue(asked)
        assertTrue(h.isMounted("nas"))
        assertEquals(emptyList<Any>(), h.hostKeys("nas"))
    }

    @Test
    fun plainUnknownHostWithItsFilesListedIsStillAsked() = runBlocking {
        val r = FakeRunner().apply {
            nasWith("userknownhostsfile /home/me/.ssh/vms\nglobalknownhostsfile /etc/ssh/ssh_known_hosts\n")
            acceptInto = "/home/me/.ssh/vms"
        }
        val h = hosts(r)
        h.reload()
        var asked: HostKeyQuestion? = null
        h.mount("nas") { q -> asked = q; true }
        assertEquals("SHA256:ed", asked?.fingerprint)
        assertTrue("StrictHostKeyChecking=accept-new" in sshfsOptions(r))
        // ssh wrote the key into its own file, where the check after the mount finds it.
        assertTrue(h.isMounted("nas"))
        h.unmount("nas")
        h.mount("nas", never)
    }

    @Test
    fun declinedHostKeyDoesNotConnect() = runBlocking {
        val r = FakeRunner()
        val h = hosts(r)
        try {
            h.mount("nas") { false }
            fail("mounted")
        } catch (e: HostKeyDeclined) {
            // Expected.
        }
        assertTrue(r.calls.none { it[0] == "sshfs" })
    }

    @Test
    fun keyChangedBetweenScanAndMountIsRefused() = runBlocking {
        val r = FakeRunner().apply { scanFingerprints = "256 SHA256:other nas (ED25519)\n" }
        val h = hosts(r)
        try {
            h.mount("nas") { true }
            fail("mounted")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!, e.message!!.contains("host key changed"))
        }
        assertFalse(h.isMounted("nas"))
    }

    @Test
    fun proxiedUnknownHostLetsSshAskThroughAskpass() = runBlocking {
        val r = FakeRunner()
        val h = hosts(r)
        h.mount("inside", never)
        assertTrue(r.calls.none { it[0] == "ssh-keyscan" })
        assertTrue(r.calls.single { it[0] == "sshfs" }[4].contains("StrictHostKeyChecking=ask"))
    }

    @Test
    fun failedMountReportsSshfsMessage() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed"; sshfsExit = 1 }
        val h = hosts(r)
        try {
            h.mount("nas", never)
            fail("mounted")
        } catch (e: java.io.IOException) {
            assertEquals("read: Connection reset by peer", e.message)
        }
        // No empty folder left to open as the host's.
        assertFalse(File(root, "nas").exists())
    }

    @Test
    fun staleMountsFromACrashedRunAreCleanedUp() {
        val r = FakeRunner()
        val stale = File(root, "old").apply { mkdirs() }
        r.mounts.add(stale.path)
        r.mounts.add("/home/u/elsewhere")
        hosts(r).cleanStale()
        assertEquals(listOf(listOf("fusermount3", "-u", "-z", stale.path)), r.calls.filter { it[0] == "fusermount3" })
        assertFalse(stale.exists())
        assertEquals(setOf("/home/u/elsewhere"), r.mounts)
    }

    @Test
    fun idleHostIsUnmountedAfterTenMinutes() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        val dir = h.mount("nas", never)
        now = 9 * 60_000L
        h.touch("$dir/photos")
        now = 18 * 60_000L
        h.tick()
        assertTrue(h.isMounted("nas"))
        now = 19 * 60_000L
        h.tick()
        assertFalse(h.isMounted("nas"))
        assertEquals(emptyList<Any>(), h.volumes())
    }

    @Test
    fun appExitUnmountsOwnMountsOnly() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        r.mounts.add(File(root, "someone-else").path)
        h.mount("nas", never)
        h.unmountAll()
        assertEquals(setOf(File(root, "someone-else").path), r.mounts)
    }

    @Test
    fun hungCallMarksTheHostNotRespondingAndListingsFailAtOnce() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        val dir = h.mount("nas", never)
        assertNull(h.guarded("nas") { Thread.sleep(5_000) })
        assertFalse(h.isResponding("nas"))
        val events = h.scan(dir, showHidden = false).toList()
        assertEquals(listOf(FolderScanner.Event.Failed("nas is not responding")), events)
        // The root answers again: the next watchdog round clears it.
        h.tick()
        assertTrue(h.isResponding("nas"))
    }

    @Test
    fun aLinkOutOfTheHostIsNeverListedOrChanged() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        val home = File(h.mount("nas", never))
        // This computer's own files, and links on the host to an absolute path and up out of the mount, as sshfs shows them.
        val mine = File(tmp.root, "mine").apply { mkdirs() }
        val precious = File(mine, "precious.txt").apply { writeText("keep") }
        java.nio.file.Files.createSymbolicLink(File(home, "etc").toPath(), mine.toPath())
        java.nio.file.Files.createSymbolicLink(File(home, "up").toPath(), File("../../..").toPath())
        val photo = File(home, "photos/a.jpg").apply { parentFile.mkdirs(); writeText("x") }

        for (dir in listOf("etc", "up", "up/mine")) {
            val events = h.scan(File(home, dir).path, showHidden = false).toList()
            assertEquals(dir, listOf(FolderScanner.Event.Failed("a link to this computer's own files, outside nas: not opened")), events)
        }
        // Its poll lists nothing either.
        val watch = h.watcher.watch(File(home, "etc").path) { fail("listed this computer's files: $it") }
        try {
            h.pollNow()
            Thread.sleep(300)
            assertTrue(listings.none { it.startsWith(File(home, "etc").path) })
        } finally {
            watch.stop()
        }

        // A delete changes only the host's own files.
        assertFalse(h.insideMount(File(home, "etc/precious.txt").path))
        assertFalse(h.insideMount(File(home, "up/mine/precious.txt").path))
        assertTrue(h.insideMount(photo.path))
        // The link itself is the host's: removing it leaves what it points at.
        assertTrue(h.insideMount(File(home, "etc").path))
        assertTrue(com.mediaviewer.data.fs.FileOps.deleteTree(File(home, "etc")))
        assertTrue(precious.isFile)
        // Replaced on the host by a folder of its own: it opens, and its poll lists it again.
        File(home, "etc").mkdirs()
        assertTrue(h.scan(File(home, "etc").path, showHidden = false).toList().none { it is FolderScanner.Event.Failed })
        val again = h.watcher.watch(File(home, "etc").path) { }
        try {
            h.pollNow()
            Thread.sleep(300)
            assertTrue(listings.any { it == File(home, "etc").path })
        } finally {
            again.stop()
        }
        // Paths that aren't on a host, and a host that isn't mounted: nothing.
        assertFalse(h.insideMount(precious.path))
        h.unmount("nas")
        assertFalse(h.insideMount(photo.path))
    }

    @Test
    fun noPollWhileEveryWindowIsMinimised() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        val photos = File(h.mount("nas", never), "photos").apply { mkdirs() }
        val window = Any()
        h.windowShown(window, false)
        listings.clear()
        val watch = h.watcher.watch(photos.path) { }
        try {
            h.pollNow()
            Thread.sleep(300)
            assertTrue(listings.none { it == photos.path })
            h.windowShown(window, true)
            h.pollNow()
            Thread.sleep(300)
            assertTrue(listings.any { it == photos.path })
        } finally {
            watch.stop()
        }
    }

    @Test
    fun aSlowFolderIsNoDeadHost() = runBlocking {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        val dir = File(h.mount("nas", never), "photos").apply { mkdirs() }
        File(dir, "a.jpg").createNewFile()
        // Each poll listing takes three probe timeouts; the mount's root answers at once.
        listingMs = 900
        val events: MutableList<Any> = Collections.synchronizedList(ArrayList())
        val watch = h.watcher.watch(dir.path) { events.add(it) }
        try {
            Thread.sleep(200)
            // Nothing is listed until a round comes: the folder's own scan lists it first.
            assertEquals(emptyList<String>(), listings.toList())
            h.pollNow()
            Thread.sleep(500)
            assertTrue(h.isResponding("nas"))
            val scanned = h.scan(dir.path, showHidden = false).toList()
            assertTrue(scanned.toString(), scanned.none { it is FolderScanner.Event.Failed })
            assertEquals(listOf("a.jpg"), scanned.filterIsInstance<FolderScanner.Event.Batch>().flatMap { b -> b.entries.map { it.name } })
            // The slow listing is taken at a later round, not started again, and changes still arrive.
            Thread.sleep(600)
            File(dir, "b.jpg").createNewFile()
            listingMs = 0
            h.pollNow()
            Thread.sleep(200)
            h.pollNow()
            Thread.sleep(200)
            assertTrue(h.isResponding("nas"))
            assertTrue(events.toString(), events.any { it is com.mediaviewer.data.fs.FolderWatcher.Event.Added && it.name == "b.jpg" })
        } finally {
            watch.stop()
        }
    }

    @Test
    fun probeMarksReachableHostsAndSkipsProxiedOnes() {
        val h = hosts(FakeRunner())
        h.reload()
        up.add("192.168.1.10")
        h.probe()
        assertEquals(listOf("192.168.1.10:22"), connects)
        assertEquals(true, h.hosts.value.first { it.alias == "nas" }.reachable)
        val inside = h.hosts.value.first { it.alias == "inside" }
        assertTrue(inside.proxied)
        assertNull(inside.reachable)
        up.clear()
        h.probe()
        assertEquals(false, h.hosts.value.first { it.alias == "nas" }.reachable)
    }

    @Test
    fun networkChangeProbesAgainOnceTheBurstSettles() {
        val r = FakeRunner()
        val h = hosts(r)
        h.reload()
        assertTrue(listOf("ip", "monitor", "address", "route") in r.calls)
        repeat(5) { r.network!!("2: wlp2s0    inet 192.168.1.50/24") }
        Thread.sleep(300)
        assertEquals(1, connects.size)
        // No loop: nothing more without a change.
        Thread.sleep(200)
        assertEquals(1, connects.size)
    }

    @Test
    fun hostKeysFromKnownHosts() {
        val r = FakeRunner().apply { known["192.168.1.10"] = "SHA256:ed" }
        val h = hosts(r)
        h.reload()
        assertEquals(listOf(com.mediaviewer.data.ssh.SshMounts.Key("ED25519", "SHA256:ed")), h.hostKeys("nas"))
        assertEquals(emptyList<Any>(), h.hostKeys("unknown-alias"))
    }
}

/** `sshfs -f -o passive` as a process: it sends the server nothing and runs until destroyed (the unmount). */
internal class FakeSshfs(private val onDestroy: () -> Unit) : Process() {
    private val toServer = java.io.PipedInputStream()
    private val feed = java.io.PipedOutputStream(toServer)
    @Volatile private var alive = true

    override fun getOutputStream(): java.io.OutputStream = java.io.ByteArrayOutputStream()
    override fun getInputStream(): java.io.InputStream = toServer
    override fun getErrorStream(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))

    override fun waitFor(): Int {
        while (alive) Thread.sleep(10)
        return 0
    }

    override fun exitValue(): Int = if (alive) throw IllegalThreadStateException("running") else 0

    override fun destroy() {
        if (!alive) return
        alive = false
        feed.close()
        onDestroy()
    }

    override fun isAlive(): Boolean = alive
}
