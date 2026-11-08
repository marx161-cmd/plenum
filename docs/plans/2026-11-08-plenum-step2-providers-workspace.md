# Plenum Step 2 — Termux Workspace, NPU Provider, LoRA Steering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Plenum build gains (1) a Termux workspace type that runs the AI's shell and file tools directly in the phone's Termux environment, replacing the Alpine proot sandbox as the default; (2) an `npud` provider that serves the on-device Gemma models; (3) LoRA steering sliders for comrade's llama.cpp profiles.

**Architecture:** Each piece slots into an existing extension point. The workspace module gets a third `WorkspaceType` and a `TermuxWorkspaceBackend` that implements `WorkspaceBackend` with plain `java.io.File` access and `ProcessBuilder` on Termux's bash (the app is UID 1000 = Termux). The `ai` module gets a `ProviderSetting.Npud` subclass plus `NpudProvider` over the ported Unix-socket client. LoRA steering is a UI card that writes the existing per-assistant `CustomBody` entry `lora` (llama-control proxies it verbatim to llama-server), with adapter names fetched from the server's `GET /lora-adapters`.

**Tech Stack:** Kotlin, Compose, Koin, Room, kotlinx.serialization, OkHttp, JUnit 4 (`./gradlew :workspace:testDebugUnitTest`, `:ai:testDebugUnitTest`), AGP 9.4, JDK 21.

**Spec:** `scope.md` entries 2026-11-07 (ports), 2026-11-08 (LoRA correction). Step 1 plan: `docs/plans/2026-11-08-plenum-step1-fork-setup.md` (build/install recipe).

## Global Constraints

