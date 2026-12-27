package com.mediaviewer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalsTest {
    @Test
    fun firstInstalledTerminalGetsTheFolder() {
        assertEquals(listOf("konsole", "--workdir", "/home/u/a b"), Terminals.command("/home/u/a b") { it in setOf("konsole", "xterm") })
        assertEquals(listOf("gnome-terminal", "--working-directory=/srv"), Terminals.command("/srv") { it == "gnome-terminal" })
        assertNull(Terminals.command("/srv") { false })
    }
}
