package com.mediaviewer.data.ssh

import com.mediaviewer.data.fs.FolderPoll
import com.mediaviewer.data.fs.FolderPoll.Stamp
import com.mediaviewer.data.fs.FolderWatcher.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SshMountsTest {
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
    fun pollDiff() {
        val before = mapOf("a.jpg" to Stamp(10, 1, false), "b.mp4" to Stamp(20, 1, false), "dir" to Stamp(0, 1, true))
        val after = mapOf("a.jpg" to Stamp(10, 1, false), "b.mp4" to Stamp(25, 2, false), "c.png" to Stamp(5, 3, false))
        assertEquals(
            listOf(Event.Removed("dir"), Event.Added("b.mp4", replaces = true), Event.Added("c.png", replaces = false)),
            FolderPoll.diff(before, after),
        )
        assertEquals(emptyList<Event>(), FolderPoll.diff(after, after))
    }
}
