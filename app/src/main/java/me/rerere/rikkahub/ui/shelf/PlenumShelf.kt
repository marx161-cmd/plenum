package me.rerere.rikkahub.ui.shelf

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.terminal.TerminalExtraKey
import me.rerere.rikkahub.ui.components.terminal.writeText
import me.rerere.rikkahub.ui.floating.ChatFloatingPanel
import me.rerere.rikkahub.ui.floating.buildFloatingChatUiState
import me.rerere.rikkahub.ui.hooks.readStringPreference
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import me.rerere.rikkahub.ui.pages.remote.NAV_KEYS
import me.rerere.rikkahub.ui.pages.remote.RemoteSessionManager
import me.rerere.rikkahub.ui.pages.remote.bracketedPaste
import me.rerere.rikkahub.ui.pages.remote.looksLikeApprovalPrompt
import me.rerere.rikkahub.ui.pages.remote.shelfKeysFor
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/**
 * Which kind of window was open last (owner 2026-12-25: "the last one that was open"). The only new state:
 * written where the last chat (ChatVM, `lastConversationId`) and the last tmux session (RemoteVM.open) are written.
 */
object PlenumLastWindow {
    const val PREF = "plenumLastWindow"
    const val CHAT = "chat"
    const val REMOTE = "remote"

    fun mark(context: Context, kind: String) = context.writeStringPreference(PREF, kind)

    /** For callers without a Context (RemoteVM). */
    fun mark(kind: String) {
        runCatching { mark(GlobalContext.get().get<Context>(), kind) }
            .onFailure { Log.w(TAG, "mark $kind failed", it) }
    }

    fun get(context: Context): String = context.readStringPreference(PREF, CHAT) ?: CHAT
}

private const val TAG = "PlenumShelf"
private const val TEAL = 0xFF66FFE8.toInt()
private const val RED = 0xFFFF0062.toInt()
private const val GLASS = 0xD9060A0C.toInt()
private val TEAL_C = Color(0xFF66FFE8)
private val DIM_C = Color(0x9966FFE8)
private const val WIDTH_DP = 288
private const val SLIDE_MS = 180L
private const val SCREEN_LINES = 22

/**
 * Plenum's pull-out shelf: a real overlay window owned by Plenum, the window shell copied from ShaderEditor's
 * WallpaperShelf (right edge, slide in/out, cut-corner glass panel with red rim, ✕, closes on a tap outside,
 * on Back and on screen off). It shows the LAST WINDOW, whichever kind was open last:
 *  - chat: upstream's floating chat panel content ([ChatFloatingPanel]: last answer, tool approval, stop, reply);
 *  - tmux session: the live session's screen text ([RemoteSessionManager.currentScreenText], per redraw),
 *    a send field (bracketed paste + Enter, never Enter on an approval prompt) and the Remote shelf's key rows.
 * Toggled by [PlenumShelfReceiver] (action `com.termux.plenum.action.TOGGLE_SHELF`, `--ez open true|false`).
 */
class PlenumShelf private constructor(private val c: Context) : LifecycleOwner, SavedStateRegistryOwner {
    companion object {
        private var current: PlenumShelf? = null

        fun toggle(context: Context) {
            current?.close() ?: show(context)
        }

        fun setOpen(context: Context, open: Boolean) {
            if (open && current == null) show(context) else if (!open) current?.close()
        }

        private fun show(any: Context) {
            val app = any.applicationContext
            if (!Settings.canDrawOverlays(app)) {
                Log.w(TAG, "no overlay permission: appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
                return
            }
            val s = PlenumShelf(ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault))
            if (s.attach()) current = s
        }
    }

