# Upstream Reference: Marionette

Luiginette is a standalone Kotlin / Jetpack Compose Android client adapted from **Marionette**, an
iOS / iPadOS remote desktop client for Apple's Screen Sharing protocol (`RFB 003.889`).

Rather than forking or bundling the upstream Swift repository and its C submodules, Luiginette keeps
a clean Android-only repository and pins the upstream baseline here for protocol reference and parity
checks.

## Pinned Baseline

- **Repository**: `https://github.com/TuringSoftware/Marionette.git`
- **Tag**: `v1.0.1-1`
- **Commit**: `854290c3f68b9f6e46e73fc097eb10842d10f0ac`
- **Upstream Licenses**:
  - `Apache-2.0`: `Packages/*` (except `SwiftVNCClient`) and `Docs/`
  - `GPL-3.0-or-later`: `App/*`, `Packages/SwiftVNCClient`, and combined distribution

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
