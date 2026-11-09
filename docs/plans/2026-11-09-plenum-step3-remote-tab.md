# Plenum Step 3 — Remote Tab (comrade tmux over Termux ssh) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A "Remote" screen in Plenum that attaches an embedded terminal to a tmux session on comrade through Termux's own `ssh`, with a session picker, a copy/paste/send-file row, tappable file paths that open an in-app viewer, and a rendered-markdown peek of the last output.

**Architecture:** The app shares Termux's UID, so it runs `$PREFIX/bin/ssh` as a local PTY child (`LocalPtyTransport` from the `:terminal` module) with Termux's HOME/PATH; the remote command is `tmux new-session -A -s <name>` (attach or create). One `RemoteSessionManager` (Koin singleton) owns the live `TerminalSession` so it survives navigation. Everything that can be unit-tested (ssh/scp argument builders, session-list parsing, output segmentation, path detection, bracketed paste bytes) is a pure Kotlin function in its own file; Compose screens stay thin. The existing workspace terminal view wiring and extra-keys bar are extracted into one shared `TerminalPane` composable and reused unchanged.

**Tech Stack:** Kotlin, Compose (Material 3), Koin, kotlinx.serialization (Settings), `:terminal` module (`TerminalSession`, `LocalPtyTransport`, termux `TerminalView`), JUnit 4 for pure helpers (`./gradlew :app:testPlenumDebugUnitTest`). Builds via `~/bin/plenum-gradle` (capped scope); stop daemons after.

**Spec:** `scope.md` entries "2026-11-08 — Addition: remote agent tab" and "2026-11-09 — Remote tab: open points decided". Rule from the spec: **never build a second chat UI**; the terminal is the truth.

## Global Constraints

- Default connection: user `comrade`, host `100.108.8.60`, both editable; Termux's default login name (`system`) is rejected by Tailscale SSH, so `-l <user>` is always passed.
- ssh/scp/tmux binaries: `/data/data/com.termux/files/usr/bin/{ssh,scp,tmux}`; child env = `HOME=/data/data/com.termux/files/home`, `PATH=/data/data/com.termux/files/usr/bin`, `TMPDIR=/data/data/com.termux/files/usr/tmp`, `TERM=xterm-256color`, `LANG=C.UTF-8` (reuse `TermuxEnvironment().env()` from the workspace module).
- ssh options everywhere: `-o StrictHostKeyChecking=accept-new -o ConnectTimeout=10 -o ServerAliveInterval=15 -o BatchMode=yes` (BatchMode: never block on a password prompt; Tailscale SSH needs none).
- Remote drop folder: `~/drop` on comrade (created with `mkdir -p` before every upload); after upload the app types `~/drop/<name>` at the terminal cursor (no newline).
- Placement: chat drawer action (icon `HugeIcons.ComputerTerminal01`) + Extensions page item. No bottom tab bar.
- Kotlin namespace stays `me.rerere.rikkahub`; new package `me.rerere.rikkahub.ui.pages.remote`; pure helpers have no Android imports.
- Phone tests are batched: one install + one announced test session per milestone (after Task 2, after Task 5). Build with `plenum-gradle`, install with `blazer-sysapp-update install com.termux.plenum <arm64 apk>`.

## Review Focus

- **comrade unreachable** (Tailscale off, box down): ssh exits non-zero within ~10 s; the pane must show ssh's own stderr text plus a "Reconnect" button, never a blank terminal or a crash. Pinned by Task 2's manual phone check (airplane mode) and `RemoteCommandsTest.attachArgsIncludeConnectTimeoutAndBatchMode`.
- **Session list fetch fails** (ssh error, `tmux ls` says "no server running"): picker shows the error line and still offers "New session…". Pinned by `RemoteCommandsTest.parseSessionListHandlesNoServer`.
- **Leaving and returning**: the session keeps running while the user is in a chat; coming back re-attaches the same `TerminalSession` (no second ssh). Pinned by `RemoteSessionManagerTest.openReturnsExistingSessionForSameName` (manager with an injected transport factory).
- **Path tapped that is not a regular file / scp fails**: toast with the scp error, nothing cached, no crash. Pinned by `RemoteFileTransferTest.downloadFailureReturnsFailureWithStderr`.
- **Huge remote file** (a 2 GB render): fetch refuses above 64 MB and says so before transferring. Pinned by `RemoteFileTransferTest.sizeAboveLimitIsRefusedBeforeDownload` (size probed with `stat -c %s` over ssh first).

