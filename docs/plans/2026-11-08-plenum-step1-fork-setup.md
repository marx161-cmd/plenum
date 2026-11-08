# Plenum Step 1 — Fork Setup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A RikkaHub build named Plenum, package `com.termux.plenum`, platform-signed, built on comrade with `./gradlew`, installed over the existing Plenum as a system-app update on the Pixel, booting to a working cloud chat.

**Architecture:** No Kotlin package rename (namespace stays `me.rerere.rikkahub`); identity changes live in a new product flavor `plenum` (applicationId, name, icon, `sharedUserId`) plus a signing fallback to the existing Termux platform keystore. Firebase/Google-services is removed outright (no `google-services.json`, microG device, no telemetry wanted). Install uses the existing `blazer-sysapp-update` tool; rollback is its `rollback` command plus the backed-up vc30 APK.

**Tech Stack:** Kotlin, AGP 9.4.0, Gradle 9.6 wrapper, compileSdk 37, JDK 21 (comrade `/usr/lib/jvm/java-21`), pnpm (web-ui), Koin DI, apksigner/aapt from `~/Android/Sdk/build-tools/37.0.0`.

**Spec:** `scope.md` (repo root), entries 2026-11-07 and 2026-11-08. This plan is step 1 of the order of work.

## Global Constraints

- Package stays **`com.termux.plenum`**; manifest must carry **`android:sharedUserId="android.uid.system"`** (installed app is UID 1000; Android refuses an update that changes shared UID).
- Signer must be the Termux platform key: keystore `/home/comrade/builds/android/termux_build/signing/termux_platform.p12`, alias `termux`, cert SHA-256 `ce89479e2858b65aa2131836ab4c2d16aa09284f2b40fb002620ad1aec91b124` (CN=marx). Credentials come from `~/.gradle/gradle.properties` keys `TERMUX_KEYSTORE`, `TERMUX_STORE_PASSWORD` (fallback `TERMUX_KEY_PASSWORD`), `TERMUX_KEY_ALIAS`, `TERMUX_KEY_PASSWORD`. **Never print or log their values.**
- versionCode must exceed the installed **30**; upstream's **194** is kept.
- Work on branch **`plenum`**; commit explicit paths only, never `git commit -a`.
- Nothing is built on the phone. Build with `./gradlew` from the repo root on comrade.
- Phone tests take over the device: announce each install/launch batch to the user and wait for an OK before running it.
- The only user-visible renames in this step are the launcher label and icon. A full "RikkaHub → Plenum" string sweep is a later step.

## Review Focus

