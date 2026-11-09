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

    /** Attach to (or create) the tmux session; `-tt` forces a PTY so the TUI runs. */
    fun attachArgs(s: RemoteTerminalSettings, session: String): List<String> =
        listOf("-tt") + sshBaseArgs(s) + listOf("--", "tmux", "new-session", "-A", "-s", session)

    fun listSessionsArgs(s: RemoteTerminalSettings): List<String> =
        sshBaseArgs(s) + listOf("--", "tmux", "list-sessions", "-F", "#S")

    /** `tmux list-sessions -F '#S'` output -> names; "no server running" is an empty list, anything else failed. */
    fun parseSessionList(output: String, exitCode: Int): Result<List<String>> {
        if (exitCode == 0) return Result.success(output.lines().map { it.trim() }.filter { it.isNotEmpty() })
        if (output.contains("no server running") || output.contains("no sessions")) return Result.success(emptyList())
        return Result.failure(IllegalStateException(output.trim().ifEmpty { "ssh exited with code $exitCode" }))
    }

    /** Child environment for ssh/scp: Termux's HOME, PATH, TMPDIR, LANG, TERM as `KEY=VALUE`. */
    fun childEnv(): Array<String> = termux.env().map { (k, v) -> "$k=$v" }.toTypedArray()
}
