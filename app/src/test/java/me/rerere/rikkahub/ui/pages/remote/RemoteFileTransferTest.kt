package me.rerere.rikkahub.ui.pages.remote

import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteFileTransferTest {
    private val s = RemoteTerminalSettings(host = "100.108.8.60", user = "comrade")

    @Test
    fun uploadArgsTargetDropFolder() =
        assertEquals("comrade@100.108.8.60:~/'drop/shot.png'", RemoteFileTransfer.uploadArgs(s, "/tmp/x/shot.png", "shot.png", "~/drop").last())

    @Test
    fun uploadArgsNeverPrompt() {
        val a = RemoteFileTransfer.uploadArgs(s, "/tmp/x/shot.png", "shot.png", "~/drop")
        assertTrue(a.containsAll(listOf("-q", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "/tmp/x/shot.png")))
    }

    /** OpenSSH 10.6 scp defaults to SFTP and would keep our shell quotes literally; -O = legacy protocol. */
    @Test
    fun scpUsesLegacyProtocol() {
        assertEquals("-O", RemoteFileTransfer.uploadArgs(s, "/tmp/x/a.png", "a.png", "~/drop").first())
        val d = RemoteFileTransfer.downloadArgs(s, "~/drop/a.png", "/tmp/a.png")
        assertEquals("-O", d.first())
        assertTrue("-T" in d)
    }

    @Test
    fun safeRemoteNameStripsOddCharsAndAddsExtension() {
        assertEquals("my_photo.jpg", RemoteFileTransfer.safeRemoteName("my photo", "image/jpeg"))
        assertEquals("a.b-c_1.txt", RemoteFileTransfer.safeRemoteName("a.b-c 1.txt", null))
    }

    @Test
    fun safeRemoteNameFallsBackWhenEmpty() = assertTrue(RemoteFileTransfer.safeRemoteName(null, null).startsWith("upload-"))

    @Test
    fun mkdirArgsCreateDropDir() =
        assertEquals(listOf("--", "mkdir -p ~/'drop'"), RemoteFileTransfer.mkdirArgs(s, "~/drop").takeLast(2))

    @Test
    fun remoteDropPathJoinsWithOneSlash() = assertEquals("~/drop/shot.png", RemoteFileTransfer.remoteDropPath("~/drop/", "shot.png"))

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun statArgsAskSizeAndType() =
        assertEquals(listOf("--", "stat -L -c '%s %F' '/tmp/x.png'"), RemoteFileTransfer.statArgs(s, "/tmp/x.png").takeLast(2))

    @Test
    fun downloadArgsCopyFromComrade() {
        val a = RemoteFileTransfer.downloadArgs(s, "/tmp/x.png", "/cache/x.png")
        assertEquals(listOf("comrade@100.108.8.60:'/tmp/x.png'", "/cache/x.png"), a.takeLast(2))
        assertTrue(a.contains("BatchMode=yes"))
    }

    @Test
    fun sizeAboveLimitIsRefusedBeforeDownload() = runTest {
        var scpCalled = false
        val runner: suspend (String, List<String>) -> CommandOutcome = { exe, _ ->
            if (exe == RemoteCommands.SCP) scpCalled = true
            CommandOutcome(0, "70000000 regular file\n", "")
        }
        val r = RemoteFileTransfer.download(s, "/tmp/big.bin", tmp.newFolder("cache"), runner)
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("limit 64 MB"))
        assertFalse(scpCalled)
    }

    @Test
    fun notARegularFileIsRefused() = runTest {
        val runner: suspend (String, List<String>) -> CommandOutcome = { _, _ -> CommandOutcome(0, "4096 directory\n", "") }
        val r = RemoteFileTransfer.download(s, "/tmp", tmp.newFolder("cache"), runner)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("not a regular file"))
    }

    @Test
    fun downloadFailureReturnsFailureWithStderr() = runTest {
        val runner: suspend (String, List<String>) -> CommandOutcome = { exe, _ ->
            if (exe == RemoteCommands.SCP) CommandOutcome(1, "", "scp: /tmp/x: No such file or directory\n")
            else CommandOutcome(0, "12 regular file\n", "")
        }
        val r = RemoteFileTransfer.download(s, "/tmp/x", tmp.newFolder("cache"), runner)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("No such file"))
    }

    @Test
    fun emptyRegularFileIsAccepted() = runTest {
        val cache = tmp.newFolder("cache")
        val runner: suspend (String, List<String>) -> CommandOutcome = { exe, args ->
            if (exe == RemoteCommands.SCP) java.io.File(args.last()).writeText("")
            CommandOutcome(0, "0 regular empty file\n", "")
        }
        assertTrue(RemoteFileTransfer.download(s, "/tmp/empty", cache, runner).isSuccess)
    }

    @Test
    fun downloadReturnsTheLocalFileOnSuccess() = runTest {
        val cache = tmp.newFolder("cache")
        val runner: suspend (String, List<String>) -> CommandOutcome = { exe, args ->
            if (exe == RemoteCommands.SCP) java.io.File(args.last()).writeText("img")
            CommandOutcome(0, "3 regular file\n", "")
        }
        val f = RemoteFileTransfer.download(s, "/home/comrade/shots/a.png", cache, runner).getOrThrow()
        assertEquals("a.png", f.name)
        assertEquals("img", f.readText())
    }
}
