# Call Recorder — full handoff

Everything learned across this project, written so another developer or model can
continue without repeating the dead ends. Read sections 1–3 first; they decide
whether the rest is even worth attempting.

---

## 1. The goal

Build an Android call recorder that records **both sides** of a phone call, on a
**Mivi phone running Android 16 (stock-ish AOSP)**, distributed as a sideloaded
APK (not Play Store), matching the look and behaviour of an older open-source
recorder that worked on an Asus Zenfone Max Pro M1 (Android 9/10).

The user's real requirement: usable two-sided recordings, one tap to play them
back, and the recordings visible in the app.

---

## 2. The hard platform facts (these decide everything)

1. **Android 10+ silences an ordinary app's microphone capture while a call is
   active.** The audio framework shares one input; the call always wins.
   Documented exemptions: a privileged app holding `CAPTURE_AUDIO_OUTPUT`, or an
   enabled `AccessibilityService`.
   Source: https://developer.android.com/media/platform/sharing-audio-input
2. **`AudioSource.VOICE_CALL` requires `android.permission.CAPTURE_AUDIO_OUTPUT`**,
   protection level `signature|privileged`. A sideloaded app can never be granted
   it. `adb shell pm grant` does not work for signature permissions.
3. **The ADB shell user (uid 2000) holds `CAPTURE_AUDIO_OUTPUT`** in the platform
   shell manifest. Anything running as shell can open `VOICE_CALL`. This is the
   only non-root route to the real call mix.
4. **Foreground-service rules (Android 12+/14+):** an app cannot start a
   foreground service from the background, and cannot *create* a `microphone`
   service while in the background at all (`RECORD_AUDIO` is while-in-use).
   A `microphone` FGS also cannot be launched from a `BOOT_COMPLETED` receiver.
   Source: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
5. **Android 16 anti-scam additions:** enabling an AccessibilityService or
   "install unknown apps" is blocked *during* a call. Services already enabled
   keep working.
6. **Developer verification** (sideloading registration) went live 2026-09-30 in
   BR/ID/SG/TH and expands globally in 2027. Unregistered APKs remain installable
   via ADB or the "advanced flow" (24h wait). Existing installs keep working.
   ADB installs are exempt.

**Consequence:** "both sides, no setup, no root" is impossible on stock Android
16. Every design must pick one of: speaker+mic, Shizuku, ADB-started shell, root.

---

## 3. What the original APK actually does (analysis, not assumption)

`Call_Recorder.apk` (supplied by the user) is:

| Property | Value |
| --- | --- |
| Package | `com.github.axet.callrecorder` |
| Version | 1.7.13 (code 219) |
| minSdk / targetSdk | 9 / **28** |
| Permissions | RECORD_AUDIO, READ_PHONE_STATE, READ_CALL_LOG, FOREGROUND_SERVICE, WAKE_LOCK, RECEIVE_BOOT_COMPLETED, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, `CAPTURE_AUDIO_OUTPUT` (never granted), storage |
| Native libs | liblame, libopus, libvorbis, libogg (MP3/OGG/Opus encoders) |
| FGS type | none declared (predates the requirement) |

It works on the Zenfone because:
* `targetSdk 28` exempts it from every foreground-service rule added in 12/14.
* It records the **microphone**, not the call. On speakerphone the far end is
  picked up acoustically — which is why handsfree sounded good and off-speaker
  sounded poor.

Its UI (decoded from `res/layout` with androguard) is the reference for "make it
look like the old app":
* `activity_main.xml`: CoordinatorLayout → AppBarLayout → Toolbar, an include,
  and a FloatingActionButton bottom-right.
* `content_main.xml`: storage line ("32G free ~ 3 hours left"), divider, list.
* `recording.xml` (row): line 1 = file name 20sp + duration right; line 2 =
  green dot + date + MoodbarView waveform + size.

---

## 4. Repository state

`https://github.com/puneet-swarup/call-recorder` — branch `main`.

* `:app` — the application (Kotlin, compileSdk/targetSdk 36, minSdk 26).
* `:shizuku-recorder` — library module: AIDL `IShizukuRecorder`, a UserService
  that runs as shell, an app-side controller and a WAV writer.
