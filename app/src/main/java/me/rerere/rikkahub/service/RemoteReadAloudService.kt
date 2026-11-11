package me.rerere.rikkahub.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.rikkahub.CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.pages.remote.ClipKind
import me.rerere.rikkahub.ui.pages.remote.HeadsetDictation
import me.rerere.rikkahub.ui.pages.remote.TorchTrigger
import me.rerere.rikkahub.ui.pages.remote.RemoteCommands
import me.rerere.rikkahub.ui.pages.remote.VoiceClip
import me.rerere.rikkahub.ui.pages.remote.VoiceFeedReader
import me.rerere.rikkahub.ui.pages.remote.RemoteSessionManager
import me.rerere.tts.controller.AudioPlayer
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.TTSResponse
import org.koin.android.ext.android.inject

private const val TAG = "RemoteReadAloudService"

/**
 * tmux read-aloud. Since scope.md 2026-11-11 "comrade speaks, the phone only plays": comrade's
 * `~/bin/agent-voice-feed <session>` follows the agent's own transcript (Claude Code / opencode), synthesizes every
 * new step with Kokoro and streams the clips over ONE ssh; this `mediaPlayback` foreground service plays them in
 * order with the screen off, pauses other media while talking, and holds a wake lock. No fallback: when comrade
 * reports a stop (unknown format, agent gone) or the connection drops, the reason is spoken, shown in a
 * notification, and read-aloud turns off. Lifetime = the `readAloud` setting; switching tmux session restarts the feed.
 */
class RemoteReadAloudService : Service() {
    companion object {
        private const val ACTION_START = "me.rerere.rikkahub.action.READ_ALOUD_START"
        private const val ACTION_STOP = "me.rerere.rikkahub.action.READ_ALOUD_STOP"
        const val NOTIFICATION_ID = 2006
        private const val WAKE_LOCK_MAX_MS = 10 * 60 * 1000L
        /** Media stays paused this long after the last sentence, so back-to-back steps do not resume/pause it. */
        private const val MEDIA_RESUME_GRACE_MS = 1_500L

        fun start(context: Context) {
            val intent = Intent(context, RemoteReadAloudService::class.java).setAction(ACTION_START)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.e(TAG, "Unable to start read-aloud service", it) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, RemoteReadAloudService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
                .onFailure { Log.e(TAG, "Unable to stop read-aloud service", it) }
        }
    }

    private val manager: RemoteSessionManager by inject()
    private val settingsStore: SettingsStore by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: AudioPlayer? = null
    private val speaking = MutableStateFlow(false)
    private val torch by lazy { TorchTrigger(this) { onTorch(it) } }

