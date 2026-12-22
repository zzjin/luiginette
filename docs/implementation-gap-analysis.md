# Android port compatibility and scope matrix

This document compares the Android port with the upstream Swift reference implementation ([Marionette v1.0.1-1](../reference/UPSTREAM.md)). It records the current compatibility boundary and decisions that remain open; it does not promise feature parity where Android or the target device has a different system contract.

## Status vocabulary

- **Aligned**: the Android port implements the same user-visible behaviour and the relevant protocol path has automated coverage.
- **Partial**: the protocol or a lower layer exists, but the end-to-end behaviour, hardware path, or an important failure path is still narrower than Swift.
- **Not implemented**: the Swift capability has no Android implementation in this port.
- **Decision**: the reference implementation exposes a choice that must be made explicitly for Android; it is not safe to infer it from the Swift UI.

## Functional matrix

| Capability | Swift reference | Android port | Status | Remaining difference or decision |
|---|---|---|---|---|
| Apple RFB 003.889 discovery and connection | `ARDConnection`, `BonjourDiscovery`, `ConnectionLadder` | `Discovery`, `Handshake`, `StandardSession` | **Aligned for Apple Standard** | Android intentionally rejects non-Apple RFB instead of falling through to VNC. |
| Mac-account SRP & DH login | `SRPLogin`, `DiffieHellmanLogin`, `ARDConnection` | `SrpLogin`, `DiffieHellmanLogin`, `Handshake` | **Aligned** | Type 36 (SRP) is preferred; type 30 (Diffie-Hellman) is used only when SRP is absent (never after a failed SRP login). Classic VNC password is not offered. |
| Encrypted record layer | `RecordLayer`, `InputCipher` | `RecordLayer`, `InputCipher`, `SealedStream` | **Aligned** | No mid-session rekey is accepted, matching the current Swift session assumptions. |
| Session selection | `SessionSelect`, prompt sheets | `Handshake`, Compose prompt | **Aligned for the supported commands** | Android supports console-sharing, own-session choices, `consoleUser` display, and declined-offer retry on the same connection. |
| Standard full-quality framebuffer | `ARDEngine`, `Framebuffer` | `StandardDisplay`, `Framebuffer` | **Aligned** | No server-side scaling or second physical-display window in the Android UI. |
| Standard Adaptive quality | `AdaptiveTiles`, quality controls | `AdaptiveTiles`, `StandardDisplay`, menu control | **Partial** | Android falls back to full quality after a decode failure; quality metrics and rate adaptation are narrower than Swift. |
| Standard cursor shape and position | `CursorCache`, renderer | `CursorCache`, `DesktopImage`, Compose overlay | **Partial** | The cursor is composited by Android UI rather than by a Metal renderer; device-density and scaling differences remain device-dependent. |
| Touch, trackpad, keyboard and Chinese IME | `RemoteDesktopInteraction`, `InputCaptureView`, `InputDeck` | `PointerInput`, `DesktopInput`, `RemoteEditor`, `MacKeyboardLayout`, `MacKeyboardDeck` | **Partial** | Smooth `event2` scroll (phase/continuous/inverted) and trackpad pinch magnify gestures are wired; compact `MacKeyboardDeck` added with modifier latches and arrows/F1–F12. Apple Pencil and swipe-on-keys trackpad takeover remain unported. |
| macOS 27.3 native touch reports | `DigitizerReport`, `TouchTests` | `Digitizer`, `InputView` | **Partial** | Android sends the observed single-display console report. Session-of-own, multi-display and OEM touch-routing behaviour remain device decisions. |
| Clipboard | `ClipboardBridge`, `PasteboardArchive` | `MacClipboard`, foreground clipboard controls | **Partial** | Supports UTF-8 text, HTML, and `public.png` with 7 MiB compressed archive limit and largest-first non-text trimming; manual and automatic (`MiscStatus` 2 + polling) sync. File flavors and promises are not mirrored. |
| Native file upload & queue | `ARDFileTransfers`, `FileTransfer`, `TransferQueue` | Upload/download/drag + `TransferQueue` in `core/` and `Panel.Files` | **Partial** | Per-item progress, cancel, clear completed, and download delete are wired. Resource forks dropped (reference parity); symlinks refused. |
| High Performance control negotiation | `ARDEngine`, `MediaNegotiation` | `HighPerformanceSession`, `HighPerformanceController`, `MediaNegotiation`, `MediaReply` | **Partial** | Supports 1- or 2-leg virtual displays, `maxVirtualDisplays` gating, physical-display matching, 8 s opening-display fallback, HP layout re-arming (`setPixelFormat`, incremental `arm`, `autoPasteboard`), capped non-virtual reassertion (`reassertsWithoutVirtualLayout`), 5×20 ms UDP bind retry, typed `MediaFailure`/`BindError`, stall restart (60 s memory), and SDR-preserving HEVC downgrade. Real-Mac validation is still pending. |
| High Performance video transport | `MediaStream`, `SwiftSRTP`, `VideoDepacketizer` | SRTP (with cached ciphers/MACs and `unprotectAfterJump` rollover recovery), reorder, PLI/refresh, ACK, periodic RR (1 s) + RCTL (50 ms) with codec-aware `ReceiveBandwidthEstimator`, dynamic HEVC/H.264 payload-type switching, per-leg one-second statistics | **Partial** | Needs real-Mac and packet-loss validation on devices. |
| High Performance video decode | `RemoteDesktopDecode.VideoDecoder`, VideoToolbox, Metal | Android `VideoDecoder`, `HevcVideoDecoder`, MediaCodec, Surface | **Partial** | H.264 and HEVC (4:4:4 capability probe) paths exist; HDR sets BT.2020/ST2084/full-range and window `COLOR_MODE_HDR`. Decoder capability probing, detached-surface rotation, colour metadata and OEM-specific MediaCodec behaviour need real-device validation. |
| High Performance audio | `AudioDecoder`, `AudioPlayer`, Oboe/AAudio path | `AacEldPacket`, `AudioMediaPipeline` (12-frame drop-oldest queue), `AudioOutput` (`AudioClock` jump reset, `onFailure`), `AudioFocusRequest` + `ACTION_AUDIO_BECOMING_NOISY` | **Partial** | Audio focus, noisy-route reset, clock jump recovery and failure teardown are wired. Bluetooth policy, underrun tuning, timestamp drift and low-latency device behaviour still need real-device validation. |
| High Performance fallback | Swift automatically chooses Standard under defined failures | Saved mode (automatic/high-performance/standard) applied at LIVE; explicit `HIGH_PERFORMANCE` fails loudly instead of silently downgrading; automatic mode falls back to Standard after stall/failure | **Partial** | Reason model is still a toast rather than typed ladder explanations. |
| HEVC 4:4:4 | Swift requests and decodes device-supported HEVC Range Extensions | HEVC depacketizer (RFC 7798), offer with HEVC entry, MediaCodec HEVC decoder; enabled only when a Main444 decoder is probed (`HevcCapability`) | **Partial** | Not device-validated; Annex-B submission may be refused by some OEM decoders. |
| HDR / 10-bit / Display P3 | Swift HDR capability, EDR renderer, HDR virtual displays | HDR offers negotiated (HEVC + 10-bit probe + saved toggle, menu toggle restarts HP); decoder sets BT.2020/ST2084/full-range and Main10HDR10 profile with HEVC SDR retry; window requests `COLOR_MODE_HDR` | **Partial** | No device validation of colour metadata/Surface HDR output. |
| Two virtual displays | Swift two-leg HP and display arrangement | Two-leg negotiation, two pipelines/decoders, per-leg statistics, second leg shown as picture-in-picture surface with input mapping | **Partial** | Not device-validated on dual-display Macs. |
| Physical display selection | Swift display arrangements and display crossing | Standard single/all-display selection in the session menu | **Partial** | Android does not yet provide the Swift multi-window crossing and external display arrangement. |
| External Android display | `ExternalDisplayController` | No equivalent | **Not implemented** | Needs Android display selection, Surface ownership and input mapping decisions. |
| Curtain mode | `Curtain`, `ARDSessionCore`, capability reasons | Curtain message + layout-flag state (`FLAG_LOGIN_WINDOW` included), per-reason unavailable text (`UnavailableReason`), note-edit dialog when raising curtain | **Partial** | Not live-validated against Remote Management Macs. |
| SSH tunnel | `SwiftSSH2`, `SSHConnection`, tunnel UI | Pure-Kotlin SSH client (curve25519/ecdh, aes256-ctr+ETM, password/publickey/keyboard-interactive, TOFU host keys, key import/management UI); Standard-only as in the reference | **Partial** | AES-GCM (OpenSSH's IV-increment nonce rule) and CTR+ETM both interwork with OpenSSH; passphrase-protected OpenSSH keys supported (bcrypt_pbkdf); password auth not live-validated. |
| SFTP browsing | `SFTPClient`, `FileAccess`, file sheets | SFTP v3 client over the tunnel session; in-session browser (list/parent `..`/download/upload), download cancel and delete | **Partial** | Single shared connection (no dedicated bulk connection); no transfer queue UI. |
| Plain VNC fallback | `SwiftVNCClient`, `ConnectionLadder` | Removed (`VncSession`/`VncEncodings` dead code deleted); Android targets Apple Screen Sharing (`RFB 003.889`) only | **Decision** | Legacy plain VNC is explicitly out of scope for the Android client. |
| Computer persistence | `ComputerRepository`, keychain credentials | v2 SQLite schema (mode/quality/display/retina/HDR/second/audio/clipboard/tunnel/protection/last-mode) with migration; opt-in Keystore or biometric-gated password storage | **Partial** | No iCloud/Keychain sync equivalent (by platform design). |
| Local network permission | Bonjour and Apple platform networking | Android NSD picker and local-network permission | **Partial** | Android 17 picker behaviour and UDP permission must be verified on target OEM builds; a denied permission is not an authentication error. |
| Background and reconnect | Swift `SessionSupport`, ladder and scene lifecycle | Foreground connection with bounded reconnect, held-input replay across login/display changes, HP resume reassertion, audio focus release on background | **Partial** | Android does not maintain a background session. Real-device background/resume checks remain pending. |
| Accessibility | Swift accessibility identifiers, VoiceOver and Dynamic Type tests | Compose semantics and TalkBack-oriented labels | **Partial** | Remote application controls are still pixels; Android UI labels cover local controls but not the remote desktop hierarchy. |
| Privacy and backup | Swift keychain/data protection and app privacy settings | `FLAG_SECURE`, private SQLite, backup exclusion | **Partial** | No desktop preview or password persistence is used. Audio/video capture policy and OEM task-switcher behaviour require device checks. |
| Control modes & shortcuts | `setControlMode` (observe/control/exclusive), `ShortcutCatalog`, curtain note | Menu items for all three modes, full shortcut catalogue port (system/windows/editing/screenshots), curtain note editor, secure-input/sleep status indicators, extended keysyms (`Insert`, `PrintScreen`, `ScrollLock`, `Pause`, numpad) | **Partial** | Exclusive requires server acceptance; no chord hold-duration timing. |
| Settings | `SessionPreferences` (default panel, natural scrolling, pointer speed, clipboard mode, HDR, mute) | Settings dialog persisted in SharedPreferences; clipboard off/manual/automatic (polling + MiscStatus 2 push), natural scrolling, pointer speed, default trackpad mode, default mute | **Partial** | No secondary-display edge (no external display support). |
| Donations, App Store and Apple-specific UI | Swift StoreKit and App Store assets | Not part of Android client | **Decision** | Android distribution, billing and branding require a separate product decision; they are not protocol-porting work. |

## Directory and layer comparison

| Swift reference | Android counterpart | Alignment |
|---|---|---|
| `Packages/AppleScreenSharing/Sources/ARDProtocol` | `core/.../display`, `media`, `session` protocol values | The important wire values are translated into Kotlin. Android does not yet have the same package-level separation between protocol-only messages and session engines. |
| `Packages/AppleScreenSharing/Sources/ARDCrypto` | `core/.../crypto` and `media/Srtp.kt` | Standard record/login crypto is separated. HP SRTP is currently JVM code rather than the design document's planned libsrtp JNI path; this is a deliberate implementation decision that requires security/performance review before release. |
| `Packages/AppleScreenSharing/Sources/AppleScreenSharing` | `core/.../session` | Standard session is integrated. HP control and media components exist, but the Swift actor-owned HP lifecycle is not yet represented as one equivalent owner. |
| `Packages/RemoteDesktopDecode` | `app/.../media/VideoDecoder.kt`, `HevcVideoDecoder.kt`, `AudioOutput.kt` | MediaCodec/AudioTrack adapters exist. Android has no equivalent of VideoToolbox/AudioToolbox capability probes or Metal colour pipeline. |
| `Packages/RemoteDesktopInteraction` | `core/.../interaction` plus `DesktopInput` | Core touch/viewport/key behaviour is translated, but Android platform input devices and fold/external-display behaviour are separate. |
| `Packages/RemoteDesktopMedia` | `DesktopImage`, `HighPerformanceSurface`, MediaCodec/AudioTrack | Standard rendering uses the existing Bitmap/Canvas path. HP uses a separate Surface path. There is no shared renderer contract yet. |
| `Packages/MarionetteKit` | `ConnectionModel`, `LibraryModel`, SQLite/NSD services | The Android app has equivalent responsibilities but not the same capability graph, prompt broker, secret store, support prompts or connection ladder. |
| `Packages/RemoteDesktopTransport` | Java sockets, `UdpMediaReceiver`, NSD | TCP/UDP and discovery exist as Android platform implementations. SSH/SOCKS/impairment/transport provider abstractions are absent. |
| `App/Marionette/Session` | `Desktop`, `ControlStrip`, `HighPerformanceSurface`, `InputView` | Main Standard and HP session layout is translated. Mac keyboard deck, fold context, external display, drag well and full Swift file sheet remain narrower. |
| `Tools/marionettectl` | JVM test fixtures only | No Android command-line diagnostic client or trace/proxy tool exists. |

## Design-document corrections

The initial feasibility documents describe High Performance as a future validation target and describe Standard mode as the first shipped Android path. The source tree now contains a broader HP implementation than those statements imply:

- `README.md` has been updated to describe the Apple-only (`RFB 003.889`) scope and implemented HP (single/dual leg, HEVC preference, AAC-ELD), SSH/SFTP, curtain, downloads/drag and settings, with device-validation caveats.
- `docs/README.md` and `docs/architecture.md` still describe SRTP as a future JNI/libsrtp choice. The current implementation uses a pure Kotlin/JCA SRTP implementation with cached ciphers/MACs and rollover jump recovery. This must be an explicit security/performance decision before release.
- The architecture document recommends Oboe/AAudio, while the current Android implementation uses `AudioTrack`. This remains an open decision for the first release.
- The validation document requires real-device proof for H.264, HEVC, HDR, AAC-ELD, audio routing, media recovery and HP fallback. Those remain **not validated** by JVM tests.

## Open decisions before claiming parity

1. **SRTP production implementation**: retain pure Kotlin/JCA or use JNI libsrtp 2.8.2 as the production path.
2. **Audio backend**: accept `AudioTrack` for the first Android release or implement the documented Oboe/AAudio ring-buffer path.
3. **HP policy**: refine typed fallback reasons for automatic mode.
4. **Supported HP matrix**: validate HEVC/HDR/dual-display behaviour across OEM MediaCodec implementations.
5. **Display scope**: external Android display and foldable layout behaviour.
6. **SSH scope**: live-validate password/key auth and bulk SFTP transfers.
7. **Distribution**: debug APK only for internal testing, or define Android signing, privacy, dependency notices, billing and release policy.

## Current Android release claim

The defensible claim before real-device validation is:

> Android client for Apple Screen Sharing (`RFB 003.889`) only — legacy plain VNC is not supported. Includes Standard mode, High Performance H.264/HEVC/HDR (single- and dual-leg) and AAC-ELD implementations, local discovery, Mac-account SRP, encrypted control/input with held-input replay and extended keys, clipboard sync (manual and automatic push/poll), file upload/download/drag-and-drop, curtain mode with note editing and unavailable reasons, and SSH/SFTP browsing. MediaCodec decoding, HDR output, audio routing, recovery, dual displays, OEM compatibility, performance and real Mac interoperation remain device-validation items.
