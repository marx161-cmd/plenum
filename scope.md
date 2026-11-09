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
