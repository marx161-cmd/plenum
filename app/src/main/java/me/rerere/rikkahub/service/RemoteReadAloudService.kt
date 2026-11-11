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
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.rikkahub.CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.pages.remote.ReadAloudEngine
import me.rerere.rikkahub.ui.pages.remote.RemoteSessionManager
import me.rerere.tts.controller.TtsController
import me.rerere.tts.provider.TTSManager
import org.koin.android.ext.android.inject

private const val TAG = "RemoteReadAloudService"

/**
 * tmux read-aloud (scope.md 2026-11-09). Owns the voice for the Remote screen's live session: a `mediaPlayback`
 * foreground service (NOT dataSync — Android caps that at 6 h/day) so Plenum keeps running and playing with the
 * screen off. It attaches nothing itself: the session lives in [RemoteSessionManager]; this service only
 * listens to its redraw ticks, narrates them through its own [TtsController] (Plenum's selected TTS provider,
 * i.e. comrade's Kokoro) and holds a partial wake lock while speaking. Lifetime = the `readAloud` setting.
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
    private val ttsManager: TTSManager by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: TtsController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var running: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        controller = TtsController(this, ttsManager)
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
        val controller = controller ?: return
        // provider follows the TTS settings (the plenum flavor seeds comrade's Kokoro and selects it). Set it
        // synchronously first: the launched collector only runs once this coroutine suspends, and the greeting
        // below must not hit "No TTS provider selected" (seen in logcat on the first phone test, 2026-11-09).
        controller.setProvider(settingsStore.settingsFlow.value.selectedTtsProvider())
        launchIn { settingsStore.settingsFlow.map { it.selectedTtsProvider() }.distinctUntilChanged().collect { controller.setProvider(it) } }
        launchIn { controller.isSpeaking.collect { speaking -> if (speaking) wakeLock?.acquire(WAKE_LOCK_MAX_MS) else wakeLock?.release() } }
        // other media (Spotify, YouTube, …) pauses while the voice talks and resumes after it (scope.md 2026-11-11).
        // NOT audio focus: the user's phone ignores focus on purpose (voices over music when the volume is in reach);
        // only this pocket read-aloud pauses players, through their media sessions. Held across a run of sentences.
        launchIn {
            controller.isSpeaking.collectLatest { speaking ->
                if (speaking) pauseOtherMedia() else { delay(MEDIA_RESUME_GRACE_MS); resumeOtherMedia() }
            }
        }
        launchIn { controller.error.collect { if (it != null) Log.w(TAG, "TTS: $it") } }
        launchIn { manager.state.map { it.sessionName }.distinctUntilChanged().collect { updateNotification(it) } }
        launchIn {
            ReadAloudEngine(
                ticks = manager.screenChanged,
                screenText = manager::currentScreenText,
                sessionName = { manager.state.value.sessionName },
                speak = { controller.speak(it, flush = false) },
            ).run()
        }
        controller.speak(getString(R.string.remote_read_aloud_started, manager.state.value.sessionName ?: ""), flush = true)
        settingsStore.settingsFlow.map { it.remoteTerminal.readAloud }.distinctUntilChanged().collectLatest { on ->
            if (!on) stopSelf()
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
                .filter { it.packageName != packageName && it.playbackState?.state == PlaybackState.STATE_PLAYING }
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

    private fun me.rerere.rikkahub.data.datastore.Settings.selectedTtsProvider() =
        ttsProviders.firstOrNull { it.id == selectedTTSProviderId }

    private fun enterForeground(): Boolean = try {
        val notification = buildNotification(manager.state.value.sessionName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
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
        scope.cancel()
        resumeOtherMedia()
        runCatching { controller?.dispose() }
        controller = null
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }
}
