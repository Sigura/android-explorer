package com.mediaviewer.data.ssh

import com.mediaviewer.data.fs.FolderPoll
import com.mediaviewer.data.fs.FolderPoll.Stamp
import com.mediaviewer.data.fs.FolderWatcher.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SshMountsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root = "/run/user/1000/media-viewer/ssh"

    @Test
    fun aliasOfPath() {
        assertEquals("nas", SshMounts.aliasOf("$root/nas", root))
        assertEquals("nas", SshMounts.aliasOf("$root/nas/photos/2026", root))
        assertNull(SshMounts.aliasOf(root, root))
        assertNull(SshMounts.aliasOf("$root-other/nas", root))
        assertNull(SshMounts.aliasOf("/home/u/nas", root))
        assertNull(SshMounts.aliasOf(null, root))
    }

    @Test
    fun sshfsMountsUnderTheRootOnly() {
        val table = """
            /dev/nvme0n1p2 / ext4 rw,relatime 0 0
            nas: $root/nas fuse.sshfs rw,nosuid,nodev,relatime,user_id=1000,group_id=1000 0 0
            box: $root/my\040box fuse.sshfs rw 0 0
            other: /home/u/mnt fuse.sshfs rw 0 0
            gvfsd-fuse /run/user/1000/gvfs fuse.gvfsd-fuse rw 0 0
        """.trimIndent()
        assertEquals(listOf("$root/nas", "$root/my box"), SshMounts.sshfsMounts(table, root))
    }

    @Test
    fun idleHostsSkipBusyOnes() {
        val ten = 10 * 60_000L
        val last = mapOf("a" to 0L, "b" to 100_000L, "c" to 0L)
        assertEquals(listOf("a"), SshMounts.idle(last, busy = setOf("c"), now = ten, limitMs = ten))
        assertEquals(emptyList<String>(), SshMounts.idle(last, busy = emptySet(), now = ten - 1, limitMs = ten))
    }

    @Test
    fun keysFromKnownHostsAndFromAScan() {
        val known = """
            # Host [nas]:2222 found: line 4
            [nas]:2222 RSA SHA256:rsaFingerprint
            # Host [nas]:2222 found: line 5
            [nas]:2222 ED25519 SHA256:edFingerprint
        """.trimIndent()
        assertEquals(
            listOf(SshMounts.Key("RSA", "SHA256:rsaFingerprint"), SshMounts.Key("ED25519", "SHA256:edFingerprint")),
            SshMounts.keys(known),
        )
        val scan = """
            3072 SHA256:rsaFp nas (RSA)
            256 SHA256:ecFp nas (ECDSA)
        """.trimIndent()
        assertEquals(listOf(SshMounts.Key("RSA", "SHA256:rsaFp"), SshMounts.Key("ECDSA", "SHA256:ecFp")), SshMounts.keys(scan))
        assertEquals(emptyList<SshMounts.Key>(), SshMounts.keys("nas: no key found\n"))
    }

    @Test
    fun aCertificateAuthorityKeyIsNoHostKey() {
        // ssh-keygen -l -F 192.168.1.10 -f <file> of OpenSSH 9.6 (run): a CA line, then the host's own key, found in two files.
        val out = "# Host 192.168.1.10 found: line 1 CA\n192.168.1.10 ED25519 SHA256:caFp\n# Host 192.168.1.10 found: line 2 \n192.168.1.10 ED25519 SHA256:own\n" +
            "# Host 192.168.1.10 found: line 7 \n192.168.1.10 ED25519 SHA256:own\n"
        assertEquals(listOf(SshMounts.Key("ED25519", "SHA256:own")), SshMounts.keys(out))
    }

    @Test
    fun preferredKey() {
        val rsa = SshMounts.Key("RSA", "SHA256:r")
        val ec = SshMounts.Key("ECDSA", "SHA256:e")
        val ed = SshMounts.Key("ED25519", "SHA256:d")
        val sk = SshMounts.Key("ED25519-SK", "SHA256:s")
        assertEquals(ed, SshMounts.preferred(listOf(rsa, ec, ed)))
        assertEquals(ec, SshMounts.preferred(listOf(rsa, ec)))
        assertEquals(rsa, SshMounts.preferred(listOf(sk, rsa)))
        assertEquals(sk, SshMounts.preferred(listOf(sk)))
        assertNull(SshMounts.preferred(emptyList()))
    }

    @Test
    fun keyForTheColourStaysWhileKnown() {
        val rsa = SshMounts.Key("RSA", "SHA256:r")
        val ed = SshMounts.Key("ED25519", "SHA256:d")
        // First time: the Ed25519 key.
        assertEquals("SHA256:d", SshMounts.chooseKey(null, listOf(rsa, ed)))
        // Saved RSA stays, though Ed25519 is preferred now.
        assertEquals("SHA256:r", SshMounts.chooseKey("SHA256:r", listOf(rsa, ed)))
        // Gone from known_hosts: picked again.
        assertEquals("SHA256:d", SshMounts.chooseKey("SHA256:old", listOf(rsa, ed)))
        // Not in known_hosts at all: grey.
        assertNull(SshMounts.chooseKey("SHA256:r", emptyList()))
    }

    @Test
    fun huesFromFingerprintsWithClashesAndChoices() {
        val fp = "SHA256:abc"
        val want = HostColors.hueOf(fp)
        assertEquals(want, HostColors.hueOf(fp))
        assertTrue(want in 0 until HostColors.HUES)
        // Same fingerprint hue for two hosts: the second takes the next free one.
        val two = HostColors.assign(linkedMapOf("a" to fp, "b" to fp, "new" to null), emptyMap())
        assertEquals(mapOf("a" to want, "b" to (want + 1) % HostColors.HUES, "new" to null), two)
        // A colour chosen in Settings wins and is taken first; a host without a known key stays grey.
        val chosen = HostColors.assign(linkedMapOf("a" to fp, "b" to "SHA256:x", "new" to null), mapOf("b" to want, "new" to 3))
        assertEquals(want, chosen["b"])
        assertEquals((want + 1) % HostColors.HUES, chosen["a"])
        assertNull(chosen["new"])
        // More hosts than hues: they repeat instead of failing.
        val many = (0..12).associate { "h$it" to fp }
        assertEquals(HostColors.HUES, HostColors.assign(many, emptyMap()).values.toSet().size)
    }

    /** As AppViewModel.updateHostKeys does it: assign with the saved hues, then save what was given. */
    private fun round(fps: Map<String, String?>, overrides: Map<String, Int>, saved: Map<String, Int>, oldKeys: Map<String, String> = emptyMap()): Pair<Map<String, Int?>, Map<String, Int>> {
        val keys = fps.mapNotNull { (a, fp) -> fp?.let { a to it } }.toMap()
        val kept = HostColors.stillValid(saved, oldKeys, keys)
        val hues = HostColors.assign(fps, overrides, kept)
        return hues to HostColors.remember(hues, overrides, kept)
    }

    @Test
    fun aHostKeepsItsHueWhenAClashingOneIsAddedAboveIt() {
        val fp = "SHA256:abc"
        val want = HostColors.hueOf(fp)
        val (first, saved) = round(linkedMapOf("a" to fp, "b" to "SHA256:x"), emptyMap(), emptyMap())
        assertEquals(want, first["a"])
        assertEquals(setOf("a", "b"), saved.keys)
        // "new" asks for the same hue and comes first in the configuration now.
        val (second, savedAgain) = round(linkedMapOf("new" to fp, "a" to fp, "b" to "SHA256:x"), emptyMap(), saved)
        assertEquals(want, second["a"])
        assertEquals(first["b"], second["b"])
        assertTrue(second["new"] != want)
        assertEquals(second["new"], savedAgain["new"])
        // A colour chosen in Settings still wins, and isn't saved as given.
        val (chosen, savedChosen) = round(linkedMapOf("new" to fp, "a" to fp), mapOf("a" to 7), savedAgain)
        assertEquals(7, chosen["a"])
        assertEquals(want, savedChosen["a"])
        // A replaced key gives the hue up: the host is given one again.
        val replaced = HostColors.stillValid(mapOf("a" to 4), mapOf("a" to fp), mapOf("a" to "SHA256:new"))
        assertEquals(emptyMap<String, Int>(), replaced)
        assertEquals(mapOf("a" to 4), HostColors.stillValid(mapOf("a" to 4), mapOf("a" to fp), emptyMap()))
    }

    @Test
    fun unreachableHostsHiddenUnlessAsked() {
        val h = RemoteHost("nas", "nas", mounted = false, responding = true, proxied = false, reachable = false)
        assertEquals(HostRow.HIDDEN, HostRows.of(h, showUnavailable = false))
        assertEquals(HostRow.DIMMED, HostRows.of(h, showUnavailable = true))
        assertEquals(HostRow.SHOWN, HostRows.of(h.copy(reachable = true), false))
        assertEquals(HostRow.SHOWN, HostRows.of(h.copy(reachable = null), false))
        assertEquals(HostRow.SHOWN, HostRows.of(h.copy(proxied = true), false))
        assertEquals(HostRow.SHOWN, HostRows.of(h.copy(mounted = true), false))
    }

    @Test
    fun pollDiff() {
        val before = mapOf("a.jpg" to Stamp(10, 1, false), "b.mp4" to Stamp(20, 1, false), "dir" to Stamp(0, 1, true))
        val after = mapOf("a.jpg" to Stamp(10, 1, false), "b.mp4" to Stamp(25, 2, false), "c.png" to Stamp(5, 3, false))
        assertEquals(
            listOf(Event.Removed("dir"), Event.Added("b.mp4", replaces = true), Event.Added("c.png", replaces = false)),
            FolderPoll.diff(before, after),
        )
        assertEquals(emptyList<Event>(), FolderPoll.diff(after, after))
    }

    private val mounts = mapOf(
        "anton" to "$root/anton",
        "docker+web" to "$root/docker+web",
        "docker+db+nas" to "$root/docker+db+nas",
        "nas" to "$root/nas",
    )

    private val homes = mapOf("anton" to "/home/anton", "nas" to "/home/me")

    @Test
    fun hostPathsAsTheUserReadsThem() {
        // A host is mounted at its `/`: its home folder reads from `~`, the rest from `/`.
        assertEquals("anton:~/photos/2026", HostPaths.display("$root/anton/home/anton/photos/2026", "anton", "$root/anton", "/home/anton"))
        assertEquals("anton:~", HostPaths.display("$root/anton/home/anton", "anton", "$root/anton", "/home/anton"))
        assertEquals("anton:/mnt/discb", HostPaths.display("$root/anton/mnt/discb", "anton", "$root/anton", "/home/anton"))
        assertEquals("anton:/home/antonia", HostPaths.display("$root/anton/home/antonia", "anton", "$root/anton", "/home/anton"))
        assertEquals("anton:/", HostPaths.display("$root/anton", "anton", "$root/anton", "/home/anton"))
        // Home not read yet: every path from `/`.
        assertEquals("anton:/home/anton/x", HostPaths.display("$root/anton/home/anton/x", "anton", "$root/anton"))
        assertEquals("docker:web:/etc", HostPaths.display("$root/docker+web/etc", "docker+web", "$root/docker+web"))
        assertEquals("docker:web:/", HostPaths.display("$root/docker+web", "docker+web", "$root/docker+web"))
        assertEquals("nas:docker:db:/var/lib", HostPaths.display("$root/docker+db+nas/var/lib", "docker+db+nas", "$root/docker+db+nas"))
        // Another host's folder whose name starts the same is not under it.
        assertEquals("$root/antonia/x", HostPaths.display("$root/antonia/x", "anton", "$root/anton"))
        assertEquals("anton", HostPaths.label("anton"))
        assertEquals("docker:web", HostPaths.label("docker+web"))
        assertEquals("nas:docker:db", HostPaths.label("docker+db+nas"))
    }

    @Test
    fun typedHostPathsBecomeMountPaths() {
        // A trailing slash stays: the location bar's completion lists inside the folder then.
        assertEquals("$root/anton/home/anton/photos/", HostPaths.local("anton:~/photos/", mounts, homes))
        assertEquals("$root/anton/home/anton/", HostPaths.local("anton:~/", mounts, homes))
        assertEquals("$root/anton/home/anton", HostPaths.local("anton:~", mounts, homes))
        assertEquals("$root/anton/home/anton/b/", HostPaths.local("anton:~/a/../b/./", mounts, homes))
        // Absolute paths on the host (owner, 2027-01-02): `anton:/mnt/` was read as a folder in the home folder.
        assertEquals("$root/anton/mnt/", HostPaths.local("anton:/mnt/", mounts, homes))
        assertEquals("$root/anton/mnt/discb", HostPaths.local("anton:/mnt/discb", mounts, homes))
        assertEquals("$root/anton", HostPaths.local("anton:/", mounts, homes)?.trimEnd('/'))
        assertEquals("$root/anton/home", HostPaths.local("anton:~/..", mounts, homes))
        assertEquals("$root/docker+web/", HostPaths.local("docker:web:/", mounts, homes))
        assertEquals("$root/docker+web/etc", HostPaths.local("docker:web:/etc", mounts, homes))
        assertEquals("$root/docker+db+nas/var", HostPaths.local("nas:docker:db:/var", mounts, homes))
        assertEquals("$root/nas/home/me/docs", HostPaths.local("nas:~/docs", mounts, homes))
        // Local paths and everything else stay as typed.
        assertEquals("/home/me/Pictures", HostPaths.local("/home/me/Pictures", mounts, homes))
        assertEquals("../x", HostPaths.local("../x", mounts, homes))
        assertEquals("anton:~photos", HostPaths.local("anton:~photos", mounts, homes))
        assertEquals("unknown:~/x", HostPaths.local("unknown:~/x", mounts, homes))
        // `~` on a host whose home folder no mount has read yet can't be placed.
        assertNull(HostPaths.local("anton:~/x", mounts))
    }

    @Test
    fun aTypedPathNeverClimbsOutOfItsMount() {
        assertNull(HostPaths.local("anton:/..", mounts, homes))
        assertNull(HostPaths.local("anton:~/../../../nas", mounts, homes))
        assertNull(HostPaths.local("docker:web:/../../../home/me", mounts, homes))
        // Round trip.
        for (path in listOf("$root/anton/home/anton/a b/c", "$root/anton/mnt/discb", "$root/docker+web/etc", "$root/docker+db+nas/")) {
            val name = aliasOf(path)!!
            val shown = HostPaths.display(path, name, mounts.getValue(name), homes[name])
            assertEquals(path.trimEnd('/'), HostPaths.local(shown, mounts, homes)?.trimEnd('/'))
        }
    }

    private fun aliasOf(path: String) = SshMounts.aliasOf(path, root)

    @Test
    fun insideIsByWholeFolderNames() {
        assertTrue(HostPaths.inside("/m/anton", "/m/anton"))
        assertTrue(HostPaths.inside("/m/anton/", "/m/anton/x"))
        assertFalse(HostPaths.inside("/m/anton", "/m/antonia"))
        assertFalse(HostPaths.inside("/m/anton", "/m"))
    }

    @Test
    fun linksOutOfTheMountAreSeenThrough() {
        // A mount as sshfs shows it: links on the host to an absolute path, or climbing with .., point at this computer's files.
        val mount = File(tmp.root, "ssh/anton").apply { mkdirs() }
        val mine = File(tmp.root, "mine").apply { mkdirs() }
        File(mount, "photos").mkdirs()
        Files.createSymbolicLink(File(mount, "etc").toPath(), mine.toPath())
        Files.createSymbolicLink(File(mount, "up").toPath(), File("../..").toPath())
        Files.createSymbolicLink(File(mount, "album").toPath(), File("photos").toPath())
        assertTrue(HostPaths.staysInside(mount.path, File(mount, "photos").path))
        assertTrue(HostPaths.staysInside(mount.path, mount.path))
        // A link that stays inside is fine.
        assertTrue(HostPaths.staysInside(mount.path, File(mount, "album/a.jpg").path))
        assertFalse(HostPaths.staysInside(mount.path, File(mount, "etc").path))
        assertFalse(HostPaths.staysInside(mount.path, File(mount, "etc/passwd").path))
        assertFalse(HostPaths.staysInside(mount.path, File(mount, "up").path))
        assertFalse(HostPaths.staysInside(mount.path, File(mount, "up/mine").path))
    }
}
