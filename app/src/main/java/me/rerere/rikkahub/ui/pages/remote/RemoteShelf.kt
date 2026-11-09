package me.rerere.rikkahub.ui.pages.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.terminal.TerminalExtraKey
import me.rerere.rikkahub.ui.components.terminal.TerminalModifierState

/**
 * The shelf pulled in from the left screen edge (user request 2026-11-09): the "upsides bubbles have"
 * (copy last / last five, bracketed paste, send file; long-press COPY = markdown peek) plus the terminal's
 * extra keys. CTRL/ALT are toggles that stay set after the shelf is closed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteShelf(
    modifiers: TerminalModifierState,
    onSendText: (String) -> Unit,
    onCopyLast: () -> Unit,
    onCopyLast5: () -> Unit,
    onPaste: () -> Unit,
    onSendFile: () -> Unit,
    onPeek: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.remote_shelf_actions), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TerminalExtraKey(stringResource(R.string.remote_copy_last), onLongClick = onPeek, onClick = onCopyLast)
            TerminalExtraKey(stringResource(R.string.remote_copy_last5), onClick = onCopyLast5)
            TerminalExtraKey(stringResource(R.string.remote_paste), onClick = onPaste)
            TerminalExtraKey(stringResource(R.string.remote_send_file), onClick = onSendFile)
        }
        Text(stringResource(R.string.remote_shelf_keys), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TerminalExtraKey("ESC") { onSendText("\u001B") }
            TerminalExtraKey("TAB") { onSendText("\t") }
            TerminalExtraKey("CTRL", selected = modifiers.controlDown) { modifiers.controlDown = !modifiers.controlDown }
            TerminalExtraKey("ALT", selected = modifiers.altDown) { modifiers.altDown = !modifiers.altDown }
            TerminalExtraKey("↑") { onSendText("\u001B[A") }
            TerminalExtraKey("↓") { onSendText("\u001B[B") }
            TerminalExtraKey("←") { onSendText("\u001B[D") }
            TerminalExtraKey("→") { onSendText("\u001B[C") }
            TerminalExtraKey("HOME") { onSendText("\u001B[H") }
            TerminalExtraKey("END") { onSendText("\u001B[F") }
            TerminalExtraKey("-") { onSendText("-") }
            TerminalExtraKey("/") { onSendText("/") }
            TerminalExtraKey("|") { onSendText("|") }
            TerminalExtraKey("ENTER") { onSendText("\r") }
        }
    }
}
