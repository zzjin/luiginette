# Luiginette

An Android 16+ (minSdk 36, compileSdk/targetSdk 37) client for Apple's Screen Sharing protocol
(`RFB 003.889`), including Mac-account SRP authentication, encrypted record/input layers, Standard
mode (Full and Adaptive tiles), High Performance mode (HEVC / H.264 / HDR negotiation and AAC-ELD
audio), native file transfer, curtain mode, and SSH/SFTP tunneling. Written in Kotlin and Jetpack
Compose as an independent adaptation of Marionette.

## Read Before Working

| For | Read |
|---|---|
| Setup, build, and manual testing | [README.md](README.md) |
| Local APK preview, UI inspection, and interactive debugging (apksim) | [README.md](README.md#本地预览与交互调试apksim) |
| Local test Mac connection data and conventions | If the git-ignored `.config/apksim-local-mac.md` exists locally, read it before manual Mac testing; never commit or quote its contents |
| Upstream Swift baseline & local reference sync | [reference/UPSTREAM.md](reference/UPSTREAM.md) |
| Current feature parity, platform differences, and implementation status | [docs/implementation-gap-analysis.md](docs/implementation-gap-analysis.md) |
| Protocol, session state, and media architecture | [docs/architecture.md](docs/architecture.md) |
| Compose UI, viewport, touch/trackpad, and IME design | [docs/interaction.md](docs/interaction.md) |
| Test strategy and real-device validation criteria | [docs/validation.md](docs/validation.md) |
| Third-party attributions and dual-license scope | [NOTICE](NOTICE) |

## Repository Structure

- `core/`: Pure Kotlin/JVM protocol framing, SRP & record-layer crypto, Standard framebuffer &
  Adaptive tile decoder, High Performance SRTP/RTP/bandwidth feedback, native file transfer, SSH/SFTP
  client, and `testFixtures` (`ScriptedMac` loopback peer). Licensed under `Apache-2.0`.
- `app/`: Android Jetpack Compose UI, computer library (SQLite + Keystore), NSD discovery, touch &
  keyboard/IME handling, MediaCodec/Surface video & AudioTrack playback. Licensed under
  `GPL-3.0-or-later`.
- `docs/`: Architecture, UI/input design, validation plan, and Swift-to-Android parity matrix.
- `reference/UPSTREAM.md` & `scripts/sync-reference.sh`: Pinned upstream Marionette commit and
  on-demand shallow fetch into git-ignored `reference/marionette/`.

## Build and Test

Requires JDK 21 (bytecode targets JVM 17; JDK 21 is required by Robolectric on API 36/37) and
Android SDK Platform `android-37.0` with Build-Tools `37.0.0`.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:bundleRelease
```

When consulting Apple Screen Sharing wire behaviour against the Swift reference, run
`./scripts/sync-reference.sh` first and inspect `reference/marionette/Docs/protocol/apple-screen-sharing.md`
and `reference/marionette/Packages/AppleScreenSharing/`.

## Preview & Interactive Debugging

Google's Android CLI (`android`, installed globally) includes the experimental `apksim`
runner (internally `droidsim`), which runs an APK as one native process without an emulator,
AVD, or `/dev/kvm`. Use it to preview the Compose UI, inspect the view tree, drive inputs, and
read app logs while iterating. It is not a substitute for real Mac or physical-device tests.

```sh
./gradlew :app:assembleDebug
# Prefix every apksim call with:
#   ANDROID_CLI_APKSIM=1 android apksim --
ANDROID_CLI_APKSIM=1 android apksim -- --headless --instance luiginette \
  app/build/outputs/apk/debug/app-debug.apk
```

With the instance running, use `ANDROID_CLI_APKSIM=1 android apksim -- <command>`:

- `screenshot luiginette FILE.png` captures a preview; `ctl luiginette dump-views` prints the
  JSON view tree (class, text, contentDescription, resourceId, bounds) for locating controls.
- `input luiginette tap X Y | swipe X1 Y1 X2 Y2 [MS] | scroll X Y DV | key NAME | text TEXT`
  drives the UI in display pixels; `rotate luiginette left|right` changes orientation.
- `am --instance luiginette start|force-stop ...`, `dumpsys --instance luiginette ...`, and
  `logcat luiginette -t N` inspect activity/window state and logs.
- `--profile phone-small|foldable|tablet|tv|wear` checks layouts; `--debug` waits for JDWP on
  `127.0.0.1:8700`; `--fresh` wipes app data; `--timeout SEC` exits `124` on timeout.
- Always end with `ctl luiginette quit`; keep screenshots and logs outside tracked paths.

`apksim` runs Android 17 (API 37) with faked system services and no Google Play Services, so it
only supports preview/smoke checks (layout, local interaction state, crashes). Mark real Mac
sessions and hardware behavior as **not tested** until validated on real devices.

Before a local apksim-to-Mac connection test, check for the git-ignored
`.config/apksim-local-mac.md`. If it exists, read it for this machine's local test Mac connection
data and testing conventions. That file is local-only: do not commit it, copy its values into
tracked files, or surface its contents in logs, screenshots, commits, PRs, or chat.

## Rules

- **Commit, push, and open pull requests only when asked.** Do not add `Co-authored-by` trailers;
  AI-assisted commits use `Assisted-by: AGENT_NAME:MODEL_VERSION`.
- **Nothing that identifies a person or a machine enters the repository or the conversation**: no IP
  or MAC addresses, email addresses, real Mac/account names, device serials, keystores, or capture
  files containing desktop/account data. Use RFC 5737 (`192.0.2.x`) and account `dev` in examples.
- **Check before you rely.** Confirm wire formats and state transitions against the code, unit
  tests, or `reference/marionette/` before changing protocol logic. Report anything requiring real
  Macs or physical Android hardware that you could not run as **not tested**.
- **Preserve licensing boundaries.** Keep SPDX headers (`Apache-2.0` in `core/`, `GPL-3.0-or-later`
  in `app/`) and upstream copyright notices intact when adapting Marionette components. Do not move
  `GPL-3.0-or-later` code into `core/`.
- **No scratch notes in the repository.** Keep temporary notes, logs, and scratch scripts outside
  tracked paths.
