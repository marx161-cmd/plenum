package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.util.Log

/**
 * Dictation trigger (scope.md 2026-11-12): the flashlight. crDroid toggles it with a long press on the power button,
 * screen off included, so the light doubles as a "recording" indicator. Torch callbacks are public API and need no
 * permission. The first report per camera after registering is the current state, not a user action, and is skipped.
 */
class TorchTrigger(context: Context, private val onTorch: (on: Boolean) -> Unit) {
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val seen = HashSet<String>()
    private var torchCamera: String? = null

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (seen.add(cameraId)) return                       // initial state on register
            if (enabled) torchCamera = cameraId
            runCatching { onTorch(enabled) }.onFailure { Log.e(TAG, "torch handler failed", it) }
        }
    }

    fun start(handler: Handler) = runCatching { cameras.registerTorchCallback(callback, handler) }
        .onFailure { Log.e(TAG, "register failed", it) }

    fun stop() { runCatching { cameras.unregisterTorchCallback(callback) } }

    /** Switch the light off (the 3-minute cap ended the recording, so the indicator must go too). */
    fun lightOff() { torchCamera?.let { id -> runCatching { cameras.setTorchMode(id, false) } } }

    private companion object { const val TAG = "TorchTrigger" }
}
