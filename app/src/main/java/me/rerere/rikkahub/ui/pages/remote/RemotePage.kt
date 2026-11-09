package me.rerere.rikkahub.ui.pages.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.graphics.Color
import me.rerere.hugeicons.stroke.Menu01
import me.rerere.rikkahub.ui.components.terminal.TerminalModifierState
import me.rerere.rikkahub.ui.components.terminal.writeText
import android.content.ClipData
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import com.termux.terminal.TerminalSession
import kotlinx.coroutines.launch
import me.rerere.rikkahub.ui.components.richtext.MaterialMarkdown
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType

/** Everything currently in the scrollback plus the screen, soft-wrapped lines joined. */
private fun TerminalSession.transcript(): String = emulator?.screen?.transcriptTextWithFullLinesJoined ?: ""

private const val DEFAULT_SESSION = "claude"

/** comrade's tmux sessions in an embedded terminal (Termux ssh). The terminal is the truth; no chat UI here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotePage(vm: RemoteVM = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var showSessions by remember { mutableStateOf(false) }
    var showConnection by remember { mutableStateOf(false) }
    var peekText by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    fun copyOutputs(session: TerminalSession, n: Int) {
        val text = lastOutputs(session.transcript(), n)
        if (text.isBlank()) {
            toaster.show(context.getString(R.string.remote_nothing_to_copy), type = ToastType.Info)
            return
        }
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("remote", text)))
            toaster.show(context.getString(R.string.remote_copied, text.length), type = ToastType.Success)
        }
    }

    fun pasteClipboard(session: TerminalSession) {
        scope.launch {
            val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            if (text.isNullOrEmpty()) {
                toaster.show(context.getString(R.string.remote_clipboard_empty), type = ToastType.Info)
            } else {
                val bytes = bracketedPaste(text)
                session.write(bytes, 0, bytes.size)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (state.session == null) vm.open(settings.lastSession ?: DEFAULT_SESSION)
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.sendFile(context, it) }
    }
    LaunchedEffect(Unit) {
        vm.messages.collect { toaster.show(it, type = ToastType.Info) }
    }
    val pendingUpload by vm.pendingUpload.collectAsStateWithLifecycle()
    LaunchedEffect(pendingUpload, state.session, state.finished) {
        if (pendingUpload != null && state.session != null && !state.finished) vm.consumePendingUpload(context)
    }
    val modifiers = remember(state.session) { TerminalModifierState() }

    RikkahubTheme(colorMode = ColorMode.DARK) {
        // Buttons live in a shelf pulled in from the left screen edge, so the terminal keeps the full height
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            scrimColor = Color.Black.copy(alpha = 0.25f),
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.width(236.dp)) {
                    state.session?.let { session ->
                        RemoteShelf(
                            modifiers = modifiers,
                            onSendText = { session.writeText(it) },
                            onCopyLast = { copyOutputs(session, 1) },
                            onCopyLast5 = { copyOutputs(session, 5) },
                            onPaste = { pasteClipboard(session) },
                            onSendFile = {
                                scope.launch { drawerState.close() }
                                pickFile.launch(arrayOf("*/*"))
                            },
                            onPeek = {
                                val text = lastOutputs(session.transcript(), 1)
                                if (text.isBlank()) toaster.show(context.getString(R.string.remote_nothing_to_copy), type = ToastType.Info)
                                else peekText = text
                            },
                        )
                    }
                }
            },
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(state.sessionName ?: stringResource(R.string.remote_title)) },
                        navigationIcon = { BackButton() },
                        actions = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(HugeIcons.Menu01, stringResource(R.string.remote_shelf))
                            }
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
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        // make room for the soft keyboard at its final height (same as the workspace terminal)
                        .windowInsetsPadding(WindowInsets.imeAnimationTarget),
                ) {
                    if (session != null && client != null) {
                        TerminalPane(
                            session = session,
                            client = client,
                            finished = state.finished,
                            finishedText = state.exitDescription ?: stringResource(R.string.remote_exited),
                            modifier = Modifier.fillMaxSize(),
                            modifiers = modifiers,
                            extraKeys = { _, _ -> },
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
        peekText?.let { text ->
            ModalBottomSheet(onDismissRequest = { peekText = null }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.remote_peek_title), style = MaterialTheme.typography.titleMedium)
                    MaterialMarkdown(content = text)
                }
            }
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