- Build: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew ...` from the repo root; run `./gradlew --stop` after every build (memory). Install with `blazer-sysapp-update install com.termux.plenum <arm64 apk>`; announce every phone batch and wait for the user's OK; batch them (three batches in this plan).
- Termux paths are constants: `TERMUX_PREFIX=/data/data/com.termux/files/usr`, `TERMUX_HOME=/data/data/com.termux/files/home`, bash `$TERMUX_PREFIX/bin/bash`. Workspace files live at `$TERMUX_HOME/plenum/<root>`.
- Command blocklist from old Plenum carries over verbatim: root escalation (`sudo`, `su`, `tsu`, `magisk`), power/bootloader (`reboot`, `shutdown`, `fastboot`, `flash_image`), block-device writes (`mkfs*`, `dd ... if|of=/dev/block`). A blocked command returns exit code 126 and the reason on stderr, nothing runs.
- npud: socket `/data/data/com.termux/files/usr/tmp/npud.sock`, line protocol `LIST` → `<kind> <name>` lines then `END`; `GEN llm <model> <payload>` → `BEGIN` … `END`; errors `ERR <msg>`. `GEN` is **not streaming**: one body per request. Newlines in the payload are escaped as `\n`. Only `kind == llm` models are chat models.
- LoRA request shape (llama.cpp server): body field `"lora": [{"id": <int>, "scale": <float>}, ...]`; adapter list `GET <baseUrl>/lora-adapters` → `[{"id":0,"path":"/…/gemma4-12b-it-disinhibition-lora-pure-bf16.gguf","scale":0.0}, ...]`. Adapter ids are positions in the profile's `--lora-scaled` list. The user's current profiles carry 2 or 6 adapters, so the UI is driven by the server list, not hardcoded to two.
- No new chat UI, no second settings system: everything hangs off existing pages (workspace page, provider settings, assistant request page).
- Kotlin namespace stays `me.rerere.rikkahub`; new code follows upstream package layout.

## Review Focus

- **AI shell runs as the system UID with Termux's full environment**, so a careless `rm -rf ~` is possible exactly as in Termux itself. The blocklist covers escalation and bricking, not data loss; `workspace_shell` keeps its default "needs approval" (`WorkspaceTools.kt:31`). Pinned by Task 1 test `blockedCommandDoesNotRun` and by leaving the approval default untouched (Task 2 step 4 check).
- **Termux workspace picked by the system file picker**: `WorkspaceDocumentsProvider` resolves files via `manager.filesDir(root)`, which does not exist for Termux roots → crash or empty listing. Pinned by Task 2 step 3 (provider resolves through `WorkspaceRepository.localFilesDir`) and its unit test.
- **npud down** (it has been off since 2026-10-29): sending a message must show the npud error text in the chat, not hang 180 s. Pinned by Task 3 `generateReportsSocketFailure` test (connect failure → `NpudException` → provider error) and a 15 s connect timeout.
- **LoRA card with a non-llama provider** (DeepSeek): `GET /lora-adapters` returns 404 or HTML → card must show "no adapters reported" and keep any stored `lora` body untouched. Pinned by Task 4 test `parseAdaptersRejectsNonJson`.
- **Existing LOCAL/SSH workspaces keep working** after the type enum grows: `capabilities()` default and every `isSsh()` branch untouched. Pinned by Task 2 step 4 (`./gradlew :workspace:testDebugUnitTest` includes the existing `LocalWorkspaceBackendTest` and ssh tests).

---

### Task 1: `TermuxWorkspaceBackend` in the workspace module

**Files:**
- Modify: `workspace/src/main/java/me/rerere/workspace/Workspace.kt` (`enum class WorkspaceType`, after `SSH`)
- Create: `workspace/src/main/java/me/rerere/workspace/termux/TermuxEnvironment.kt`
- Create: `workspace/src/main/java/me/rerere/workspace/termux/TermuxCommandPolicy.kt`
- Create: `workspace/src/main/java/me/rerere/workspace/termux/TermuxWorkspaceBackend.kt`
- Create: `workspace/src/main/java/me/rerere/workspace/termux/TermuxBackgroundCommand.kt`
- Test: `workspace/src/test/java/me/rerere/workspace/termux/TermuxCommandPolicyTest.kt`
- Test: `workspace/src/test/java/me/rerere/workspace/termux/TermuxWorkspaceBackendTest.kt`

**Interfaces:**
- Produces:
  - `WorkspaceType.TERMUX` with `WorkspaceCapabilities(rootfs = false, terminal = true, localFiles = true, fileWriteTools = true, backgroundShell = true)`.
  - `data class TermuxEnvironment(val prefix: String = "/data/data/com.termux/files/usr", val home: String = "/data/data/com.termux/files/home")` with `val bash: String get() = "$prefix/bin/bash"`, `fun env(): Map<String, String>` (HOME, PREFIX, TMPDIR=`$prefix/tmp`, PATH=`$prefix/bin:$prefix/bin/applets:/system/bin:/system/xbin`, LANG=C.UTF-8, TERM=xterm-256color), `fun isAvailable(): Boolean` (bash exists and can execute).
  - `fun blockedTermuxCommandReason(command: String): String?` (null = allowed).
  - `class TermuxWorkspaceBackend(root: String, environment: TermuxEnvironment = TermuxEnvironment(), config: WorkspaceConfig = WorkspaceConfig()) : WorkspaceBackend` with `companion object { fun layoutOf(environment: TermuxEnvironment, root: String): WorkspaceLayout; fun workspaceDir(environment, root): File }` and `fun terminalLaunch(): WorkspaceTerminalLaunch` (bash, cwd = workspace dir, args `["-l"]`, env from `environment.env()` as `KEY=VALUE` strings).
  - Layout: `workspaceDir = "$home/plenum/$root"`, `writableRoots = listOf(workspaceDir, home, "$prefix/tmp")`. Areas: `FILES` → `File(workspaceDir)`, `LINUX` → `File("/")`.

- [ ] **Step 1: Write the policy tests**

```kotlin
class TermuxCommandPolicyTest {
    @Test fun allowsOrdinaryCommand() = assertNull(blockedTermuxCommandReason("ls -la ~/plenum"))
    @Test fun blocksSu() = assertNotNull(blockedTermuxCommandReason("su -c id"))
    @Test fun blocksSudoInPipeline() = assertNotNull(blockedTermuxCommandReason("echo x | sudo tee /etc/hosts"))
    @Test fun blocksReboot() = assertNotNull(blockedTermuxCommandReason("sync; reboot"))
    @Test fun blocksBlockDeviceDd() = assertNotNull(blockedTermuxCommandReason("dd if=/dev/zero of=/dev/block/sda bs=1M"))
    @Test fun blocksMkfs() = assertNotNull(blockedTermuxCommandReason("mkfs.ext4 /dev/block/sda1"))
    @Test fun doesNotBlockWordsInsideOtherWords() = assertNull(blockedTermuxCommandReason("grep result file.txt && echo superb"))
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :workspace:testDebugUnitTest --tests 'me.rerere.workspace.termux.TermuxCommandPolicyTest' -q 2>&1 | tail -5`
Expected: compilation failure, `blockedTermuxCommandReason` unresolved.

- [ ] **Step 3: Implement `TermuxCommandPolicy.kt`**

Port the two regexes from old Plenum's `sandbox/TermuxSandboxManager.kt` (`blockedTermuxCommandReason` + `blockedRootCommandReason`, root shell always disabled) as one top-level function returning the same message strings.

- [ ] **Step 4: Run the policy tests, expect PASS**

Run: same command as step 2. Expected: `BUILD SUCCESSFUL`, 7 tests pass.

- [ ] **Step 5: Write the backend tests**

The tests use a fake environment pointing at a `TemporaryFolder` and the host's `/bin/bash` (the backend takes the shell path from `environment.bash`; in tests `TermuxEnvironment(prefix = <tmp>/usr, home = <tmp>/home)` with `<tmp>/usr/bin/bash` a symlink to `/bin/bash`).

```kotlin
class TermuxWorkspaceBackendTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var env: TermuxEnvironment
    private lateinit var backend: TermuxWorkspaceBackend
    @Before fun setUp() { /* create <tmp>/usr/bin/bash -> /bin/bash, <tmp>/home; env = TermuxEnvironment(prefix, home); backend = TermuxWorkspaceBackend("ws1", env) */ }

