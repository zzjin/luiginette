# Upstream Reference: Marionette

Luiginette is a standalone Kotlin / Jetpack Compose Android client adapted from **Marionette**, an
iOS / iPadOS remote desktop client for Apple's Screen Sharing protocol (`RFB 003.889`).

Rather than forking or bundling the upstream Swift repository and its C submodules, Luiginette keeps
a clean Android-only repository and pins the upstream baseline here for protocol reference and parity
checks.

## Pinned Baseline

- **Repository**: `https://github.com/TuringSoftware/Marionette.git`
- **Tag**: `v1.0.2-1`
- **Commit**: `46c05fa68e665b038f155c40d884f731fa794669`
- **Upstream Licenses**:
  - `Apache-2.0`: `Packages/*` (except `SwiftVNCClient`) and `Docs/`
  - `GPL-3.0-or-later`: `App/*`, `Packages/SwiftVNCClient`, and combined distribution

## Changes Since v1.0.1-1

The v1.0.2-1 baseline adds macOS virtual key codes and keyboard-type fields to encrypted `0x10`
input key blocks, a table of 264 macOS keyboard layouts for typing with the Mac layout's Shift and
Option keys, and `0x455` input-source tracking. It also accepts clear `ServerCutText`/pasteboard
frames sent before the rekey, filters High Performance layouts to displays that actually carry a
stream, nudges the resting pointer after releases and scrolls, and adds multi-address connection,
UI toolbar, localization and stability changes. Luiginette ports the protocol/input/stability
parts listed in `docs/implementation-gap-analysis.md`; iOS-only UI and multi-address flows remain
local design differences documented there.

## Fetching the Reference Checkout Locally

Unit tests and APK builds **do not** require the upstream checkout (the 4 `adaptive` tile test
samples are bundled directly under `core/src/test/resources/fixtures/adaptive/`).

When you want to inspect the Swift reference implementation or read
`Docs/protocol/apple-screen-sharing.md` locally, run:

```sh
./scripts/sync-reference.sh
```

This performs a shallow (`--depth 1`), **non-recursive** fetch of the pinned commit into
`reference/marionette/` (ignored by Git), avoiding Marionette's heavy C submodules (`openssl`,
`libsrtp`, `libssh2`, `libvncserver`).

To inspect a newer upstream commit or tag without changing the default pin:

```sh
./scripts/sync-reference.sh <tag-or-commit-sha>
```

## Key Reference Paths (inside `reference/marionette/`)

| Upstream Path | Purpose in Luiginette |
|---|---|
| `Docs/protocol/apple-screen-sharing.md` | Wire protocol specification and verified macOS behaviour |
| `Packages/AppleScreenSharing/Sources/ARDProtocol/` | Wire framing, Standard & High Performance messages, Adaptive tiles, RTP/video depacketizers |
| `Packages/AppleScreenSharing/Sources/ARDCrypto/` | Mac-account SRP (type 36), record layer, encrypted input |
| `Packages/AppleScreenSharing/Sources/AppleScreenSharing/` | Handshake, Standard engine, High Performance media streams & file transfer |
| `Packages/RemoteDesktopInteraction/` | Viewport geometry, touch/trackpad gestures, modifier latches, key translation |
| `Packages/MarionetteKit/` | Session state machine, capabilities, connection ladder, computer library |
| `App/Marionette/` | Reference UI flows, control strip, prompt sheets, and input deck |
