# Plenum tmux Read-Aloud Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A speaker toggle in Plenum's Remote screen that reads every step of the open tmux session (Claude Code / opencode on comrade) aloud through Plenum's own TTS, voiced by comrade's Kokoro, with the phone screen off.

**Architecture:** Comrade's Kokoro server gains an OpenAI-compatible `/v1/audio/speech` route reachable over Tailscale, and Plenum seeds it as its default TTS provider. On the phone, the live Remote terminal session (which already survives leaving the screen) publishes a tick on every redraw; a pure-Kotlin `ReadAloudNarrator` diffs consecutive screen frames into utterances (narration, tool descriptions, questions, "Done"; never tool output or chrome); a `mediaPlayback` foreground service owns a `TtsController` that speaks them in order and keeps the process alive.

**Tech Stack:** Python 3 (`http.server`, `soundfile`, `ffmpeg` libmp3lame) on comrade; Kotlin, Compose, Koin, kotlinx-coroutines, termux `terminal` module, `speech` module (`TtsController`, ExoPlayer), JUnit 4 + `kotlinx-coroutines-test` in the Plenum fork.

**Spec:** `scope.md`, entries "2026-11-09 — Addition: tmux read-aloud" and "2026-11-09 — tmux read-aloud: source corrected" (the second supersedes decisions 1, 4, 5 of the first).

## Global Constraints

