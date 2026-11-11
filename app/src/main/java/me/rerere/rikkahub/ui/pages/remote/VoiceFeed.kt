package me.rerere.rikkahub.ui.pages.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream

/*
 * tmux read-aloud, scope.md 2026-11-11 ("comrade speaks, the phone only plays"): comrade's
 * `~/bin/agent-voice-feed <session>` follows the agent's transcript, synthesizes with Kokoro and writes clips:
 * one JSON header line {"kind","text","bytes"} followed by that many mp3 bytes. The phone never sees transcript
 * text except the short label in the header (shown in the notification on a stop).
 */

enum class ClipKind { LOST, SAY, STOP }

class VoiceClip(val kind: ClipKind, val text: String, val audio: ByteArray)

/** Reads clips from the feed's stdout. [next] returns null at a clean end of stream; a malformed header throws. */
class VoiceFeedReader(private val input: InputStream) {
    fun next(): VoiceClip? {
        val header = readLine() ?: return null
        val json = runCatching { Json.parseToJsonElement(header).jsonObject }
            .getOrElse { throw IllegalStateException("bad feed header: ${header.take(80)}") }
        fun str(key: String) = json[key]?.jsonPrimitive?.content.orEmpty()
        val kind = when (str("kind")) {
            "lost" -> ClipKind.LOST
            "say" -> ClipKind.SAY
            "stop" -> ClipKind.STOP
            else -> throw IllegalStateException("unknown clip kind: ${str("kind")}")
        }
        val size = json["bytes"]?.jsonPrimitive?.intOrNull ?: -1
        require(size in 0..MAX_CLIP_BYTES) { "bad clip size $size" }
        val audio = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(audio, read, size - read)
            if (n < 0) throw EOFException("feed ended inside a clip")
            read += n
        }
        return VoiceClip(kind, str("text"), audio)
    }

    private fun readLine(): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else throw EOFException("feed ended inside a header")
            if (b == '\n'.code) return buf.toString(Charsets.UTF_8.name())
            buf.write(b)
            if (buf.size() > MAX_HEADER_BYTES) throw IllegalStateException("feed header too long")
        }
    }

    private companion object {
        const val MAX_CLIP_BYTES = 32 * 1024 * 1024
        const val MAX_HEADER_BYTES = 64 * 1024
    }
}