---

### Task 1: Shared `TerminalPane` (extract from the workspace terminal page)

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/components/terminal/TerminalPane.kt`
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalPage.kt:284-430` (replace `WorkspaceTerminalTabContent` body, `TerminalExtraKeysBar`, `TerminalExtraKey`, `TerminalSession.writeText` with calls into the new file)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSession.kt` (make `WorkspaceTerminalSessionClient` and `WorkspaceTerminalViewClient` `internal` → keep, but move both classes to `ui/components/terminal/TerminalClients.kt` with names `AppTerminalSessionClient`, `AppTerminalViewClient`; leave `typealias`es in the old file so the workspace code compiles unchanged)

**Interfaces:**
- Produces:
  - `@Composable fun TerminalPane(session: TerminalSession, client: AppTerminalSessionClient, finished: Boolean, modifier: Modifier = Modifier, finishedText: String, extraKeys: @Composable (onSendText: (String) -> Unit) -> Unit = { DefaultTerminalExtraKeys(it) }, viewClient: AppTerminalViewClient = remember { AppTerminalViewClient(LocalContext.current) })` — the AndroidView/TerminalView wiring exactly as today (12 sp JetBrains Mono, focus + keyboard, dispose handling), the finished footer, and the extra-keys row below.
  - `@Composable fun DefaultTerminalExtraKeys(onSendText: (String) -> Unit, leading: @Composable RowScope.() -> Unit = {})` — today's ESC/TAB/CTRL/ALT/…/END row; `leading` renders extra buttons at the start (Task 3 uses it).
  - `fun TerminalSession.writeText(text: String)` (internal, in `TerminalPane.kt`).
  - `open class AppTerminalViewClient(context: Context) : TerminalViewClient` with today's behaviour plus two `open` hooks: `open fun onTerminalTap(line: String, indexInLine: Int): Boolean = false` (called before URL detection with the logical line under the tap and the tapped index; return true to consume) and `open fun onTerminalLongPress(line: String, indexInLine: Int): Boolean = false`.
- Consumes: nothing new.

- [ ] **Step 1: Move the two client classes** into `ui/components/terminal/TerminalClients.kt` (package `me.rerere.rikkahub.ui.components.terminal`), renamed as above, with the two `open` hooks; the existing URL detection becomes `protected fun logicalLineAt(e: MotionEvent): Pair<String, Int>?` + the URL match, and `onSingleTapUp` calls `onTerminalTap(line, index)` first. Leave `internal typealias WorkspaceTerminalSessionClient = AppTerminalSessionClient` and `internal typealias WorkspaceTerminalViewClient = AppTerminalViewClient` in `WorkspaceTerminalSession.kt`.
- [ ] **Step 2: Create `TerminalPane.kt`** with `TerminalPane`, `DefaultTerminalExtraKeys`, `TerminalExtraKey` (private), `writeText`, moving the bodies from `WorkspaceTerminalPage.kt:284-430`. `WorkspaceTerminalTabContent` becomes: `TerminalPane(session = tab.session, client = tab.client, finished = tab.finished, finishedText = stringResource(R.string.workspace_terminal_exited), modifier = modifier)`.
- [ ] **Step 3: Build**

Run: `plenum-gradle :app:compilePlenumDebugKotlin 2>&1 | tail -3`
Expected: `BUILD SUCCESSFUL`, no new warnings about unused imports in the two touched files.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/components/terminal app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalPage.kt app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSession.kt
git commit -m "refactor(terminal): shared TerminalPane and clients for reuse by the remote screen"
```

---

