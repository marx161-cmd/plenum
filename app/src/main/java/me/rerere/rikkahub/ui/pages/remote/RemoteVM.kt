package me.rerere.rikkahub.ui.pages.remote

import androidx.lifecycle.ViewModel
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

class RemoteVM(
    private val manager: RemoteSessionManager,
    private val settingsStore: SettingsStore,
) : ViewModel() {
    val state: StateFlow<RemoteState> = manager.state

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