    // ---- Compose in a bare WindowManager window needs its own lifecycle / saved-state owner ----
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private val wm = c.getSystemService(WindowManager::class.java)
    private val kind = PlenumLastWindow.get(c)
    private val root = Root(c)
    private val panel = LinearLayout(c)
    private val lp: WindowManager.LayoutParams
    private var closing = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = close()
    }

    init {
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        panel.orientation = LinearLayout.VERTICAL
        panel.background = PanelBg(density())
        panel.setPadding(dp(14), dp(10), dp(12), dp(10))

        val head = LinearLayout(c)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = text(if (kind == PlenumLastWindow.REMOTE) "plenum · tmux" else "plenum · chat", RED, 15f)
        title.typeface = Typeface.DEFAULT_BOLD
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val open = text("↗", TEAL, 18f)
        open.setPadding(dp(12), dp(2), dp(4), dp(2))
        open.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            openInPlenum()
        }
        head.addView(open)
        val x = text("✕", TEAL, 18f)
        x.setPadding(dp(12), dp(2), dp(4), dp(2))
        x.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            close()
        }
        head.addView(x)
        panel.addView(head)

        val compose = ComposeView(c).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { RikkahubTheme { if (kind == PlenumLastWindow.REMOTE) RemoteBody() else ChatBody() } }
        }
        panel.addView(compose, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(panel, FrameLayout.LayoutParams(dp(WIDTH_DP), ViewGroup.LayoutParams.WRAP_CONTENT))
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)

        lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        lp.title = "PlenumShelf"
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
    }

    private fun attach(): Boolean {
        try {
            wm.addView(root, lp)
        } catch (e: RuntimeException) {
            Log.e(TAG, "addView failed", e)
            return false
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        if (Build.VERSION.SDK_INT >= 33) {
            c.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            c.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
        Log.i(TAG, "open ($kind)")
        panel.translationX = dp(WIDTH_DP).toFloat()
        panel.animate().translationX(0f).setDuration(SLIDE_MS).start()
        return true
    }

    fun close() {
        if (closing) return
        closing = true
        if (current === this) current = null
        runCatching { c.unregisterReceiver(screenOff) }
        hideKeyboard()
        Log.i(TAG, "close")
        panel.animate().cancel()
        panel.animate().translationX((if (panel.width > 0) panel.width else dp(WIDTH_DP)).toFloat())
            .setDuration(SLIDE_MS)
            .withEndAction {
                runCatching { wm.removeView(root) }
                lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
            }.start()
    }

    private fun openInPlenum() {
        val intent = if (kind == PlenumLastWindow.CHAT) {
            c.readStringPreference("lastConversationId")?.let { conversationIntent(c, it) }
        } else {
            // TODO(shelf): RouteActivity.handleIntent() has no "open Remote" intent yet; the launcher intent
            // brings Plenum's task to the front, which is the Remote screen when that was the last one used.
            c.packageManager.getLaunchIntentForPackage(c.packageName)
        } ?: return
        runCatching { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "open in Plenum failed", it) }
        close()
    }

    // ---- content ------------------------------------------------------------------------------------------------

    @Composable
    private fun ChatBody() {
        val id = remember { c.readStringPreference("lastConversationId")?.let { runCatching { Uuid.parse(it) }.getOrNull() } }
        if (id == null) {
            Text("no last chat", color = DIM_C, fontSize = 12.sp)
            return
        }
        val koin = GlobalContext.get()
        val chatService = remember { koin.get<ChatService>() }
        val appScope = remember { koin.get<AppScope>() }
        // same state as ChatFloatingWindows.chatState(id): this round's error, conversation + reply, generating, queue
        val flow = remember(id) {
            val error = combine(chatService.errors, chatService.getGenerationStartedAtFlow(id)) { errors, since ->
                since?.let { errors.lastOrNull { it.conversationId == id && it.timestamp >= since } }
            }
            val conversation = combine(chatService.getConversationFlow(id), chatService.getReplyMessageIdFlow(id), ::Pair)
            combine(
                conversation,
                chatService.getGenerationJobStateFlow(id).map { it != null },
                chatService.getProcessingStatusFlow(id),
                chatService.getInboxFlow(id),
                error,
            ) { (conv, replyId), generating, status, queue, err ->
                buildFloatingChatUiState(conv, replyId, generating, status, queue, err)
            }.flowOn(Dispatchers.Default)
        }
        val state by flow.collectAsState(initial = null)
        val s = state ?: return
        ChatFloatingPanel(
            state = s,
            maxHeight = (c.resources.displayMetrics.heightPixels * 0.78f / density()).dp,
            onCollapse = ::close,
            onDismiss = ::close,
            onOpenConversation = ::openInPlenum,
            onToolApproval = { toolCallId, approved -> chatService.handleToolApproval(id, toolCallId, approved) },
            onStop = { appScope.launch { chatService.stopGeneration(id) } },
            onSend = { text -> chatService.sendMessage(id, listOf(UIMessagePart.Text(text))) },
            onResumeQueue = { chatService.resumeInbox(id) },
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun RemoteBody() {
        val manager = remember { GlobalContext.get().get<RemoteSessionManager>() }
        val state by manager.state.collectAsState()
        var screen by remember { mutableStateOf("") }
        LaunchedEffect(manager) {
            manager.screenChanged.collect {
                screen = manager.currentScreenText().orEmpty().trimEnd().lines().takeLast(SCREEN_LINES).joinToString("\n")
            }
        }
        val session = state.session
        if (session == null || session.emulator == null || state.finished) {
            // the transport only starts once Plenum's own terminal view has attached: no cold start from here
            Text(
                if (state.finished) "session ${state.sessionName} ended: open Plenum to reconnect"
                else "no live tmux session: open Plenum (↗)",
                color = DIM_C, fontSize = 12.sp,
            )
            return
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(state.sessionName.orEmpty(), color = DIM_C, fontSize = 11.sp)
            Text(
                screen,
                color = TEAL_C,
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 9.sp, lineHeight = 11.sp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState(), reverseScrolling = true),
            )
            var draft by remember { mutableStateOf("") }
            var blocked by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it; blocked = false },
                    textStyle = TextStyle(color = TEAL_C, fontSize = 13.sp),
                    cursorBrush = SolidColor(TEAL_C),
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                )
                TerminalExtraKey("send") {
                    if (draft.isNotEmpty()) {
                        val bytes = bracketedPaste(draft)
                        session.write(bytes, 0, bytes.size)
                        draft = ""
                    }
                    // never let Enter confirm an approval prompt (same check as the Remote screen's compose bar)
                    if (looksLikeApprovalPrompt(session.emulator?.screen?.transcriptText.orEmpty().takeLast(1_500))) {
                        blocked = true
                    } else {
                        session.writeText("\r")
                    }
                }
            }
            if (blocked) Text("Enter held back: approval prompt on screen", color = DIM_C, fontSize = 11.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (shelfKeysFor(state.sessionName) + NAV_KEYS).forEach { key ->
                    TerminalExtraKey(key.label) { sendSteps(session, key.steps) }
                }
            }
        }
    }

    private fun sendSteps(session: com.termux.terminal.TerminalSession, steps: List<String>) {
        GlobalContext.get().get<AppScope>().launch(Dispatchers.Main) {
            steps.forEachIndexed { i, step ->
                if (i > 0) kotlinx.coroutines.delay(if (step == "\r") 150 else 60)
                session.writeText(step)
            }
        }
    }

    // ---- window helpers (as ShaderEditor's WallpaperShelf) -----------------------------------------------------

    /** The window takes focus on the first touch inside it (reply / send field); a touch outside closes it. */
    private fun setFocusable(focusable: Boolean) {
        val flags = if (focusable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (flags == lp.flags || closing) return
        lp.flags = flags
        runCatching { wm.updateViewLayout(root, lp) }
    }

    private fun hideKeyboard() {
        c.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun density() = c.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density() + 0.5f).toInt()

    private fun text(s: String, color: Int, sp: Float) = TextView(c).apply {
        text = s
        setTextColor(color)
        textSize = sp
    }

    @SuppressLint("ViewConstructor")
    private inner class Root(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                close()
                return true
            }
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) setFocusable(true)
            return super.dispatchTouchEvent(ev)
        }

        override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
            if (ev.keyCode == KeyEvent.KEYCODE_BACK) {
                if (ev.action == KeyEvent.ACTION_UP) close()
                return true
            }
            return super.dispatchKeyEvent(ev)
        }
    }

    /** ShaderEditor's panel: dark glass, red 1 dp rim, top-left and bottom-right corners cut. */
    private class PanelBg(density: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = RED
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1f, density)
        }
        private val path = Path()
        private val cut = 14 * density

        override fun onBoundsChange(b: Rect) {
            val h = stroke.strokeWidth / 2
            val l = b.left + h
            val t = b.top + h
            val r = b.right - h
            val bt = b.bottom - h
            path.reset()
            path.moveTo(l + cut, t)
            path.lineTo(r, t)
            path.lineTo(r, bt - cut)
            path.lineTo(r - cut, bt)
            path.lineTo(l, bt)
            path.lineTo(l, t + cut)
            path.close()
        }

        override fun draw(canvas: Canvas) {
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }

        override fun setAlpha(a: Int) {
            fill.alpha = a
            stroke.alpha = a
        }

        override fun setColorFilter(cf: ColorFilter?) {
            fill.colorFilter = cf
            stroke.colorFilter = cf
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/**
 * am broadcast -n com.termux.plenum/me.rerere.rikkahub.ui.shelf.PlenumShelfReceiver \
 *     -a com.termux.plenum.action.TOGGLE_SHELF [--ez open true|false]
 * Senders need WRITE_SECURE_SETTINGS (adb shell, UID 1000 = Termux / Lawnchair edge dock), as ShaderEditor's receiver.
 */
class PlenumShelfReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!intent.action.orEmpty().endsWith(".action.TOGGLE_SHELF")) return
        if (intent.hasExtra("open")) PlenumShelf.setOpen(context, intent.getBooleanExtra("open", false))
        else PlenumShelf.toggle(context)
        resultCode = 0
    }
}
