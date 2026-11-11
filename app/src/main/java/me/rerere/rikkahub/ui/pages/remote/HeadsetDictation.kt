package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Headphone dictation into the read-aloud tmux session (scope.md 2026-11-11). Ported from SpectreBoard's
 * PieceDictation (field-tested 2026-10-17..11-09: pause-aware 20-30 s pieces, Opus, uploaded over Termux ssh to
 * comrade's `~/bin/dictate-piece <id> <seq>` while the user keeps talking, retries). Differences: the Bluetooth
 * headset mic when one is connected (phone in the pocket), pings in the headphones instead of buzzes only, and the
 * text is never typed here — comrade's `~/bin/agent-voice-reply <session> <id>` puts it into tmux and presses Enter.
 */
class HeadsetDictation(
    private val ctx: Context,
    private val settings: () -> RemoteTerminalSettings,
    /** The 3-minute cap stopped the recording (the trigger's indicator should go off). */
    private val onAutoStop: () -> Unit = {},
    private val onResult: (Result, String) -> Unit,
) {
    enum class Result { SENT, CANCELLED, EMPTY, MENU_OPEN, FAILED, MIC_UNAVAILABLE }

    private val _recording = MutableStateFlow(false)
    /** Mic open. Read-aloud clips wait while this is true. */
    val recording: StateFlow<Boolean> = _recording.asStateFlow()
    private val _busy = MutableStateFlow(false)
    /** From start until comrade answered (recording + transcribing + sending). */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var session: Session? = null

    private class Piece(val seq: Int, val file: File, val pcm: ShortArray? = null)

    private class Session(val id: String, val dir: File, val tmux: String) {
        val queue = LinkedBlockingQueue<Piece>()   // seq = -1 marks the end of the recording
        @Volatile var failed = false
        @Volatile var cancelled = false
        @Volatile var open = true
        var recorder: AudioRecord? = null
        var bluetooth = false
    }

    /** Play/pause: start, or stop-and-send. */
    fun toggle(tmuxSession: String) {
        when {
            _recording.value -> stop(cancel = false)
            _busy.value -> tone(ToneGenerator.TONE_PROP_NACK, bt = false)      // still sending the last one
            else -> start(tmuxSession)
        }
    }

    /** Double-press ("next"): drop the recording, nothing is sent. */
    fun cancel() { if (_recording.value) stop(cancel = true) }

    private fun start(tmuxSession: String) {
        val root = File(ctx.cacheDir, "headset-dictation").apply { mkdirs() }
        root.listFiles()?.forEach { it.deleteRecursively() }                        // no recovery: stale = gone
        val id = "pl" + System.currentTimeMillis().toString(36) + (1000..9999).random()
        val s = Session(id, File(root, id).apply { mkdirs() }, tmuxSession)
        session = s
        _busy.value = true
        thread(name = "dictation-start") {
            // NO Bluetooth headset mic: switching the headset to call mode (SCO) made Telecom mute the microphone
            // system-wide (mic mute FromApi, stayed on after Plenum died, every recording silent incl. SpectreBoard;
            // 2026-11-11 23:51) and turned the headphone button into a call button. Phone mic only.
            s.bluetooth = false
            unmuteMicrophone()
            val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val source = if (s.bluetooth) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = try {
                AudioRecord(source, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SR * 2 * 4))
            } catch (e: Exception) { Log.e(TAG, "AudioRecord ctor failed", e); null }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                releaseHeadsetMic(s)
                s.dir.deleteRecursively()
                session = null
                _busy.value = false
                tone(ToneGenerator.TONE_SUP_ERROR, bt = false)
                onResult(Result.MIC_UNAVAILABLE, "")
                return@thread
            }
            s.recorder = rec
            tone(ToneGenerator.TONE_PROP_BEEP, s.bluetooth)                 // ping = speak now
            vibrate(longArrayOf(0, 45))
            rec.startRecording()
            _recording.value = true
            Log.i(TAG, "session ${s.id} start (bluetooth mic: ${s.bluetooth})")
            thread(name = "piece-capture") { captureLoop(s, rec) }
            // safety: a stop that never arrives must not leave the mic open (first test, 2026-11-11)
            thread(name = "dictation-cap") {
                Thread.sleep(MAX_RECORDING_MS)
                if (session === s && s.open) { Log.w(TAG, "session ${s.id} hit the ${MAX_RECORDING_MS / 1000} s cap"); stop(cancel = false); onAutoStop() }
            }
            thread(name = "piece-upload") { uploadLoop(s) }
        }
    }

    private fun stop(cancel: Boolean) {
        val s = session ?: return
        Log.i(TAG, "session ${s.id} ${if (cancel) "cancel" else "stop"}")
        s.cancelled = cancel
        s.open = false
        _recording.value = false
        try { s.recorder?.stop() } catch (_: Exception) {}
        tone(if (cancel) ToneGenerator.TONE_PROP_NACK else ToneGenerator.TONE_PROP_ACK, s.bluetooth)
        vibrate(longArrayOf(0, 45, 90, 45))
        thread { Thread.sleep(400); releaseHeadsetMic(s) }                    // let the ping finish on the headset
    }

    // ---------------------------------------------------------------- headset mic

    /** Bluetooth headset mic (SCO) when one is connected; true when it is routed. */
    private fun routeToHeadsetMic(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val sco = audio.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: return false
        if (!audio.setCommunicationDevice(sco)) return false
        val deadline = System.currentTimeMillis() + 2_000                       // A2DP -> HFP switch takes ~1 s
        while (System.currentTimeMillis() < deadline && audio.communicationDevice?.id != sco.id) Thread.sleep(50)
        Thread.sleep(250)
        return audio.communicationDevice?.id == sco.id
    }

    /** Repairs a system-wide mic mute left behind by anything (see start); Plenum is UID system, so it may. */
    fun unmuteMicrophone() {
        runCatching { if (audio.isMicrophoneMute) { audio.isMicrophoneMute = false; Log.w(TAG, "microphone was muted system-wide: unmuted") } }
    }

    private fun releaseHeadsetMic(s: Session) {
        if (s.bluetooth && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { audio.clearCommunicationDevice() }
    }

    // ---------------------------------------------------------------- capture + cutting (PieceDictation)

    private fun captureLoop(s: Session, rec: AudioRecord) {
        val frame = ShortArray(FRAME)
        var piece = ShortArray(MAX_PIECE_FRAMES * FRAME + FRAME)
        var len = 0
        val frameDb = FloatArray(MAX_PIECE_FRAMES + 2)
        var frames = 0
        var floorDb = -50f
        var quietRun = 0
        var seq = 0

        // never encode here: this thread must keep reading the mic (SpectreBoard 2026-11-09, lost speech)
        // a piece with no voice in it never goes to Whisper: on silence it invents text ("*crying*", "Thanks for
        // watching") that would be typed into the agent (user 2026-11-11). Same rule SpectreBoard used for the last piece.
        var pieceLoud = false
        fun cut(samples: Int) {
            if (pieceLoud) {
                s.queue.put(Piece(seq, File(s.dir, "$seq.piece"), piece.copyOf(samples)))
                seq++
            }
            pieceLoud = false
        }

        try {
            while (true) {
                val n = rec.read(frame, 0, FRAME)
                if (n <= 0) { if (!s.open) break else continue }
                System.arraycopy(frame, 0, piece, len, n)
                len += n
                val db = dbfs(frame, n)
                frameDb[frames] = db
                frames++
                floorDb = if (db < floorDb) db else floorDb + 0.02f
                quietRun = if (db < floorDb + QUIET_ABOVE_FLOOR_DB) quietRun + 1 else 0
                if (quietRun == 0 && frames > 3) pieceLoud = true    // the first frames set the noise floor
                if (frames >= MIN_PIECE_FRAMES && quietRun >= PAUSE_FRAMES) {
                    cut(len); len = 0; frames = 0; quietRun = 0
                } else if (frames >= MAX_PIECE_FRAMES) {
                    val from = frames - 5_000 / 30
                    var best = frames - 1
                    for (i in from until frames) if (frameDb[i] < frameDb[best]) best = i
                    val cutAt = (best + 1) * FRAME
                    val rest = len - cutAt
                    cut(cutAt)
                    val next = ShortArray(piece.size)
                    System.arraycopy(piece, cutAt, next, 0, rest)
                    piece = next
                    len = rest
                    val restFrames = frames - (best + 1)
                    System.arraycopy(frameDb, best + 1, frameDb, 0, restFrames)
                    frames = restFrames
                    quietRun = 0
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "capture loop error", e)
        } finally {
            try { rec.release() } catch (_: Exception) {}
        }
        if (frames >= MIN_FINAL_FRAMES) cut(len)                // cut() drops it when nothing in it was loud
        s.queue.put(Piece(-1, File("")))
    }

    private fun dbfs(buf: ShortArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        val rms = sqrt(sum / n) / Short.MAX_VALUE
        return if (rms <= 1e-6) -120f else (20 * log10(rms)).toFloat()
    }

    // ---------------------------------------------------------------- upload + send

    private fun uploadLoop(s: Session) {
        var pieces = 0
        while (true) {
            val p = s.queue.take()
            if (p.seq < 0) break
            if (s.cancelled || s.failed) continue
            if (p.pcm != null && !encodeOpus(p.pcm, p.file)) writeWav(p.pcm, p.file)
            if (!sendPiece(s.id, p)) s.failed = true else pieces++
            p.file.delete()
        }
        val (result, detail) = when {
            s.cancelled -> Result.CANCELLED to ""
            s.failed -> Result.FAILED to "comrade did not take the recording"
            pieces == 0 -> Result.EMPTY to ""
            else -> {
                val r = runRemote("/home/comrade/bin/agent-voice-reply ${RemoteCommands.shQuote(s.tmux)} ${s.id}", null)
                when (r.first) {
                    0 -> Result.SENT to r.second
                    3 -> Result.MENU_OPEN to ""
                    4 -> Result.EMPTY to ""
                    else -> Result.FAILED to "agent-voice-reply exit ${r.first}"
                }
            }
        }
        s.dir.deleteRecursively()
        session = null
        unmuteMicrophone()
        _busy.value = false
        when (result) {
            Result.SENT -> tone(ToneGenerator.TONE_PROP_PROMPT, bt = false)
            Result.CANCELLED -> Unit
            else -> { tone(ToneGenerator.TONE_SUP_ERROR, bt = false); vibrate(longArrayOf(0, 300)) }
        }
        Log.i(TAG, "session ${s.id} -> $result $detail")
        onResult(result, detail)
    }

    private fun sendPiece(id: String, p: Piece): Boolean {
        for (attempt in 0..RETRY_DELAYS_S.size) {
            val r = runRemote("/home/comrade/bin/dictate-piece $id ${p.seq}", p.file)
            if (r.first == 0) return true
            if (r.first == 2) { Log.e(TAG, "piece ${p.seq} rejected by comrade"); return true }
            if (attempt == RETRY_DELAYS_S.size) break
            Log.w(TAG, "piece ${p.seq} attempt ${attempt + 1} failed (rc=${r.first}), retrying")
            Thread.sleep(RETRY_DELAYS_S[attempt] * 1000)
        }
        return false
    }

    /** Termux's own ssh, same flags as the Remote screen; stdout/stderr to files (see PieceDictation). */
    private fun runRemote(command: String, stdin: File?): Pair<Int, String> {
        val tmp = File(ctx.cacheDir, "headset-dictation").apply { mkdirs() }
        val out = File.createTempFile("ssh", ".out", tmp)
        val err = File.createTempFile("ssh", ".err", tmp)
        try {
            val pb = ProcessBuilder(listOf(RemoteCommands.SSH) + RemoteCommands.sshBaseArgs(settings()) + listOf("--", command))
            pb.environment().clear()
            RemoteCommands.childEnv().forEach { kv -> kv.split("=", limit = 2).let { (k, v) -> pb.environment()[k] = v } }
            pb.redirectInput(stdin ?: File("/dev/null"))
            pb.redirectOutput(out)
            pb.redirectError(err)
            val proc = pb.start()
            if (!proc.waitFor(180, TimeUnit.SECONDS)) { proc.destroyForcibly(); return 255 to "" }
            val rc = proc.exitValue()
            if (rc != 0) Log.w(TAG, "ssh rc=$rc: ${err.readText().take(300)}")
            return rc to out.readText().trim()
        } catch (e: Exception) {
            Log.e(TAG, "ssh launch failed", e)
            return 255 to ""
        } finally {
            out.delete(); err.delete()
        }
    }

    // ---------------------------------------------------------------- feedback

    /** Short tone; on the headset's call channel while its mic is routed, else on the media channel. */
    private fun tone(type: Int, bt: Boolean) {
        runCatching {
            val g = ToneGenerator(if (bt) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC, 90)
            g.startTone(type, 180)
            thread { Thread.sleep(400); g.release() }
        }
    }

    private fun vibrate(pattern: LongArray) {
        runCatching { ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(pattern, -1)) }
    }

    // ---------------------------------------------------------------- encoding (PieceDictation, verbatim)

    /** Opus in Ogg via the platform encoder. False on any failure (caller falls back to WAV). */
    private fun encodeOpus(pcm: ShortArray, out: File): Boolean {
        if (pcm.isEmpty()) return false
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (v in pcm) bytes.putShort(v)
            val raw = bytes.array()
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SR, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            var track = -1
            var inPos = 0
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val deadline = System.currentTimeMillis() + 20_000
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline) throw IllegalStateException("opus encode timeout")
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        buf.clear()
                        val n = min(buf.remaining(), raw.size - inPos) and 1.inv()
                        buf.put(raw, inPos, n)
                        val ptsUs = (inPos / 2).toLong() * 1_000_000L / SR
                        inPos += n
                        if (inPos >= raw.size) {
                            codec.queueInputBuffer(i, 0, n, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ptsUs, 0)
                        }
                    }
                }
                // Drain every ready output. Waiting only once all input is queued: a 10 ms wait
                // per input buffer made a 20 s piece take ~10 s to encode.
                while (!outputDone) {
                    val o = codec.dequeueOutputBuffer(info, if (inputDone) 10_000L else 0L)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    } else if (o >= 0) {
                        val ob = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            muxer.writeSampleData(track, ob, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    } else if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break
                    }
                }
            }
            muxer.stop()
            out.length() > 0
        } catch (e: Exception) {
            Log.w(TAG, "opus encode failed, using WAV", e)
            false
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }

    private fun writeWav(pcm: ShortArray, out: File) {
        val dataLen = pcm.size * 2
        RandomAccessFile(out, "rw").use { f ->
            f.setLength(0)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + dataLen); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(SR); h.putInt(SR * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(dataLen)
            f.write(h.array())
            val b = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
            for (v in pcm) b.putShort(v)
            f.write(b.array())
        }
    }

    private companion object {
        const val TAG = "HeadsetDictation"
        const val SR = 16_000
        const val FRAME = 480                     // 30 ms
        const val MIN_PIECE_FRAMES = 20_000 / 30  // start looking for a pause after ~20 s
        const val MAX_PIECE_FRAMES = 30_000 / 30  // hard cut by 30 s (Whisper's window)
        const val PAUSE_FRAMES = 10               // 300 ms of quiet = a pause
        const val QUIET_ABOVE_FLOOR_DB = 12f
        const val MIN_FINAL_FRAMES = 15           // drop a last piece shorter than 0.45 s
        val RETRY_DELAYS_S = longArrayOf(1, 2, 4, 8)   // interactive: give up after ~15 s
        const val MAX_RECORDING_MS = 3 * 60_000L       // user-approved cap, 2026-11-11
    }
}