* CI: `.github/workflows/ci.yml` — runs `:app:testDebugUnitTest` (includes
  Robolectric screen tests) then `:app:assembleDebug`, uploads artifacts.
* Release: `.github/workflows/release.yml` — on tag `v*.*.*` builds a signed
  release APK, verifies signature + alignment, publishes a GitHub release.
  **Requires four repo secrets that are not yet set** (see §7).

Latest release at handoff: **v1.12.0 (versionCode 23)**.

Signing:
* Keystore delivered to the user as `call-recorder-signing.keystore`
  (PKCS12, alias `callrecorder`, store/key password `callrecorder2026`).
* Certificate SHA-256: `5E:3E:5F:47:39:13:64:F6:71:E0:AB:5A:FD:04:54:C9:D6:31:07:C3:98:F3:E5:DA:FA:A1:80:7D:23:24:07:76`
* Every release from 1.8.1 onward uses this key, so updates install over each
  other. Anything installed before 1.8.1 must be uninstalled first.

---

## 5. What works today (verified on the user's device)

* Install, launch, permissions, enable/disable recording.
* **Microphone recording.** The user confirmed test recordings capture their
  voice. One-sided off speaker; both audible on speakerphone.
* Recordings are written to app-private `filesDir/recordings` and listed with
  name, date, size; tap to play.
* Menu: enable/disable, speaker toggle, test recording, share all, check for
  updates, copy diagnostics, settings.
* Settings screen: permissions, folder picker (SAF), format, quality, behaviour,
  sharing, updates, minimise.
* Update check works (INTERNET permission was missing until 1.11.1; fixed).
  Manual: menu → Check for updates → downloads APK → system installer.
  Automatic: daily WorkManager job (`UpdateWorker`) posts a notification.
* Shizuku path compiles and is wired (`PreferredAudioRecorder` → fallback to
  MediaRecorder), but has **never been exercised on a device**.

---

## 6. Open problems (in priority order)

### 6.1 Existing recordings are not listed  ← the user's main complaint
Three access paths exist, all implemented:
1. app-private `filesDir/recordings` (always works),
2. the SAF folder the user picks (persisted tree URI),
3. MediaStore audio query (`READ_MEDIA_AUDIO` on 33+).

Known traps already fixed: the SAF scan was accidentally deleted in the 1.7.0
rewrite (restored in 1.10.0); a saved tree URI whose permission died with an app
reinstall is now cleared and re-requested; the MediaStore query no longer filters
by filename.

**Still unresolved.** Since 1.11.5 the empty screen prints the diagnosis:

```
Media index: N (permission granted|DENIED)
Folder: not chosen | 0 audio files (permission may have been lost) | N files | error: ...
Private: N
```

Ask the user for that text (or menu → Copy diagnostics) before changing anything.
Interpretation:
* `permission DENIED` → the app's permission request is failing; fix that.
* `Folder: not chosen` → they must pick the folder once (button on empty screen).
* `Media index: 0` with permission granted → the files are not indexed by
  MediaStore (common for folders copied in via USB or under `Android/data`).
  No app can read them without the user granting that folder through SAF.
  This is a permission boundary, not a bug.

### 6.2 Both-sided audio
Only reachable via Shizuku / ADB shell / root (§2). Speaker+mic is the shipped
fallback (1.12.0 forces the speaker during recording and releases it on stop).

### 6.3 MP3 that is not MP3
`RecordingFormat.MP3` maps to `MediaRecorder.OutputFormat.MPEG_4` + AAC, so files
are AAC inside a `.mp3` name. Either implement a real encoder (the axet APK
bundles LAME) or remove the option. Playback failures on those files are expected.

### 6.4 Unverified on hardware
Shizuku path, SAF folder copy-on-complete, WorkManager notification, notification
taps, and the `MediaPlayer` playback of SAF URIs have never run on a device.

---

## 7. Build, test, release

Local:
```
./gradlew :app:testDebugUnitTest   # includes Robolectric screen tests
./gradlew :app:assembleDebug
```
`local.properties` needs `sdk.dir` plus, for signed builds:
```
RELEASE_STORE_FILE=... RELEASE_STORE_PASSWORD=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASSWORD=...
```