- **Install refused with `INSTALL_FAILED_SHARED_USER_INCOMPATIBLE`** if the flavor manifest's `sharedUserId` does not merge: pinned by Task 2 step 6 (`aapt dump badging` must print `sharedUserId='android.uid.system'`).
- **Install refused with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`** if signed with the wrong key: pinned by Task 2 step 6 (`apksigner --print-certs` digest check) and `blazer-sysapp-update install` compares against the manifest signer.
- **Crash at launch with Koin `NoDefinitionFoundException`** after removing Firebase if a `get()` for analytics remains: pinned by Task 1 step 3 (`rg` must find zero Firebase/analytics references) and Task 3 step 3 (logcat check after first launch).
- **`buildWebUi` fails** because `web-ui/node_modules` is empty or pnpm is missing: pinned by Task 1 step 1 (`pnpm install` once, `pnpm --version` check).
- **Old Plenum data (2.1 GB: Alpine rootfs, `agora_db`) stays on disk** under the new app and is never read: pinned by Task 3 step 2 (`pm clear` after install; backup exists at `~/builds/android/plenum-backup-20261107/`).

---

### Task 1: Remove Firebase / Google services from the build

**Files:**
- Modify: `app/build.gradle.kts` (plugins block lines 12–13; dependencies lines 224–226)
- Modify: `build.gradle.kts` (root; line 8 `firebase.crashlytics apply false`, and the matching `google.services apply false` line if present)
- Modify: `app/src/main/java/me/rerere/rikkahub/di/AppModule.kt` (imports lines 3–5; `single { Firebase.crashlytics }` and `single { Firebase.analytics }` around lines 58–64)
- Modify: `app/src/main/java/me/rerere/rikkahub/di/ViewModelModule.kt:39` (`analytics = get(),`)
- Modify: `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt` (import line 15, constructor param line 64, `analytics.logEvent(...)` at lines 242, 249, 283, 292)

**Interfaces:**
- Produces: `ChatVM` constructor without the `analytics: FirebaseAnalytics` parameter. Nothing else changes shape.

- [ ] **Step 1: Prepare the toolchain once**

Run:
```bash
cd /home/comrade/builds/android/rikkahub/rikkahub
printf 'sdk.dir=/home/comrade/Android/Sdk\n' > local.properties
pnpm --version
(cd web-ui && pnpm install --frozen-lockfile)
```
Expected: pnpm prints a version; install ends without error; `web-ui/node_modules` is non-empty. `local.properties` is gitignored.

- [ ] **Step 2: Remove the Firebase plugins, dependencies and code**

Delete the two plugin aliases (`google.services`, `firebase.crashlytics`) from `app/build.gradle.kts` and the root `build.gradle.kts`; delete the three `firebase.*` implementation lines; delete the two Koin `single { Firebase.* }` providers and their imports in `AppModule.kt`; delete `analytics = get(),` in `ViewModelModule.kt`; in `ChatVM.kt` delete the import, the constructor parameter and the four `analytics.logEvent(...)` statements (keep the surrounding code). Leave `gradle/libs.versions.toml` entries in place (unused aliases are harmless and keep the upstream diff small).

- [ ] **Step 3: Verify no references remain**

Run: `rg -n -i 'firebase|crashlytics|FirebaseAnalytics|analytics = get' app/src/main/java app/build.gradle.kts build.gradle.kts`
Expected: no output.

- [ ] **Step 4: Verify the upstream flavor still compiles**

Run: `./gradlew :app:compileGithubReleaseKotlin --console=plain 2>&1 | tail -5`
Expected: `BUILD SUCCESSFUL`. (First run downloads Gradle 9.6 and dependencies; allow 10–20 minutes.)

- [ ] **Step 5: Commit**

```bash
git add app/build.gradle.kts build.gradle.kts \
  app/src/main/java/me/rerere/rikkahub/di/AppModule.kt \
  app/src/main/java/me/rerere/rikkahub/di/ViewModelModule.kt \
  app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt
git commit -m "build: drop Firebase/Google services (no google-services.json, microG device)"
```

---

### Task 2: `plenum` product flavor, identity, and platform signing

**Files:**
- Modify: `app/build.gradle.kts` (`productFlavors` block lines 93–104; `signingConfigs` block lines 51–74)
- Create: `app/src/plenum/AndroidManifest.xml`
- Create: `app/src/plenum/res/values/strings.xml` and one `app/src/plenum/res/values-<q>/strings.xml` for each locale qualifier that `app/src/main/res/` defines `app_name` in (`ar`, `de`, `ja`, `ko`, `ko-rKR`, `ru`, `zh`, `zh-rTW`)
- Create: `app/src/plenum/res/mipmap-anydpi-v26/ic_launcher.xml`, `app/src/plenum/res/drawable/ic_launcher_background.xml`, `app/src/plenum/res/drawable/ic_launcher_foreground.xml`, `app/src/plenum/res/drawable-night/ic_launcher_background.xml`, `app/src/plenum/res/drawable-night/ic_launcher_foreground.xml` (copied from `/home/comrade/builds/android/agora/Agora/app/src/main/res/`)

**Interfaces:**
- Produces: Gradle tasks `assemblePlenumRelease` / `assemblePlenumDebug`; `BuildConfig.IS_PLAY_STORE == true` in the `plenum` flavor (RikkaHub's existing "cannot self-update" switch, which is exactly our situation: updates come from comrade builds).
- Produces: release APKs at `app/build/outputs/apk/plenum/release/` (arm64-v8a, x86_64 and universal splits).

- [ ] **Step 1: Add the `plenum` flavor**

In `productFlavors`, add a third flavor in the same style as `github` and `play`:

```kotlin
create("plenum") {
    dimension = "distribution"
    isDefault = true
    applicationId = "com.termux.plenum"
    versionNameSuffix = "-plenum"
    // No self-update: builds come from comrade and install as a system-app update.
    buildConfigField("boolean", "IS_PLAY_STORE", "true")
}
```
Remove `isDefault = true` from `github`.

- [ ] **Step 2: Flavor manifest with the shared system UID**

Create `app/src/plenum/AndroidManifest.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
  android:sharedUserId="android.uid.system" />
