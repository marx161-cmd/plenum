package me.rerere.rikkahub.ui.pages.remote

import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TerminalTransport
import me.rerere.rikkahub.data.datastore.RemoteTerminalSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** In-memory transport: output is swallowed, input stays open until kill()/close(); records lifecycle. */
private class FakeTransport : TerminalTransport {
    val started = CountDownLatch(1)
    var killed = false
    private val done = CountDownLatch(1)
    private val inPipe = PipedInputStream()
    private val inWriter = PipedOutputStream(inPipe)
    override fun start(columns: Int, rows: Int) { started.countDown() }
    override fun getInputStream(): InputStream = inPipe
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun setWindowSize(columns: Int, rows: Int) = Unit
    override fun waitFor(): Int { done.await(); return 0 }
    override fun kill() { killed = true; close() }
    override fun close() { runCatching { inWriter.close() }; done.countDown() }
}

/** Headless client for the JVM tests (the real one needs an Android Context for the clipboard); [tick] = the manager's screen-changed hook. */
private class NoopClient(private val tick: (TerminalSession) -> Unit = {}) : TerminalSessionClient {
    override fun onTextChanged(changedSession: TerminalSession) = tick(changedSession)
    override fun onTitleChanged(changedSession: TerminalSession) = Unit
    override fun onSessionFinished(finishedSession: TerminalSession) = Unit
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) = Unit
    override fun onPasteTextFromClipboard(session: TerminalSession) = Unit
    override fun onBell(session: TerminalSession) = Unit
    override fun onColorsChanged(session: TerminalSession) = Unit
    override fun onTerminalCursorStateChange(state: Boolean) = Unit
    override fun getTerminalCursorStyle(): Int = 0
    override fun logError(tag: String, message: String) = Unit
    override fun logWarn(tag: String, message: String) = Unit
    override fun logInfo(tag: String, message: String) = Unit
    override fun logDebug(tag: String, message: String) = Unit
    override fun logVerbose(tag: String, message: String) = Unit
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) = Unit
    override fun logStackTrace(tag: String, e: Exception) = Unit
}

class RemoteSessionManagerTest {
    private val settings = RemoteTerminalSettings()
    private val transports = mutableListOf<FakeTransport>()
    private val manager = RemoteSessionManager(
        settings = { settings },
        transportFactory = { _, _ -> FakeTransport().also { transports += it } },
        clientFactory = { tick -> NoopClient(tick) },
    )

    @Test
    fun openReturnsExistingSessionForSameName() {
        manager.open("claude")
        val first = manager.state.value.session
        manager.open("claude")
        assertSame(first, manager.state.value.session)
        assertEquals(1, transports.size)
        assertEquals("claude", manager.state.value.sessionName)
    }

    @Test
    fun openDifferentNameReplacesSession() {
        manager.open("claude")
        val first = manager.state.value.session
        manager.open("opencode")
        assertNotSame(first, manager.state.value.session)
        assertEquals(2, transports.size)
        assertTrue("first transport should have been killed", transports[0].killed)
        assertEquals("opencode", manager.state.value.sessionName)
    }

    @Test
    fun closeClearsState() {
        manager.open("claude")
        manager.close()
        assertNull(manager.state.value.session)
        assertNull(manager.state.value.sessionName)
        assertTrue(transports.single().killed)
    }

    // --- tmux read-aloud (scope.md 2026-11-09): the live session publishes a tick per redraw ---

    @Test
    fun onTextChangedEmitsScreenChanged() = runTest {
        manager.open("claude")
        val got = async { manager.screenChanged.first() }
        manager.state.value.client!!.onTextChanged(manager.state.value.session!!)
        got.await()
    }

    @Test
    fun screenChangedFollowsReconnect() = runTest {
        manager.open("claude")
        val oldClient = manager.state.value.client!!
        val oldSession = manager.state.value.session!!
        manager.reconnect()
        oldClient.onTextChanged(oldSession)
        assertNull(withTimeoutOrNull(200) { manager.screenChanged.first() })
        val got = async { manager.screenChanged.first() }
        manager.state.value.client!!.onTextChanged(manager.state.value.session!!)
        got.await()
    }

    @Test
    fun currentScreenTextNullBeforeEmulator() {
        manager.open("claude")
        assertNull(manager.currentScreenText())
    }
}
