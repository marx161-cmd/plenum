package me.rerere.rikkahub.ui.pages.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.terminal.AppTerminalSessionClient
import me.rerere.rikkahub.ui.components.terminal.TerminalPane
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import org.koin.androidx.compose.koinViewModel

private const val DEFAULT_SESSION = "claude"

/** comrade's tmux sessions in an embedded terminal (Termux ssh). The terminal is the truth; no chat UI here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotePage(vm: RemoteVM = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var showSessions by remember { mutableStateOf(false) }
    var showConnection by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (state.session == null) vm.open(settings.lastSession ?: DEFAULT_SESSION)
    }

    RikkahubTheme(colorMode = ColorMode.DARK) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(state.sessionName ?: stringResource(R.string.remote_title)) },
                    navigationIcon = { BackButton() },
                    actions = {
                        IconButton(onClick = { showSessions = true; vm.refreshSessions() }) {
                            Icon(HugeIcons.CloudServer, stringResource(R.string.remote_sessions))
                        }
                        IconButton(onClick = { showConnection = true }) {
                            Icon(HugeIcons.Settings03, stringResource(R.string.remote_connection))
                        }
                        if (state.session != null) {
                            IconButton(onClick = { vm.close() }) {
                                Icon(HugeIcons.Cancel01, stringResource(R.string.remote_disconnect))
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            val session = state.session
            val client = state.client as? AppTerminalSessionClient
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (session != null && client != null) {
                    TerminalPane(
                        session = session,
                        client = client,
                        finished = state.finished,
                        finishedText = state.exitDescription ?: stringResource(R.string.remote_exited),
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (state.finished) {
                        Button(
                            onClick = { vm.reconnect() },
                            modifier = Modifier.align(Alignment.Center),
                        ) { Text(stringResource(R.string.remote_reconnect)) }
                    }
                } else {
                    Button(
                        onClick = { vm.open(settings.lastSession ?: DEFAULT_SESSION) },
                        modifier = Modifier.align(Alignment.Center),
                    ) { Text(stringResource(R.string.remote_connect, settings.lastSession ?: DEFAULT_SESSION)) }
                }
            }
        }

        if (showSessions) {
            SessionsSheet(
                vm = vm,
                current = state.sessionName,
                onPick = { name ->
                    showSessions = false
                    vm.open(name)
                },
                onDismiss = { showSessions = false },
            )
        }
        if (showConnection) {
            ConnectionSheet(
                host = settings.host,
                user = settings.user,
                dropDir = settings.dropDir,
                onSave = { h, u, d ->
                    vm.saveConnection(h, u, d)
                    showConnection = false
                },
                onDismiss = { showConnection = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionsSheet(
    vm: RemoteVM,
    current: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val result by vm.sessions.collectAsStateWithLifecycle()
    val listing by vm.listing.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.remote_sessions), style = MaterialTheme.typography.titleMedium)
            when {
                listing && result == null -> CircularProgressIndicator(modifier = Modifier.padding(8.dp))
                result?.isFailure == true -> Text(
                    stringResource(R.string.remote_list_failed, result?.exceptionOrNull()?.message ?: "?"),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                result?.getOrNull()?.isEmpty() == true -> Text(stringResource(R.string.remote_no_sessions))
                else -> {
                    // Claude Code and opencode first, then the rest in tmux order
                    val names = result?.getOrNull().orEmpty()
                    val ordered = names.filter { it == "claude" || it == "opencode" } + names.filterNot { it == "claude" || it == "opencode" }
                    LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(ordered) { name ->
                            ListItem(
                                headlineContent = { Text(name) },
                                supportingContent = if (name == current) ({ Text("attached") }) else null,
                                modifier = Modifier.fillMaxWidth(),
                                trailingContent = { TextButton(onClick = { onPick(name) }) { Text("→") } },
                            )
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text(stringResource(R.string.remote_new_session)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onPick(newName) }, enabled = newName.isNotBlank()) { Text("→") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionSheet(
    host: String,
    user: String,
    dropDir: String,
    onSave: (host: String, user: String, dropDir: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var h by remember { mutableStateOf(host) }
    var u by remember { mutableStateOf(user) }
    var d by remember { mutableStateOf(dropDir) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.remote_connection), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(value = h, onValueChange = { h = it }, label = { Text(stringResource(R.string.remote_host)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = u, onValueChange = { u = it }, label = { Text(stringResource(R.string.remote_user)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = d, onValueChange = { d = it }, label = { Text(stringResource(R.string.remote_drop_dir)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { onSave(h, u, d) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_save)) }
        }
    }
}
