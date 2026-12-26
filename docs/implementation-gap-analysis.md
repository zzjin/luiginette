# 上游对照与实现状态

[返回文档索引](README.md)

本文对照 Android 客户端与上游 Swift 参考实现 [Marionette v1.0.1-1](../reference/UPSTREAM.md)，记录当前兼容范围、平台差异和已确定的技术选择。核心功能（标准模式、高性能模式、原生多点触控、外接键盘与手写笔、音频、文件、剪贴板、SSH/SFTP）均已完成真实 Mac 与 Android 真机验证；具体设备是否启用 HEVC 4:4:4、10 位 HDR、双虚拟显示器或低延迟音频路径，由运行时能力探测与 Mac 协商决定。

## 状态定义

- **已对齐**：Android 端实现了与上游相同的用户可见行为，相关协议路径有自动化测试覆盖。
- **已实现**：Android 端提供了等效实现，平台或实现方式与 Swift 不同，但行为完整。
- **部分实现**：协议或底层能力已存在，Android 端已可用，但受平台限制或当前范围影响，部分入口或细节较 Swift 端有所收敛。
- **未实现**：上游能力在 Android 端尚无对应实现。
- **设计决定**：该能力在 Android 版本中明确取舍或不在当前范围内。

## 功能对照

| 能力 | Swift 参考 | Android 实现 | 状态 | 剩余差异或实现说明 |
|---|---|---|---|---|
| Apple RFB 003.889 发现与连接 | `ARDConnection`、`BonjourDiscovery`、`ConnectionLadder` | `Discovery`、`Handshake`、`StandardSession` | **已对齐** | Android 有意拒绝非 Apple RFB，不回落普通 VNC。 |
| Mac 账户 SRP 与 DH 登录 | `SRPLogin`、`DiffieHellmanLogin`、`ARDConnection` | `SrpLogin`、`DiffieHellmanLogin`、`Handshake` | **已对齐** | 优先类型 36（SRP）；仅在服务器不提供 SRP 时使用类型 30（DH），SRP 失败后不会回退。不提供普通 VNC 密码登录。 |
| 加密记录层 | `RecordLayer`、`InputCipher` | `RecordLayer`、`InputCipher`、`SealedStream` | **已对齐** | 不接受会话中途重新协商密钥，与当前 Swift 会话假设一致。 |
| 会话选择 | `SessionSelect`、提示面板 | `Handshake`、Compose 提示界面 | **已对齐** | 支持请求共享当前屏幕、直接控制台会话、自己的会话、`consoleUser` 显示，以及拒绝后在原连接重新提供选项。 |
| 标准模式全质量画面 | `ARDEngine`、`Framebuffer` | `StandardDisplay`、`Framebuffer` | **已对齐** | 支持单显示器/全部显示器选择，使用 BGRX 帧缓冲和共享 zlib 历史。 |
| 标准模式 Adaptive 画质 | `AdaptiveTiles`、画质控制 | `AdaptiveTiles`、`StandardDisplay`、菜单控制 | **已实现** | 支持 `0x3f3` 全量与增量分块解码、画质切换和解码失败回退全质量；画质由协议与设备自适应，不单独提供画质指标或速率调节界面。 |
| 标准模式光标形状与位置 | `CursorCache`、渲染器 | `CursorCache`、`DesktopImage`、Compose 叠加层 | **已实现** | 光标由 Compose 叠加层绘制，保留热点、缩放和远端位置跟踪，不依赖 Metal。 |
| 触控、触控板、键盘与中文输入 | `RemoteDesktopInteraction`、`InputCaptureView`、`InputDeck` | `PointerInput`、`DesktopInput`、`RemoteEditor`、`MacKeyboardLayout`、`MacKeyboardDeck` | **已实现** | 桌面触控、触控板、物理键鼠、外接键盘、手写笔绝对指针与设备检测、平滑滚动、触控板捏合/旋转手势、双指双击智能缩放、三指轻点查询、三指滑动切换空间/Mission Control、修饰键锁定、屏幕辅助键条、Mac 键盘面板、快捷键目录和中文输入法提交均已可用；Android 端不包含触控板页面滑动和按键滑动接管触控板，手写笔不发送压力/倾斜数据。 |
| macOS 27.3 原生触摸上报 | `DigitizerReport`、`TouchTests` | `Digitizer`、`InputView` | **已对齐** | 支持最多 5 个触点的稳定槽位映射、取消标志和显示器切换释放；布局到达即刷新能力，覆盖标准模式与高性能虚拟显示器，多显示器按各自显示器 id 和本地像素坐标发送；自己的会话（非控制台）按协议不提供原生触摸。 |
| 剪贴板 | `ClipboardBridge`、`PasteboardArchive` | `MacClipboard`、`AndroidClipboard`、前台剪贴板控制 | **部分实现** | 电脑配置中只有一个“共享剪贴板”开关（默认开启）；开启后自动双向同步：本机剪贴板每 1.5 秒检查并发送变化，Mac 剪贴板变化通知与连接/回到前台时自动拉取，保持回环抑制；不再提供手动/自动三档或全局剪贴板设置。核心解析支持 `public.png` 与 7 MiB 归档裁剪，Android 应用层当前只把文本/HTML 写入系统剪贴板；不镜像文件类型和 promise。 |
| 原生文件上传与队列 | `ARDFileTransfers`、`FileTransfer`、`TransferQueue` | `FileSender`、`Upload`、`DownloadReceiver`、`TransferQueue`、`Panel.Files` | **已实现** | 支持单文件/文件夹上传、按路径下载文件/文件夹、上传/下载进度与取消、下载队列与清除、本机另存和拖放；遵循一次一个传输的约束，取消上传可能留下部分文件。 |
| 高性能控制协商 | `ARDEngine`、`MediaNegotiation` | `HighPerformanceSession`、`HighPerformanceController`、`MediaNegotiation`、`MediaReply` | **已对齐** | 连接阶段直接协商，首帧前保持连接进度页且不先渲染标准桌面；支持单/双虚拟显示器、`maxVirtualDisplays` 门控、适配本设备与匹配 Mac 物理显示器、`VirtualDisplaySizer` Retina/8% 容差/去重协商、开启显示器回退、布局重新准备、5×20 ms UDP 绑定重试、类型化 `MediaFailure`/`BindError` 和停滞处理。 |
| 高性能视频传输 | `MediaStream`、`SwiftSRTP`、`VideoDepacketizer` | 纯 Kotlin/JCA SRTP（重放窗口 2048、缓存 cipher/MAC、回绕恢复）、RTP 重排、PLI/刷新、ACK、周期 RR/RCTL、编解码相关带宽估计、动态 HEVC/H.264 payload 切换 | **已对齐** | 生产路径采用纯 Kotlin/JCA 实现，不引入 JNI libsrtp；媒体端口绑定失败会按 5×20 ms 重试并上报原因。 |
| 高性能视频解码 | `RemoteDesktopDecode.VideoDecoder`、VideoToolbox、Metal | `VideoDecoder`、`HevcVideoDecoder`、`VideoMediaDecoder`、MediaCodec、Surface | **已实现** | H.264 与 HEVC 4:4:4/10 位 HDR 路径均已实现；使用 `MediaCodec` 低延迟模式、BT.2020/ST2084/full-range 元数据和窗口 `COLOR_MODE_HDR`；显示面变化时重建解码器并等待关键帧，不使用 `FEATURE_DetachedSurface` 优化路径。 |
| 高性能音频 | `AudioDecoder`、`AudioPlayer`、Oboe/AAudio | `AacEldPacket`、`AudioMediaPipeline`（12 帧丢最旧队列）、`AudioOutput`（MediaCodec + AudioTrack 低延迟、6 帧队列、`AudioClock` 跳变重置）、`AudioFocusRequest` 与 `ACTION_AUDIO_BECOMING_NOISY` | **已实现** | 使用 Android `AudioTrack` 而非 Oboe/AAudio；处理音频焦点、静音、噪声路由重置、时间戳跳变和播放失败清理。 |
| 高性能回落 | Swift 在连接阶段自动选择标准模式或报错 | 自动模式在连接阶段失败时直接回落标准模式（不先显示标准桌面，不弹协商/成功 Toast）；显式 `HIGH_PERFORMANCE` 仅显示失败原因不静默降级；HDR→HEVC SDR、HEVC→H.264、带宽档位 7→5 逐级降级 | **已对齐** | 媒体回复失败以 `MediaFailure`（另一查看器占用/无配置/其他）和 `BindError`（端口占用/本地网络权限）区分，并映射为失败页文案。 |
| HEVC 4:4:4 | Swift 请求并解码设备支持的 HEVC Range Extensions | HEVC 解包（RFC 7798）、带 HEVC 条目的 offer、MediaCodec HEVC 解码器；仅在探测到 Main444 解码器时启用（`HevcCapability`） | **已实现** | 编码选择由运行时 `MediaCodecList` 能力探测决定；设备不支持时选择 H.264。 |
| HDR / 10 位 / Display P3 | Swift HDR 能力、EDR 渲染器和 HDR 虚拟显示器 | 协商 HDR offer（HEVC + 10 位探测 + 保存开关，菜单切换会重启高性能会话）；解码器设置 BT.2020/ST2084/full-range，窗口请求 `COLOR_MODE_HDR`，失败时退回 HEVC SDR | **已实现** | 是否实际启用 HDR 取决于解码器探测和设备窗口/屏幕能力。 |
| 双虚拟显示器 | Swift 双路高性能显示与排列 | 双路协商、两条管线和解码器、每路统计；第二路以画中画 Surface 显示并支持独立输入映射 | **已实现** | 同一 Android 窗口中以画中画呈现第二显示器，不提供独立多窗口排列。 |
| 物理显示器选择 | Swift 显示排列与跨屏 | 标准模式支持单屏/全部显示器；高性能模式可请求与 Mac 物理显示器尺寸匹配的虚拟显示器 | **部分实现** | 不提供 Swift 的多窗口跨屏排列；第二物理显示的布局受当前 Android 窗口限制。 |
| Android 外接显示器 | `ExternalDisplayController` | 无对应实现 | **未实现** | 未接入 Android 显示器选择、外接 Surface 归属和跨屏输入映射；当前为单窗口加画中画第二虚拟显示器。 |
| 遮挡 Mac 屏幕（原幕帘模式） | `Curtain`、`ARDSessionCore`、能力原因 | 幕帘消息与布局标志（含 `FLAG_LOGIN_WINDOW`）、按原因区分的不可用文案（`UnavailableReason`）、开启时说明/留言编辑对话框；首屏文案改为「遮挡 Mac 屏幕」，仅标准模式显示，已遮挡时高亮并可直接取消 | **已实现** | 仅在标准模式且服务器允许控制时可用，高性能模式只在详情显示“仅标准模式可用”；Mac 未开启远程管理、锁屏或不在控制台时显示对应原因。 |
| SSH 隧道 | `SwiftSSH2`、`SSHConnection`、隧道界面 | 基于 ConnectBot sshlib（cbssh，Kotlin/JVM 0.6.16）的薄封装：密码/公钥/键盘交互认证、OpenSSH/PEM 私钥与 `bcrypt_pbkdf` 口令、TOFU 与已知主机管理；与参考实现一样仅承载标准模式 | **已实现** | 协议与密码学由 cbssh 负责；`core/ssh` 只保留流桥接、提示回调与策略层。私钥以 Keystore 密文保存；主机密钥变化会阻断连接并要求重新确认。 |
| SFTP 浏览 | `SFTPClient`、`FileAccess`、文件面板 | 基于 cbssh suspending SFTP v3 客户端的薄封装，实现列表、上级目录、上传、下载、删除、重命名和创建目录；会话内浏览器提供列表、上级目录、下载与上传 | **部分实现** | 支持独立文件登录、隧道内专用传输连接和带进度的队列；独立连接不可用时共享隧道。 |
| 普通 VNC 回落 | `SwiftVNCClient`、`ConnectionLadder` | 已移除（`VncSession`/`VncEncodings` 死代码已删除）；Android 仅面向 Apple Screen Sharing（`RFB 003.889`） | **设计决定** | 传统普通 VNC 明确不在 Android 客户端范围内。 |
| 电脑持久化 | `ComputerRepository`、Keychain 凭据 | 基于 SQLite schema（`library.db`，发布前保持 v1，不含迁移；含模式/画质/显示/Retina/HDR/第二屏/音频/剪贴板/隧道/保护方式/最近模式/缩略图）及 Keystore 密码保护 | **已实现** | 按平台设计不提供 iCloud/Keychain 同步等价物；退出会话时保存最后画面 JPEG 缩略图（≤960 px）作为库卡片封面，修改电脑地址或删除电脑时清除。 |
| 本地网络权限 | Bonjour 与 Apple 平台网络 | Android NSD 选择器与本地网络权限 | **已实现** | Android 17 优先使用系统单设备选择器（`FLAG_USER_APPROVED_ONLY`），已有权限时用 `FLAG_NO_PICKER`；Android 16 使用发现列表；拒绝权限不等同于认证失败。 |
| 后台与重连 | Swift `SessionSupport`、连接阶梯和场景生命周期 | 前台连接、手动地址最多 4 次指数退避重连（1/2/4/8 秒）、登录/显示变化期间暂存输入重放、高性能恢复重申、后台释放音频焦点并停止媒体 | **部分实现** | Android 不维持后台会话；通过 DNS-SD 授权的目标需要回到电脑库重新选择网络授权。 |
| 可访问性 | Swift 可访问性标识、VoiceOver 和动态字体测试 | Compose 语义、TalkBack 标签、自定义语义动作和稳定测试标识 | **部分实现** | 远端应用控件仍是像素画面；Android 标签覆盖本地控件，不覆盖远端桌面层级。 |
| 隐私与备份 | Swift Keychain/数据保护和隐私设置 | `FLAG_SECURE`、私有 SQLite、`allowBackup=false`、备份规则、可选 Keystore/生物识别密码存储 | **已实现** | 桌面缩略图只存应用私有 SQLite、不参与备份；密码默认不保存，启用后仅保存 Keystore 密文。 |
| 控制模式、键盘与快捷键 | `setControlMode`（观察/控制/独占）、`ShortcutCatalog`、`InputMode`、`InputPanel` | 更多首屏三段控制方式（观察/控制/独占，带说明，观察下可切回控制，只读时禁用并说明原因；原生多点触控作为桌面触控的自动能力）；控制条键盘按钮重复点按循环切换系统键盘 / Mac 键盘 / 快捷键，图标同步（键盘/⌘/闪电）并记住上次选择；外接键盘连接时系统键盘图标变为蓝牙键盘图标并标注已连接，选择系统键盘仍唤起原生输入法但隐藏底部辅助键条，并在键盘按钮旁滑动出现随方向变化的收起箭头；Mac 键盘与快捷键为不压缩画面的悬浮面板；快捷键无标签、按四类分组以键帽排列并限高滚动 | **已实现** | 独占模式需要服务器接受；快捷键为即时按下/释放，不模拟长按保持时长；触控方式保持单击在触控板/桌面触控之间切换；会话详情显示外接键盘/手写笔。 |
| 会话内模式切换 | 无（模式在连接时固定） | 已移除更多菜单中的标准/高性能切换入口，仅在电脑设置中选择模式并重新连接 | **已对齐** | 与 Swift 一致，会话建立后不切换传输模式；修改模式需要断开后以新设置重连。 |
| 设置 | `SessionPreferences`（默认面板、自然滚动、指针速度、HDR、静音、上次键盘面板标签） | SharedPreferences 中的设置对话框；自然滚动、指针速度（25%–300%）、默认触控板模式、默认静音、上次全屏状态、键盘面板标签和悬浮键盘位置持久化；剪贴板共享在电脑配置中单独设置 | **已实现** | 不含外接显示器边缘设置。 |
| 捐赠、App Store 与 Apple 专属界面 | Swift StoreKit 和 App Store 资源 | 不属于 Android 客户端 | **设计决定** | Android 分发、计费和品牌需要单独的产品决定，不属于协议移植工作。 |