    /** Flashlight = dictation into the read tmux session (scope.md 2026-11-12). */
    private val dictation by lazy {
        HeadsetDictation(this, { settingsStore.settingsFlow.value.remoteTerminal }, onAutoStop = { torch.lightOff() }) { result, detail ->
            val text = when (result) {
                HeadsetDictation.Result.SENT, HeadsetDictation.Result.CANCELLED -> null
                HeadsetDictation.Result.EMPTY -> getString(R.string.remote_dictation_empty)
                HeadsetDictation.Result.MENU_OPEN -> getString(R.string.remote_dictation_menu_open)
                HeadsetDictation.Result.MIC_UNAVAILABLE -> getString(R.string.remote_dictation_no_mic)
                HeadsetDictation.Result.FAILED -> getString(R.string.remote_dictation_failed, detail)
            }
            text?.let { notifyStop(getString(R.string.remote_dictation_title), it) }
        }
    }
    private var wakeLock: PowerManager.WakeLock? = null
    private var running: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        player = AudioPlayer(this)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plenum:readaloud")
            .apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch { settingsStore.update { it.copy(remoteTerminal = it.remoteTerminal.copy(readAloud = false)) } }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!enterForeground()) return START_NOT_STICKY
        if (running == null) running = scope.launch { runUntilToggledOff() }
        return START_STICKY
    }

    private suspend fun runUntilToggledOff() {
        // flashlight on (long-press power, screen off too) starts a dictation, flashlight off sends it (scope.md 2026-11-12)
        torch.start(Handler(Looper.getMainLooper()))
        dictation.unmuteMicrophone()
        val talking = combine(speaking, dictation.busy) { a, b -> a || b }
        launchIn { talking.collect { on -> if (on) wakeLock?.acquire(WAKE_LOCK_MAX_MS) else wakeLock?.release() } }
        // recording with the screen off needs the microphone FGS type on top of mediaPlayback
        launchIn { dictation.recording.collect { rec -> enterForeground(microphone = rec) } }
        // other media (Spotify, YouTube, …) pauses while the voice talks and resumes after it (scope.md 2026-11-11).
        // NOT audio focus: the user's phone ignores focus on purpose (voices over music when the volume is in reach);
        // only this pocket read-aloud pauses players, through their media sessions. Held across a run of clips.
        launchIn {
            talking.collectLatest { on ->
                if (on) pauseOtherMedia() else { delay(MEDIA_RESUME_GRACE_MS); resumeOtherMedia() }
            }
        }
        launchIn {
            manager.state.map { it.sessionName }.distinctUntilChanged().collectLatest { name ->
                updateNotification(name)
                if (name != null) followFeed(name)
            }
        }
        settingsStore.settingsFlow.map { it.remoteTerminal.readAloud }.distinctUntilChanged().collectLatest { on ->
            if (!on) stopSelf()
        }
    }

    /** Runs comrade's feed for [session] and plays its clips until it ends; returns only when cancelled or stopped. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun followFeed(session: String): Unit = coroutineScope {
        val process = withContext(Dispatchers.IO) {
            runCatching {
                val builder = ProcessBuilder(listOf(RemoteCommands.SSH) + RemoteCommands.voiceFeedArgs(settingsStore.settingsFlow.value.remoteTerminal, session))
                builder.environment().clear()
                RemoteCommands.childEnv().forEach { kv -> kv.split("=", limit = 2).let { (k, v) -> builder.environment()[k] = v } }
                builder.start()   // stdin stays open: comrade's feed exits when it sees EOF there (ssh gone)
            }.getOrNull()
        }
        if (process == null) {
            endReadAloud(getString(R.string.remote_read_aloud_cannot_start))
            return@coroutineScope
        }
        val stderr = StringBuffer()
        launch(Dispatchers.IO) {
            runCatching { process.errorStream.bufferedReader().forEachLine { if (stderr.length < 4_000) stderr.append(it).append('\n') } }
        }
        val clips = Channel<VoiceClip>(Channel.UNLIMITED)
        launch(Dispatchers.IO) {
            var lost: VoiceClip? = null
            val end: VoiceClip? = try {
                val reader = VoiceFeedReader(process.inputStream)
                var stop: VoiceClip? = null
                while (stop == null) {
                    val clip = reader.next() ?: break
                    when (clip.kind) {
                        ClipKind.LOST -> lost = clip
                        ClipKind.SAY -> clips.send(clip)
                        ClipKind.STOP -> stop = clip
                    }
                }
                stop
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "feed read failed", e)
                null
            }
            // comrade's own stop clip, or the connection dropped: comrade's pre-made "connection lost" clip
            val reason = stderr.lineSequence().lastOrNull { it.isNotBlank() }
            clips.send(end ?: VoiceClip(ClipKind.LOST, listOfNotNull(lost?.text ?: getString(R.string.remote_read_aloud_lost), reason).joinToString("\n"), lost?.audio ?: ByteArray(0)))
            clips.close()
        }
        try {
            for (clip in clips) {
                dictation.recording.first { !it }          // never talk over the user's dictation
                speaking.value = true
                if (clip.audio.isNotEmpty()) {
                    runCatching { player?.play(TTSResponse(clip.audio, AudioFormat.MP3)) }
                        .onFailure { if (it is CancellationException) throw it; Log.w(TAG, "clip playback failed", it) }
                }
                if (clip.kind != ClipKind.SAY) {
                    endReadAloud(clip.text)
                    break
                }
                if (clips.isEmpty) speaking.value = false
            }
        } finally {
            speaking.value = false
            process.destroy()
            coroutineContext.cancelChildren()
        }
    }

    /** No fallback (scope.md 2026-11-11): say why in a notification and turn read-aloud off. */
    private fun endReadAloud(reason: String) {
        Log.w(TAG, "read-aloud ended: $reason")
        notifyStop(getString(R.string.remote_read_aloud_stopped), reason)
        scope.launch { settingsStore.update { it.copy(remoteTerminal = it.remoteTerminal.copy(readAloud = false)) } }
    }

    private fun onTorch(on: Boolean) {
        val session = manager.state.value.sessionName ?: return
        val recording = dictation.recording.value
        if (on && !recording) dictation.toggle(session)       // start
        if (!on && recording) dictation.toggle(session)       // stop and send
    }

    private fun notifyStop(title: String, reason: String) {
        runCatching {
            ContextCompat.getSystemService(this, android.app.NotificationManager::class.java)?.notify(
                NOTIFICATION_ID + 2,
                NotificationCompat.Builder(this, CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_rikkahub)
                    .setContentTitle(title)
                    .setContentText(reason)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                    .setContentIntent(launchPendingIntent())
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    private fun launchIn(block: suspend () -> Unit) { scope.launch { block() } }

    /** Players this service paused (by session token), resumed when the voice is done. */
    private val pausedByUs = mutableListOf<MediaController>()

    /** Plenum is platform-signed (UID system) and holds MEDIA_CONTENT_CONTROL, so it sees every app's session. */
    private fun pauseOtherMedia() {
        if (pausedByUs.isNotEmpty()) return
        runCatching {
            val msm = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            msm.getActiveSessions(null)
                // Float player's "comrade" card remote-controls the DESKTOP's player (MPRIS): never pause that one —
                // only audio playing on the phone (user 2026-11-12)
                .filter { it.packageName != packageName && it.tag != "comrade" && it.playbackState?.state == PlaybackState.STATE_PLAYING }
                .forEach { it.transportControls.pause(); pausedByUs += it }
        }.onFailure { Log.w(TAG, "pausing other media failed", it) }
    }

    private fun resumeOtherMedia() {
        pausedByUs.forEach { c ->
            // only resume what is still paused (the user may have stopped or switched it meanwhile)
            if (c.playbackState?.state == PlaybackState.STATE_PAUSED) runCatching { c.transportControls.play() }
        }
        pausedByUs.clear()
    }

    private fun enterForeground(microphone: Boolean = false): Boolean = try {
        val notification = buildNotification(manager.state.value.sessionName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                (if (microphone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Failed to enter foreground", e)
        stopSelf()
        false
    }

    private fun updateNotification(sessionName: String?) {
        runCatching { ContextCompat.getSystemService(this, android.app.NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(sessionName)) }
    }

    private fun buildNotification(sessionName: String?) =
        NotificationCompat.Builder(this, CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle(getString(R.string.remote_read_aloud))
            .setContentText(getString(R.string.remote_read_aloud_reading, sessionName ?: "…"))
            .setContentIntent(launchPendingIntent())
            .addAction(0, getString(R.string.remote_read_aloud_stop), stopPendingIntent())
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun stopPendingIntent(): PendingIntent = PendingIntent.getService(
        this, NOTIFICATION_ID,
        Intent(this, RemoteReadAloudService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun launchPendingIntent(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, NOTIFICATION_ID + 1, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onDestroy() {
        torch.stop()
        dictation.cancel()
        scope.cancel()
        resumeOtherMedia()
        runCatching { player?.release() }
        player = null
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }
}
