package me.rerere.rikkahub.ui.pages.remote

import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFileTransferTest {
    private val s = RemoteTerminalSettings(host = "100.108.8.60", user = "comrade")

    @Test
    fun uploadArgsTargetDropFolder() =
        assertEquals("comrade@100.108.8.60:~/drop/shot.png", RemoteFileTransfer.uploadArgs(s, "/tmp/x/shot.png", "shot.png", "~/drop").last())

    @Test
    fun uploadArgsNeverPrompt() {
        val a = RemoteFileTransfer.uploadArgs(s, "/tmp/x/shot.png", "shot.png", "~/drop")
        assertTrue(a.containsAll(listOf("-q", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "/tmp/x/shot.png")))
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
        assertEquals(listOf("--", "mkdir", "-p", "~/drop"), RemoteFileTransfer.mkdirArgs(s, "~/drop").takeLast(4))

    @Test
    fun remoteDropPathJoinsWithOneSlash() = assertEquals("~/drop/shot.png", RemoteFileTransfer.remoteDropPath("~/drop/", "shot.png"))
}
