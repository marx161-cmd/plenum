package me.rerere.workspace.termux

import me.rerere.workspace.WorkspaceStorageArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class TermuxWorkspaceBackendTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var env: TermuxEnvironment
    private lateinit var backend: TermuxWorkspaceBackend

    @Before
    fun setUp() {
        val prefix = tmp.newFolder("usr")
        val home = tmp.newFolder("home")
        File(prefix, "bin").mkdirs()
        // The fake prefix stands in for Termux's: bash plus the host tools a login shell's
        // profile scripts and the tests themselves need. Production PATH is prefix-only too.
        // find/xargs/gettext are REQUIRED on a Fedora host: /etc/profile.d/debuginfod.sh runs
        // find|xargs, and PackageKit.sh's command_not_found_handle calls gettext from its own
        // error path - without gettext in PATH the handler recurses forever (fork bomb, 2026-11-09).
        for (tool in listOf("bash", "sh", "grep", "sed", "cat", "sleep", "setsid", "kill", "id", "tty", "ls",
            "dirname", "basename", "uname", "hostname", "tr", "cut", "head", "env", "pwd", "readlink", "date",
            "find", "xargs", "gettext")) {
            val target = listOf("/usr/bin/$tool", "/bin/$tool").map(::File).firstOrNull { it.exists() } ?: continue
            Files.createSymbolicLink(File(prefix, "bin/$tool").toPath(), target.toPath())
        }
        env = TermuxEnvironment(prefix = prefix.path, home = home.path)
        backend = TermuxWorkspaceBackend("ws1", env)
    }

    @Test
    fun layoutPointsIntoTermuxHome() {
        assertEquals("${env.home}/plenum/ws1", backend.layout.workspaceDir)
        // Termux home itself is NOT approval-free: dotfiles (~/.bashrc, ~/.termux/boot/*) run on the next login shell
        assertEquals(listOf("${env.home}/plenum/ws1", "${env.prefix}/tmp"), backend.layout.writableRoots)
        assertEquals(env.bash, backend.shell())
        assertTrue(env.isAvailable())
    }

    @Test
    fun writeThenReadTextRoundTrips() {
        backend.writeText("notes/a.md", "hello", overwrite = false)
        assertEquals("hello", backend.readText("notes/a.md"))
        assertEquals("a.md", backend.listFiles(WorkspaceStorageArea.FILES, "notes").single().name)
    }

    @Test
    fun executeCommandRunsInWorkspaceDirWithTermuxEnv() {
        val r = backend.executeCommand("pwd; echo \$PREFIX", cwd = "", timeoutMillis = 10_000, stdin = null)
        assertEquals(r.stderr, 0, r.exitCode)
        assertEquals("${env.home}/plenum/ws1\n${env.prefix}\n", r.stdout)
    }

    @Test
    fun blockedCommandDoesNotRun() {
        val marker = File(backend.layout.workspaceDir, "ran")
        val r = backend.executeCommand("su -c 'touch ${marker.path}'", "", 10_000, null)
        assertEquals(126, r.exitCode)
        assertTrue(r.stderr, r.stderr.contains("Root escalation is blocked"))
        assertFalse(marker.exists())
    }

    @Test
    fun linuxAreaListsRealRoot() {
        assertTrue(backend.listFiles(WorkspaceStorageArea.LINUX, "").any { it.name == "usr" || it.name == "tmp" })
    }

    @Test
    fun backgroundCommandWritesLogAndCanBeKilled() {
        val cmd = backend.startBackgroundCommand("echo started; sleep 30", cwd = "", id = "bg1")
        Thread.sleep(700)
        assertTrue(String(cmd.readOutput(0, 1024)).startsWith("started"))
        cmd.kill()
        assertNotEquals(0, cmd.waitFor())
    }

    @Test
    fun timedOutCommandLeavesNoChildrenBehind() {
        val marker = "sleep 37.31"
        val r = backend.executeCommand("$marker & $marker", cwd = "", timeoutMillis = 500, stdin = null)
        assertTrue(r.timedOut)
        val deadline = System.currentTimeMillis() + 3_000
        var survivors = pgrep(marker)
        while (survivors.isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
            survivors = pgrep(marker)
        }
        assertEquals("children survived the timeout: $survivors", emptyList<String>(), survivors)
    }

    private fun pgrep(pattern: String): List<String> {
        // "[s]leep ..." matches the sleeps but not this sh wrapper's own command line
        val bracketed = "[" + pattern.first() + "]" + pattern.drop(1)
        val p = ProcessBuilder("/bin/sh", "-c", "pgrep -f -- '$bracketed' || true").redirectErrorStream(true).start()
        return p.inputStream.bufferedReader().readText().trim().lines().filter { it.isNotBlank() }
    }

    @Test
    fun terminalLaunchUsesBashLoginShell() {
        val launch = backend.terminalLaunch()
        assertEquals(env.bash, launch.executable)
        assertEquals(listOf("-l"), launch.args)
        assertTrue(launch.env.contains("HOME=${env.home}"))
    }
}
