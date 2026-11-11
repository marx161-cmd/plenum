package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FileUtils
import me.rerere.rikkahub.ui.components.terminal.writeText
import java.io.File
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.service.RemoteReadAloudService

class RemoteVM(
    private val manager: RemoteSessionManager,
    private val settingsStore: SettingsStore,
) : ViewModel() {
    val state: StateFlow<RemoteState> = manager.state

    /** One tick per terminal redraw of the open session. */
    val screenChanged = manager.screenChanged

    val settings: StateFlow<RemoteTerminalSettings> = settingsStore.settingsFlow
        .map { it.remoteTerminal }
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsStore.settingsFlow.value.remoteTerminal)

    private val _sessions = MutableStateFlow<Result<List<String>>?>(null)
    val sessions: StateFlow<Result<List<String>>?> = _sessions.asStateFlow()

    private val _listing = MutableStateFlow(false)
    val listing: StateFlow<Boolean> = _listing.asStateFlow()

    fun refreshSessions() {
        viewModelScope.launch {
            _listing.value = true
            _sessions.value = manager.listSessions()
            _listing.value = false
        }
    }

    fun open(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        manager.open(trimmed)
        viewModelScope.launch {
            settingsStore.update { it.copy(remoteTerminal = it.remoteTerminal.copy(lastSession = trimmed)) }
        }
    }

    /** One-line user messages (toasts) from background work. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val pendingUpload: StateFlow<Uri?> = manager.pendingUpload

    fun consumePendingUpload(context: Context) {
        val uri = manager.pendingUpload.value ?: return
        manager.pendingUpload.value = null
        sendFile(context, uri)
    }

    /**
     * Copy the picked/shared file to a temp file, scp it into comrade's drop folder and type its path at the
     * terminal cursor. Errors become one toast line; nothing is retried.
     */
    fun sendFile(context: Context, uri: Uri) {
        val session = manager.state.value.session
        if (session == null || manager.state.value.finished) {
            _messages.tryEmit(context.getString(R.string.remote_send_needs_session))
            return
        }
        viewModelScope.launch {
            val s = settings.value
            val name = RemoteFileTransfer.safeRemoteName(
                FileUtils.getFileNameFromUri(context, uri),
                FileUtils.getFileMimeType(context, uri),
            )
            _messages.emit(context.getString(R.string.remote_sending, name))
            val tmpDir = File(context.cacheDir, "remote-upload").also { it.mkdirs() }
            val tmp = File(tmpDir, name)
            try {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                            ?: error("cannot open $uri")
                    }
                }
                if (copied.isFailure) {
                    _messages.emit(context.getString(R.string.remote_send_failed, copied.exceptionOrNull()?.message ?: "?"))
                    return@launch
                }
                val mkdir = RemoteFileTransfer.run(RemoteCommands.SSH, RemoteFileTransfer.mkdirArgs(s, s.dropDir), 30_000)
                if (!mkdir.ok) {
                    _messages.emit(context.getString(R.string.remote_send_failed, mkdir.error))
                    return@launch
                }
                val scp = RemoteFileTransfer.run(RemoteCommands.SCP, RemoteFileTransfer.uploadArgs(s, tmp.path, name, s.dropDir))
                if (!scp.ok) {
                    _messages.emit(context.getString(R.string.remote_send_failed, scp.error))
                    return@launch
                }
                session.writeText(RemoteFileTransfer.remoteDropPath(s.dropDir, name))
                _messages.emit(context.getString(R.string.remote_sent))
            } finally {
                tmp.delete()
            }
        }
    }

    private val _viewing = MutableStateFlow<File?>(null)
    val viewing: StateFlow<File?> = _viewing.asStateFlow()

    fun clearViewing() { _viewing.value = null }

    /** A path tapped in the terminal: fetch it from comrade (64 MB cap) and show it. */
    fun fetch(context: Context, remotePath: String) {
        viewModelScope.launch {
            _messages.emit(context.getString(R.string.remote_fetching, remotePath.substringAfterLast('/')))
            RemoteFileTransfer.download(settings.value, remotePath, context.cacheDir)
                .onSuccess { _viewing.value = it }
                .onFailure { _messages.emit(context.getString(R.string.remote_fetch_failed, it.message ?: "?")) }
        }
    }

    /** Copy a fetched file into Download/Plenum through MediaStore (Android 10+). */
    fun saveToDownloads(context: Context, file: File) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) error("needs Android 10+")
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, FileUtils.guessMimeType(file, file.name))
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/Plenum")
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore refused")
                    resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("cannot write")
                    file.name
                }
            }
            result.onSuccess { _messages.emit(context.getString(R.string.remote_saved_to_downloads, it)) }
                .onFailure { _messages.emit(context.getString(R.string.remote_save_failed, it.message ?: "?")) }
        }
    }

    /** Text to segment for COPY/peek: tmux's own history (the TUI's alternate screen has no local scrollback), local screen as fallback. */
    suspend fun transcriptForCopy(local: () -> String): String = manager.captureTranscript() ?: local()

    fun setComposeBar(enabled: Boolean) {
        viewModelScope.launch { settingsStore.update { it.copy(remoteTerminal = it.remoteTerminal.copy(composeBar = enabled)) } }
    }

    /** tmux read-aloud toggle: persisted, then the mediaPlayback service is started/stopped (it watches the setting too). */
    fun setReadAloud(context: Context, enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.update { it.copy(remoteTerminal = it.remoteTerminal.copy(readAloud = enabled)) }
            if (enabled) RemoteReadAloudService.start(context) else RemoteReadAloudService.stop(context)
        }
    }

    fun reconnect() = manager.reconnect()

    fun close() = manager.close()

    fun saveConnection(host: String, user: String, dropDir: String) {
        viewModelScope.launch {
            settingsStore.update {
                it.copy(
                    remoteTerminal = it.remoteTerminal.copy(
                        host = host.trim().ifEmpty { RemoteTerminalSettings().host },
                        user = user.trim().ifEmpty { RemoteTerminalSettings().user },
                        dropDir = dropDir.trim().ifEmpty { RemoteTerminalSettings().dropDir },
                    ),
                )
            }
        }
    }
}
