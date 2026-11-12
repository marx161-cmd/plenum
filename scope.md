# scope.md — Plenum (RikkaHub fork)

> Append-only. Never overwrite or delete an entry. If a decision changes, add a new dated entry
> saying what changed and why; the old entry stays. Style follows
> `~/builds/amd/shader-backdrop/HANDOFF.md`.
>
> Machine: **comrade** (builds, cross-compiles to aarch64). Device: **Pixel 10 Pro "blazer"**
> (crDroid, Termux UID 1000 = `android.uid.system`). Project root:
> `/home/comrade/builds/android/rikkahub/rikkahub/` (upstream clone, our work on branch `plenum`).
> Old Plenum (Agora fork) stays at `/home/comrade/builds/android/agora/Agora/` for reference only.

## 2026-11-07 — Decision: replace Plenum, don't refactor it

**Problem (user):** Plenum (our Agora 2.0.0 fork, `com.termux.plenum`) is never used: "clunky
and heavy". Either refactor on a newer upstream, or replace.

**Rejected:**
- *Rebase onto upstream Agora v2.1/v2.2.* Kotlin doubled (77k → 165k lines), release notes add
  features (Skills, Phone Use, Remote, HTML cards), nothing about speed or size; v2.2 went
  GPL-3.0; our 6 feature commits would need re-porting. Direction is the opposite of the goal.
- *Terminal agents in Termux (Crush, opencode CLI, Codex CLI).* User: "i asked for apps for a
  reason, i want sth that can do chats and coding".
- *Operit.* Heavier than Agora. *Chatbox.* Chat only.

**Chosen base: RikkaHub** (`rikkahub/rikkahub`, v3.1.1 of 2026-10-24, AGPL-3.0). Lightweight
chat + coding app; providers = sealed `ProviderSetting` in `ai/`; workspaces behind one
`WorkspaceBackend` interface (`workspace/src/main/java/me/rerere/workspace/WorkspaceBackend.kt`)
with two implementations (local proot Alpine, SSH); ships Termux's terminal-view and its own
`:terminal` emulator module; MCP + Skills; single arm64 APK.

**Identity:** rename to **Plenum**, package **`com.termux.plenum`** (same as today), overwrite the
installed app. User: "rename to plenum simply and overwrite plenum thats easier".

**Install path:** straight system-app update via `blazer-sysapp-update`. RikkaHub versionCode 194
> installed Plenum vc30, so it applies on top. Rollback = the backed-up old APK, until the next
OTA promotes whatever wins. User: "directly sys update and we can still roll back til next ota".

**Backup (done 2026-11-07):** `~/builds/android/plenum-backup-20261107/` — ROM prebuilt
`plenum-rom-vc26.apk`, installed `plenum-2.0.0-vc30-data.apk`, `plenum-data.tgz` (1.76 GB,
includes chat DB `agora_db`).

**Ported from old Plenum — ONLY these** (user: "lora steering is the only important part next
to the npu gemma"):
1. **Termux workspace backend** — third `WorkspaceBackend` implementation, modelled on old
   Plenum's `sandbox/TermuxSandboxManager.kt`: app runs as UID 1000 shared with Termux, calls
   `/data/data/com.termux/files/usr/bin/bash` directly, keeps the same blocks (root escalation,
   reboot, writes to block devices). Becomes the default workspace; Alpine download hidden.
2. **NPU Gemma chat** via npud — new `ProviderSetting` subclass; carry over the npud client
   (old `api/npud/`, ~130 lines) and what `api/litert/` needs. Known catch: npud has been OFF
   since 2026-10-29 (OOM trouble); this path has no backend until npud runs again.
3. **LoRA steering** (old commit `0e315f80`: `BaseOpenAiProvider`, `GenerationRequestBuilder`,
   `LlmProvider`).

**Not ported:** DocRag/PhoneRag tools, sub-agent, opencode coding screen, Chat Island pill,
backdrop art.

## 2026-11-08 — Addition: remote agent tab (comrade's Claude Code + opencode sessions)

**Why (user):** the official Claude app's Claude Code tab misbehaves on the Pixel (microG, no
Google Play). The terminal already receives everything the app does (images as "[Image #1]",
file paths) but can't display or click it; an app can.

**Facts established 2026-11-08:**
- Claude Code *Remote Control* is closed: only claude.ai/code and the Claude app can connect,
  protocol unpublished. Not an option for a third-party client.
- The app is UID 1000 = Termux. It can run Termux's own `ssh`/`tmux` with Termux's keys and
  attach to comrade's tmux sessions (`claude`, `opencode-serve`, …) exactly as the user does
  from Termux today. Full system read/write on the phone; SSH both ways over Tailscale.
- Everything Claude Code reads or produces on comrade (renders, screenshots, pulled captures)
  is a file on comrade's disk and the TUI prints its path. Files the phone sends are files the
  app already has. So **the session transcript never needs to be read.**