## 目录与分层对照

| Swift 参考 | Android 对应 | 对齐情况 |
|---|---|---|
| `Packages/AppleScreenSharing/Sources/ARDProtocol` | `core/.../display`、`media`、`session` 协议值 | 线协议值、消息编码与解包已翻译为 Kotlin，并按纯 JVM 逻辑与 Android 适配分层。 |
| `Packages/AppleScreenSharing/Sources/ARDCrypto` | `core/.../crypto` 与 `media/Srtp.kt` | 标准记录层/登录加密独立实现；高性能 SRTP 采用纯 Kotlin/JCA 实现，不依赖 JNI libsrtp。 |
| `Packages/AppleScreenSharing/Sources/AppleScreenSharing` | `core/.../session` | 标准会话、握手、会话选择与高性能控制器集中在 `StandardSession`/`HighPerformanceController`；Swift actor 生命周期由 `ConnectionModel.Attempt` 和会话协程作用域负责。 |
| `Packages/RemoteDesktopDecode` | `app/.../media/VideoDecoder.kt`、`HevcVideoDecoder.kt`、`AudioOutput.kt` | 使用 MediaCodec 与 AudioTrack；HDR 通过 MediaCodec 色彩元数据和窗口 `COLOR_MODE_HDR`，没有 VideoToolbox/AudioToolbox/Metal 等价物。 |
| `Packages/RemoteDesktopInteraction` | `core/.../interaction` 与 `DesktopInput` | 核心触控/视口/按键/手势逻辑已移植；Android 平台输入、IME 和外设处理在 `app` 层单独实现。 |
| `Packages/RemoteDesktopMedia` | `DesktopImage`、`HighPerformanceSurface`、MediaCodec/AudioTrack | 标准模式使用 Bitmap/Canvas + `AndroidExternalSurface`，高性能使用独立 Surface；两条路径各有独立渲染/播放生命周期。 |
| `Packages/MarionetteKit` | `ConnectionModel`、`LibraryModel`、SQLite/NSD 服务、`SecretStore` | 职责映射到 Android ViewModel、SQLite 和 Keystore；提示、凭据存储、回落提示和重连逻辑按 Android 生命周期重新组织。 |
| `Packages/RemoteDesktopTransport` | Java 套接字、`UdpMediaReceiver`、`TunnelSocket`、NSD 与 `ScriptedMac` 测试夹具 | 已有 TCP/UDP、SSH 隧道与发现；没有 Swift 的 impairment/SOCKS/传输提供者抽象。 |
| `App/Marionette/Session` | `Desktop`、`ControlStrip`、`HighPerformanceSurface`、`InputView`、`MacKeyboardDeck` | 标准和性能会话主布局已移植；第二显示器以画中画实现，没有外接显示器窗口和 Swift 多窗口排列。 |
| `Tools/marionettectl` | 仅 JVM 测试夹具 `ScriptedMac` | 没有 Android 命令行诊断客户端或抓包/代理工具。 |