    @Test fun layoutPointsIntoTermuxHome() {
        assertEquals("${env.home}/plenum/ws1", backend.layout.workspaceDir)
        assertEquals(listOf("${env.home}/plenum/ws1", env.home, "${env.prefix}/tmp"), backend.layout.writableRoots)
        assertEquals(env.bash, backend.shell())
    }
    @Test fun writeThenReadTextRoundTrips() {
        backend.writeText("notes/a.md", "hello", overwrite = false)
        assertEquals("hello", backend.readText("notes/a.md"))
        assertTrue(backend.listFiles(WorkspaceStorageArea.FILES, "notes").single().name == "a.md")
    }
    @Test fun executeCommandRunsInWorkspaceDirWithTermuxEnv() {
        val r = backend.executeCommand("pwd; echo \$PREFIX", cwd = "", timeoutMillis = 10_000, stdin = null)
        assertEquals(0, r.exitCode)
        assertEquals("${env.home}/plenum/ws1\n${env.prefix}\n", r.stdout)
    }
    @Test fun blockedCommandDoesNotRun() {
        val marker = File(backend.layout.workspaceDir, "ran")
        val r = backend.executeCommand("su -c 'touch ${marker.path}'", "", 10_000, null)
        assertEquals(126, r.exitCode)
        assertTrue(r.stderr.contains("Root escalation is blocked"))
        assertFalse(marker.exists())
    }
    @Test fun linuxAreaListsRealRoot() {
        assertTrue(backend.listFiles(WorkspaceStorageArea.LINUX, "").any { it.name == "usr" || it.name == "tmp" })
    }
    @Test fun backgroundCommandWritesLogAndCanBeKilled() {
        val cmd = backend.startBackgroundCommand("echo started; sleep 30", cwd = "", id = "bg1")
        Thread.sleep(500)
        assertTrue(String(cmd.readOutput(0, 1024)).startsWith("started"))
        cmd.kill()
        assertNotEquals(0, cmd.waitFor())
    }
    @Test fun terminalLaunchUsesBashLoginShell() {
        val launch = backend.terminalLaunch()
        assertEquals(env.bash, launch.executable)
        assertEquals(listOf("-l"), launch.args)
        assertTrue(launch.env.contains("HOME=${env.home}"))
    }
}
```

- [ ] **Step 6: Run them to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :workspace:testDebugUnitTest --tests 'me.rerere.workspace.termux.TermuxWorkspaceBackendTest' -q 2>&1 | tail -5`
Expected: compilation failure, `TermuxWorkspaceBackend` unresolved.

- [ ] **Step 7: Implement `TermuxEnvironment.kt`, `TermuxWorkspaceBackend.kt`, `TermuxBackgroundCommand.kt`, and add `WorkspaceType.TERMUX`**

