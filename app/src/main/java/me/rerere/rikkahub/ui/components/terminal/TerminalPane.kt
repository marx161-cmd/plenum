package me.rerere.rikkahub.ui.components.terminal

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import me.rerere.rikkahub.R

/** CTRL/ALT toggle state of a terminal, hoistable so a screen can render the keys elsewhere (e.g. a side shelf). */
class TerminalModifierState {
    var controlDown by mutableStateOf(false)
    var altDown by mutableStateOf(false)
}

/**
 * One terminal: the termux TerminalView bound to [session] (12 sp JetBrains Mono, keyboard focus, dispose
 * handling), a footer when the session has [finished], and an extra-keys row below. Shared by the workspace
 * terminal tabs and the Remote screen. [extraKeys] receives the "send text to the session" callback.
 */
@Composable
fun TerminalPane(
    session: TerminalSession,
    client: AppTerminalSessionClient,
    finished: Boolean,
    finishedText: String,
    modifier: Modifier = Modifier,
    viewClient: AppTerminalViewClient = run {
        val context = LocalContext.current
        remember(session) { AppTerminalViewClient(context) }
    },
    modifiers: TerminalModifierState = remember(session) { TerminalModifierState() },
    extraKeys: @Composable (onSendText: (String) -> Unit, modifiers: TerminalModifierState) -> Unit =
        { onSendText, mods -> DefaultTerminalExtraKeys(onSendText, mods) },
) {
    val context = LocalContext.current
    val terminalTextSizePx = with(LocalDensity.current) { 12.sp.roundToPx() }
    val terminalTypeface = remember(context) {
        ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
    }
    viewClient.controlDown = modifiers.controlDown
    viewClient.altDown = modifiers.altDown

    DisposableEffect(session, viewClient) {
        onDispose {
            if (client.terminalView === viewClient.terminalView) {
                client.terminalView = null
            }
            viewClient.terminalView = null
        }
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext, null).apply {
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTextSize(terminalTextSizePx)
                        setTypeface(terminalTypeface)
                        setTerminalViewClient(viewClient)
                        attachSession(session)
                        client.terminalView = this
                        viewClient.terminalView = this
                        post {
                            viewClient.focusAndShowKeyboard()
                        }
                    }
                },
                update = { terminalView ->
                    terminalView.isFocusable = true
                    terminalView.isFocusableInTouchMode = true
                    terminalView.setTextSize(terminalTextSizePx)
                    terminalView.setTypeface(terminalTypeface)
                    terminalView.setTerminalViewClient(viewClient)
                    client.terminalView = terminalView
                    viewClient.terminalView = terminalView
                    terminalView.attachSession(session)
                    terminalView.onScreenUpdated()
                },
            )
            if (finished) {
                Text(
                    text = finishedText,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                )
            }
        }
        extraKeys({ session.writeText(it) }, modifiers)
    }
}

@Composable
fun DefaultTerminalExtraKeys(
    onSendText: (String) -> Unit,
    modifiers: TerminalModifierState,
    leading: @Composable RowScope.() -> Unit = {},
) {
    val controlDown = modifiers.controlDown
    val altDown = modifiers.altDown
    val onControlToggle = { modifiers.controlDown = !modifiers.controlDown }
    val onAltToggle = { modifiers.altDown = !modifiers.altDown }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        TerminalExtraKey("ESC") { onSendText("\u001B") }
        TerminalExtraKey("TAB") { onSendText("\t") }
        TerminalExtraKey("CTRL", selected = controlDown, onClick = onControlToggle)
        TerminalExtraKey("ALT", selected = altDown, onClick = onAltToggle)
        TerminalExtraKey("-") { onSendText("-") }
        TerminalExtraKey("/") { onSendText("/") }
        TerminalExtraKey("|") { onSendText("|") }
        TerminalExtraKey("←") { onSendText("\u001B[D") }
        TerminalExtraKey("↓") { onSendText("\u001B[B") }
        TerminalExtraKey("↑") { onSendText("\u001B[A") }
        TerminalExtraKey("→") { onSendText("\u001B[C") }
        TerminalExtraKey("HOME") { onSendText("\u001B[H") }
        TerminalExtraKey("END") { onSendText("\u001B[F") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TerminalExtraKey(
    label: String,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        modifier = Modifier
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                },
                shape = RoundedCornerShape(6.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
        },
    )
}

fun TerminalSession.writeText(text: String) {
    val bytes = text.toByteArray()
    write(bytes, 0, bytes.size)
}
