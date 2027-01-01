package com.mediaviewer.data.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SshConfigTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, text: String) = File(tmp.root, name).apply { parentFile.mkdirs(); writeText(text.trimIndent()) }

    @Test
    fun hostsWithoutWildcardsOrNegations() {
        val config = file(
            "config",
            """
            # Comment
            Host nas backup-box
                HostName 192.168.1.10
            Host *.internal !secret prod-?
                User admin
            Host=pi
            host "quoted one"
            Host *
                ServerAliveInterval 30
            Host nas
            """,
        )
        assertEquals(listOf("nas", "backup-box", "pi", "quoted one"), SshConfig.aliases(config))
    }

    @Test
    fun includesRelativeAbsoluteAndGlobbed() {
        file("conf.d/20-work", "Host work\n")
        file("conf.d/10-home", "Host home\nInclude nested\n")
        file("conf.d/notes.txt", "Host not-included\n")
        file("nested", "Host deep\n")
        val abs = file("elsewhere/extra", "Host extra\n")
        val config = file(
            "config",
            """
            Host first
            Include conf.d/[0-9]*
            Include ${abs.path} missing-file
            Host last
            """,
        )
        assertEquals(listOf("first", "home", "deep", "work", "extra", "last"), SshConfig.aliases(config, sshDir = tmp.root))
    }

    @Test
    fun includeLoopStops() {
        val config = file("config", "Host a\nInclude config\n")
        assertEquals(listOf("a"), SshConfig.aliases(config, sshDir = tmp.root))
    }

    @Test
    fun missingConfigHasNoHosts() {
        assertEquals(emptyList<String>(), SshConfig.aliases(File(tmp.root, "none")))
    }

    @Test
    fun resolvedFromSshG() {
        val out = """
            host nas
            user sigura
            hostname 192.168.1.10
            port 2222
            hostkeyalias nas-key
            proxycommand none
            identityfile ~/.ssh/id_ed25519
        """.trimIndent()
        val h = SshConfig.resolved("nas", out)
        assertEquals(SshHost("nas", "192.168.1.10", "sigura", 2222, "nas-key", proxied = false), h)
        assertEquals("sigura@192.168.1.10:2222", h.address)
    }

    @Test
    fun knownHostsFilesAndCheckingFromSshG() {
        // As OpenSSH 9.6 prints them (run): ~ expanded, `none` for no file, `false` for StrictHostKeyChecking no and off.
        val vm = SshConfig.resolved("vm", "stricthostkeychecking false\nglobalknownhostsfile /etc/ssh/ssh_known_hosts /etc/ssh/ssh_known_hosts2\nuserknownhostsfile /dev/null\n")
        assertEquals(listOf("/dev/null", "/etc/ssh/ssh_known_hosts", "/etc/ssh/ssh_known_hosts2"), vm.knownHostsFiles)
        assertFalse(vm.checksHostKey)
        val none = SshConfig.resolved("n", "stricthostkeychecking ask\nuserknownhostsfile none\nglobalknownhostsfile /etc/ssh/ssh_known_hosts\n")
        assertEquals(listOf("/etc/ssh/ssh_known_hosts"), none.knownHostsFiles)
        assertTrue(none.checksHostKey)
        assertTrue(SshConfig.resolved("a", "stricthostkeychecking accept-new\n").checksHostKey)
    }

    @Test
    fun proxiedHostsAndDefaults() {
        assertTrue(SshConfig.resolved("in", "hostname 10.0.0.5\nproxyjump bastion\n").proxied)
        assertTrue(SshConfig.resolved("in", "hostname 10.0.0.5\nproxycommand nc %h %p\n").proxied)
        val bare = SshConfig.resolved("box", "")
        assertEquals("box", bare.hostName)
        assertEquals(22, bare.port)
        assertNull(bare.user)
        assertFalse(bare.proxied)
        assertEquals("box", bare.address)
    }

    @Test
    fun commandCarriesUserPortAndProxy() {
        val h = SshHost("nas", "192.168.1.10", null, 22, null, proxied = false)
        assertEquals("ssh 192.168.1.10", SshConfig.command(h))
        assertEquals("ssh -p 2222 sigura@192.168.1.10", SshConfig.command(h.copy(user = "sigura", port = 2222)))
        assertEquals(
            "ssh -J bastion -o HostKeyAlias=nas-key 10.0.0.5",
            SshConfig.command(SshConfig.resolved("in", "hostname 10.0.0.5\nproxyjump bastion\nhostkeyalias nas-key\n")),
        )
        assertEquals(
            "ssh -o 'ProxyCommand=nc %h %p' 10.0.0.5",
            SshConfig.command(SshConfig.resolved("in", "hostname 10.0.0.5\nproxycommand nc %h %p\n")),
        )
        assertEquals("'it'\\''s'", SshConfig.shellWord("it's"))
    }

    @Test
    fun knownHostsName() {
        val h = SshHost("nas", "192.168.1.10", null, 22, null, proxied = false)
        assertEquals("192.168.1.10", SshConfig.knownHostsName(h))
        assertEquals("[192.168.1.10]:2222", SshConfig.knownHostsName(h.copy(port = 2222)))
        assertEquals("nas-key", SshConfig.knownHostsName(h.copy(port = 2222, hostKeyAlias = "nas-key")))
    }
}