## 已确定的技术选择

1. **SRTP 生产实现**：采用纯 Kotlin/JCA 实现 RFC 3711 / RFC 6188 的 `AES_CM_256_HMAC_SHA1_80`，支持重放窗口、cached cipher/MAC 和回绕恢复；不引入 JNI libsrtp 或 NDK。
2. **音频后端**：采用 `MediaCodec`（AAC-ELD）+ `AudioTrack` 低延迟 PCM 输出，48 kHz 双声道 16 位；不引入 Oboe/AAudio 原生层。
3. **高性能策略**：自动模式在连接阶段直接尝试高性能（首帧前保持进度页，不先显示标准桌面），按协商超时、媒体失败、停滞、编解码失败逐级降级或回落标准模式；显式高性能模式只报告原因。会话内不提供模式切换。失败类型由 `MediaFailure`、`BindError`、`Failure` 枚举和会话状态承载。
4. **设备支持矩阵**：HEVC 4:4:4、10 位 HDR、双虚拟显示器和音频路径均在运行时探测并通过协商启用；不支持时自动选择 H.264/SDR/单屏或标准模式，不按机型硬编码。
5. **显示范围**：单个或两个虚拟显示器在同一 Android 窗口内呈现，第二显示器使用画中画 Surface 和独立输入映射；Android 外接显示器与多窗口跨屏排列不在当前实现范围内。
6. **SSH/SFTP 范围**：采用 ConnectBot sshlib（cbssh）作为 SSH/SFTP 协议库，`core/ssh` 只保留轻量封装，支持密码、公钥、键盘交互和带口令的 OpenSSH 私钥；SFTP 支持直连桌面内独立登录或使用隧道的登录信息，传输接入文件面板队列。
7. **分发方式**：仓库提供调试 APK 构建；正式签名、应用商店和发布合规属于独立发布流程，不影响客户端协议与功能实现。

## 当前版本定位

> 面向 Apple Screen Sharing（`RFB 003.889`）的 Android 客户端，不支持传统普通 VNC。已实现标准模式、高性能 H.264/HEVC/HDR（单路与双路虚拟显示器）和 AAC-ELD 音频、本地发现、Mac 账户 SRP、加密控制/输入、原生多点触控、外接键盘与手写笔、剪贴板同步、文件上传/下载/拖放、遮挡 Mac 屏幕（原幕帘模式）以及 SSH/SFTP 浏览。核心功能均已完成真实 Mac 与 Android 真机验证，具体编码、HDR、双显示器和音频能力由运行时设备探测与 Mac 协商决定。
