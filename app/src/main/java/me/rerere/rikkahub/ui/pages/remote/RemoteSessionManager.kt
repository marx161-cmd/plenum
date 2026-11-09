package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import com.termux.terminal.LocalPtyTransport
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TerminalTransport
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import me.rerere.rikkahub.ui.components.terminal.AppTerminalSessionClient
import me.rerere.workspace.termux.TermuxEnvironment

data class RemoteState(
    val sessionName: String? = null,
    val session: TerminalSession? = null,
    val client: TerminalSessionClient? = null,
    val finished: Boolean = false,
    val exitDescription: String? = null,
)

/**
 * Owns the one live Remote terminal session (ssh -> tmux attach) so it survives navigation: leaving the
 * screen keeps the TUI running, coming back re-attaches the same [TerminalSession]. Koin singleton.
 * The transport only starts once a TerminalView attaches (termux initialises the emulator on first size).
 */
class RemoteSessionManager(
    private val settings: () -> RemoteTerminalSettings,
    appContext: Context? = null,
    private val transportFactory: (args: List<String>, env: Array<String>) -> TerminalTransport = { args, env ->
        LocalPtyTransport(RemoteCommands.SSH, TermuxEnvironment().home, args.toTypedArray(), env)
    },
    private val clientFactory: (onTextChanged: (TerminalSession) -> Unit) -> TerminalSessionClient = { onTextChanged ->
        AppTerminalSessionClient(
            context = requireNotNull(appContext) { "RemoteSessionManager needs a Context for the default client" },
            onTitleUpdated = {},
            onFinished = {},
            onTextChanged = onTextChanged,
        )
    },
) {
    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state.asStateFlow()

    /**
     * One tick per redraw of the CURRENT session (ticks from a replaced/dead session are dropped). Read-aloud
     * debounces this and reads [currentScreenText]. replay = 1 so a listener that starts late reads the screen once.
     */
    private val _screenChanged = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val screenChanged: SharedFlow<Unit> = _screenChanged.asSharedFlow()

    /** The visible screen (the TUIs run on the alternate screen, so there is no local scrollback); null before the emulator exists. */
    fun currentScreenText(): String? = _state.value.session?.emulator?.screen?.transcriptText

    /** A content Uri the share sheet handed over; the Remote screen uploads it once a session is attached. */
    val pendingUpload = MutableStateFlow<android.net.Uri?>(null)

    /** Attach to [sessionName]; a live session with the same name is kept, any other one is replaced. */
    fun open(sessionName: String) {
        val current = _state.value
        if (current.sessionName == sessionName && current.session != null && !current.finished) return
        current.session?.finishIfRunning()
        val client = clientFactory { changed -> if (_state.value.session === changed) _screenChanged.tryEmit(Unit) }
        val transport = watchExit(transportFactory(RemoteCommands.attachArgs(settings(), sessionName), RemoteCommands.childEnv()), client)
        val session = TerminalSession(transport, TRANSCRIPT_ROWS, client).apply { mSessionName = sessionName }
        _state.value = RemoteState(sessionName = sessionName, session = session, client = client)
    }

    /** Same session name again after the connection dropped. */
    fun reconnect() {
        val name = _state.value.sessionName ?: return
        _state.update { it.copy(finished = true) }
        open(name)
    }

    fun close() {
        _state.value.session?.finishIfRunning()
        _state.value = RemoteState()
    }

    /** `tmux list-sessions` on comrade through a non-PTY ssh; 15 s budget (kills a hung ssh); never throws. */
    suspend fun listSessions(): Result<List<String>> {
        val out = RemoteFileTransfer.run(RemoteCommands.SSH, RemoteCommands.listSessionsArgs(settings()), 15_000)
        return if (out.ok) RemoteCommands.parseSessionList(out.stdout, 0)
        else RemoteCommands.parseSessionList(out.stdout + out.stderr, out.exitCode)
    }

    /** tmux's own pane history for copy/peek; null when comrade cannot be reached. */
    suspend fun captureTranscript(): String? {
        val name = _state.value.sessionName ?: return null
        val out = RemoteFileTransfer.run(RemoteCommands.SSH, RemoteCommands.capturePaneArgs(settings(), name), 15_000)
        return if (out.ok) out.stdout else null
    }

    /** The session reports its end only to its client; mirror it into the state flow via the transport's exit. */
    private fun watchExit(transport: TerminalTransport, client: TerminalSessionClient): TerminalTransport =
        object : TerminalTransport by transport {
            override fun waitFor(): Int {
                val status = transport.waitFor()
                _state.update { st ->
                    if (st.client === client) st.copy(finished = true, exitDescription = transport.describeExit(status)) else st
                }
                return status
            }
        }

    private companion object {
        const val TRANSCRIPT_ROWS = 4_000
    }
}
