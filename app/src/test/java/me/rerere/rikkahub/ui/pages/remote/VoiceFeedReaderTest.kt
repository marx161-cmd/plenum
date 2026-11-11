package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

/** Wire format of comrade's ~/bin/agent-voice-feed (scope.md 2026-11-11): JSON header line + N mp3 bytes. */
class VoiceFeedReaderTest {
    private fun clip(kind: String, text: String, audio: ByteArray) =
        "{\"kind\": \"$kind\", \"text\": \"$text\", \"bytes\": ${audio.size}}\n".toByteArray() + audio

    @Test
    fun readsClipsInOrderAndEndsCleanly() {
        val a = byteArrayOf(1, 2, 3, '\n'.code.toByte(), 5)   // audio may contain newlines
        val out = ByteArrayOutputStream().apply {
            write(clip("lost", "Connection lost.", byteArrayOf(9)))
            write(clip("say", "Reading Claude in claude.", a))
            write(clip("stop", "Read-aloud stopped. Format changed.", ByteArray(0)))
        }
        val r = VoiceFeedReader(ByteArrayInputStream(out.toByteArray()))
        assertEquals(ClipKind.LOST, r.next()!!.kind)
        val say = r.next()!!
        assertEquals(ClipKind.SAY, say.kind)
        assertEquals("Reading Claude in claude.", say.text)
        assertArrayEquals(a, say.audio)
        val stop = r.next()!!
        assertEquals(ClipKind.STOP, stop.kind)
        assertEquals(0, stop.audio.size)
        assertNull(r.next())
    }

    @Test(expected = EOFException::class)
    fun connectionDroppedInsideAClipThrows() {
        val bytes = clip("say", "x", ByteArray(10)).copyOf(20)
        VoiceFeedReader(ByteArrayInputStream(bytes)).next()
    }

    @Test(expected = IllegalStateException::class)
    fun unknownKindThrows() {
        VoiceFeedReader(ByteArrayInputStream(clip("dance", "x", ByteArray(0)))).next()
    }
}