- File operations delegate to `WorkspaceFileSystem(config)` with root `File(workspaceDir)` for `FILES` and `File("/")` for `LINUX` (`list`, `readText`, `writeText`, `importBytes`, `delete`, `resolve`). `localFile`/`localAbsoluteFile` return the resolved `File`. `absoluteFileSize`/`exportAbsoluteFile`/`writeAbsoluteText` use `File(path)` directly (create parents, respect `overwrite`, size guard `config.maxWriteBytes`).
- `executeCommand`: check `blockedTermuxCommandReason` first → `WorkspaceCommandResult(126, "", reason)`. Otherwise `ProcessBuilder(environment.bash, "-lc", command)`, `.directory(File(workspaceDir, cwd))` (create the workspace dir if missing), environment replaced by `environment.env()`, then the module's existing `Process.readResult(timeoutMillis, stdin)`.
- `startBackgroundCommand`: same policy check (throw `IllegalArgumentException(reason)`); log file `File("${environment.prefix}/tmp/plenum-bg", "$id.log")`; run `ProcessBuilder(bash, "-lc", "exec setsid bash -lc <quoted command>")` with stdout+stderr redirected to the log (`redirectErrorStream(true)`, `redirectOutput(logFile)`); `TermuxBackgroundCommand(process, logFile, logPath)` implements `WorkspaceBackgroundCommand`: `kill()` sends `kill -TERM -- -<pid>` via bash then `destroyForcibly()` after 3 s. (`setsid` is in Termux's `util-linux`; when it is missing fall back to plain `bash -lc`.)
- `terminalLaunch()` as in Interfaces.
- `WorkspaceType.TERMUX` capabilities as in Interfaces, with a KDoc line: "Runs in the phone's Termux environment (app shares Termux's UID); no rootfs install".

- [ ] **Step 8: Run the whole workspace module test suite, expect PASS**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :workspace:testDebugUnitTest -q 2>&1 | tail -5`
Expected: `BUILD SUCCESSFUL`, all tests pass (existing Local/SSH tests included).

- [ ] **Step 9: Commit**

```bash
git add workspace/src/main/java/me/rerere/workspace/Workspace.kt workspace/src/main/java/me/rerere/workspace/termux workspace/src/test/java/me/rerere/workspace/termux
git commit -m "feat(workspace): Termux workspace backend (UID-shared Termux bash, no rootfs)"
```

---

### Task 2: Wire Termux workspaces into the app (default type, hide Alpine)

**Files:**
- Modify: `app/src/main/java/me/rerere/rikkahub/data/db/entity/WorkspaceEntity.kt` (`isSsh()` area; `workspaceDir()`)
- Modify: `app/src/main/java/me/rerere/rikkahub/data/repository/WorkspaceRepository.kt` (`create`, `checkIntegrity` ~line 53, `layout` ~line 210, `backendOf` ~line 390)
- Modify: `app/src/main/java/me/rerere/rikkahub/service/WorkspaceDocumentsProvider.kt` (`resolveFile`, line 98 `manager().filesDir`)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt` (`terminalTransport`, ~line 204)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspacePage.kt` (type sheet, lines 118–160)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceVM.kt` (`create`)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceDetailPage.kt` (`statusLabel`, ~line 1191)
- Modify: `app/src/main/res/values/strings.xml` (+ `app/src/plenum/res/values/strings.xml` is NOT used for these; add to main so all flavors compile)
- Test: `app/src/test/java/me/rerere/rikkahub/data/repository/WorkspaceLocalFilesDirTest.kt`

**Interfaces:**
- Consumes: Task 1 (`WorkspaceType.TERMUX`, `TermuxWorkspaceBackend`, `TermuxEnvironment`).
- Produces: `WorkspaceEntity.isTermux(): Boolean`; `WorkspaceRepository.createTermux(name: String): WorkspaceEntity` (type `TERMUX`, `shellStatus = READY`, root = id, creates `$TERMUX_HOME/plenum/<id>`); `WorkspaceRepository.localFilesDir(workspace: WorkspaceEntity): File` (manager `filesDir(root)` for LOCAL, Termux workspace dir for TERMUX; `error()` for SSH) — a pure companion/top-level `fun localFilesDirOf(workspace: WorkspaceEntity, manager: WorkspaceManager, env: TermuxEnvironment): File` so it is unit-testable; `WorkspaceVM.createTermux(name)`.

- [ ] **Step 1: Write the failing test**

```kotlin
class WorkspaceLocalFilesDirTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun termuxWorkspaceResolvesIntoTermuxHome() {
        val env = TermuxEnvironment(prefix = tmp.newFolder("usr").path, home = tmp.newFolder("home").path)
        val manager = WorkspaceManager(baseDir = tmp.newFolder("ws"))
        val ws = WorkspaceEntity(id = "abc", name = "t", root = "abc", createdAt = 0, updatedAt = 0, type = WorkspaceType.TERMUX.name)
        assertEquals(File(env.home, "plenum/abc"), localFilesDirOf(ws, manager, env))
    }
    @Test fun localWorkspaceStillResolvesIntoManager() {
        val manager = WorkspaceManager(baseDir = tmp.newFolder("ws"))
        val ws = WorkspaceEntity(id = "abc", name = "t", root = "abc", createdAt = 0, updatedAt = 0)
        assertEquals(manager.filesDir("abc"), localFilesDirOf(ws, manager, TermuxEnvironment()))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:testPlenumDebugUnitTest --tests '*WorkspaceLocalFilesDirTest*' -q 2>&1 | tail -5`
Expected: compilation failure, `localFilesDirOf` unresolved.

- [ ] **Step 3: Implement the wiring**

- Entity: `fun isTermux() = type == WorkspaceType.TERMUX.name`; `workspaceDir()` returns `TermuxWorkspaceBackend.layoutOf(TermuxEnvironment(), root).workspaceDir` for Termux.
- Repository: `createTermux(name)` mirroring `create` + `saveSsh`'s READY status; `backendOf`: `workspace.isTermux() -> TermuxWorkspaceBackend(workspace.root)`; `layout(id)`: Termux → `TermuxWorkspaceBackend.layoutOf(TermuxEnvironment(), root)`; `checkIntegrity`: use `localFilesDir(workspace)` instead of `manager.workspaceDir(root)`; add `localFilesDir` + top-level `localFilesDirOf`.
- Documents provider: replace `manager().filesDir(ws.root)` and the inside of `resolveFile(root, relPath)` with `repository.localFilesDir(workspace)` (look the entity up by root from the existing `allWorkspaces()`).
- Terminal: `terminalTransport`: `workspace.isTermux() -> TermuxWorkspaceBackend(workspace.root).terminalLaunch().toTransport()` before the local branch.
- Workspace page: add a **Termux** item first in the type sheet (strings `workspace_page_type_termux` = "Termux workspace", `workspace_page_type_termux_desc` = "Runs in this phone's Termux (shared UID). Files under ~/plenum"), reusing `EditWorkspaceDialog` → `vm.createTermux(name)`. Hide the **Local workspace** item behind a new flavor flag: `buildConfigField("boolean", "TERMUX_WORKSPACE_ONLY", "true")` in the `plenum` flavor and `"false"` in `github`/`play` (`app/build.gradle.kts` productFlavors); the item renders only when `!BuildConfig.TERMUX_WORKSPACE_ONLY`. Do not reuse `IS_PLAY_STORE` for this (it means "no self-update"). SSH item stays.
- Detail page `statusLabel`: `isTermux() -> "Termux · ~/plenum/${root.take(8)}"`.

- [ ] **Step 4: Run tests and build the APK**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:testPlenumDebugUnitTest --tests '*WorkspaceLocalFilesDirTest*' :workspace:testDebugUnitTest -q 2>&1 | tail -3 && ./gradlew :app:assemblePlenumRelease --console=plain 2>&1 | tail -2; ./gradlew --stop`
Expected: tests pass, `BUILD SUCCESSFUL`. Also confirm `rg -n '"workspace_shell" to true' app/src/main/java/me/rerere/rikkahub/data/ai/tools/WorkspaceTools.kt` still matches (shell approval default untouched).

- [ ] **Step 5: Phone batch A (announce, wait for OK)**

Tell the user: "Batch A: installing step 2 build, then I create a Termux workspace, run one shell command through the AI tool and open its terminal. About five minutes." After OK: `blazer-sysapp-update install com.termux.plenum <apk>`; on the phone (user or adb `am start`): Extensions → Workspace → create → Termux → name "home". Then via adb/logcat verify no crash; ask the user to bind the workspace to an assistant, send "run `ls ~` in the shell" and open the Terminal tab. Expected: file list of Termux home in the reply, a bash prompt in the terminal.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/data/db/entity/WorkspaceEntity.kt app/src/main/java/me/rerere/rikkahub/data/repository/WorkspaceRepository.kt app/src/main/java/me/rerere/rikkahub/service/WorkspaceDocumentsProvider.kt app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace app/src/main/res/values/strings.xml app/build.gradle.kts app/src/test/java/me/rerere/rikkahub/data/repository/WorkspaceLocalFilesDirTest.kt
git commit -m "feat: Termux workspace type in app (default in plenum flavor, Local proot hidden)"
```

---

### Task 3: `npud` provider (on-device Gemma via the NPU daemon)

**Files:**
- Create: `ai/src/main/java/me/rerere/ai/provider/providers/npud/NpudClient.kt`
- Create: `ai/src/main/java/me/rerere/ai/provider/providers/npud/NpudProvider.kt`
- Create: `ai/src/main/java/me/rerere/ai/provider/providers/npud/NpudPrompt.kt`
- Modify: `ai/src/main/java/me/rerere/ai/provider/ProviderSetting.kt` (new subclass; `supportsBuiltInSearch` when; `Types`)
- Modify: `ai/src/main/java/me/rerere/ai/provider/ProviderQuota.kt:66-70` (`supportsQuota` when)
- Modify: `ai/src/main/java/me/rerere/ai/provider/ProviderManager.kt` (register + `getProviderByType`)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/setting/components/ProviderConfigure.kt` (dispatcher line 114; type conversion `when`s at ~lines 143–175 and 182)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/setting/SettingProviderPage.kt:653` (`typeName`)
- Modify: `app/src/main/java/me/rerere/rikkahub/data/sync/importer/ChatboxImporter.kt:669-684`, `CherryStudioProviderImporter.kt:124-131`
- Modify: `app/src/main/res/values/strings.xml`
- Test: `ai/src/test/java/me/rerere/ai/provider/providers/npud/NpudClientTest.kt`, `NpudPromptTest.kt`, `NpudProviderTest.kt`

**Interfaces:**
- Produces:
  - `@Serializable @SerialName("npud") data class Npud(id, enabled, name = "NPU (npud)", models, customHeaders, builtIn/description/shortDescription transient, var socketPath: String = "/data/data/com.termux/files/usr/tmp/npud.sock") : ProviderSetting()` with `copyProvider` like the others.
  - `class NpudClient(socketPath: String, connect: (String) -> NpudConnection = ::localSocketConnection)` where `interface NpudConnection : Closeable { val input: BufferedReader; val output: OutputStream; var timeoutMs: Int }` — the injectable transport. Methods `list(): List<NpudModel>`, `generate(kind, model, payload, timeoutMs = 180_000): String`, `isAvailable(): Boolean`. Connect timeout 15 s. `class NpudException(message) : Exception`.
  - `fun buildNpudPrompt(messages: List<UIMessage>): String` — text parts only; `SYSTEM` → text + blank line at the top, `USER` → `User: …`, `ASSISTANT` → `Assistant: …`, others skipped; ends with `Assistant:`.
  - `fun npudContextLength(modelName: String): Int` — digits after `ekv` (e.g. `…-ekv4096` → 4096), default 4096.
  - `class NpudProvider(client: (ProviderSetting.Npud) -> NpudClient = { NpudClient(it.socketPath) }) : Provider<ProviderSetting.Npud>`: `listModels` → llm models as `Model(modelId = name, displayName = name, contextLength = npudContextLength(name))`; `generateText` → `TextGenerationResult(id = Uuid, model = modelId, message = UIMessage(ASSISTANT, [Text(body)]), finishReason = "stop")`; `streamText` → `flow { TextStart(id); TextDelta(id, body); TextEnd(id); Finish("stop", model = modelId) }` with the blocking call under `withContext(Dispatchers.IO)`. Errors propagate as `NpudException` (the chat layer shows the message).

- [ ] **Step 1: Write the failing tests**

```kotlin
class NpudPromptTest {
    @Test fun flattensRolesAndEndsWithAssistantCue() {
        val msgs = listOf(
            UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("Be brief."))),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Hi"))),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Hello!"))),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Name?"))),
        )
        assertEquals("Be brief.\n\nUser: Hi\nAssistant: Hello!\nUser: Name?\nAssistant:", buildNpudPrompt(msgs))
    }
    @Test fun contextLengthFromEkvSuffix() {
        assertEquals(8192, npudContextLength("gemma3-1b-it-tensor-g5-ekv8192"))
        assertEquals(4096, npudContextLength("qwen25-05b-splitcache64-g5"))
    }
}
class NpudClientTest {
    // FakeConnection feeds scripted reply lines and records what was written
    @Test fun listParsesKindAndName() { /* reply "llm gemma3-1b-it-tensor-g5-ekv4096\nembed eg\nEND\n" → 2 models, first kind llm */ }
    @Test fun generateReturnsBodyBetweenBeginAndEnd() { /* "BEGIN\nhello\nworld\nEND\n" → "hello\nworld"; written command == "GEN llm m User: hi\\nAssistant:\n" (newline escaped) */ }
    @Test fun errLineThrowsNpudException() { /* "ERR no such model\n" → NpudException("no such model") */ }
    @Test fun generateReportsSocketFailure() { /* connect lambda throws IOException → NpudException whose message mentions the socket path */ }
}
class NpudProviderTest {
    @Test fun listModelsKeepsOnlyLlm() = runTest { /* fake client → 1 Model with contextLength 4096 */ }
    @Test fun streamTextEmitsStartDeltaEndFinish() = runTest { /* chunks types in order, delta text == body */ }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :ai:testDebugUnitTest --tests 'me.rerere.ai.provider.providers.npud.*' -q 2>&1 | tail -5`
Expected: compilation failure (unresolved `NpudClient`/`buildNpudPrompt`).

- [ ] **Step 3: Implement the `ai` side**

Port `NpudClient` from old Plenum (`api/npud/NpudClient.kt`) onto the `NpudConnection` abstraction; `localSocketConnection` wraps `android.net.LocalSocket` (FILESYSTEM namespace). Add `ProviderSetting.Npud`; extend `supportsBuiltInSearch` (`false`), `supportsQuota` (`false`), `ProviderManager` (`registerProvider("npud", NpudProvider())`, `is ProviderSetting.Npud -> getProvider("npud")`), `Types` (append `Npud::class`).

- [ ] **Step 4: Run the ai tests, expect PASS**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :ai:testDebugUnitTest -q 2>&1 | tail -3`
Expected: `BUILD SUCCESSFUL`, all ai tests pass.

- [ ] **Step 5: App-side `when` branches and the editor**

- `ProviderConfigure`: `is ProviderSetting.Npud -> ProviderConfigureNpud(provider, onEdit)` — a `CardGroup` with `nameItem` and one `textFieldItem(label = R.string.setting_provider_page_npud_socket, value = provider.socketPath, onValueChange = { onEdit(provider.copy(socketPath = it.trim())) })`. In the type-conversion function add `ProviderSetting.Npud::class -> ProviderSetting.Npud(id, enabled, name, models, customHeaders, builtIn, description, shortDescription)` before each `else -> error(...)`, and in the base-URL `when` at ~182 return `""` for Npud.
- `SettingProviderPage.typeName`: `is ProviderSetting.Npud -> "NPU"`.
- Importers: `is ProviderSetting.Npud -> "npud|${provider.id}"` in both identity functions; `providerTypeName`: `"npud"`.
- Strings: `setting_provider_page_npud_socket` = "npud socket path"; `setting_provider_page_npud_desc` = "On-device Gemma on the Tensor NPU via the npud daemon (Termux). Non-streaming."

- [ ] **Step 6: Build**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:assemblePlenumRelease --console=plain 2>&1 | tail -2; ./gradlew --stop`
Expected: `BUILD SUCCESSFUL` (every exhaustive `when` compiles).

- [ ] **Step 7: Phone batch B (announce, wait for OK — this one starts npud)**

Tell the user: "Batch B: installing, then starting npud on the phone by hand (`sh ~/.termux/boot/20-npud.disabled` in the lab tmux; Gemma 1B takes about 3.7 GB RAM once loaded) and sending one message to the NPU provider. Say OK, or tell me to skip the npud part." After OK: install; start npud; `ssh … 'ls -la $PREFIX/tmp/npud.sock'`; on the phone add provider type "NPU", fetch models (expect the three `llm` names), chat one message. Expected: a reply within ~10 s cold. Then stop npud again unless the user wants it kept (`pkill npud`), since the boot script is still disabled by the user's choice.

- [ ] **Step 8: Commit**

```bash
git add ai/src/main/java/me/rerere/ai/provider ai/src/test/java/me/rerere/ai/provider/providers/npud app/src/main/java/me/rerere/rikkahub/ui/pages/setting app/src/main/java/me/rerere/rikkahub/data/sync/importer app/src/main/res/values/strings.xml
git commit -m "feat(ai): npud provider for on-device Gemma (Unix socket, non-streaming)"
```

---

### Task 4: LoRA steering sliders on the assistant request page

**Files:**
- Create: `app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/LoraSteering.kt` (pure helpers + composable)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantRequestPage.kt` (insert the card above `CustomBodies`, ~line 90)
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/me/rerere/rikkahub/ui/pages/assistant/detail/LoraSteeringTest.kt`

**Interfaces:**
- Produces (pure, in `LoraSteering.kt`):
  - `data class LoraAdapter(val id: Int, val name: String, val scale: Float)`; `fun parseLoraAdapters(json: String): List<LoraAdapter>` (name = file basename without extension and without the `gemma4-12b-it-` prefix and `-lora-pure-bf16`/`-bf16` suffixes, e.g. `disinhibition`, `refusal`, `valence_pos_s1p00`); throws `IllegalArgumentException` on non-array input.
  - `fun loraBody(scales: Map<Int, Float>): CustomBody?` → `CustomBody("lora", [{"id","scale"}...])` sorted by id, or `null` when every scale is 0.
  - `fun scalesFromBodies(bodies: List<CustomBody>): Map<Int, Float>` (reads an existing `lora` entry; empty map if none).
  - `fun List<CustomBody>.withLora(body: CustomBody?): List<CustomBody>` (replace or remove the `lora` key, keep others).
  - `suspend fun fetchLoraAdapters(client: OkHttpClient, baseUrl: String): Result<List<LoraAdapter>>` → `GET ${baseUrl.trimEnd('/')}/lora-adapters`.
- Consumes: `Assistant.customBodies`, `Settings.findModelById`, `Model.findProvider(providers)` → `ProviderSetting.OpenAI.baseUrl`.

- [ ] **Step 1: Write the failing tests**

```kotlin
class LoraSteeringTest {
    @Test fun parsesServerListAndShortensNames() {
        val json = """[{"id":0,"path":"/m/lora/gemma4-12b-it-disinhibition-lora-pure-bf16.gguf","scale":0.0},
                       {"id":1,"path":"/m/lora/gemma4-12b-it-refusal-lora-pure-bf16.gguf","scale":1.0}]"""
        assertEquals(listOf(LoraAdapter(0, "disinhibition", 0f), LoraAdapter(1, "refusal", 1f)), parseLoraAdapters(json))
    }
    @Test fun parseAdaptersRejectsNonJson() { assertThrows(IllegalArgumentException::class.java) { parseLoraAdapters("<html>404</html>") } }
    @Test fun bodyIsNullWhenAllZero() = assertNull(loraBody(mapOf(0 to 0f, 1 to 0f)))
    @Test fun bodyEncodesIdsAndScales() {
        assertEquals("""[{"id":0,"scale":1.0},{"id":3,"scale":0.5}]""", loraBody(mapOf(3 to 0.5f, 0 to 1f))!!.value.toString())
    }
    @Test fun withLoraReplacesOnlyTheLoraKey() {
        val others = listOf(CustomBody("temperature", JsonPrimitive(0.3)), CustomBody("lora", JsonPrimitive("old")))
        val out = others.withLora(loraBody(mapOf(1 to 1f)))
        assertEquals(listOf("temperature", "lora"), out.map { it.key })
        assertEquals(mapOf(1 to 1f), scalesFromBodies(out))
        assertEquals(listOf("temperature"), others.withLora(null).map { it.key })
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:testPlenumDebugUnitTest --tests '*LoraSteeringTest*' -q 2>&1 | tail -5`
Expected: compilation failure.

- [ ] **Step 3: Implement helpers and the card**

Composable `LoraSteeringCard(assistant: Assistant, onUpdate: (Assistant) -> Unit)`: resolves the assistant's model → provider; shown only when the provider is `ProviderSetting.OpenAI`. On first composition fetches adapters (Koin `OkHttpClient` via `koinInject()`); shows a `CardGroup` titled `assistant_page_lora_steering` ("LoRA steering") with one `Slider(0f..1f, steps = 19)` per adapter labelled `name` and the current value; initial values from `scalesFromBodies(assistant.customBodies)`; on change `onUpdate(assistant.copy(customBodies = assistant.customBodies.withLora(loraBody(newScales))))`. If the fetch fails: a single line `assistant_page_lora_none` ("No LoRA adapters reported by this provider") and no slider. Strings also: `assistant_page_lora_steering_desc` ("Adapter scales sent as the `lora` body field; 0 = off. Applies to llama.cpp profiles on comrade.").

- [ ] **Step 4: Run tests and build**

Run: `JAVA_HOME=/usr/lib/jvm/java-21 ./gradlew :app:testPlenumDebugUnitTest --tests '*LoraSteeringTest*' -q 2>&1 | tail -3 && ./gradlew :app:assemblePlenumRelease --console=plain 2>&1 | tail -2; ./gradlew --stop`
Expected: tests pass, `BUILD SUCCESSFUL`.

- [ ] **Step 5: Phone batch C (announce, wait for OK — needs llama-control on comrade)**

Tell the user: "Batch C: installing, then I need llama-control running on comrade (`systemctl --user start llama-control`, loads a Gemma 4 12B profile on the GPU) to test the LoRA sliders with a message through the abliterated profile. OK to start it?" After OK: start the service, check `curl -s http://100.108.8.60:18080/lora-adapters`; install; on the phone add/choose the OpenAI-compatible provider at `http://100.108.8.60:18080/v1` with model alias `gemma4-abliterated`, open the assistant's Request page, confirm sliders named `disinhibition`, `refusal`, set one to 1.0, send a message; on comrade confirm the request carried it: `journalctl --user -u llama-control -n 50 | rg -i lora` or llama-server log. Expected: reply arrives, body contained `"lora"`.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/LoraSteering.kt app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantRequestPage.kt app/src/main/res/values/strings.xml app/src/test/java/me/rerere/rikkahub/ui/pages/assistant/detail/LoraSteeringTest.kt
git commit -m "feat: LoRA steering sliders (lora custom body from server adapter list)"
```

---

### Task 5: Record the new state

**Files:**
- Modify: `scope.md` (append dated entry)
- Modify: `/home/comrade/homelab/docs-consolidated/80-pixel-apps.md` (Plenum section: step 2 done, how to use the three features)
- Modify: `/home/comrade/.claude/projects/-home-comrade-homelab/memory/project_plenum_rikkahub_swap.md` (append) + `MEMORY.md` line

- [ ] **Step 1: scope.md entry** — "Step 2 done": commits, APK sha256, decisions made during the step (Termux files under `~/plenum/<id>`, Local proot hidden behind `TERMUX_WORKSPACE_ONLY`, npud non-streaming, LoRA as server-driven sliders at assistant level), what was verified on the phone and what was skipped (if npud or llama-control tests were declined), and the web-ui "leave it in" decision from 2026-11-08.
- [ ] **Step 2: docs + memory** as above.
- [ ] **Step 3: Commit and push**

```bash
git add scope.md docs/plans/2026-11-08-plenum-step2-providers-workspace.md
git commit -m "docs: step 2 done (Termux workspace, npud provider, LoRA steering)"
git push marx plenum
```