### Task 2: Remote screen — settings, ssh/tmux commands, session manager, picker, navigation (milestone 1)

**Files:**
- Modify: `app/src/main/java/me/rerere/rikkahub/data/datastore/Settings.kt` (add `val remoteTerminal: RemoteTerminalSettings = RemoteTerminalSettings()` as the last field of `Settings`; add the data class next to `NetworkSetting`)
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteCommands.kt` (pure)
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteSessionManager.kt`
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteVM.kt`
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemotePage.kt`
- Modify: `app/src/main/java/me/rerere/rikkahub/RouteActivity.kt` (`@Serializable data object Remote : Screen` next to `Workspaces`; `entry<Screen.Remote> { RemotePage() }` next to the workspace entries; import)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawer.kt:~440` (a `DrawerAction` with `HugeIcons.ComputerTerminal01` → `navController.navigate(Screen.Remote)`, placed after the Favorite action)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/ExtensionsPage.kt` (item after Workspace → `Screen.Remote`)
- Modify: `app/src/main/java/me/rerere/rikkahub/di/AppModule.kt` (`single { val store: SettingsStore = get(); RemoteSessionManager(settings = { store.settingsFlow.value.remoteTerminal }) }`), `di/ViewModelModule.kt` (`viewModelOf(::RemoteVM)`)
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/RemoteCommandsTest.kt`, `RemoteSessionManagerTest.kt`

**Interfaces:**
- Produces:
  - `@Serializable data class RemoteTerminalSettings(val host: String = "100.108.8.60", val user: String = "comrade", val dropDir: String = "~/drop", val lastSession: String? = null)`.
  - `object RemoteCommands` (pure): `val SSH = "/data/data/com.termux/files/usr/bin/ssh"`, `val SCP = ".../bin/scp"`; `fun sshBaseArgs(s: RemoteTerminalSettings): List<String>` = `["-o","StrictHostKeyChecking=accept-new","-o","ConnectTimeout=10","-o","ServerAliveInterval=15","-o","BatchMode=yes","-l",s.user,s.host]`; `fun attachArgs(s, session: String): List<String>` = `["-tt"] + sshBaseArgs(s) + ["--","tmux","new-session","-A","-s",session]`; `fun listSessionsArgs(s): List<String>` = `sshBaseArgs(s) + ["--","tmux","list-sessions","-F","#S"]`; `fun parseSessionList(stdout: String, exitCode: Int): Result<List<String>>` — non-blank lines on exit 0; exit ≠ 0 with stdout/stderr containing `no server running` → `Result.success(emptyList())`; any other failure → `Result.failure(IllegalStateException(trimmed output))`; `fun childEnv(): Array<String>` = `TermuxEnvironment().env()` entries as `K=V`.
  - `class RemoteSessionManager(private val settings: () -> RemoteTerminalSettings, private val transportFactory: (args: List<String>, env: Array<String>) -> TerminalTransport = { args, env -> LocalPtyTransport(RemoteCommands.SSH, TermuxEnvironment().home, args.toTypedArray(), env) })`: `val state: StateFlow<RemoteState>` where `data class RemoteState(val sessionName: String?, val session: TerminalSession?, val client: AppTerminalSessionClient?, val finished: Boolean, val exitDescription: String?)`; `fun open(context: Context, sessionName: String)` — if a live (not finished) session with the same name exists, no-op; otherwise closes the current one and starts a new `TerminalSession(transport, 2_000, client)` with `client = AppTerminalSessionClient(context, onTitleUpdated = {}, onFinished = { mark finished + exitDescription })`; `fun reconnect(context)`; `fun close()`; `suspend fun listSessions(): Result<List<String>>` — runs `ProcessBuilder(SSH, listSessionsArgs)` with `childEnv()`, 15 s timeout, on `Dispatchers.IO`, through `parseSessionList`.
  - `class RemoteVM(manager, settingsStore)`: exposes `state`, `settings: StateFlow<RemoteTerminalSettings>`, `sessions: StateFlow<Result<List<String>>?>`, `fun refreshSessions()`, `fun open(context, name)`, `fun saveSettings(RemoteTerminalSettings)` (also stores `lastSession`).
  - `RemotePage()`: top bar title = current session name or "Remote", actions: session picker icon (opens a `ModalBottomSheet` listing sessions from `refreshSessions()`, `claude` and `opencode` first if present, plus a "New session…" text field row), connection icon (sheet with host/user/drop dir fields → `saveSettings`), close icon (`close()`). Body: `TerminalPane(session, client, finished, finishedText = exitDescription ?: stringResource(R.string.remote_exited))` when a session exists, else an empty state with "Connect to <lastSession ?: claude>" button. When `finished`, a "Reconnect" button over the pane. On first entry with no session: auto-open `lastSession ?: "claude"`.
- Consumes: Task 1 `TerminalPane`, `AppTerminalSessionClient`.

- [ ] **Step 1: Write the failing tests**

```kotlin
class RemoteCommandsTest {
    private val s = RemoteTerminalSettings(host = "100.108.8.60", user = "comrade")
    @Test fun attachArgsIncludeConnectTimeoutAndBatchMode() {
        val a = RemoteCommands.attachArgs(s, "claude")
        assertEquals("-tt", a.first())
        assertTrue(a.containsAll(listOf("-o", "ConnectTimeout=10", "-o", "BatchMode=yes", "-l", "comrade", "100.108.8.60")))
        assertEquals(listOf("--", "tmux", "new-session", "-A", "-s", "claude"), a.takeLast(6))
    }
    @Test fun listSessionsArgsEndWithTmuxFormat() =
        assertEquals(listOf("--", "tmux", "list-sessions", "-F", "#S"), RemoteCommands.listSessionsArgs(s).takeLast(5))
    @Test fun parseSessionListReturnsNames() =
        assertEquals(listOf("claude", "opencode", "zeal_render"), RemoteCommands.parseSessionList("claude\nopencode\nzeal_render\n", 0).getOrThrow())
    @Test fun parseSessionListHandlesNoServer() =
        assertEquals(emptyList<String>(), RemoteCommands.parseSessionList("no server running on /tmp/tmux-1000/default\n", 1).getOrThrow())
    @Test fun parseSessionListReportsSshFailure() {
        val r = RemoteCommands.parseSessionList("ssh: connect to host 100.108.8.60 port 22: No route to host\n", 255)
        assertTrue(r.isFailure); assertTrue(r.exceptionOrNull()!!.message!!.contains("No route to host"))
    }
    @Test fun childEnvPointsAtTermux() {
        val env = RemoteCommands.childEnv().toList()
        assertTrue(env.contains("HOME=/data/data/com.termux/files/home"))
        assertTrue(env.any { it.startsWith("PATH=/data/data/com.termux/files/usr/bin") })
    }
}
class RemoteSessionManagerTest {
    // FakeTransport: in-memory TerminalTransport whose waitFor() blocks until kill()/close(); records start calls
    @Test fun openReturnsExistingSessionForSameName() { /* open("claude") twice → transportFactory called once, same TerminalSession instance */ }
    @Test fun openDifferentNameReplacesSession() { /* open("claude") then open("opencode") → first transport killed, factory called twice */ }
    @Test fun closeClearsState() { /* after close(): state.session == null, sessionName == null */ }
}
```
(The manager takes `settings: () -> RemoteTerminalSettings`, so the tests pass a plain lambda; `SettingsStore` lives in `data/datastore/PreferencesStore.kt`.)

- [ ] **Step 2: Run them to verify they fail**

Run: `plenum-gradle :app:testPlenumDebugUnitTest --tests 'me.rerere.rikkahub.ui.pages.remote.*' -q 2>&1 | rg -o "Unresolved reference '\w+'" | sort -u`
Expected: `RemoteCommands`, `RemoteSessionManager`, `RemoteTerminalSettings` unresolved.

- [ ] **Step 3: Implement** `RemoteTerminalSettings`, `RemoteCommands`, `RemoteSessionManager` (constructor `(settings: () -> RemoteTerminalSettings, transportFactory = …)`), then `RemoteVM`, `RemotePage`, `Screen.Remote` + entry, drawer action, Extensions item, Koin registrations, strings: `remote_title` "Remote", `remote_sessions` "Sessions on comrade", `remote_new_session` "New session…", `remote_connection` "Connection", `remote_host` "Host", `remote_user` "Login name", `remote_drop_dir` "Drop folder on comrade", `remote_connect` "Connect to %s", `remote_reconnect` "Reconnect", `remote_exited` "Connection closed", `remote_list_failed` "Could not list sessions: %s", `extensions_page_remote` "Remote", `extensions_page_remote_desc` "Attach to comrade's Claude Code / opencode tmux sessions".

- [ ] **Step 4: Run the tests, expect PASS; build the APK**

Run: `plenum-gradle :app:testPlenumDebugUnitTest --tests 'me.rerere.rikkahub.ui.pages.remote.*' 2>&1 | tail -3 && plenum-gradle :app:assemblePlenumRelease 2>&1 | tail -2; plenum-gradle --stop`
Expected: tests pass, `BUILD SUCCESSFUL`.

- [ ] **Step 5: Phone milestone 1 (announce, user pre-approved installs)**

Install; open drawer → Remote; expect auto-attach to `claude` (the live Claude Code TUI, typing works), picker lists `claude`, `opencode`, `opencode-serve`, `zeal_render`; switch to `opencode`; leave to a chat and come back → same screen content, no reconnect; airplane mode + Reconnect → ssh error text visible + Reconnect button. Record outcome in the ledger.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote app/src/main/java/me/rerere/rikkahub/data/datastore/Settings.kt app/src/main/java/me/rerere/rikkahub/RouteActivity.kt app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawer.kt app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/ExtensionsPage.kt app/src/main/java/me/rerere/rikkahub/di/AppModule.kt app/src/main/java/me/rerere/rikkahub/di/ViewModelModule.kt app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/remote
git commit -m "feat(remote): comrade tmux sessions in an embedded Termux-ssh terminal (picker, drawer entry)"
```

