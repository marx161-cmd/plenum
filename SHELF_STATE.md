# Plenum pull-out shelf: state (branch `plenum-shelf`, written 2026-12-25 14:46 CET)

Decisions: `/home/comrade/homelab/docs-consolidated/drafts/shelf-per-app-survey-20261225.md` (Plenum section +
OWNER DECISIONS), `/home/comrade/builds/android/ShaderEditor/DECISIONS.md` item 10. Closed, not repeated here.

## What is built
- `app/src/main/java/me/rerere/rikkahub/ui/shelf/PlenumShelf.kt` (new):
  - `PlenumShelf`: a real overlay window (`TYPE_APPLICATION_OVERLAY`) owned by Plenum. The window shell is a copy of
    ShaderEditor's `WallpaperShelf`: right edge, centred vertically, 288 dp wide, slides in/out in 180 ms, dark glass
    panel with red 1 dp rim and two cut corners, red bold title, teal ✕. Closes on ✕, Back, a tap outside, screen off.
    Extra head button `↗` = open the same window in Plenum (then the shelf closes).
    Compose content inside the bare window via a small lifecycle / saved-state owner (the shelf itself).
  - `PlenumLastWindow`: the one new marker, SharedPreferences key `plenumLastWindow` = `chat` | `remote`
    (same prefs file as `lastConversationId`).
  - `PlenumShelfReceiver`: toggles the shelf.
- Marker writes: `ui/pages/chat/ChatPage.kt` (`LaunchedEffect(id)` -> `chat`) and `ui/pages/remote/RemotePage.kt`
  (`LaunchedEffect(Unit)` -> `remote`), i.e. every time either screen comes up. (Not in the VMs: the chat VM survives
  a trip to Remote and back, and entering Remote with a live session does not call `RemoteVM.open()`.)
- `ui/pages/remote/RemoteShelf.kt`: `NAV_KEYS` private -> internal (reused by the shelf).
- `app/src/plenum/AndroidManifest.xml`: `SYSTEM_ALERT_WINDOW` + the receiver (exported, protected by
  `WRITE_SECURE_SETTINGS`, exactly like ShaderEditor's).
- `app/build.gradle.kts`: versionCode 198 -> 199 (198 is staged in the OTA).

## Dock tile / test line
```
am broadcast -n com.termux.plenum/me.rerere.rikkahub.ui.shelf.PlenumShelfReceiver -a com.termux.plenum.action.TOGGLE_SHELF
am broadcast -n com.termux.plenum/me.rerere.rikkahub.ui.shelf.PlenumShelfReceiver -a com.termux.plenum.action.TOGGLE_SHELF --ez open true
```
No extra = toggle. Sender needs WRITE_SECURE_SETTINGS (Termux / adb shell / Lawnchair at UID 1000 have it).

## Permission step (main session runs it once on the phone, after install)
```
appops set com.termux.plenum SYSTEM_ALERT_WINDOW allow
```
Without it the shelf does not open and logs `PlenumShelf: no overlay permission: appops set ...`.

## What the shelf shows
- Last window = chat: upstream's floating chat panel `ChatFloatingPanel` (`ui/floating/ChatFloatingContent.kt`) for
  `lastConversationId`: title, status, last answer (or reasoning), tool approval, queue, stop, reply field, open.
  State is built exactly like `ChatFloatingWindows.chatState(id)` (same flows + `buildFloatingChatUiState`); actions
  are the same `ChatService` calls (sendMessage / stopGeneration / handleToolApproval / resumeInbox).
  The panel's own collapse / dismiss buttons close the shelf.
- Last window = tmux session: from the live `RemoteSessionManager` session: session name, last 22 lines of
  `currentScreenText()` (monospace, refreshed on each `screenChanged` tick, TEXT only, no second TerminalView, so the
  tmux client is never resized), a send field (`bracketedPaste` + Enter; Enter held back when
  `looksLikeApprovalPrompt` matches, as the Remote compose bar does), and the key rows `shelfKeysFor(session)` +
  `NAV_KEYS` sent with the same step pauses as `RemotePage.sendKeySteps`.
  No live session (Plenum killed / never opened Remote) -> one line "no live tmux session: open Plenum (↗)": the
  transport only starts once Plenum's own terminal view attaches, so the shelf does not cold-start one.
- Focus: the window becomes focusable on the first touch inside it (so the reply / send field gets the keyboard);
  a touch outside closes it anyway.

## Verified (comrade only)
- `:app:compilePlenumReleaseKotlin` BUILD SUCCESSFUL (log `/tmp/claude-1000/s/796653988875/scratchpad/plenum-shelf-build/compile2.log`).
- Full `:app:assemblePlenumRelease` BUILD SUCCESSFUL in 3m 4s (2026-12-25 14:45). APK
  `app/build/outputs/apk/plenum/release/app-plenum-arm64-v8a-release.apk`, 15.6 MB,
  sha256 `bcd93781b225061f251236eaafb707177cef2fc78520315a82956868dfa9b214`, signer ce89479e (same as vc198).
  aapt2 manifest check: versionCode 199, SYSTEM_ALERT_WINDOW, PlenumShelfReceiver with TOGGLE_SHELF present.
- Build env note: the build needed `pnpm install --frozen-lockfile` in `web-ui/` (node_modules was missing; scope.md
  already lists the web-ui deps as a build need).

## Needs the phone (nothing of this is tested)
- Install vc199, run the appops line, send the broadcast: shelf slides in, both kinds, keyboard in the reply field
  (first tap may only focus the window; a second tap may be needed), outside tap / Back / screen off close it.
- Compose inside the bare overlay window (lifecycle owner shim) is the main unknown at runtime.
- `↗` for a tmux session uses Plenum's launcher intent (brings the task to the front); `RouteActivity.handleIntent()`
  still has no "open Remote" intent (TODO in PlenumShelf.kt).
- Lawnchair edge-dock tile: not built (other repo).

## Way back
- Code: `git checkout plenum` (branch `plenum` untouched). Phone: reinstall the vc198 APK from the OTA / backup
  as for every Plenum system-app update; `appops set com.termux.plenum SYSTEM_ALERT_WINDOW default` resets the grant.

## 15:56 (2026-12-25) on the phone: owner confirmed
- Plenum vc 199 installed 15:23 (blazer-repack-privapp --privileged + blazer-sysapp-update), overlay allowed by appops.
- Opened from the Lawnchair edge dock's shelf tile (swipe down). OWNER: "plenum shelf works too": Compose inside the
  bare overlay window draws (that was the main unknown).
- Not yet reported by him: which kind it showed (chat / tmux), the keyboard in the reply field, the key rows, each way
  of closing. Still half-done: the arrow button only brings Plenum to the front for a tmux session.
