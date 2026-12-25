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

/** One shelf button: [steps] are written to the terminal one after another with a short pause between them. */
data class ShelfKey(val label: String, val steps: List<String>)

private const val ESC = "\u001B"
private const val SHIFT_TAB = "\u001B[Z"
private const val OPENCODE_LEADER = "\u0018" // Ctrl+X, opencode 2.2.5 default leader

/** tmux prefix on comrade is Ctrl+Space (= NUL) since 2026-11-09, so Ctrl+B reaches Claude Code directly. */
private val TMUX_KEY = ShelfKey("tmux", listOf("\u0000"))

private fun slash(command: String) = ShelfKey(command, listOf(command, "\r"))

/** Claude Code 2.1.319 keys (verified against the installed binary 2026-11-09). */
private val CLAUDE_KEYS = listOf(
    ShelfKey("ESC", listOf(ESC)),
    ShelfKey("ESC ESC", listOf(ESC, ESC)),
    ShelfKey("⇧TAB mode", listOf(SHIFT_TAB)),
    ShelfKey("^O transcript", listOf("\u000F")),
    ShelfKey("^T todos", listOf("\u0014")),
    ShelfKey("^B background", listOf("\u0002")),
    ShelfKey("^C", listOf("\u0003")),
    slash("/model"),
    slash("/effort"),
    slash("/clear"),
    slash("/compact"),
    slash("/resume"),
    TMUX_KEY,
)

private fun leader(label: String, key: String) = ShelfKey(label, listOf(OPENCODE_LEADER, key))

/** opencode 2.2.5 default keybinds (verified against the installed binary 2026-11-09). */
private val OPENCODE_KEYS = listOf(
    ShelfKey("ESC", listOf(ESC)),
    ShelfKey("⇧TAB agent", listOf(SHIFT_TAB)),
    leader("agents", "a"),
    leader("model", "m"),
    ShelfKey("^P commands", listOf("\u0010")),
    ShelfKey("^T variant", listOf("\u0014")),
    leader("resume", "l"),
    leader("new", "n"),
    leader("compact", "c"),
    leader("undo", "u"),
    leader("redo", "r"),
    leader("timeline", "g"),
    ShelfKey("^C", listOf("\u0003")),
    TMUX_KEY,
)

/** Arrows/Enter/Tab for every session. */
internal val NAV_KEYS = listOf(
    ShelfKey("↑", listOf("\u001B[A")),
    ShelfKey("↓", listOf("\u001B[B")),
    ShelfKey("←", listOf("\u001B[D")),
    ShelfKey("→", listOf("\u001B[C")),
    ShelfKey("TAB", listOf("\t")),
    ShelfKey("ENTER", listOf("\r")),
)

private val GENERIC_KEYS = listOf(
    ShelfKey("ESC", listOf(ESC)),
    ShelfKey("HOME", listOf("\u001B[H")),
    ShelfKey("END", listOf("\u001B[F")),
    ShelfKey("^C", listOf("\u0003")),
    ShelfKey("-", listOf("-")),
    ShelfKey("/", listOf("/")),
    ShelfKey("|", listOf("|")),
    TMUX_KEY,
)

/** Key set by session name: claude / opencode get their own TUI's keys, anything else the generic ones. */
fun shelfKeysFor(sessionName: String?): List<ShelfKey> {
    val name = sessionName.orEmpty().lowercase()
    return when {
        "claude" in name -> CLAUDE_KEYS
        "opencode" in name -> OPENCODE_KEYS
        else -> GENERIC_KEYS
    }
}

/**
 * The shelf pulled in from the RIGHT screen edge, top half only (user decisions 2026-11-09, scope.md):
 * copy last / last five, bracketed paste, send file (long-press COPY = markdown peek), the session's own
 * keys, then arrows. CTRL/ALT are toggles that stay set after the shelf is closed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteShelf(
    sessionName: String?,
    modifiers: TerminalModifierState,
    onSendKeys: (List<String>) -> Unit,
    onCopyLast: () -> Unit,
    onCopyLast5: () -> Unit,
    onPaste: () -> Unit,
    onSendFile: () -> Unit,
    onPeek: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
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
            shelfKeysFor(sessionName).forEach { key ->
                TerminalExtraKey(key.label) { onSendKeys(key.steps) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            NAV_KEYS.forEach { key ->
                TerminalExtraKey(key.label) { onSendKeys(key.steps) }
            }
            TerminalExtraKey("CTRL", selected = modifiers.controlDown) { modifiers.controlDown = !modifiers.controlDown }
            TerminalExtraKey("ALT", selected = modifiers.altDown) { modifiers.altDown = !modifiers.altDown }
        }
    }
}