```

- [ ] **Step 3: Flavor name and icon**

Create `app/src/plenum/res/values/strings.xml` with `<string name="app_name">Plenum</string>` and the same single-string file under each locale qualifier listed in Files. Copy the five old Plenum icon resources listed in Files into the matching `app/src/plenum/res/` paths; the copied `ic_launcher.xml` already references `@drawable/ic_launcher_background` / `@drawable/ic_launcher_foreground`, which the flavor now provides. Do not add `ic_launcher_round` (main manifest does not reference one).

- [ ] **Step 4: Signing fallback to the Termux platform keystore**

In the `release` signing config, after the `local.properties` block, add a fallback so that when `storeFile` is still unset, the four values are read from Gradle project properties `TERMUX_KEYSTORE`, `TERMUX_STORE_PASSWORD` (falling back to `TERMUX_KEY_PASSWORD`), `TERMUX_KEY_ALIAS`, `TERMUX_KEY_PASSWORD` via `project.findProperty(...) as String?`, applied only when all four resolve. Keep `local.properties` as the first choice so upstream behaviour is unchanged.

- [ ] **Step 5: Build the release**

Run: `./gradlew :app:assemblePlenumRelease --console=plain 2>&1 | tail -5 && ls app/build/outputs/apk/plenum/release/`
Expected: `BUILD SUCCESSFUL`; files `app-plenum-arm64-v8a-release.apk`, `app-plenum-x86_64-release.apk`, `app-plenum-universal-release.apk` (exact names may carry the flavor differently; pick the arm64-v8a one).

- [ ] **Step 6: Verify identity, UID and signer**

Run (set `APK` to the arm64-v8a file):
```bash
BT=/home/comrade/Android/Sdk/build-tools/37.0.0
$BT/aapt dump badging "$APK" | rg -o "package: name='[^']*' versionCode='[^']*' versionName='[^']*'|sharedUserId='[^']*'|application-label:'[^']*'|launchable-activity: name='[^']*'"
$BT/apksigner verify --print-certs "$APK" | rg 'SHA-256'
```
Expected: `package: name='com.termux.plenum' versionCode='194' versionName='3.1.1-plenum'`, `sharedUserId='android.uid.system'`, `application-label:'Plenum'`, `launchable-activity: name='me.rerere.rikkahub.RouteActivity'`, and a certificate SHA-256 digest of `ce89479e2858b65aa2131836ab4c2d16aa09284f2b40fb002620ad1aec91b124`.

- [ ] **Step 7: Commit**

```bash
git add app/build.gradle.kts app/src/plenum
git commit -m "feat: plenum flavor (com.termux.plenum, system shared UID, Plenum name/icon, platform signing fallback)"
```

---

### Task 3: Install over Plenum on the Pixel and verify it boots

**Files:**
- None in the repo. Uses `~/bin/blazer-sysapp-update` and `adb -s 100.69.13.12:5555`.

**Interfaces:**
- Consumes: the arm64-v8a release APK from Task 2.

- [ ] **Step 1: Announce, then record the pre-install state**

Tell the user: "Installing the new Plenum build on the phone now; it will force-stop Plenum and clear its old data (backed up). Takes about two minutes. OK?" Wait for the OK. Then:

Run: `blazer-sysapp-update state com.termux.plenum`
Expected: shows versionCode 30, `UPDATED_SYSTEM_APP`, shared user `android.uid.system`.

- [ ] **Step 2: Install and clear stale data**

Run:
```bash
blazer-sysapp-update install com.termux.plenum "$APK"
adb -s 100.69.13.12:5555 shell pm clear com.termux.plenum
```
Expected: `Success` from the install, `Success` from `pm clear`. If the install fails with `INSTALL_FAILED_SHARED_USER_INCOMPATIBLE` or `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, stop: Task 2 step 6 was not met.

