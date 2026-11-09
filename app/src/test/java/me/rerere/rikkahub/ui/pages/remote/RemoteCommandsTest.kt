package me.rerere.rikkahub.ui.pages.remote

import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCommandsTest {
    private val s = RemoteTerminalSettings(host = "100.108.8.60", user = "comrade")

    @Test
    fun attachArgsIncludeConnectTimeoutAndBatchMode() {
        val a = RemoteCommands.attachArgs(s, "claude")
        assertEquals("-tt", a.first())
        assertTrue(a.containsAll(listOf("-o", "ConnectTimeout=10", "-o", "BatchMode=yes", "-l", "comrade", "100.108.8.60")))
        assertEquals(listOf("--", "tmux", "new-session", "-A", "-s", "claude"), a.takeLast(6))
    }

    @Test
    fun listSessionsArgsEndWithTmuxFormat() =
        assertEquals(listOf("--", "tmux", "list-sessions", "-F", "#S"), RemoteCommands.listSessionsArgs(s).takeLast(5))

    @Test
    fun parseSessionListReturnsNames() =
        assertEquals(listOf("claude", "opencode", "zeal_render"), RemoteCommands.parseSessionList("claude\nopencode\nzeal_render\n", 0).getOrThrow())

    @Test
    fun parseSessionListHandlesNoServer() =
        assertEquals(emptyList<String>(), RemoteCommands.parseSessionList("no server running on /tmp/tmux-1000/default\n", 1).getOrThrow())

    @Test
    fun parseSessionListReportsSshFailure() {
        val r = RemoteCommands.parseSessionList("ssh: connect to host 100.108.8.60 port 22: No route to host\n", 255)
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("No route to host"))
    }

    @Test
    fun childEnvPointsAtTermux() {
        val env = RemoteCommands.childEnv().toList()
        assertTrue(env.contains("HOME=/data/data/com.termux/files/home"))
        assertTrue(env.any { it.startsWith("PATH=/data/data/com.termux/files/usr/bin") })
    }
}
