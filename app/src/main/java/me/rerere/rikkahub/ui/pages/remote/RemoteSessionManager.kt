package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import com.termux.terminal.LocalPtyTransport
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TerminalTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import me.rerere.rikkahub.ui.components.terminal.AppTerminalSessionClient
import me.rerere.workspace.termux.TermuxEnvironment
import java.util.concurrent.TimeUnit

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
    private val clientFactory: () -> TerminalSessionClient = {
        AppTerminalSessionClient(
            context = requireNotNull(appContext) { "RemoteSessionManager needs a Context for the default client" },
            onTitleUpdated = {},
            onFinished = {},
        )
    },
) {
    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state.asStateFlow()

    /** A content Uri the share sheet handed over; the Remote screen uploads it once a session is attached. */
    val pendingUpload = MutableStateFlow<android.net.Uri?>(null)

    /** Attach to [sessionName]; a live session with the same name is kept, any other one is replaced. */
    fun open(sessionName: String) {
        val current = _state.value
        if (current.sessionName == sessionName && current.session != null && !current.finished) return
        current.session?.finishIfRunning()
        val client = clientFactory()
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

    /** `tmux list-sessions` on comrade through a non-PTY ssh; 15 s budget; never throws. */
    suspend fun listSessions(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val builder = ProcessBuilder(listOf(RemoteCommands.SSH) + RemoteCommands.listSessionsArgs(settings()))
                .redirectErrorStream(true)
            builder.environment().clear()
            RemoteCommands.childEnv().forEach { kv ->
                val (k, v) = kv.split("=", limit = 2)
                builder.environment()[k] = v
            }
            val process = builder.start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IllegalStateException("ssh timed out after 15 s")
            }
            RemoteCommands.parseSessionList(output, process.exitValue()).getOrThrow()
        }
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