---

### Task 3: Copy last output / copy last 5 / paste, with long-press markdown peek

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/TerminalOutputSegmenter.kt` (pure)
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteActionRow.kt`
- Modify: `RemotePage.kt` (pass `extraKeys = { DefaultTerminalExtraKeys(it, leading = { RemoteActionRow(...) }) }`), `strings.xml`
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/TerminalOutputSegmenterTest.kt`

**Interfaces:**
- Produces (pure): `fun segmentTerminalOutputs(transcript: String): List<String>` — split the transcript at **prompt lines** (a line whose trimmed start matches `^(>|❯|›|\$)\s` or `^╭` box tops that contain `>`); each segment is the text between two prompt lines with trailing/leading blank lines removed and Claude Code's `⏺ ` / opencode's leading `│ ` gutters stripped per line; the final segment (after the last prompt) is the "last output". `fun lastOutputs(transcript: String, n: Int): String` = last `n` segments joined by `\n\n---\n\n`. `fun bracketedPaste(text: String): ByteArray` = `ESC[200~` + text + `ESC[201~` (UTF-8).
- UI: `RemoteActionRow(onCopyLast, onCopyLast5, onPaste, onSendFile, onPeek: (String) -> Unit)`: four `TerminalExtraKey`-styled buttons "COPY", "COPY×5", "PASTE", "FILE"; long-press on COPY opens the peek sheet with `MaterialMarkdown(lastOutputs(transcript, 1))`. Transcript source: `session.emulator.screen.transcriptTextWithFullLinesJoined` (termux `TerminalBuffer.getTranscriptTextWithFullLinesJoined()`).
- Consumes: Task 1 `DefaultTerminalExtraKeys(leading)`, Task 2 `RemotePage`.

- [ ] **Step 1: Write the failing tests** — fixtures as string constants in the test: a Claude Code transcript (`> run ls`, `⏺ Bash(ls ~)`, `⏺ Here are your files…`, `> thanks`, `⏺ You're welcome.`), an opencode transcript with `│ ` gutters, a transcript with no prompt line.

```kotlin
@Test fun lastOutputIsTextAfterLastPrompt() = assertEquals("You're welcome.", lastOutputs(CLAUDE_TRANSCRIPT, 1))
@Test fun lastFiveReturnsAtMostFiveMostRecentSegmentsOldestFirst() { /* 7 prompts → 5 segments, first == 3rd overall */ }
@Test fun gutterIsStrippedFromOpencodeLines() { /* "│ hello" → "hello" */ }
@Test fun transcriptWithoutPromptIsOneSegment() = assertEquals(1, segmentTerminalOutputs("plain\noutput").size)
@Test fun bracketedPasteWrapsText() = assertArrayEquals("\u001B[200~hi\n\u001B[201~".toByteArray(), bracketedPaste("hi\n"))
```

- [ ] **Step 2: Run to verify fail** — Run: `plenum-gradle :app:testPlenumDebugUnitTest --tests '*TerminalOutputSegmenterTest*' -q 2>&1 | tail -3` Expected: unresolved references.
- [ ] **Step 3: Implement** the segmenter, the action row (clipboard via `LocalClipboard`/`ClipboardManager` as `ErrorCard.kt` does; paste reads the clipboard text and writes `bracketedPaste(text)` to the session), the peek `ModalBottomSheet`, strings `remote_copy_last` "COPY", `remote_copy_last5` "COPY×5", `remote_paste` "PASTE", `remote_send_file` "FILE", `remote_copied` "Copied %d characters", `remote_clipboard_empty` "Clipboard is empty".
- [ ] **Step 4: Tests pass + build** — Run: `plenum-gradle :app:testPlenumDebugUnitTest --tests '*TerminalOutputSegmenterTest*' 2>&1 | tail -2 && plenum-gradle :app:compilePlenumDebugKotlin 2>&1 | tail -2` Expected: PASS, BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** — `git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/remote && git commit -m "feat(remote): copy last/last-5 outputs, bracketed paste, markdown peek"`

---

### Task 4: Send file / photo to comrade's drop folder

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteFileTransfer.kt` (pure arg builders + a small runner)
- Modify: `RemoteActionRow.kt` / `RemotePage.kt` (FILE button → `ActivityResultContracts.OpenDocument()` for any type + a second long-press option `PickVisualMedia` for photos), `RemoteVM.kt` (`fun sendFile(context, uri)`), `strings.xml`
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/share/handler/ShareHandlerPage.kt` (one more action "Send to comrade" when `streamUri` is present → `navController.navigate(Screen.Remote)` after `RemoteSessionManager.pendingUpload = uri`; `RemotePage` consumes `pendingUpload` on entry)
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/RemoteFileTransferTest.kt`

**Interfaces:**
- Produces: `object RemoteFileTransfer` with `fun mkdirArgs(s, dropDir): List<String>` = `sshBaseArgs(s) + ["--","mkdir","-p",dropDir]`; `fun uploadArgs(s, localPath: String, remoteName: String, dropDir): List<String>` = `["-q","-o","StrictHostKeyChecking=accept-new","-o","BatchMode=yes","-o","ConnectTimeout=10", localPath, "${s.user}@${s.host}:$dropDir/$remoteName"]` (scp); `fun remoteDropPath(dropDir, remoteName): String` = `"$dropDir/$remoteName"`; `fun safeRemoteName(displayName: String?, mime: String?): String` — keep `[A-Za-z0-9._-]`, replace others with `_`, add an extension from the mime when missing, fall back to `upload-<epoch>`; `suspend fun run(executable: String, args: List<String>, timeoutMs: Long): CommandOutcome(exitCode, stdout, stderr)` on `Dispatchers.IO` with `childEnv()`.
- Flow in `RemoteVM.sendFile`: copy the content URI to `cacheDir/remote-upload/<safeName>` → `run(SSH, mkdirArgs)` → `run(SCP, uploadArgs)` → on success `session.writeText(remoteDropPath)` and toast; on failure toast with stderr. Temp file deleted afterwards.
- Consumes: Task 2 `RemoteCommands.sshBaseArgs/childEnv`, session from the manager.

- [ ] **Step 1: Failing tests**
```kotlin
@Test fun uploadArgsTargetDropFolder() = assertEquals("comrade@100.108.8.60:~/drop/shot.png", RemoteFileTransfer.uploadArgs(s, "/tmp/x/shot.png", "shot.png", "~/drop").last())
@Test fun safeRemoteNameStripsOddCharsAndAddsExtension() { assertEquals("my_photo.jpg", safeRemoteName("my photo", "image/jpeg")); assertEquals("a.b-c_1.txt", safeRemoteName("a.b-c 1.txt", null)) }
@Test fun safeRemoteNameFallsBackWhenEmpty() = assertTrue(safeRemoteName(null, null).startsWith("upload-"))
@Test fun mkdirArgsCreateDropDir() = assertEquals(listOf("--", "mkdir", "-p", "~/drop"), RemoteFileTransfer.mkdirArgs(s, "~/drop").takeLast(4))
```
- [ ] **Step 2: Run to verify fail** — `plenum-gradle :app:testPlenumDebugUnitTest --tests '*RemoteFileTransferTest*' -q 2>&1 | tail -3` Expected: unresolved `RemoteFileTransfer`.
- [ ] **Step 3: Implement** the object, the VM flow, the pickers, the share-handler action, strings `remote_sending` "Sending %s…", `remote_sent` "Sent, path typed at the cursor", `remote_send_failed` "Send failed: %s", `share_send_to_comrade` "Send to comrade terminal".
- [ ] **Step 4: Tests pass + build** — same commands as Task 3 Step 4 with `*RemoteFileTransferTest*`.
- [ ] **Step 5: Commit** — `git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote app/src/main/java/me/rerere/rikkahub/ui/pages/share/handler/ShareHandlerPage.kt app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/remote && git commit -m "feat(remote): send file/photo to comrade's drop folder and type its path"`

---

### Task 5: Tappable paths → fetch → in-app viewer → save to phone (milestone 2)

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemotePathDetector.kt` (pure)
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteFileViewer.kt` (sheet/dialog)
- Modify: `RemoteFileTransfer.kt` (`statArgs`, `downloadArgs`, `suspend fun download(s, remotePath, cacheDir): Result<File>` with the 64 MB cap), `RemotePage.kt` (a `AppTerminalViewClient` subclass whose `onTerminalTap(line, index)` runs the detector and opens the viewer), `strings.xml`
- Test: `RemotePathDetectorTest.kt`, additions to `RemoteFileTransferTest.kt`

**Interfaces:**
- Produces: `fun findRemotePathAt(line: String, index: Int): String?` — matches `(?<![\w/])(/(?:home|tmp|srv|var|opt|mnt|run|data|etc|usr|root|builds)/[^\s"'`<>()\[\]{}|;:]+)` and `~/[^\s"'`<>()\[\]{}|;:]+`, trims trailing `.,:;)` ; returns the match containing `index`. `fun statArgs(s, remotePath): List<String>` = `sshBaseArgs(s) + ["--","stat","-c","%s %F",remotePath]`; `fun downloadArgs(s, remotePath, localPath): List<String>` (scp, same options as upload, reversed); `suspend fun download(s, remotePath, cacheDir: File): Result<File>` — stat first; not `regular file` → failure("not a regular file"); size > `MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024` → failure("file is N MB, limit 64 MB"); else scp to `cacheDir/remote-view/<basename>` and return it.
- Viewer: `RemoteFileViewer(file: File, onDismiss, onSave)`: by extension — `png jpg jpeg webp gif` → `ImagePreviewDialog(images = [file.toUri().toString()], actions = { save button })`; `md` → `MaterialMarkdown` in a sheet; `txt log json yaml yml kt py sh glsl toml ini csv` and no-extension → `HighlightCodeBlock(code, language)` in a scrollable sheet; `pdf` and everything else → `Intent.ACTION_VIEW` through the app's existing `FileProvider` authority with grant-read flags. Save = copy into `MediaStore.Downloads` (`Environment.DIRECTORY_DOWNLOADS`, `RELATIVE_PATH = "Download/Plenum"`), toast with the file name.
- Consumes: Task 1 `AppTerminalViewClient.onTerminalTap`, Task 2 settings/manager, Task 4 `run`.

- [ ] **Step 1: Failing tests**
```kotlin
@Test fun findsAbsolutePathUnderTap() = assertEquals("/home/comrade/tmp/render_0012.png", findRemotePathAt("Saved to /home/comrade/tmp/render_0012.png, open it", 25))
@Test fun findsTildePathAndTrimsPunctuation() = assertEquals("~/shots/a.png", findRemotePathAt("see ~/shots/a.png.", 8))
@Test fun ignoresTapOutsideAnyPath() = assertNull(findRemotePathAt("Saved to /tmp/x.png now", 2))
@Test fun doesNotMatchUrlPaths() = assertNull(findRemotePathAt("https://example.com/home/x", 20))
@Test fun statArgsAskSizeAndType() = assertEquals(listOf("--", "stat", "-c", "%s %F", "/tmp/x.png"), RemoteFileTransfer.statArgs(s, "/tmp/x.png").takeLast(5))
@Test fun sizeAboveLimitIsRefusedBeforeDownload() { /* fake runner: stat → "70000000 regular file"; download() → failure containing "limit 64 MB"; scp runner never called */ }
@Test fun downloadFailureReturnsFailureWithStderr() { /* fake runner: stat ok, scp exit 1 stderr "scp: /tmp/x: No such file" → failure message contains it */ }
```
(`download` takes a `runner: suspend (String, List<String>) -> CommandOutcome = RemoteFileTransfer::run` parameter for these tests.)
- [ ] **Step 2: Run to verify fail** — `plenum-gradle :app:testPlenumDebugUnitTest --tests '*RemotePathDetectorTest*' --tests '*RemoteFileTransferTest*' -q 2>&1 | tail -3` Expected: unresolved `findRemotePathAt`, `statArgs`.
- [ ] **Step 3: Implement** detector, transfer additions, viewer, tap wiring, strings `remote_fetching` "Fetching %s…", `remote_fetch_failed` "Could not fetch: %s", `remote_saved_to_downloads` "Saved to Download/Plenum/%s", `remote_open_externally` "Open with…".
- [ ] **Step 4: Tests pass + build APK** — `plenum-gradle :app:testPlenumDebugUnitTest --tests 'me.rerere.rikkahub.ui.pages.remote.*' 2>&1 | tail -2 && plenum-gradle :app:assemblePlenumRelease 2>&1 | tail -2; plenum-gradle --stop` Expected: PASS, BUILD SUCCESSFUL.
- [ ] **Step 5: Phone milestone 2 (announce)** — install; in `claude` session ask Claude Code to print a png path and a .md path; tap each → image viewer / markdown sheet; save the image → appears in Download/Plenum; COPY / COPY×5 / PASTE round trip; FILE → pick a photo → path typed at the cursor and file present in `~/drop` on comrade (`ls ~/drop`). Record outcome.
- [ ] **Step 6: Commit** — `git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/remote && git commit -m "feat(remote): tappable paths with in-app viewer and save to phone"`

---

### Task 6: Record the new state

**Files:** `scope.md` (append), `/home/comrade/homelab/docs-consolidated/80-pixel-apps.md` (Plenum section: step 3 done, how to use), memory `project_plenum_rikkahub_swap.md` + `MEMORY.md` line.

- [ ] **Step 1:** scope.md dated entry: commits, APK sha256, decisions made during the step (segmentation heuristics, 64 MB cap, drop folder behaviour, what the picker shows).
- [ ] **Step 2:** docs + memory as above.
- [ ] **Step 3:** `git add scope.md docs/plans/2026-11-09-plenum-step3-remote-tab.md && git commit -m "docs: step 3 done (remote tab)" && git push marx plenum`
