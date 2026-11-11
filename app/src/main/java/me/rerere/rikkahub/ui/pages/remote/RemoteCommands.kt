package me.rerere.rikkahub.ui.pages.remote

import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import me.rerere.workspace.termux.TermuxEnvironment

/**
 * Pure builders for the ssh/tmux invocations of the Remote screen. The app shares Termux's UID, so it runs
 * Termux's own ssh binary with Termux's HOME (known_hosts) and PATH. Tailscale SSH on comrade needs no key
 * but rejects Termux's default login name, hence the explicit `-l`.
 */
object RemoteCommands {
    private val termux = TermuxEnvironment()
    val SSH: String = "${termux.prefix}/bin/ssh"
    val SCP: String = "${termux.prefix}/bin/scp"

    fun sshBaseArgs(s: RemoteTerminalSettings): List<String> = listOf(
        "-o", "StrictHostKeyChecking=accept-new",
        "-o", "ConnectTimeout=10",
        "-o", "ServerAliveInterval=15",
        "-o", "BatchMode=yes",
        "-l", s.user,
        s.host,
    )

    /**
     * ssh joins everything after the host into ONE string and the remote login shell re-splits it, so the
     * remote command is always passed pre-quoted as a single argument (`tmux -F #S` would otherwise lose
     * the `#S` to a bash comment, `stat -c %s %F` would treat `%F` as a file name).
     */
    fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** Quote a remote path but keep a leading `~/` unquoted so the remote shell still expands it. */
    fun quoteRemotePath(path: String): String =
        if (path.startsWith("~/")) "~/" + shQuote(path.removePrefix("~/")) else shQuote(path)

    /** Attach to (or create) the tmux session; `-tt` forces a PTY so the TUI runs; `-u` = UTF-8 regardless of the remote locale. */
    fun attachArgs(s: RemoteTerminalSettings, session: String): List<String> =
        listOf("-tt") + sshBaseArgs(s) + listOf("--", "tmux -u new-session -A -s ${shQuote(session)}")

    /** tmux read-aloud feed (scope.md 2026-11-11): comrade follows the agent transcript and streams Kokoro clips. */
    fun voiceFeedArgs(s: RemoteTerminalSettings, session: String): List<String> =
        sshBaseArgs(s) + listOf("--", "/home/comrade/bin/agent-voice-feed ${shQuote(session)}")

    fun listSessionsArgs(s: RemoteTerminalSettings): List<String> =
        sshBaseArgs(s) + listOf("--", "tmux list-sessions -F '#S'")

    /** tmux's own history of the pane (3000 lines, wrapped lines joined) - the TUI runs on the alternate screen, so the local scrollback is one screen only. */
    fun capturePaneArgs(s: RemoteTerminalSettings, session: String): List<String> =
        sshBaseArgs(s) + listOf("--", "tmux capture-pane -p -J -S -3000 -t ${shQuote(session)}")

    /** Sessions that are services, not chats (2026-11-09): `opencode-serve` is the opencode server itself. */
    val HIDDEN_SESSIONS = setOf("opencode-serve")

    /** `tmux list-sessions -F '#S'` output -> names; "no server running" is an empty list, anything else failed. */
    fun parseSessionList(output: String, exitCode: Int): Result<List<String>> {
        if (exitCode == 0) return Result.success(
            output.lines().map { it.trim() }.filter { it.isNotEmpty() && it !in HIDDEN_SESSIONS }
        )
        if (output.contains("no server running") || output.contains("no sessions")) return Result.success(emptyList())
        return Result.failure(IllegalStateException(output.trim().ifEmpty { "ssh exited with code $exitCode" }))
    }

    /** Child environment for ssh/scp: Termux's HOME, PATH, TMPDIR, LANG, TERM as `KEY=VALUE`. */
    fun childEnv(): Array<String> = termux.env().map { (k, v) -> "$k=$v" }.toTypedArray()
}