**Rejected along the way (recorded so they don't come back):**
- *Bridge on comrade (Agent SDK / `claude -p` stream-json) feeding a chat UI.* Unnecessary once
  tmux attach is free; it also reintroduced a "one driver at a time" rule and a dependency on
  Claude Code internals.
- *Parsing the session transcript (`~/.claude/projects/<proj>/<id>.jsonl`) for images.* Internal
  format; not needed (see facts).
- *Scraping the tmux screen into chat bubbles.* The pane is a drawn screen (wrapped, redrawn,
  collapsed "… +12 lines"); parsing it back into messages breaks on every TUI change.
- *Old Plenum "Coding" screen as a model.* User: "barely usable, more clunky than the terminal".
  It was a separate 541-line bespoke screen (`ui/coding/CodingScreen.kt`): plain `Text()`, no
  markdown/code/diff rendering, no images, tool output cut at 6000 chars, own drawer, full
  message refetch per event. **Rule: never build a second chat UI.**

**Chosen design — "the terminal is the truth, add the upsides bubbles have on top"** (user):
- **Embedded terminal** (RikkaHub's termux terminal-view + `:terminal` module) that runs
  Termux's `ssh` to comrade and attaches to a tmux session. **Session picker** lists comrade's
  tmux sessions, so Claude Code and opencode are both just entries. Attaching IS the session:
  full TUI, typing works mid-turn, prompts/approvals/slash commands work, no second writer.
- **Button row** above the keyboard:
  - *Copy last output* / *copy last 5 outputs* — segmented by the TUI's own markers (Claude
    Code: reply bullet and prompt line; opencode: its equivalents). Best effort; worst case
    copies a bit extra.
  - *Paste* from clipboard — bracketed paste, delivered in one piece, not keystrokes.
  - *Send file / photo* — pick or share → `scp` to a drop folder on comrade → type the path at
    the cursor.
  - *Long-press copy = peek*: shows that output segment as rendered markdown in a sheet
    (approved 2026-11-08: "great add on").
- **Tappable paths** in terminal output → fetched over Tailscale → in-app viewer by type
  (image, text/code, PDF) with a *save to phone* button (reverse direction).
- opencode's HTTP server on comrade (`opencode-serve.service`, 100.108.8.60:4096) stays
  available but is **not** used in v1.

**Order of work (approved 2026-11-08):**
1. Fork setup: branch `plenum`, rename/package/signing, builds and installs over Plenum as
   system app, boots to a working chat. (Milestone: app replaces Plenum on the phone.)
2. Termux workspace backend + NPU Gemma provider.
3. Remote tab: terminal + SSH/tmux attach + session picker; then button row, tappable paths,
   drop folder, peek sheet.
4. LoRA steering (only matters once npud is back on).

**Verification per step:** build on comrade with `./gradlew`, install with
`blazer-sysapp-update`, user confirms on the phone. Phone tests are batched and announced
(they take over the device).

## 2026-11-08 — Correction: LoRA steering targets the AMD llama.cpp models, not Gemma

**User:** "the lora steering actually isnt mainly for gemma but for my AMD side models i can run
in llama". Verified against old commit `0e315f80`: two toggles (disinhibition, abliteration) add a
`lora: [{id, scale}]` adapter list to the **OpenAI-compatible Chat Completions request**, i.e.
llama.cpp's `llama-server` on comrade (RX 9060 XT, ROCm). It does not touch npud or the NPU path.

**Consequences:**
- The 2026-11-07 line "LoRA steering (only matters once npud is back on)" is wrong. LoRA has no
  dependency on npud.
- In RikkaHub it lives in the OpenAI-compatible provider (`ai/` module request builder) plus a
  per-chat advanced-settings toggle pair, same shape as before.
- **Order changes:** LoRA moves from step 4 into **step 2** alongside the Termux workspace and
  NPU provider, since it is the same provider-layer work. Step 4 is gone; the remote tab is the
  last step.

## 2026-11-08 — Step 1 done: Plenum = RikkaHub 3.1.1 `plenum` flavor, installed vc194

- Branch `plenum`, commits `aa75cc2a` (Firebase/Google services removed: no `google-services.json`,
  microG device; 5 analytics call sites, Koin providers, plugins, deps) and `cf3dfd28` (`plenum`
  flavor: `applicationId com.termux.plenum`, `versionNameSuffix -plenum`, `IS_PLAY_STORE=true` =
  no self-update, flavor manifest `sharedUserId=android.uid.system`, `app_name=Plenum` in all 8
  locale sets, old Plenum adaptive icon, signing fallback to `TERMUX_*` gradle properties).
- Kotlin package/namespace stays `me.rerere.rikkahub` on purpose (small upstream diff).
- Build: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:assemblePlenumRelease`; needs
  `local.properties` with `sdk.dir` and `web-ui` deps (`pnpm@10` via corepack — the corepack
  shim cannot run pnpm 12). Stop daemons after building (`./gradlew --stop`): a build pushed
  comrade to 2 GB free.
- APK: `app/build/outputs/apk/plenum/release/app-plenum-arm64-v8a-release.apk`, 15 MB,
  sha256 `498afca1b666aa99d937d58c824f34aa67f3e90ee8900f0fa3f2547c198cc1f0`, signer ce89479e
  (CN=marx platform key). Installed with `blazer-sysapp-update install com.termux.plenum <apk>`
  over ROM vc26 / overlay vc30; `pm clear` freed 2.1 GB of old Plenum data (backup at
  `~/builds/android/plenum-backup-20261107/`).
- Accepted by user 2026-11-08: "looks like its working smoothly, deepseek api set up".
- Rollback: `blazer-sysapp-update rollback com.termux.plenum` (back to ROM vc26), then
  `adb install -r -d ~/builds/android/plenum-backup-20261107/plenum-2.0.0-vc30-data.apk`.
- OTA trap: the ROM prebuilt is vc26; the next OTA must carry a Plenum prebuilt with
  versionCode ≥ 194 or this overlay shadows it (see 80-pixel-apps.md).
- Next: step 2 (Termux workspace backend, NPU Gemma provider, LoRA toggles for llama.cpp).

## 2026-11-09 — Step 2, Tasks 1–3 done; Task 4 open

- Termux workspace backend (9d506c7f), app wiring (50656e4a), npud provider (ea64209a), plus a
  review fix pass (next commit). Workspace suite 64 tests, ai suite 296, app workspace/npud tests pass.
- Deviation from the step-2 plan, on review: Termux **home is not approval-free**. Writable roots are
  `~/plenum/<id>` and `$PREFIX/tmp` only; writes elsewhere (dotfiles, `~/.termux/boot`, `~/.ssh`) go
  through the normal approval prompt, because a login shell would run them next. Tool paths are
  normalized before the writable check (`..` traversal), timed-out commands kill their whole group,
  a missing Termux folder is recreated instead of marking the workspace BROKEN, uploads get real paths.
- Termux workspaces get their own system prompt (no proot mounts; `pkg install`; real permissions);
  a Termux workspace delete keeps `~/plenum/<id>`.
- npud: `ProviderSetting.Npud` (socket path only), NPU in the add-provider list, non-streaming.
  `Types` (the per-model override type switch) deliberately does not include it.
- **Task 4 (LoRA sliders) not implemented** in this session; the plan's Task 4 spec stands as written.
- Plenum flavor hides the Local (proot) workspace type via `BuildConfig.TERMUX_WORKSPACE_ONLY`.
- 2026-11-09 ~02:50 user acceptance on the phone: Termux workspace write/read/shell all working ("everything looks good"); NPU not yet tried (npud off).

## 2026-11-09 — Remote tab: open points decided, spec frozen for planning

Design as recorded on 2026-11-08 (terminal is the truth; attach to comrade's tmux over Termux's own
ssh; session picker; copy-last / copy-5 / paste / send-file row; long-press copy = markdown peek;
tappable paths → in-app viewer with save-to-phone). Decided today with the user:
- **Placement:** an entry in the chat drawer (next to Assistants/Settings) plus an item on the
  Extensions page. No bottom tab bar.
- **Connection:** `ssh -l comrade 100.108.8.60` over Tailscale SSH (no keys; the default login
  name `system` is rejected by Tailscale SSH — verified from the phone's Termux). Host and login
  editable in Settings. Sessions are read live with `tmux ls` on comrade's default socket;
  `tmux-server.service` (2026-11-09) owns that server, so attaching/detaching never kills it.
- **Drop folder** for files sent from the phone: `~/drop/` on comrade; the path is typed at the
  terminal cursor after the upload.
- **Order of delivery:** (1) terminal + ssh/tmux attach + session picker, (2) copy/paste row,
  (3) send file/photo, (4) tappable paths + viewer + save-to-phone, (5) markdown peek sheet.
  Each builds and installs; user confirms on the phone in one batch per milestone.
- Reuse: `:terminal` module (`LocalPtyTransport` running `$PREFIX/bin/ssh`), the workspace
  terminal page's TerminalView wiring and extra-keys bar (extract a shared composable),
  `ImagePreviewDialog`/`ZoomableAsyncImage`, `MaterialMarkdown`, `HighlightCodeBlock`.

## 2026-11-09 — Step 3 done: Remote tab shipped (commits 84d11dae..feefaa9a)

- Installed on the Pixel (arm64 APK sha256 904bfb89…, vc194). User-verified: tmux attach to `claude`,
  typing, keyboard room, compose bar ("we got a working text box"). FILE, share, tappable paths and
  the drawer section are built and reviewed but not yet exercised on the phone.
- Decisions made during the step (all user-driven or review-driven):
  - Buttons live in a **left-edge shelf** (ModalNavigationDrawer), not a row above the keyboard.
  - **Compose bar** (real text field, autocorrect) under the terminal; ⏎ = bracketed paste + Enter,
    hold = paste only; Enter withheld when an approval prompt is on screen; off switch in the top bar.
  - Drawer: comrade's tmux sessions are **their own section under the chats** (ConversationList
    footer); the Remote circle in the action row was removed; action icons tinted onPrimaryContainer.
  - All remote commands are sent to comrade as ONE pre-quoted string (`shQuote`, `~/` kept
    expandable): ssh joins argv and bash re-splits it — the plan's unquoted `-F #S` / `%s %F` could
    not work. Path detector rejects shell metacharacters.
  - COPY / COPY×5 / peek read `tmux capture-pane -p -J -S -3000` (alternate screen has no local
    scrollback), local screen as fallback. 64 MB cap on fetched files; `stat -L`.
  - Share sheet: `*/*` SEND filter; EXTRA_STREAM read as the Parcelable Uri (upstream read a String).
- Deferred (ledger `.superpowers/sdd/2026-11-09-plenum-step3-remote-tab/progress.md`): drop-name
  collisions, "Sent" toast after disconnect, trailing-blank tap, wrapped paths, describeExit text,
  picker spinner, watchExit tests.
- **Later add-on (user):** Media Creation → comrade ComfyUI (OpenAI-compatible image shim or provider).
- Step 2 Task 4 (LoRA sliders) is still open.

## 2026-11-09 — Remote tab layout + per-agent keys (user decisions, after first phone use)

- **Left edge = the normal chats drawer** (same `ChatDrawerContent` as a chat): a tmux session is
  "a conversation window", no back arrow. Supersedes the left-edge shelf from the step-3 entry.
- **Shelf moves to the right edge**, opens ONLY from an edge swipe in the **top half** of the screen
  (the user's back gesture uses the bottom half), and the panel is **half the screen tall** so it
  doesn't hide the terminal. Swipes elsewhere must never open it (it made scrolling near impossible).
- **Key sets per session**, chosen by session name (claude / opencode / anything else = generic),
  copy/paste/send-file kept for all. Verified against installed versions 2026-11-09:
  - Claude Code 2.1.319: Esc, Esc Esc, Shift+Tab (mode), Ctrl+O (transcript), Ctrl+T (todos),
    Ctrl+C, `/model`, `/effort`, `/clear`, `/compact`, Ctrl+B (= tmux prefix, opens tmux's menu),
    Ctrl+B Ctrl+B (tmux passes one Ctrl+B through = background the running task).
  - opencode 2.2.5 (leader Ctrl+X): Shift+Tab (agent cycle, NOT Tab), leader+a (agent list),
    leader+m (model list), Ctrl+P (command palette), leader+l (sessions = resume), leader+n (new =
    clear), leader+c (compact), leader+u / leader+r (undo / redo), Ctrl+T (variant), Esc (interrupt).
- **Hide `opencode-serve`** from the session list (it is the opencode server, not a chat).
- **scp fix:** the Pixel's OpenSSH 10.6 scp uses SFTP, so the shell-quoted remote path arrived with
  literal quotes ("dest open 'drop/…': No such file"). Use `-O` (legacy protocol, remote shell
  expands the quoting) for upload and `-O -T` for download (strict filename check rejects the
  quoted name). Tested from the phone both ways.
- **tmux prefix moved to Ctrl+Space** (user, 2026-11-09; `~/.tmux.conf`, live on the server): Ctrl+B
  now reaches Claude Code directly (background task). The claude key set gets one plain Ctrl+B and a
  "tmux" button that sends Ctrl+Space (NUL) instead of Ctrl+B / Ctrl+B Ctrl+B.
- **tmux sessions pinned ABOVE the chats** in the drawer (user 2026-11-09: "theyre all the way below everything").
- Installed 07:03 (APK sha256 e59fbf36…). Accepted by user 2026-11-09: "thats so much more usable".

## 2026-11-09 — Addition: tmux read-aloud (per-session toggle, Kokoro voice)

**User intent (2026-11-09):** be outside with the phone in the pocket and hear every step the agents in
comrade's tmux sessions (claude, opencode) take — "every single step spoken out, no tool output but the
intermediate steps, so I know if I need to interact". Screen off, headphones, fully automatic once a
toggle is on. The user rejected a comrade-side daemon design (DeepSeek, opencode session
`ses_e40137976ffetnnLovgwFsfTOw`: transcript tailing + SSE + new TCP protocol) as "too much plumbing":
**route it through Plenum's existing read-aloud, give each tmux session a toggle, grab the text the
terminal already shows.**

**Facts verified live before deciding:**
- The voice the user knows ("TT5"/"whisper" in conversation) is **Kokoro**: `kokoro-tts.service` on
  comrade, CPU, `127.0.0.1:8774`, `POST /speak` -> PCM, `textclean.py` in front. The IME megaphone key
  (SpectreBoard -> UDTTSR -> ssh `speak-text`) uses it: 32 jobs in 30 days. F5-TTS served 0 requests
  and was **disabled for good 2026-11-09** (it idled on the dGPU with ~950 MB VRAM).
- Plenum's TTS stack: `speech/` module, `TtsController` (160-char `TextChunker`, prefetch 2, ExoPlayer
  `AudioPlayer` that plays MP3/WAV bytes and wraps PCM into WAV), providers incl.
  `TTSProviderSetting.OpenAI` (`POST {baseUrl}/audio/speech`, body `model/input/voice/response_format=mp3`,
  whole body = one chunk). `CustomTtsState.speak(text, flushCalled=false)` appends to the queue.
- **Both tmux panes run on the alternate screen with `history_size 0`** (claude 2.1.319 and opencode
  2.2.5, pane 58x46 = the phone client). So there is NO scrollback anywhere: `capture-pane -S -3000`
  (COPY) and the phone's local terminal buffer both only ever see the visible screen. The readout is a
  **screen diff**, best effort, same class as COPY.
- Claude Code frame anatomy (captured): reply paragraphs `● text…` (U+25CF; the segmenter's `⏺`
  U+23FA must be accepted too), tool call = `● <Bash description>` followed by `⎿  $ cmd` result lines,
  collapsed `Ran N shell commands`, spinner `✢/✻/· Transmuting… (3m 46s · ↓ 12.4k tokens)`, turn end
  `✻ Worked for 1m 5s · done 4:18 PM`, user echo `❯ text`, chrome = `────` rules + `❯ ` input box +
  `⏵⏵ bypass permissions…` status line. opencode = box-drawing chrome (`┃`, `╹▀▀`), status footer.

**Decisions:**
1. **Text source = tmux `capture-pane -p -J` polled over ONE persistent non-PTY ssh per toggled
   session** (the loop is an inline command string in `RemoteCommands`, like the others; no new file on
   comrade; frames separated by a control char; ~1.5 s period). Chosen over diffing the phone's local
   terminal buffer because (a) it does not add a tmux client (an attach resizes the shared pane), (b) it
   works with the Remote screen closed, (c) the content is identical (alternate screen, see above).
   Phone-local buffer diff stays the documented fallback.
2. **Spoken / skipped** (pure-Kotlin classifier, unit-tested, lives next to `TerminalOutputSegmenter`):
   speak `●` narration paragraphs; speak tool calls as their description line ("Running: …" prefix
   dropped if the line already reads like one); speak questions/approval menus (`Do you want to`,
   `❯ 1. Yes`, AskUserQuestion boxes) in full; speak the turn end as "Done"; skip `⎿` result lines,
   `Ran N …` summaries, spinner/status/chrome, user echo, `✻ Worked for …` details beyond "Done";
   thinking is never on screen. Blocks = blank-line separated; a block is spoken once it is stable
   across two frames and something sits below it (not the still-streaming paragraph). Dedupe by
   normalised block text, plus prefix/suffix match so a block cut at the top of the screen is not re-read.
3. **Voice path = Plenum's own TTS**, provider `OpenAI` pointed at Kokoro. Kokoro gets an
   OpenAI-compatible `POST /v1/audio/speech` route (`input/voice/speed/response_format` wav|mp3|pcm;
   mp3 via ffmpeg libmp3lame, present) and binds `100.108.8.60` in addition to `127.0.0.1`
   (tailnet only; bearer token accepted and ignored — tailnet is trusted, see feedback memory).
   `/speak` and the megaphone path are untouched. The plenum flavor seeds a "comrade Kokoro" TTS
   provider (`http://100.108.8.60:8774/v1`, voice `af_heart`, speed 1.1) and selects it when the
   user has not chosen a provider yet; the chat read-aloud button then also speaks with Kokoro.
4. **Toggle** = speaker icon on each tmux row in the drawer's comrade section (and the Remote top
   bar for the open session). Toggled names persist in `RemoteTerminalSettings.readAloud: Set<String>`
   so they survive restarts and the box reboot; a reconnect loop keeps polling when ssh drops.
5. **Screen-off** = `RemoteReadAloudService`, foreground type **`mediaPlayback`** (new permission
   `FOREGROUND_SERVICE_MEDIA_PLAYBACK`; NOT `dataSync`, which Android caps at 6 h/day), its own
   `TtsController` instance (not the Compose-scoped one), partial wake lock while speaking, ongoing
   notification with the toggled session names and a Stop action (= all toggles off). Starts from the
   drawer toggle; `BOOT_COMPLETED` restart deferred until the user asks. Audio focus: transient
   may-duck. Headphone-only routing: NOT in v1 (user to decide after first use).
6. **Ordering/backlog v1:** everything appended in order (`flush=false`), one voice. Preemption of
   narration by questions and backlog compression are deferred until the first pocket test shows
   they are needed.
7. Build order: (a) Kokoro route + bind + seeded provider — testable immediately with the chat
   read-aloud button; (b) classifier + poller with unit tests on captured frames; (c) service +
   toggles + notification; (d) phone test outside, then decide on preemption/headphone gating.

## 2026-11-09 — tmux read-aloud: source corrected (user decisions, same day)

Supersedes decisions 1, 4 and 5 of the entry above; the rest (voice path, classifier, ordering, build
order) stands.

- **Why the screen is all there is:** Claude Code 2.1.319 renders with its `tui: "fullscreen"`
  renderer (feature-gated default): alt screen + *virtualized scrollback inside Claude Code* — it
  repaints a viewport in place, so tmux history stays at 0 lines and turning `alternate-screen off`
  in tmux would only smear repaints onto the main grid. The user's swipe-scrolling is Claude Code
  redrawing its own history (mouse tracking on). Switching to `tui: "default"` (classic main-screen
  renderer; env `CLAUDE_CODE_DISABLE_ALTERNATE_SCREEN=1`) or `axScreenReader: true` would give tmux
  and Plenum real scrollback — **kept as the documented fallback**, not done (changes the desktop look,
  needs Claude restarts). opencode (Bubble Tea) has no such switch.
- **Transcript tailing rejected again** (user: we worked around the transcript yesterday because its
  format churns; if we fell back to it now we could have used it from the start). Not an option.
- **ssh capture-pane poll rejected**: 1.5 s polling loses fast long answers; the phone's emulator
  already receives every redraw frame.
- **Headless background attaches rejected** (user). The Remote screen's one live session already
  survives leaving the screen (verified on the phone 2026-11-09: Plenum's `ssh -tt … tmux new-session -A`
  kept running while the user was elsewhere). **That live session is the source.** Plenum's chats are
  NOT a source (tmux sessions were deliberately never mapped to chat bubbles, 2026-11-08). Termux is
  not a source (0 Termux sessions on the phone; separate process, would need new IPC).
- **Toggle = speaker icon in the Remote screen's top bar, for the open session.** Switching sessions
  switches what is read. Two sessions at once = a second attach, later only if asked. State persisted
  (`RemoteTerminalSettings.readAloud: Boolean`) so reopening the screen keeps reading.
- **Service** (`RemoteReadAloudService`, type `mediaPlayback`) only keeps the process alive and owns
  audio with the screen off; it attaches nothing. Stop action in its notification = toggle off.
- **Frame diff on the live emulator** (text-changed callback, debounced ~400 ms): blocks that are stable
  across two frames and have something drawn below them are classified and spoken once; dedupe by
  normalised text plus prefix/suffix match (top-cut blocks, user scroll-back). Known loss: text that
  appears and leaves within one repaint; streaming makes this rare; fallback = `tui: "default"`.
- opencode: same code path on its live session; chrome patterns for its box drawing; best effort.

## 2026-11-09 — tmux read-aloud SHIPPED (commits 149bc3a8..9fe51a73, plan `docs/plans/2026-11-09-plenum-tmux-read-aloud.md`)

- **User verdict (first install 18:03, phone test in the pocket): "Everything works perfectly"**, and later, hearing
  this session narrated: "insanely convenient". Only remark: scrolling back through Claude Code's history reads
  older blocks → user: toggle off while scrolling, fine. **Accepted limitation**, not a bug to chase.
- Built as planned (6 tasks, TDD, native execution, ledger `.superpowers/sdd/2026-11-09-plenum-tmux-read-aloud/`):
  Kokoro `POST /v1/audio/speech` (+ bind 100.108.8.60, `~/kokoro-tts/openai_compat.py`, 9 tests) → plenum flavor seeds
  and selects TTS provider "comrade Kokoro" (`BuildConfig.IS_PLENUM`) → `ReadAloudNarrator` (frame diff, 18 tests on real
  captures) → `RemoteSessionManager.screenChanged` tick per redraw → `ReadAloudEngine` (debounce 400 ms) →
  `RemoteReadAloudService` (`mediaPlayback` FGS, own TtsController, wake lock, Stop in notification) → speaker toggle in
  the Remote top bar, setting `remoteTerminal.readAloud`. The chat read-aloud button speaks with Kokoro too.
- Deviations from the plan, all ledgered as rulings: first frame after toggle-on only seeds (nothing on screen is
  read back); Tool/Ask blocks are complete once stable; tick hook = `AppTerminalSessionClient(onTextChanged)` (a
  wrapper would have broken the TerminalView hand-over); `screenChanged` replay = 1; narrator reset on session NAME
  change; provider followed live from settings.
- Fresh-reviewer pass (0 critical / 3 important / 7 minor) → fixed in 9fe51a73: Kokoro switch only on first seed
  (System TTS selectable again; user: "doesn't matter, if comrade is down I have no tmux either" — kept, harmless);
  top-cut `⎿` result continuation lines never spoken; an approval menu / tool call that just appeared is announced even
  if the same words were heard before; empty `❯` input line is chrome. **Found on the way: `remoteTerminal` settings
  (host/login/drop folder/last session/compose bar) had never been registered in `SETTINGS_FIELDS` since step 3, so
  they never reached disk** — registered as `remote_terminal`; the read-aloud toggle now survives app restarts.
- Deferred minors (ledger): START_STICKY cold restart greets/stops on dummy settings (no crash); wake lock not
  re-acquired after 10 min of continuous speech; an exception in one frame ends narration silently; Kokoro
  Content-Length unguarded; PlenumTtsDefaultsTest is plenum-flavor-only; debounce starvation not measured.
- Fallback if the screen diff ever loses text: Claude Code `"tui": "default"` (classic renderer = real scrollback);
  `axScreenReader` exists too. Not done, not needed so far.
- Open ideas, not asked for: both sessions at once (second attach), preemption of narration by questions, headphone-only
  routing, voice replies via `dictate-piece`.
- Final build installed 2026-11-09 18:38:40 (3.1.1-plenum, arm64 APK sha256 3205d64a…) via `blazer-sysapp-update`; still vc194, same OTA trap as before.

## 2026-11-11 — Remote screen polish: compose bar over the tmux input, slimmer top bar (user, screenshot 22:12)

- **Compose bar overlays the bottom of the terminal** instead of sitting below it (user: "be on top of the tmux
  text box so I dont have this huge unused space above it"). The terminal keeps the full height; the bar covers
  Claude Code's own input box / mode line / tmux status row.
- **Safety addition (mine, flagged to the user):** while an approval prompt or selection menu is on the screen
  (`looksLikeApprovalPrompt` on the screen tail, now also matching "Enter to select"), the bar hides so the menu
  is never covered; it comes back when the menu is gone.
- **Top bar = read-aloud, compose-bar toggle, X only.** Removed: shelf (⌘ — the right-edge swipe still opens it),
  sessions (cloud — the drawer lists the sessions), connection settings (gear — user: not needed). Reason: the
  read-aloud button sat under the camera cutout and the cutout tap opens Termux (Guake overlay).
- Open from the same report: tapping printed paths does nothing yet; read-aloud flaky — both still to diagnose.

## 2026-11-11 — read-aloud reliability + pause other media (user: "super flaky", re-reads, reads my message)

- **Diagnosed on real frames, not guessed:** recorded ~650 changed frames of the `claude` pane (capture-pane every
  0.4 s + the tmux status row), replayed them through the narrator (`ReadAloudReplayTest`, skipped unless
  `READALOUD_FRAMES` is set). Causes found:
  1. user message: only the `❯` line was dropped; its wrapped continuation lines (and the queued-message hint
     "ctrl+x ctrl+s to send now") were read as narration;
  2. grouped tool calls without their own `●`: the narrator read the command's wrapped lines under `⎿`;
  3. running tools: Claude Code ticks a live timer on the description ("· 4s", "· 5s"…); the block key changed every
     second and the "fresh tool call" rule re-read the description each tick (= "re-reads when you stall");
  4. Claude Code's input box writes a NO-BREAK SPACE after `❯`, so `\s`-based chrome patterns missed it;
  5. 2.1.x tool-group summaries ("Listed 1 directory, ran 4 shell commands", "● Running 1 shell command…").
- **Fixes:** echo = prompt line + continuation up to the next blank line, never spoken and remembered (a top-cut
  tail stays quiet); NBSP → space before matching; tmux status row + update notice = chrome; timers stripped; any
  block with `⎿` = tool, description only; stability judged on the spoken text, "fresh" repeat only for approval
  menus (Ask), not tool descriptions; summary regex widened. 6 new regression tests from the real frames.
- **Pause other media while the voice talks — NOT via audio focus.** User: the phone ignores audio focus on
  purpose (voices over music while the volume is in reach); only the pocket read-aloud must pause players.
  → `RemoteReadAloudService` pauses every *playing* media session (MediaSessionManager, MEDIA_CONTENT_CONTROL, held
  by Plenum as UID system; declared in the plenum flavor manifest) when speech starts and resumes exactly those
  (if still paused) 1.5 s after the last sentence. Chat read-aloud unchanged.

## 2026-11-11 — read-aloud source = agent transcripts (replaces the screen narrator) — DRAFT, awaiting user OK

**Why:** the screen narrator can only read what is drawn. Claude Code paints whole paragraphs at once, so any reply
taller than the visible rows (keyboard up ≈ 15 rows) loses its top — user lost the start of a reply on 2026-11-11.
The 2026-11-09 rejection of transcripts ("the format churns") was **measured** on 2026-11-11 and did not hold:
Claude Code, 11 versions 2.1.284..2.1.321 — core reading fields identical in every version; opencode, ~45 versions
since 2026-03 — one storage break (2.0.29, 2026-10-14), text/tool-name fields unchanged since. User then chose
transcripts for both tools, with no fallback.

**Shape (user: "we already have the plumbing … just make it arrive the same way"):**
- Only the *source of the text* changes. Everything downstream stays as shipped: `RemoteReadAloudService`
  (mediaPlayback FGS, wake lock, notification + Stop), its `TtsController` → comrade Kokoro, the media-session pause,
  the speaker toggle in the Remote top bar, "read the OPEN tmux session".
- **comrade:** one script, `~/bin/agent-say-feed <tmux-session>`, prints one utterance per line on stdout while it
  runs. It finds the agent in that tmux pane (pane pid → `claude` / `opencode` process → its working folder), follows
  the newest transcript there (new file after `/clear` is picked up), and emits only what is NEW after it started
  (nothing read back on toggle-on).
  - Claude: `~/.claude/projects/<cwd>/<session>.jsonl`, main thread only (`isSidechain` false, no subagent files).
  - opencode: `~/.local/share/opencode/opencode.db` read-only, `session_message` of the newest session for that folder.
- **Spoken:** the agent's text, a short line per tool call (its description / name + target, never input bodies or
  output), menu questions (Claude AskUserQuestion), and "Done" at turn end. **Never:** the user's own messages,
  thinking/reasoning, tool output.
- **Each record is spoken exactly once** (keyed by its id), so scrolling, screen size and the keyboard no longer matter.
- **Plenum:** the service runs `ssh … agent-say-feed <session>` (same Termux ssh as the Remote terminal) and passes
  each line to the existing `controller.speak(…, flush = false)`. Switching sessions restarts the feed.
- **No fallback — fail loudly** (user: "rather have it fail, that way we know we need to fix it"). Unknown record
  shape, transcript not found, or the feed/ssh dying → the voice says why ("Read-aloud stopped: transcript format
  changed" / "…connection lost"), the notification says the same, read-aloud turns off.
- **Removed:** `ReadAloudNarrator` (screen diff), its tests and the `screenChanged` hook's read-aloud use.
- **Accepted loss:** plain "allow this command?" permission prompts exist only on screen and are not read (user runs
  with permissions bypassed). Text arrives when the agent writes the record — same moment it appears on screen.

## 2026-11-11 — REVISION of the entry above: comrade speaks, the phone only plays — DRAFT, awaiting user OK

User: "Can't we just make Kokoro read out loud the text from the transcript on my computer already and send that to the
phone the same way it would answer when we send text from the phone?" → yes. **The text never leaves comrade.**
Supersedes the "Plenum passes each line to `controller.speak`" part of the entry above; the rest stands
(transcript sources, what is spoken, exactly-once, no fallback, screen narrator removed).

- **comrade:** `~/bin/agent-voice-feed <tmux-session>` = transcript follower + `textclean` + Kokoro in one process; it
  writes **audio** to stdout as length-prefixed clips (one per utterance, same encoding Kokoro already returns), in order.
- **Plenum:** `RemoteReadAloudService` opens `ssh … agent-voice-feed <session>` (one stream, same Termux ssh as the
  Remote terminal) and plays each clip with the existing `AudioPlayer`, one after another. Media-session pause, wake
  lock, notification + Stop and the speaker toggle stay as shipped. The phone's TTS provider setting is not involved.
- **Failure, no fallback:** comrade-side errors (transcript not found, unknown record shape, Kokoro down) are spoken
  by comrade as the last clip ("Read-aloud stopped: …") before the feed exits. If the connection itself dies the phone
  plays a "connection lost" clip that the feed sends once at start (so it's still Kokoro's voice), shows it in the
  notification, and turns read-aloud off.

## 2026-11-11 — IDEA (user, not designed yet): headphone play/pause = voice reply into tmux

User: hijack the headphones' play/pause to start a Whisper dictation (dictate-piece, 30 s pieces — "runs just perfectly")
whose text is typed into the open tmux window and sent; "i dont use headphone play pause much anyways". Pairs with the
transcript read-aloud (hands-free while working at the shelves). To settle before building: media-button routing (Android
gives it to the most recent media session — Spotify may win), mic choice (BT headset SCO vs phone mic), confirmation
(sound / Kokoro "recording" / "sent"), approval-prompt safety (never let a dictated Enter confirm a menu). Next after the
transcript read-aloud ships.

## 2026-11-11 23:45 — transcript read-aloud SHIPPED + user-verified ("Perfect! Works like a charm")

Built as in the two entries above. comrade: `~/bin/agent-voice-feed` → `~/kokoro-tts/agent_voice_feed.py` (+14 tests);
phone: `VoiceFeed.kt` reader + `RemoteReadAloudService` plays the clips; `ReadAloudNarrator`/`ReadAloudEngine` deleted.
Found while building: since Claude Code 2.1.300 short visible progress notes are stored as `thinking` with record field
`thinkingDisplay: "updates"` — spoken; empty thinking / "omitted" silent; unknown display value = stop. Parser run over
all local data without a false stop (267,797 Claude records, 44,656 opencode messages). Feed exits when its stdin closes
(phone gone). Long reply with keyboard up heard from the first word on the phone, 23:40.

## 2026-11-11 — headphone dictation into the tmux session (user-approved design)

User: while the Remote read-aloud runs and the phone is in the pocket, the headphones' play/pause starts a Whisper
dictation; comrade (AMD box) puts the text into the tmux session and sends it. "I'll never have Claude and opencode
both read simultaneously" → scoped to the read-aloud session only; normal chat UIs keep the keyboard's dictate button.

- **Active only while `RemoteReadAloudService` runs.** It registers a system media-key listener
  (`MediaSessionManager.setOnMediaKeyListener`, SET_MEDIA_KEY_LISTENER — Plenum is UID system), so the button reaches
  Plenum before Spotify & co. Read-aloud off → buttons behave normally.
- **Press play/pause = start (ping); press again = stop and send (different ping). Double-press (headphones send
  "next track") = cancel, nothing sent.** (user choice) While not recording, "next" passes through to the player.
- **No read-back; a "sent" ping** (user choice). Read-aloud clips arriving during a recording wait until it ends;
  other media stays paused while recording.
- **Mic:** the Bluetooth headset mic when one is connected (phone mic is muffled in a pocket), else the phone mic.
- **Audio → comrade in pieces** through the existing `~/bin/dictate-piece <id> <seq>` (Whisper on the AMD box, 30 s
  pieces as in SpectreBoard). The text never returns to the phone: `~/bin/agent-voice-reply <session> <id>` takes
  `dictate-piece <id> --full` and types it into the tmux session (`send-keys -l`), then Enter.
- **Safety:** if the pane shows an approval prompt / selection menu, comrade types nothing and the phone plays an
  error ping + the voice says "a menu is open". Empty recognition = nothing sent, error ping.

## 2026-11-11 ~23:55 — CHANGE: dictation trigger = long-press volume DOWN (not headphone play/pause)

First phone test of play/pause failed: the headset mic needs Bluetooth call mode (SCO/HFP), and in call mode the
headphone button is a call-control button, not play/pause — the second press dropped the SCO link (log 23:51:42), the
stop never reached Plenum, the mic stayed open until Plenum was force-stopped. User: "how about we take sth more robust
like long pressing vol down?" → `MediaSessionManager.setOnVolumeKeyLongPressListener` (@SystemApi,
SET_VOLUME_KEY_LONG_PRESS_LISTENER, Plenum = UID system): short presses keep changing the volume, long presses go to
Plenum, independent of the headphones' mode. **Long-press volume down = start, again = stop and send; long-press
volume up while recording = cancel.** Only while read-aloud runs. Play/pause hook removed. crDroid's volume-rocker
track skip is not enabled on the phone (checked), so nothing else claims the long press.

## 2026-11-12 ~00:25 — CHANGE: dictation trigger = the flashlight (long-press power), not volume

Volume long-press cannot work with the screen off: crDroid/AOSP `MediaSessionService` detects a volume long press only
from key auto-repeat events (`isFirstLongPressKeyEvent`, repeatCount == 1), and with the screen off PhoneWindowManager
forwards just DOWN/UP — verified on the phone (00:18:25, a 0.96 s hold replayed as a short press) and in
`frameworks/base/.../media/MediaSessionService.java`. This crDroid tree has no volume-rocker music control either.
User: "How about we hijack the power button, it turns on flashlight right now so we also get a visual indicator too".
→ Plenum registers a `CameraManager.TorchCallback` while read-aloud runs (public API, no system hook): **flashlight on =
start dictation (ping), flashlight off = stop and send (ping)**; the light itself shows that recording is running. The
3-minute cap also switches the flashlight off. Accepted side effect: using the flashlight for real while read-aloud is
on starts a recording — harmless when nothing is said (silent pieces are dropped). Volume hook removed. Also turned off
on the phone for this (user OK, old values in the session notes): ambient tilt/touch/wake gesture, ambient on charge,
crDroid ambient pulse — otherwise the dozing screen woke on every key.

## 2026-11-12 00:24 — flashlight dictation WORKS on the phone (user: "Seems to work, I heard the blip")

First real message dictated via the flashlight trigger (recording plmwcqx4q74746) arrived verbatim in the claude
session. Phone mic, no Bluetooth call mode; mic stayed unmuted. Comrade side: `~/bin/agent-voice-reply` (not in git) +
spoken notices through `agent-voice-feed` (`~/.cache/agent-voice/<session>.notice`).

## 2026-11-12 ~07:35 — LIVE WALLPAPER chat background (user: "add the same transparency patch to Plenum we added to Termux already, so when we do shader work I don't need to switch out all the time")
Port of Termux's backdrop `mode=wallpaper` (termux-app 4f1555b1) into RikkaHub's own per-assistant background model:
a new assistant switch "Live Wallpaper Background" (Assistant.useWallpaperBackground, default off; exclusive with the
gradient / image). On: RouteActivity adds FLAG_SHOW_WALLPAPER + a transparent window background (the theme's drawable is
restored on off), the root Box and the chat page's base Surface go transparent, Background.kt draws a black scrim at
1 - backgroundOpacity (the existing opacity slider = how much wallpaper shows; first switch-on sets 0.3, like Termux's
dim 0.7). Bubbles / top bar / input keep their own surfaces; every other screen keeps its opaque background. Cost: the
live wallpaper keeps rendering while Plenum is in front (as with Termux).
- 2026-11-12 ~07:45 — vc195 installed (temporary, sysapp ledger). PACKAGING NOTE for the next OTA (homelab rule: system
  apps ROM-ready out of Gradle = uncompressed dex/.so): Plenum keeps upstream's `jniLibs { useLegacyPackaging = true }`
  ON PURPOSE -- the workspace's ProotShellRunner EXECUTES libproot_exec.so from nativeLibraryDir, which only exists when
  the libs are extracted (compressed). The APK ships dex + .so deflated. The OTA prebuilt must extract native libs
  (or proot moves to an asset / app-private copy) -- decide with the user at OTA time; do not flip the flag blind.
- 2026-11-12 ~07:55 — CHANGE (user: "it doesn't work, and the window we are in is the remote sessions, not the assistant
  chats"): (1) it did not show at all -- Termux also switches the window to PixelFormat.TRANSLUCENT (an opaque surface
  hides the wallpaper even with FLAG_SHOW_WALLPAPER); now set / reset with the flag. (2) ONE GLOBAL SWITCH instead of the
  per-assistant one (reverted): DisplaySetting.wallpaperBackground + wallpaperShow (default 0.3), Settings -> Preferences
  -> UI, under the bubble opacity. The chat page AND the remote-session page follow it (remote: transparent Scaffold +
  the black scrim; the terminal view never paints the default cell background, as in Termux).
- 2026-11-12 ~08:05 — FIX (user: "it's broken, the text duplicates and the ringbox [wallpaper] is only visible in between
  once in a while"): a fully transparent window + in-app scrims left stale pixels wherever only part of the screen
  redrew. Now exactly Termux's way: the DIM is the window background drawable (black at 1 - wallpaperShow), repainted by
  the system under every frame; the chat / remote in-app scrims are gone (no double dim).
- 2026-11-12 ~08:15 — FIX 2 (user screenshot 07:49: terminal text still piled up): the dim as a normal ColorDrawable
  blends OVER the old buffer (translucent windows keep it where only part of the screen redraws) -> ReplaceColorDrawable
  paints the dim with PorterDuff SRC = the old frame's pixels are replaced under every redraw.