- Repo `~/builds/android/rikkahub/rikkahub`, branch `plenum`; build ONLY via `~/bin/plenum-gradle <tasks>` (capped systemd scope); run `~/bin/plenum-gradle --stop` after builds.
- Stage explicit paths; never `git commit -a` (other agents' WIP may be present).
- Comrade side: `~/kokoro-tts/` is not a git repo; keep `server.py.bak-20261109` before editing. `/speak` (IME megaphone path via `~/bin/speak-text`) must keep working unchanged.
- Kokoro voice `af_heart`, speed 1.1, PCM s16le mono 24 kHz. Bind `127.0.0.1:8774` AND `100.108.8.60:8774` (tailnet only; bearer token accepted and ignored).
- Plenum TTS provider seed: id `7a1f3c2e-5b6d-4e8f-9a0b-1c2d3e4f5a6b`, name `comrade Kokoro`, baseUrl `http://100.108.8.60:8774/v1`, model `kokoro`, voice `af_heart`, apiKey `plenum`. Only in the `plenum` flavor (`BuildConfig.IS_PLENUM`).
- Foreground service type `mediaPlayback` — never `dataSync`.
- Spoken: `●`/`⏺` narration paragraphs, tool-call description lines, questions/approval menus, turn end as "Done". Never spoken: `⎿` result lines and their continuations, `Ran N shell commands`, spinner/status/chrome, user echo (`❯ text`, `> text`).
- A block is spoken once it is identical in two consecutive frames and either another content block is drawn below it or the frame shows no spinner.
- Phone tests are batches the user runs; announce what/how long and wait (feedback memory). Install with `~/bin/blazer-sysapp-update install com.termux.plenum <apk>`.

## Review Focus

1. Claude Code streams a paragraph token by token: the growing block must never be spoken early or twice — pinned in Task 3 (`streamingParagraphSpokenOnceWhenNextBlockStarts`).
2. User swipes back through history while the toggle is on: already-spoken blocks reappear — nothing is re-read (Task 3 `scrollBackRepeatsNothing`).
3. ssh drops and `reconnect()` creates a new session: the frame tick must follow the new client, not the dead one (Task 4 `screenChangedFollowsReconnect`).
4. Kokoro receives empty or whitespace `input`, or an unknown voice: HTTP 400 for empty, fallback to `af_heart` for unknown voice, never a 500 (Task 1 tests).
5. Kokoro is slow or unreachable: the service must not crash; the `TtsController` already surfaces errors to `error`; the service logs and continues (Task 5 manual check: stop `kokoro-tts`, toggle on, no crash, toggle off).

---

### Task 1: Kokoro OpenAI-compatible speech route + Tailscale bind (comrade)

**Files:**
- Create: `~/kokoro-tts/openai_compat.py`
- Create: `~/kokoro-tts/test_openai_compat.py`
- Modify: `~/kokoro-tts/server.py` (route dispatch, second bind)
- Modify: `~/.config/systemd/user/kokoro-tts.service` (Description only)
- Modify: `~/homelab/docs-consolidated/40-services.md` (kokoro row)

**Interfaces:**
- Produces: `POST /v1/audio/speech` JSON `{"model": str, "input": str, "voice": str, "speed": float?, "response_format": "mp3"|"wav"|"pcm"}` → body = whole encoded file, `Content-Type` `audio/mpeg` | `audio/wav` | `audio/L16;rate=24000;channels=1`. 400 on empty input / bad JSON. Unknown voice → `af_heart`; missing speed → 1.1; speed clamped 0.5..2.0.
- Produces in `openai_compat.py`: `parse_speech_request(body: bytes, voices: set[str]) -> SpeechRequest` (dataclass `text, voice, speed, fmt`; raises `ValueError` on bad JSON / empty text / unknown fmt), `encode(pcm: bytes, fmt: str) -> tuple[str, bytes]` (content-type, bytes; wav via `soundfile`-free manual 44-byte header, mp3 via `ffmpeg -f s16le -ar 24000 -ac 1 -i pipe:0 -codec:a libmp3lame -b:a 64k -f mp3 pipe:1`).

- [ ] **Step 1: Write the failing tests** in `~/kokoro-tts/test_openai_compat.py` (unittest):

```python
def test_parse_defaults(self):
    r = parse_speech_request(b'{"input":"Hello there","voice":"af_heart"}', {"af_heart"})
    self.assertEqual((r.text, r.voice, r.speed, r.fmt), ("Hello there", "af_heart", 1.1, "mp3"))
def test_unknown_voice_falls_back(self):
    self.assertEqual(parse_speech_request(b'{"input":"x","voice":"nova"}', {"af_heart"}).voice, "af_heart")
def test_speed_clamped(self):
    self.assertEqual(parse_speech_request(b'{"input":"x","speed":9}', {"af_heart"}).speed, 2.0)
def test_empty_input_rejected(self):
    with self.assertRaises(ValueError): parse_speech_request(b'{"input":"   "}', {"af_heart"})
def test_bad_json_rejected(self):
    with self.assertRaises(ValueError): parse_speech_request(b'nope', {"af_heart"})
def test_bad_format_rejected(self):
    with self.assertRaises(ValueError): parse_speech_request(b'{"input":"x","response_format":"ogg"}', {"af_heart"})
def test_wav_header(self):
    ct, data = encode(b"\x00\x00" * 2400, "wav")
    self.assertEqual(ct, "audio/wav"); self.assertEqual(data[:4], b"RIFF"); self.assertEqual(data[8:12], b"WAVE"); self.assertEqual(len(data), 44 + 4800)
def test_pcm_passthrough(self):
    self.assertEqual(encode(b"ab", "pcm"), ("audio/L16;rate=24000;channels=1", b"ab"))
def test_mp3_via_ffmpeg(self):
    ct, data = encode(b"\x00\x00" * 24000, "mp3")
    self.assertEqual(ct, "audio/mpeg"); self.assertTrue(data[:3] == b"ID3" or data[0] == 0xFF)
```

- [ ] **Step 2: Run to verify failure**

Run: `cd ~/kokoro-tts && .venv/bin/python -I -m unittest test_openai_compat -v`
Expected: FAIL / ERROR with `No module named 'openai_compat'`

- [ ] **Step 3: Implement `openai_compat.py`** with `@dataclass SpeechRequest`, `parse_speech_request`, `encode` as specified in Interfaces. `encode("mp3")` uses `subprocess.run([...], input=pcm, capture_output=True, check=True)`.

- [ ] **Step 4: Run tests**

Run: `cd ~/kokoro-tts && .venv/bin/python -I -m unittest test_openai_compat -v`
Expected: all 9 PASS

- [ ] **Step 5: Wire the route in `server.py`**: `cp server.py server.py.bak-20261109`; in `Handler.do_POST` dispatch `u.path == "/v1/audio/speech"` to a new `speak_openai(self)` method: parse (400 + JSON `{"error": ...}` on `ValueError`), synthesize all `chunks(req.text)` under `lock` into one PCM buffer with the same `GAP_S` gaps, `encode`, reply 200 with `Content-Type` and `Content-Length`, then `print(f"openai {len(req.text)} chars {req.fmt} {elapsed:.1f}s voice={req.voice}", flush=True)`. Keep `/speak` byte-for-byte as is. Replace the `__main__` single server with two `ThreadingHTTPServer` instances (one per address in `BIND = ["127.0.0.1", "100.108.8.60"]`) each in a daemon thread; the Tailscale bind retries every 5 s until it succeeds (interface may not exist yet at login). Print `kokoro-tts listening on <addr>:8774` per bind.

- [ ] **Step 6: Restart and verify live**

Run:
```bash
systemctl --user restart kokoro-tts && sleep 6 && ss -ltnp | rg 8774
curl -s -o /tmp/claude-1000/k.wav -w '%{http_code} %{content_type}\n' -X POST http://100.108.8.60:8774/v1/audio/speech -H 'Authorization: Bearer plenum' -H 'Content-Type: application/json' -d '{"model":"kokoro","input":"Hello from comrade, this is Kokoro.","voice":"af_heart","response_format":"wav"}'
curl -s -o /tmp/claude-1000/k.mp3 -w '%{http_code} %{content_type}\n' -X POST http://100.108.8.60:8774/v1/audio/speech -H 'Content-Type: application/json' -d '{"input":"Second test as mp3.","response_format":"mp3"}'
ffprobe -v error -show_entries format=duration -of csv=p=0 /tmp/claude-1000/k.wav /tmp/claude-1000/k.mp3
curl -s -o /dev/null -w '%{http_code}\n' -X POST http://100.108.8.60:8774/v1/audio/speech -H 'Content-Type: application/json' -d '{"input":""}'
echo "megaphone path still fine" | ~/bin/speak-text | wc -c
```
Expected: two LISTEN lines (127.0.0.1 and 100.108.8.60); `200 audio/wav`; `200 audio/mpeg`; two durations around 2–3 s; `400`; a byte count > 50000 from `speak-text`.

- [ ] **Step 7: Docs**: in `~/.config/systemd/user/kokoro-tts.service` Description append `; also OpenAI-compatible /v1/audio/speech on 100.108.8.60 for Plenum (2026-11-09)`, then `systemctl --user daemon-reload`. In `docs-consolidated/40-services.md` kokoro row append the same fact and the request shape. No git for `~/kokoro-tts`; the docs edit is in the homelab repo (commit with the homelab docs convention of that repo if it is one, else leave).

### Task 2: Seed the "comrade Kokoro" TTS provider in the plenum flavor

**Files:**
- Modify: `app/build.gradle.kts:109-130` (add `IS_PLENUM` buildConfigField to all three flavors)
- Modify: `app/src/main/java/me/rerere/rikkahub/data/datastore/DefaultSettings.kt:38-50`
- Modify: `app/src/main/java/me/rerere/rikkahub/data/datastore/SettingsNormalization.kt:8-50` (`withBuiltInDefaults`)
- Test: `app/src/test/java/me/rerere/rikkahub/data/datastore/PlenumTtsDefaultsTest.kt`

**Interfaces:**
- Produces: `val PLENUM_KOKORO_TTS_ID: Uuid` (DefaultSettings.kt), `internal val PLENUM_TTS_PROVIDERS: List<TTSProviderSetting>` (the one OpenAI entry from Global Constraints). `Settings.withBuiltInDefaults()` adds it when `BuildConfig.IS_PLENUM` and, when `selectedTTSProviderId == DEFAULT_SYSTEM_TTS_ID`, selects `PLENUM_KOKORO_TTS_ID`.

- [ ] **Step 1: Write the failing test** `PlenumTtsDefaultsTest`:

```kotlin
@Test fun plenumSeedsKokoroProviderAndSelectsIt() {
    val s = Settings().withBuiltInDefaults()
    val kokoro = s.ttsProviders.single { it.id == PLENUM_KOKORO_TTS_ID } as TTSProviderSetting.OpenAI
    assertEquals("http://100.108.8.60:8774/v1", kokoro.baseUrl)
    assertEquals("af_heart", kokoro.voice)
    assertEquals(PLENUM_KOKORO_TTS_ID, s.selectedTTSProviderId)
}
@Test fun userChoiceOfAnotherProviderIsKept() {
    val other = Uuid.random()
    val s = Settings(selectedTTSProviderId = other).withBuiltInDefaults()
    assertEquals(other, s.selectedTTSProviderId)
}
@Test fun seedIsIdempotent() {
    val s = Settings().withBuiltInDefaults().withBuiltInDefaults()
    assertEquals(1, s.ttsProviders.count { it.id == PLENUM_KOKORO_TTS_ID })
}
```

- [ ] **Step 2: Run to verify failure**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*PlenumTtsDefaultsTest*'`
Expected: compile FAIL, `Unresolved reference: PLENUM_KOKORO_TTS_ID`

- [ ] **Step 3: Implement**: `buildConfigField("boolean", "IS_PLENUM", "true")` in `plenum`, `"false"` in `github` and `play`; constants in `DefaultSettings.kt`; in `withBuiltInDefaults()` after the DEFAULT_TTS_PROVIDERS loop: `if (BuildConfig.IS_PLENUM) { add missing PLENUM_TTS_PROVIDERS by id; selected = if (selectedTTSProviderId == DEFAULT_SYSTEM_TTS_ID) PLENUM_KOKORO_TTS_ID else selectedTTSProviderId }` and include `selectedTTSProviderId` in the `copy(...)`.

- [ ] **Step 4: Run tests**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*PlenumTtsDefaultsTest*'`
Expected: 3 PASS

- [ ] **Step 5: Commit**

```bash
git add app/build.gradle.kts app/src/main/java/me/rerere/rikkahub/data/datastore/DefaultSettings.kt app/src/main/java/me/rerere/rikkahub/data/datastore/SettingsNormalization.kt app/src/test/java/me/rerere/rikkahub/data/datastore/PlenumTtsDefaultsTest.kt
git commit -m "feat(tts): plenum flavor seeds comrade Kokoro as the default TTS provider"
```

### Task 3: `ReadAloudNarrator` — frame diff + classifier (pure Kotlin)

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudNarrator.kt`
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudNarratorTest.kt`

**Interfaces:**
- Produces: `enum class TuiFlavor { CLAUDE, OPENCODE, GENERIC }`, `fun tuiFlavorFor(sessionName: String?): TuiFlavor` (`claude*` → CLAUDE, `opencode*` → OPENCODE, else GENERIC — same rule as the shelf key sets), `class ReadAloudNarrator(val flavor: TuiFlavor)` with `fun onFrame(screenText: String): List<String>` (utterances to speak, in order; empty when nothing new) and `fun reset()`.
- Internal, also tested directly: `internal fun contentBlocks(screenText: String, flavor: TuiFlavor): List<Block>` (`data class Block(val lines: List<String>, val hasSpinnerBelow: Boolean)` — chrome removed, blank-line separated), `internal fun classify(block: Block, flavor: TuiFlavor): Utterance?` (`sealed class Utterance { Say(text), Tool(text), Ask(text), Done }` → spoken text: Say = joined lines without bullet; Tool = description line without bullet; Ask = joined lines without `❯`/box borders; Done = `"Done"`), `internal fun normalise(text: String): String` (collapse whitespace, strip leading bullet).

Patterns (CLAUDE): bullet `^\s*[●⏺]\s`; result `^\s*⎿`; a block whose first line is a bullet and whose second line starts with `⎿` is a Tool block; collapsed summary `^\s*Ran \d+ (shell )?commands?$` skipped; spinner = a line containing `… (` and (`tokens` or `s)`) or matching `^[✶✻✢·*✳✽⠁-⣿]\s`; done = `^\s*✻ Worked for `; user echo `^\s*❯\s` and `^\s*>\s` skipped; chrome `^─{3,}`, `^\s*⏵⏵`, empty input box; Ask = block containing `Do you want to`, `(y/n)`, `[Y/n]`, or ≥2 lines matching `^\s*(❯\s*)?\d+\.\s`. OPENCODE: strip leading `[│┃]\s?`, drop lines of only box glyphs `[╭╮╰╯╹▀─┃│ ]`, drop footer lines containing both `~/` and `%` or starting `✓ Server`; user echo `^\s*>\s`. GENERIC: `>`/`$` prompt lines skipped, everything else Say.

Stability/dedupe rules: `onFrame` keeps `previousBlocks: List<String>` (normalised) and `spoken: ArrayDeque<String>` (cap 400). A block at index i is emitted when its normalised text equals an entry of the previous frame AND (i < lastIndex OR frame has no spinner line) AND it is not deduped. Dedupe: skip if `spoken` contains it, or contains an entry that `endsWith` it (top-cut), or it `endsWith`/`startsWith` an entry with length ≥ 20; if it `startsWith` a spoken entry (paragraph grew), emit only the remainder. Done is emitted once per `✻ Worked for` line text (the time stamp makes each distinct).

- [ ] **Step 1: Write the failing tests** with fixtures copied from the real capture of 2026-11-09 (scope entry). Minimum set:

```kotlin
@Test fun narrationParagraphSpokenWhenNextBlockStarts()   // f1: "● Let me look…" streaming (spinner below); f2 same + "● Plenum's TTS…" started -> ["Let me look at scope.md's current style and the internals the plan has to fit, then write the entry."]
@Test fun streamingParagraphSpokenOnceWhenNextBlockStarts() // paragraph text changes across f1..f3 (grows), stable in f4 with a block below -> emitted exactly once, full text
@Test fun toolBlockSpeaksDescriptionOnly()                 // "● Gather TTS controller wiring…" + "⎿ $ cd …" -> ["Gather TTS controller wiring, drawer rows, DI, settings, flavor checks, FGS template and a full Claude pane frame"]; assert no utterance contains "cd ~/builds"
@Test fun resultLinesAndSummariesNeverSpoken()             // "⎿  $ …", continuation lines, "Ran 6 shell commands" -> []
@Test fun spinnerStatusChromeAndEchoNeverSpoken()          // "✢ Transmuting… (3m 46s · ↓ 12.4k tokens)", "──────", "❯ ", "⏵⏵ bypass permissions…", "❯ Yeah let's go for it 🔥" -> []
@Test fun lastParagraphSpokenWhenSpinnerGone()             // f1: paragraph + spinner -> []; f2: same paragraph, "✻ Worked for 1m 5s · done 4:18 PM", input box -> [paragraph, "Done"]
@Test fun doneOnlyOnce()                                   // f2 repeated -> []
@Test fun identicalFrameEmitsNothing()
@Test fun scrollBackRepeatsNothing()                       // frame showing blocks spoken earlier (shifted down) -> []
@Test fun topCutBlockNotRespoken()                         // spoken block minus its first line at row 0 -> []
@Test fun approvalPromptSpokenInFull()                     // "Do you want to run this command?" / "❯ 1. Yes" / "2. Yes, and don't ask again" / "3. No" -> one utterance containing "Do you want to run this command" and "1. Yes" and "3. No"
@Test fun opencodeGutterStrippedAndFooterSkipped()         // "│ It is 03:58." + "~/homelab  132.1K (13%) · $0.04" + "✓ Server  ○ UI" -> ["It is 03:58."]
@Test fun flavorFromSessionName()                          // "claude"->CLAUDE, "opencode"->OPENCODE, "lab"->GENERIC, null->GENERIC
```

- [ ] **Step 2: Run to verify failure**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*ReadAloudNarratorTest*'`
Expected: compile FAIL, `Unresolved reference: ReadAloudNarrator`

- [ ] **Step 3: Implement `ReadAloudNarrator.kt`** per Interfaces. Keep the regexes as top-level `private val`s next to the existing ones in `TerminalOutputSegmenter.kt` style; reuse `PROMPT_LINE`/`GUTTER` by making them `internal` there rather than duplicating.

- [ ] **Step 4: Run tests**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*ReadAloudNarratorTest*' --tests '*TerminalOutputSegmenterTest*'`
Expected: all PASS (segmenter tests still green after the visibility change)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudNarrator.kt app/src/main/java/me/rerere/rikkahub/ui/pages/remote/TerminalOutputSegmenter.kt app/src/test/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudNarratorTest.kt
git commit -m "feat(remote): ReadAloudNarrator diffs screen frames into spoken steps"
```

### Task 4: Screen-change ticks from the live Remote session

**Files:**
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteSessionManager.kt`
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/RemoteSessionManagerTest.kt`

**Interfaces:**
- Produces on `RemoteSessionManager`: `val screenChanged: SharedFlow<Unit>` (`MutableSharedFlow(extraBufferCapacity = 1, onBufferOverflow = DROP_OLDEST)`), `fun currentScreenText(): String?` (= `state.value.session?.emulator?.screen?.transcriptText`, null when no emulator yet). The client returned by `clientFactory` is wrapped (same pattern as `watchExit`) in a delegating `TerminalSessionClient` whose `onTextChanged` forwards to the wrapped client and then `tryEmit(Unit)` only while that client is the one in `state`.

- [ ] **Step 1: Write the failing tests** in `RemoteSessionManagerTest`:

```kotlin
@Test fun onTextChangedEmitsScreenChanged() = runTest {
    manager.open("claude")
    val got = async { manager.screenChanged.first() }
    manager.state.value.client!!.onTextChanged(manager.state.value.session!!)
    got.await()   // completes
}
@Test fun screenChangedFollowsReconnect() = runTest {
    manager.open("claude"); val oldClient = manager.state.value.client!!; val oldSession = manager.state.value.session!!
    manager.reconnect()
    oldClient.onTextChanged(oldSession)
    assertNull(withTimeoutOrNull(200) { manager.screenChanged.first() })
    val got = async { manager.screenChanged.first() }
    manager.state.value.client!!.onTextChanged(manager.state.value.session!!)
    got.await()
}
@Test fun currentScreenTextNullBeforeEmulator() { manager.open("claude"); assertNull(manager.currentScreenText()) }
```

- [ ] **Step 2: Run to verify failure**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*RemoteSessionManagerTest*'`
Expected: compile FAIL, `Unresolved reference: screenChanged`

- [ ] **Step 3: Implement** the wrapper `private fun tickOnText(client: TerminalSessionClient): TerminalSessionClient = object : TerminalSessionClient by client { override fun onTextChanged(s) { client.onTextChanged(s); if (_state.value.client === this) _screenChanged.tryEmit(Unit) } }` and store the wrapper (not the raw client) in `RemoteState.client`.

- [ ] **Step 4: Run tests**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*RemoteSessionManagerTest*'`
Expected: all PASS (existing tests included)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteSessionManager.kt app/src/test/java/me/rerere/rikkahub/ui/pages/remote/RemoteSessionManagerTest.kt
git commit -m "feat(remote): session manager publishes screen-changed ticks and the current screen text"
```

### Task 5: `ReadAloudEngine` + `RemoteReadAloudService` (mediaPlayback FGS)

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudEngine.kt`
- Create: `app/src/main/java/me/rerere/rikkahub/service/RemoteReadAloudService.kt`
- Modify: `app/src/main/AndroidManifest.xml` (permissions `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`; service entry `foregroundServiceType="mediaPlayback"`, `exported="false"`)
- Modify: `app/src/main/java/me/rerere/rikkahub/data/datastore/Settings.kt:97-104` (`RemoteTerminalSettings.readAloud: Boolean = false`)
- Modify: `app/src/main/res/values/strings.xml` (after `remote_open_externally`): `remote_read_aloud` "Read aloud", `remote_read_aloud_reading` "Reading %s aloud", `remote_read_aloud_stop` "Stop", `remote_read_aloud_started` "Reading %s"
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudEngineTest.kt`

**Interfaces:**
- Produces: `class ReadAloudEngine(private val ticks: Flow<Unit>, private val screenText: () -> String?, private val sessionName: () -> String?, private val speak: (String) -> Unit, private val debounceMs: Long = 400)` with `suspend fun run()` (collects `ticks`, debounces, reads `screenText()`, feeds a `ReadAloudNarrator` for `tuiFlavorFor(sessionName())` — recreated when the name changes — and calls `speak` per utterance).
- Produces: `RemoteReadAloudService` with `companion object { fun start(context: Context); fun stop(context: Context); const val NOTIFICATION_ID = 2006 }`. `onCreate` builds `TtsController(this, get<TTSManager>())`, sets the provider from `settingsStore.settingsFlow.value` (`ttsProviders.firstOrNull { it.id == selectedTTSProviderId }`), speaks `remote_read_aloud_started` with the session name, launches `ReadAloudEngine(manager.screenChanged, manager::currentScreenText, { manager.state.value.sessionName }, { controller.speak(it, flush = false) }).run()`, and stops itself when `settingsFlow.map { it.remoteTerminal.readAloud }` turns false. Notification on `CHAT_LIVE_UPDATE_NOTIFICATION_CHANNEL_ID`, ongoing, content `remote_read_aloud_reading`, action `remote_read_aloud_stop` → `PendingIntent` to the service with `ACTION_STOP` → `settingsStore.update { readAloud = false }`. `startForeground` with `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` (API ≥ 34 via `ServiceCompat`). `PowerManager.PARTIAL_WAKE_LOCK` (`plenum:readaloud`) held while `controller.isSpeaking` is true, released in `onDestroy`; `controller.dispose()` in `onDestroy`.

- [ ] **Step 1: Write the failing tests** `ReadAloudEngineTest` (kotlinx-coroutines-test `runTest`, `StandardTestDispatcher`):

```kotlin
@Test fun burstOfTicksReadsScreenOnceAfterDebounce()   // 5 ticks within 100 ms -> screenText() called once; frame = stable paragraph + next block -> speak called with that paragraph
@Test fun sessionNameChangeResetsNarrator()           // speak paragraph P for "claude"; name -> "opencode"; same P in a frame -> spoken again (fresh narrator)
@Test fun nullScreenTextIsIgnored()                   // screenText() == null -> speak never called, no exception
```

- [ ] **Step 2: Run to verify failure**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*ReadAloudEngineTest*'`
Expected: compile FAIL, `Unresolved reference: ReadAloudEngine`

- [ ] **Step 3: Implement `ReadAloudEngine.kt`** (debounce via `ticks.debounce(debounceMs)`; `@OptIn(FlowPreview::class)`).

- [ ] **Step 4: Run tests**

Run: `~/bin/plenum-gradle :app:testPlenumDebugUnitTest --tests '*ReadAloudEngineTest*'`
Expected: 3 PASS

- [ ] **Step 5: Implement the service, manifest, settings field and strings** per Interfaces (model the lifecycle on `BackgroundShellForegroundService.kt`, the type on the scope decision: `mediaPlayback`).

- [ ] **Step 6: Build**

Run: `~/bin/plenum-gradle :app:assemblePlenumRelease && ~/bin/plenum-gradle --stop`
Expected: `BUILD SUCCESSFUL`, APK at `app/build/outputs/apk/plenum/release/`

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudEngine.kt app/src/main/java/me/rerere/rikkahub/service/RemoteReadAloudService.kt app/src/main/AndroidManifest.xml app/src/main/java/me/rerere/rikkahub/data/datastore/Settings.kt app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/remote/ReadAloudEngineTest.kt
git commit -m "feat(remote): read-aloud engine and mediaPlayback foreground service"
```

### Task 6: Toggle in the Remote top bar + install + phone test

**Files:**
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteVM.kt` (after `setComposeBar`)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemotePage.kt:227-256` (actions)
- Modify: `~/homelab/docs-consolidated/80-pixel-apps.md` (Plenum section), `scope.md` (append result)

**Interfaces:**
- Consumes: `RemoteReadAloudService.start/stop`, `RemoteTerminalSettings.readAloud`.
- Produces: `RemoteVM.setReadAloud(context: Context, enabled: Boolean)` = `settingsStore.update { remoteTerminal.copy(readAloud = enabled) }` then `RemoteReadAloudService.start(context)` / `stop(context)`.

- [ ] **Step 1: Add the toggle**: first `IconButton` in `actions`, icon `HugeIcons.VolumeHigh` when on / `HugeIcons.VolumeOff` when off (imports `me.rerere.hugeicons.stroke.VolumeHigh`, `.VolumeOff`), tint primary when on (same pattern as the compose-bar button), content description `remote_read_aloud`, `onClick = { vm.setReadAloud(context, !settings.readAloud) }`. On screen entry, if `settings.readAloud` is true and the service is not running, call `RemoteReadAloudService.start(context)` from a `LaunchedEffect(settings.readAloud)`.

- [ ] **Step 2: Build and install**

Run: `~/bin/plenum-gradle :app:assemblePlenumRelease && ~/bin/plenum-gradle --stop && ~/bin/blazer-sysapp-update install com.termux.plenum app/build/outputs/apk/plenum/release/*.apk`
Expected: install OK; `adb -s 100.69.13.12:5555 shell dumpsys package com.termux.plenum | rg versionName` shows `-plenum`.

- [ ] **Step 3: Phone test batch (announce to the user first, ~10 min, takes over the Pixel)**:
  1. Open Plenum → Settings → TTS: "comrade Kokoro" is listed and selected. In a chat, tap read-aloud on any assistant message: Kokoro's voice; comrade `journalctl --user -u kokoro-tts -n 3` shows `openai … chars mp3` lines.
  2. Remote → open `claude`, toggle the speaker: hears "Reading claude". Ask Claude (from the desktop or the phone) for a two-paragraph answer that runs one shell command: hears the first paragraph, the command description, the second paragraph, "Done"; never the command output.
  3. Screen off, phone pocketed, another prompt: still spoken. Notification shows "Reading claude aloud" with Stop; Stop silences and removes it.
  4. Swipe back in Claude Code's history with the toggle on: nothing is re-read.
  5. `adb shell dumpsys activity services com.termux.plenum | rg -A3 ReadAloud` shows `types=0x2` (mediaPlayback).
  6. Review Focus 5: `systemctl --user stop kokoro-tts` on comrade, send a prompt: no crash (logcat `RemoteReadAloudService`), then `start` again.

- [ ] **Step 4: Record**: append to `scope.md` a dated "tmux read-aloud: shipped / verdict" entry (what the user said, deferred items), update `docs-consolidated/80-pixel-apps.md` Plenum section (toggle, service, Kokoro provider, limits), update the memory file.

- [ ] **Step 5: Commit + push**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemoteVM.kt app/src/main/java/me/rerere/rikkahub/ui/pages/remote/RemotePage.kt scope.md docs/plans/2026-11-09-plenum-tmux-read-aloud.md
git commit -m "feat(remote): read-aloud toggle in the Remote top bar"
git push marx plenum
```