CI is the practical build path: a full Gradle build in a 2 GB container times out
at resource processing, while GitHub runners finish in ~2 minutes.

To let `release.yml` publish on its own, add four repo secrets:
`RELEASE_STORE_FILE_BASE64` (base64 of the keystore), `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`.

Manual publish used during this project (works today):
1. `gh run download <run-id> -n app-debug-apk -D out`
2. re-sign with apksigner:
   `java -Xmx192m -XX:MaxMetaspaceSize=80m -XX:+UseSerialGC -jar $ANDROID_HOME/build-tools/36.0.0/lib/apksigner.jar sign --ks release.keystore --ks-key-alias callrecorder --out signed.apk out/app-debug.apk`
3. `gh release create vX.Y.Z signed.apk --title ... --notes ...`

---

## 8. Recommended next step: built-in ADB (no external app)

The user's explicit objection is "why do I have to install Shizuku". The only way
to remove that dependency is for the app to speak ADB to its own device:

1. Add `libadb-android` (MuntashirAkon, Apache-2.0) as a module.
2. Settings screen: "Enable both-sides recording" → wireless-debugging pairing
   (IP, port, six-digit code), persist the key pair.
3. Start a shell process via ADB: `app_process` with our own classpath, running
   the existing `RecorderUserService` logic (it already opens `VOICE_CALL` and
   writes PCM into a pipe).
4. Reuse `ShizukuRecorder`'s pipe/WAV plumbing — only the transport changes.
5. Handle the reboot case explicitly: the ADB connection dies; surface a
   notification "tap to reconnect" rather than failing silently.

Alternative if the phone can be rooted: install as a priv-app with
`CAPTURE_AUDIO_OUTPUT` in `privapp-permissions`, or use a Magisk module. Most
robust, most friction.

---

## 9. Traps hit during this project (do not repeat)

* **Missing `INTERNET` permission** — the app shipped nine permissions without it;
  every HTTP call failed with a socket permission error and the updater never
  worked. Check the manifest, not the code, when "network error" appears.
* **`Theme.MaterialComponents.DayNight` with a light background** — in dark mode
  text turns white while the background stays light: a blank white screen. Pin
  the theme to Light and set text colours explicitly.
* **SAF scanning on the UI thread** — `DocumentFile.listFiles()` inside
  `onCreate` hangs the first frame. Always scan on a background executor, cap the
  entry count, and check `persistedUriPermissions` first.
* **Rebuilding the list on tap** — playing a file used to rebuild the whole list
  from app-private storage, making every folder/media row disappear. Update the
  row in place.
* **Version-code vs version-name comparison** in the updater — comparing
  `versionCode` (4) with a tag-derived number (10300) reports "update available"
  forever.
* **Stale clones** — this repo was worked on from several short-lived containers;
  always `git fetch` and check `origin/main` before committing, or a commit can
  silently revert earlier fixes.
* **Release JSON parsing** — GitHub puts `browser_download_url` about 1.5 kB after
  the asset `name`; a 400-byte lookahead window misses it.

---

## 10. Diagnostics to collect before touching code

From the app (no cable needed):
* Menu → **Copy diagnostics**: version, Android version, device, permissions,
  folder URI, whether the folder permission is alive, private file count, last
  crash.
* The empty screen text (Media index / Folder / Private).
* The `.json` sidecar written next to every recording: `source`, `peakAmplitude`
  (0 = silence), `durationMs`, `bytes`, `sdkInt`, `device`.

With a cable:
* `adb logcat -d -s AndroidRuntime` after a crash.
* `adb shell dumpsys package com.callrecorder | grep -A30 "runtime permissions"`.

The app also saves the last uncaught exception to `filesDir/last-crash.txt` and
shows it in a dialog on next launch (1.11.2+).

---

## 11. Honest assessment

The parts that fail are the parts that need the phone: audio routing and file
access are governed by permissions the app cannot grant itself. The engineering
that is done — foreground-service arming, crash capture, CI with real UI tests,
signed reproducible releases, a working updater — is solid but secondary to the
user's actual goal, which remains blocked on either the user granting a folder,
or on the ADB/root route being built.

Do not ship another version that does not move one of those two things.
