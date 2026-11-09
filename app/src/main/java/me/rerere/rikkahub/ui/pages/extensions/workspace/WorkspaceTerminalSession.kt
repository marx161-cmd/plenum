package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.content.Context
import android.net.ConnectivityManager
import com.termux.terminal.LocalPtyTransport
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TerminalTransport
import me.rerere.rikkahub.ui.components.terminal.AppTerminalSessionClient
import me.rerere.rikkahub.ui.components.terminal.AppTerminalViewClient
import me.rerere.workspace.WorkspaceTerminalLaunch

internal fun createWorkspaceTerminalSession(
    transport: TerminalTransport,
    root: String,
    client: TerminalSessionClient,
): TerminalSession =
    TerminalSession(transport, 2_000, client).apply {
        mSessionName = root
    }

internal fun WorkspaceTerminalLaunch.toTransport(): TerminalTransport =
    LocalPtyTransport(executable, cwd, args.toTypedArray(), env.toTypedArray())

internal typealias WorkspaceTerminalSessionClient = AppTerminalSessionClient
internal typealias WorkspaceTerminalViewClient = AppTerminalViewClient

internal fun Context.activeDnsServers(): List<String> {
    val connectivityManager =
        getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
    val network = connectivityManager.activeNetwork ?: return emptyList()
    return connectivityManager.getLinkProperties(network)
        ?.dnsServers
        ?.mapNotNull { it.hostAddress }
        .orEmpty()
}
