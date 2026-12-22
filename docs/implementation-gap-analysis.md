# Android port compatibility and scope matrix

This document compares the Android port with the Swift reference implementation in this repository. It records the current compatibility boundary and decisions that remain open; it does not promise feature parity where Android or the target device has a different system contract.

## Status vocabulary

- **Aligned**: the Android port implements the same user-visible behaviour and the relevant protocol path has automated coverage.
- **Partial**: the protocol or a lower layer exists, but the end-to-end behaviour, hardware path, or an important failure path is still narrower than Swift.
- **Not implemented**: the Swift capability has no Android implementation in this port.
- **Decision**: the reference implementation exposes a choice that must be made explicitly for Android; it is not safe to infer it from the Swift UI.

## Functional matrix

| Capability | Swift reference | Android port | Status | Remaining difference or decision |
|---|---|---|---|---|
| Apple RFB 003.889 discovery and connection | `ARDConnection`, `BonjourDiscovery`, `ConnectionLadder` | `Discovery`, `Handshake`, `StandardSession` | **Aligned for Apple Standard** | Android intentionally rejects non-Apple RFB instead of falling through to VNC. |
| Mac-account SRP login | `SRPLogin`, `ARDConnection` | `SrpLogin`, `Handshake` | **Aligned** | Type 36 is required. Diffie-Hellman and classic VNC password are intentionally not offered. |
| Encrypted record layer | `RecordLayer`, `InputCipher` | `RecordLayer`, `InputCipher`, `SealedStream` | **Aligned** | No mid-session rekey is accepted, matching the current Swift session assumptions. |
| Session selection | `SessionSelect`, prompt sheets | `Handshake`, Compose prompt | **Aligned for the supported commands** | Android supports the observed console-sharing and own-session choices; unusual future commands remain unsupported. |
| Standard full-quality framebuffer | `ARDEngine`, `Framebuffer` | `StandardDisplay`, `Framebuffer` | **Aligned** | No server-side scaling or second physical-display window in the first Android UI. |
| Standard Adaptive quality | `AdaptiveTiles`, quality controls | `AdaptiveTiles`, `StandardDisplay`, menu control | **Partial** | Android falls back to full quality after a decode failure; quality metrics and rate adaptation are narrower than Swift. |
| Standard cursor shape and position | `CursorCache`, renderer | `CursorCache`, `DesktopImage`, Compose overlay | **Partial** | The cursor is composited by Android UI rather than by a Metal renderer; device-density and scaling differences remain device-dependent. |
| Touch, trackpad, keyboard and Chinese IME | `RemoteDesktopInteraction`, `InputCaptureView`, `InputDeck` | `PointerInput`, `DesktopInput`, `RemoteEditor`, encrypted input | **Partial** | The core gestures and IME are present. Apple Pencil, full Mac keyboard deck, all gesture kinds and hardware-device combinations are not parity-tested. |
| macOS 27.3 native touch reports | `DigitizerReport`, `TouchTests` | `Digitizer`, `InputView` | **Partial** | Android sends the observed single-display console report. Session-of-own, multi-display and OEM touch-routing behaviour remain device decisions. |
| Text clipboard | `ClipboardBridge`, `PasteboardArchive` | `MacClipboard`, foreground clipboard controls | **Aligned for UTF-8 text** | Android deliberately keeps clipboard transfer manual and foreground-only; file flavors and promises are not mirrored. |
| Native file upload | `ARDFileTransfers`, `FileTransfer` | Upload to a chosen Mac folder, download (fetch) with folder trees into staging, drag-out receive + take-over download, drag-in by tapping the drop folder; files panel lists device downloads saved via SAF | **Partial** | Resource forks dropped (reference parity); no transfer queue/cancel UI beyond dialogs; symlinks refused. |
| High Performance control negotiation | `ARDEngine`, `MediaNegotiation` | `HighPerformanceSession`, `HighPerformanceController`, `MediaNegotiation`, `MediaReply` | **Partial** | Single virtual display, H.264/SDR and one video leg only. The control path does not yet expose all Swift reassertion, resize and busy recovery semantics. |
| High Performance video transport | `MediaStream`, `SwiftSRTP`, `VideoDepacketizer` | SRTP, reorder, PLI/refresh, ACK, periodic RR (1 s) + RCTL (50 ms) with ported `ReceiveBandwidthEstimator`/delay/burst feedback, HEVC depacketizer, one-second statistics to the session UI | **Partial** | Restart heuristics simplified (500 ms gate); statistics are per-leg last-writer. |
| High Performance video decode | `RemoteDesktopDecode.VideoDecoder`, VideoToolbox, Metal | Android `VideoDecoder`, `VideoMediaDecoder`, MediaCodec, Surface | **Partial** | H.264 AVC is the supported Android codec. Decoder capability probing, detached-surface rotation, colour metadata and OEM-specific MediaCodec behaviour need real-device validation. |
| High Performance audio | `AudioDecoder`, `AudioPlayer`, Oboe/AAudio path | `AacEldPacket`, `AudioMediaPipeline`, `AudioOutput`, MediaCodec + AudioTrack | **Partial** | The data path is present for AAC-ELD. Audio focus, route changes, Bluetooth policy, underrun tuning, timestamp drift and low-latency device behaviour still need real-device validation. |
| High Performance fallback | Swift automatically chooses Standard under defined failures | Saved mode (automatic/high-performance/standard) applied at LIVE; auto-start once per generation, failure leaves Standard with a toast | **Partial** | Reason model is a toast, not the ladder's typed explanations; required-HP mode does not hard-fail. |
| HEVC 4:4:4 | Swift requests and decodes device-supported HEVC Range Extensions | HEVC depacketizer (RFC 7798), offer with HEVC entry, MediaCodec HEVC decoder; enabled only when a Main444 decoder is probed (`HevcCapability`) | **Partial** | Not device-validated; Annex-B submission may be refused by some OEM decoders. |
| HDR / 10-bit / Display P3 | Swift HDR capability, EDR renderer, HDR virtual displays | HDR offers negotiated (HEVC + 10-bit probe + saved toggle, menu toggle restarts HP); decoder requests Main10HDR10 profile with SDR retry | **Partial** | No device validation of colour metadata/Surface HDR output. |
| Two virtual displays | Swift two-leg HP and display arrangement | Two-leg negotiation, two pipelines/decoders, second leg shown as picture-in-picture surface; input maps to the main leg only | **Partial** | No leg switching or second-leg input; not device-validated. |
| Physical display selection | Swift display arrangements and display crossing | Standard single/all-display selection in the session menu | **Partial** | Android does not yet provide the Swift multi-window crossing and external display arrangement. |
| External Android display | `ExternalDisplayController` | No equivalent | **Not implemented** | Needs Android display selection, Surface ownership and input mapping decisions. |
| Curtain mode | `Curtain`, `ARDSessionCore`, capability reasons | Curtain message + layout-flag state, menu toggle shown when the Mac reports it available | **Partial** | No per-reason unavailable text (hidden when unavailable). |
| SSH tunnel | `SwiftSSH2`, `SSHConnection`, tunnel UI | Pure-Kotlin SSH client (curve25519/ecdh, aes256-ctr+ETM, password/publickey/keyboard-interactive, TOFU host keys, key import/management UI); Standard-only as in the reference | **Partial** | AES-GCM (OpenSSH's IV-increment nonce rule) and CTR+ETM both interwork with OpenSSH; passphrase-protected OpenSSH keys supported (bcrypt_pbkdf); password auth not live-validated. |
| SFTP browsing | `SFTPClient`, `FileAccess`, file sheets | SFTP v3 client over the tunnel session; in-session browser (list/download/upload) | **Partial** | Single shared connection (no dedicated bulk connection); no transfer queue UI. |
| Plain VNC fallback | `SwiftVNCClient`, `ConnectionLadder` | Not wired into the Android connection flow: the ladder is Apple Screen Sharing only (HP then Standard), as decided for this port. A standalone, tested Kotlin RFB client remains in `core` unused. | **Decision** | Keep the Apple-only ladder; delete or re-wire the standalone client later. |
| Computer persistence | `ComputerRepository`, keychain credentials | v2 SQLite schema (mode/quality/display/retina/HDR/second/audio/clipboard/tunnel/protection/last-mode) with migration; opt-in Keystore or biometric-gated password storage | **Partial** | No iCloud/Keychain sync equivalent (by platform design). |
| Local network permission | Bonjour and Apple platform networking | Android NSD picker and local-network permission | **Partial** | Android 17 picker behaviour and UDP permission must be verified on target OEM builds; a denied permission is not an authentication error. |
| Background and reconnect | Swift `SessionSupport`, ladder and scene lifecycle | Foreground connection with bounded reconnect for selected cases | **Partial** | Android does not maintain a background session. Returning from background must rebuild or validate the media path without replaying input. |
| Accessibility | Swift accessibility identifiers, VoiceOver and Dynamic Type tests | Compose semantics and TalkBack-oriented labels | **Partial** | Remote application controls are still pixels; Android UI labels cover local controls but not the remote desktop hierarchy. |
| Privacy and backup | Swift keychain/data protection and app privacy settings | `FLAG_SECURE`, private SQLite, backup exclusion | **Partial** | No desktop preview or password persistence is used. Audio/video capture policy and OEM task-switcher behaviour require device checks. |
| Control modes & shortcuts | `setControlMode` (observe/control/exclusive), `ShortcutCatalog`, curtain note | Menu items for all three modes, full shortcut catalogue port (system/windows/editing/screenshots) sending held chords | **Partial** | Exclusive requires server acceptance; no chord hold-duration timing. |
| Settings | `SessionPreferences` (default panel, natural scrolling, pointer speed, clipboard mode, HDR, mute) | Settings dialog persisted in SharedPreferences; clipboard off/manual/automatic (polling sync), natural scrolling, pointer speed, default trackpad mode, default mute | **Partial** | No secondary-display edge (no external display support). |
| Donations, App Store and Apple-specific UI | Swift StoreKit and App Store assets | Not part of Android client | **Decision** | Android distribution, billing and branding require a separate product decision; they are not protocol-porting work. |

## Directory and layer comparison

| Swift reference | Android counterpart | Alignment |
|---|---|---|
| `Packages/AppleScreenSharing/Sources/ARDProtocol` | `Android/core/.../display`, `media`, `session` protocol values | The important wire values are translated into Kotlin. Android does not yet have the same package-level separation between protocol-only messages and session engines. |
| `Packages/AppleScreenSharing/Sources/ARDCrypto` | `Android/core/.../crypto` and `media/Srtp.kt` | Standard record/login crypto is separated. HP SRTP is currently JVM code rather than the design document's planned libsrtp JNI path; this is a deliberate implementation decision that requires security/performance review before release. |
| `Packages/AppleScreenSharing/Sources/AppleScreenSharing` | `Android/core/.../session` | Standard session is integrated. HP control and media components exist, but the Swift actor-owned HP lifecycle is not yet represented as one equivalent owner. |
| `Packages/RemoteDesktopDecode` | `Android/app/.../media/VideoDecoder.kt`, `AudioOutput.kt` | MediaCodec/AudioTrack adapters exist. Android has no equivalent of VideoToolbox/AudioToolbox capability probes or Metal colour pipeline. |
| `Packages/RemoteDesktopInteraction` | `Android/core/.../interaction` plus `DesktopInput` | Core touch/viewport/key behaviour is translated, but Android platform input devices and fold/external-display behaviour are separate. |
| `Packages/RemoteDesktopMedia` | `DesktopImage`, `HighPerformanceSurface`, MediaCodec/AudioTrack | Standard rendering uses the existing Bitmap/Canvas path. HP uses a separate Surface path. There is no shared renderer contract yet. |
| `Packages/MarionetteKit` | `ConnectionModel`, `LibraryModel`, SQLite/NSD services | The Android app has equivalent responsibilities but not the same capability graph, prompt broker, secret store, support prompts or connection ladder. |
| `Packages/RemoteDesktopTransport` | Java sockets, `UdpMediaReceiver`, NSD | TCP/UDP and discovery exist as Android platform implementations. SSH/SOCKS/impairment/transport provider abstractions are absent. |
| `App/Marionette/Session` | `Desktop`, `ControlStrip`, `HighPerformanceSurface`, `InputView` | Main Standard session layout is translated. Mac keyboard deck, fold context, external display, drag well, file sheet and HDR reader are absent. |
| `Tools/marionettectl` | JVM test fixtures only | No Android command-line diagnostic client or trace/proxy tool exists. |

## Design-document corrections

The initial feasibility documents describe High Performance as a future validation target and describe Standard mode as the first shipped Android path. The source tree now contains a broader HP implementation than those statements imply:

- `Android/README.md` has been updated to describe the implemented HP (single/dual leg, HEVC preference, AAC-ELD), VNC fallback, SSH/SFTP, curtain, downloads/drag and settings, with device-validation caveats.
- `Design/Android/README.md` and `Design/Android/architecture.md` still describe SRTP as a future JNI/libsrtp choice. The current implementation uses a pure Kotlin/JCA SRTP implementation. This must be an explicit security/performance decision before release: keep it only if it passes independent vectors, review and device benchmarks; otherwise replace the production path with audited libsrtp JNI while retaining the Kotlin implementation as a test oracle.
- The architecture document recommends Oboe/AAudio, while the current Android implementation uses `AudioTrack`. This remains an open decision for the first release.
- The validation document requires real-device proof for H.264, AAC-ELD, audio routing, media recovery and HP fallback. Those remain **not validated** by JVM/Robolectric tests.
- The initial design recommends automatic HP-to-Standard fallback with a visible reason. The current controller can stop HP and restore the Standard surface, but its automatic ladder and reason presentation are not yet equivalent to Swift.

## Open decisions before claiming parity

1. **SRTP production implementation**: retain pure Kotlin/JCA or use JNI libsrtp 2.8.2 as the production path.
2. **Audio backend**: accept `AudioTrack` for the first Android release or implement the documented Oboe/AAudio ring-buffer path.
3. **HP policy**: automatic mode selection, explicit user-only selection, or both; define the exact fallback reasons.
4. **Supported HP matrix**: single H.264/SDR + AAC-ELD only, or include HEVC where the device advertises Range Extensions.
5. **Display scope**: one virtual display only, two displays, external Android display, and foldable layout behaviour.
6. **Credentials**: never save Mac passwords, or add explicit Keystore-backed opt-in storage with biometric/device-credential gating.
7. **VNC/SSH scope**: keep Apple-only Android client, or accept the additional GPL/native/credential work for parity with the full Swift app.
8. **Distribution**: debug APK only for internal testing, or define Android signing, privacy, dependency notices, billing and release policy.

## Current Android release claim

The defensible claim before the requested real-device validation is:

> Android client for Apple Screen Sharing Standard mode, with a single-leg High Performance H.264/SDR and AAC-ELD implementation, local discovery, Mac-account SRP, encrypted control/input, text clipboard, single-file upload, keyboard/touch input, and bounded protocol/media tests. HP decoder, audio routing, recovery, OEM compatibility, performance and real Mac interoperation remain device-validation items. HEVC/HDR, dual displays, SSH/SFTP, VNC fallback, curtain mode, downloads and drag/drop are not parity features.