- [ ] **Step 3: Launch and check for crashes**

Run:
```bash
adb -s 100.69.13.12:5555 logcat -c
adb -s 100.69.13.12:5555 shell am start -n com.termux.plenum/me.rerere.rikkahub.RouteActivity
sleep 8
adb -s 100.69.13.12:5555 shell 'dumpsys package com.termux.plenum | grep -E "versionCode|sharedUser" | head -2'
adb -s 100.69.13.12:5555 logcat -d | rg -i 'FATAL EXCEPTION|NoDefinitionFound|com.termux.plenum.*died' | head
```
Expected: `versionCode=194`, `sharedUser=...android.uid.system/1000`, and no logcat hits.

- [ ] **Step 4: User check on the phone**

Ask the user to open Plenum, add one cloud provider key, send one message, and confirm the reply arrives. This is the acceptance test for step 1. If it fails, roll back:

```bash
blazer-sysapp-update rollback com.termux.plenum          # back to the ROM's vc26
adb -s 100.69.13.12:5555 install -r -d ~/builds/android/plenum-backup-20261107/plenum-2.0.0-vc30-data.apk
```

---

### Task 4: Record the new state

**Files:**
- Modify: `scope.md` (append a dated entry)
- Modify: `/home/comrade/homelab/docs-consolidated/80-pixel-apps.md` (Plenum section, line 283 onward)
- Modify: `/home/comrade/.claude/projects/-home-comrade-homelab/memory/project_plenum_rikkahub_swap.md` (append)

- [ ] **Step 1: scope.md entry**

Append `## 2026-11-DD — Step 1 done: Plenum = RikkaHub 3.1.1 flavor, installed vc194` with: the commit hash, the APK path and SHA-256 (`sha256sum "$APK"`), that Firebase was removed, that the old data was cleared, and the rollback commands from Task 3 step 4.

- [ ] **Step 2: docs-consolidated**

Rewrite the Plenum section of `80-pixel-apps.md` to say: Plenum is now a RikkaHub fork at `~/builds/android/rikkahub/rikkahub` (branch `plenum`), same package, installed as a temporary system-app update (vc194 over ROM vc26), spec in `scope.md`, old Agora fork kept at `~/builds/android/agora/Agora` for reference, NPU/LoRA/Termux workspace not yet ported (step 2). Note the OTA trap: the ROM prebuilt must be rebuilt with versionCode ≥ 194 before the next OTA or the overlay shadows it.

- [ ] **Step 3: Commit and memory**

```bash
git add scope.md docs/plans/2026-11-08-plenum-step1-fork-setup.md
git commit -m "docs: step 1 done, record installed build and rollback"
```
Append the same facts (one short paragraph) to the memory file and update its MEMORY.md index line.

- [ ] **Step 4: Push (confirm first)**

No GitHub remote exists for the fork yet. Ask the user whether to create a private repo `marx161-cmd/plenum` and push branch `plenum` (`gh repo create marx161-cmd/plenum --private --source . --remote marx --push`). Do not create it without the answer.
