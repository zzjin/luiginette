# 架构与协议设计

[返回文档索引](README.md) · [界面与交互设计](interaction.md) · [测试与验证](validation.md) · [功能范围与上游对照](implementation-gap-analysis.md)

Luiginette 是纯客户端架构的 Android 远程桌面应用，直接连接 macOS 系统自带的「屏幕共享」服务（`RFB 003.889`）。整个连接路径不依赖任何 Mac 端附加代理、云账户或第三方中转服务器；SSH 隧道与 SFTP 均为按需启用的独立能力。

## 1. 模块分层与许可边界

仓库划分为两个职责清晰的 Gradle 模块：

| 模块 | 许可证 | 核心职责 |
|---|---|---|
| `core` | `Apache-2.0` | 纯 Kotlin/JVM 协议与会话核心：RFB 握手、Mac 账户 SRP/DH 认证、记录层与输入加密、标准模式帧缓冲与 Adaptive 分块解码、视口与手势/键位状态机、高性能媒体协商与纯 Kotlin/JCA SRTP、原生文件传输、基于 cbssh 的 SSH/SFTP 薄封装，以及回环模拟对端 `ScriptedMac`。 |
| `app` | `GPL-3.0-or-later` | Android 平台客户端：Jetpack Compose 电脑库与会话界面、NSD 局域网发现与系统权限、`MediaCodec` / `Surface` 低延迟视频解码、`AudioTrack` 音频播放、Android Keystore 凭据与密钥存储、剪贴板及 Storage Access Framework 文件交互。 |

`core` 不依赖 Android API，也不直接耦合底层套接字，核心握手、加密、显示与高性能媒体流均可在纯 JVM 测试中通过 `ScriptedMac` 独立回放与验证。

## 2. 连接与安全认证流程

1. **发现与寻址**：通过 `NsdManager` 发现局域网 `_rfb._tcp` 服务，或直连用户配置的主机名、IPv4 / IPv6 地址（默认端口 `5900`）。发现信息仅用于寻址，不作为服务端身份凭据。
2. **协议校验**：建立 TCP 连接后严格校验 Apple `RFB 003.889` 握手标识，明确拒绝普通 VNC 服务端，避免静默回退到弱认证路径。
3. **Mac 账户认证**：优先使用 Apple SRP（安全类型 36，4096 位 SRP-6a，SHA-512 / PBKDF2 派生）并验证服务器证明；仅当服务端未提供 SRP 时才允许回退到类型 30（Diffie-Hellman），SRP 认证失败绝不降级。
4. **会话选择与加密通道**：支持请求共享当前屏幕、直接接入控制台会话或登录独立用户会话；认证通过后立即启用加密记录层与加密输入封装，完成校验前不发送任何远端操作、媒体密钥或文件数据。等待 rekey 期间兼容 wayshare 等实现在加密前提前发送的明文 `ServerCutText` / Apple 剪贴板通知，读取并丢弃其内容后继续，不把明文数据当作会话状态。
5. **会话模式建立**：根据服务端能力与电脑配置确定本次连接模式。「自动」模式在连接阶段直接优先协商高性能模式，网络或编解码条件不满足时平滑回落至加密标准模式；显式指定「高性能」模式时若协商失败则直接报告具体原因，不静默降级。

## 3. 双模式媒体与交互管线

### 标准模式

- **画面解码**：通过加密 TCP 传输桌面更新，支持全质量（共享 zlib 历史的 BGRX 帧缓冲）与 Adaptive 自适应画质（Apple `0x3f3` 8×8 有状态分块编码，异常时自动请求全质量完整刷新）。
- **桌面控制与协作**：支持多物理显示器选择、远端光标形状与热点渲染、观察 / 控制 / 独占控制切换、遮挡 Mac 屏幕（幕帘模式）、UTF-8 / HTML 剪贴板自动双向同步，以及原生单文件 / 文件夹上传、下载与拖放队列。指针在移动、释放或滚动结束后按 150 ms / 1 s / 1.9 s 进行 Resting Nudge 以刷新光标形状；点击释放后 600 ms 内不提前 Nudge，输入、布局变化或光标隐藏时取消/跳过。
- **键盘输入与布局映射**：加密 `0x10` 键盘块在可用时携带 macOS virtual key code、ANSI keyboard type（`0x28`）与 keysym，并置 flags `0x03`；Android 实体键盘先以 USB HID usage 标识物理键，Mac 通过 `0x455` 上报输入源后，`MacKeyMap` 从内置 264 套 macOS 布局表中匹配目标按键，无法匹配时回退 keysym。文本输入由 `MacTyping` 按布局成串按下/释放 Shift 与 Option；Mac 输入法开启时，单 ASCII 字符改走键码，安全输入时回退 keysym。

### 高性能模式

- **控制与媒体分离**：加密 TCP 继续承载控制与输入信令，音视频流通过协商出的独立 UDP 端口传输（通常为音频 `5900`、主屏视频 `5901`、第二虚拟屏 `5902`，以服务端实际协商结果为准）。
- **自适应虚拟显示器**：通过 `VirtualDisplaySizer` 根据 Android 设备真实物理分辨率、像素密度与 Retina 偏好请求单个或两个虚拟显示器（高密度屏幕优先请求 2× Retina，尺寸变化去抖 350 ms 且 8% 容差内复用现有虚拟屏），也可选择匹配 Mac 物理显示器；第二虚拟显示器以画中画 Surface 呈现并具备独立输入坐标映射。High Performance 布局只取属于本会话、带 `dynamicVirtual` 标记且最多等于媒体腿数的显示器，Mac 额外列出的无流显示器会被忽略。
- **纯 Kotlin SRTP 与低延迟播放**：采用纯 Kotlin/JCA 实现 `AES_CM_256_HMAC_SHA1_80` SRTP/SRTCP（RFC 3711 / RFC 6188，含重放窗口与序号回绕恢复），无需引入 JNI `libsrtp` 或 NDK。视频由 `MediaCodec` 低延迟模式直出 `Surface`，运行时自动探测 HEVC Main 4:4:4 与 10 位 HDR（BT.2020 / ST2084 / `COLOR_MODE_HDR`）能力，不支持时自动选用 H.264 SDR；音频为 48 kHz 双声道 10 ms 帧长的 AAC-ELD，经 `MediaCodec` 解码至低延迟 `AudioTrack`，并集成 RTP 重排、PLI 关键帧恢复、周期接收报告与带宽估计。

### SSH 隧道与 SFTP

- 基于 ConnectBot `sshlib`（cbssh，Kotlin/JVM，`Apache-2.0`）构建薄封装，支持密码、键盘交互及未加密或带口令保护（含 `bcrypt_pbkdf`）的 OpenSSH / PEM 私钥认证。
- 采用主机密钥首次信任（TOFU）策略，指纹变更时立即阻断连接并要求人工核对；支持通过 SSH 隧道承载标准模式桌面连接，也支持在直连桌面会话中按需登录 SFTP 浏览与传输远程文件。

## 4. 并发、生命周期与容错恢复

- **地址与网络路径**：当前每台电脑保存单个主机地址；上游 v1.0.2 的多地址并行拨号尚未移植。High Performance 的 UDP 媒体套接字直接使用已连接 TCP 的对端 `InetAddress`，不对目标重新做主机名解析，从而在 IPv6-only / NAT64 网络下仍让 IPv4 字面量走 IPv4 路径。
- **隔离拨号与代次保护**：每次连接尝试拥有独立的协程作用域、取消句柄与媒体资源生命周期；显示布局、视频流与 `Surface` 均带代次标记，防止迟到回调或旧帧污染新会话。
- **前后台与断线重连**：退入后台时主动暂停音视频并释放音频焦点，回到前台后自动恢复并重申虚拟显示器；手动地址连接意外中断时提供最多 4 次前台指数退避重连（1 / 2 / 4 / 8 秒），正常断开前确保释放所有远端按住的修饰键与输入状态。

## 5. 本地数据安全与系统集成

| 数据类型 | 存储与保护方式 |
|---|---|
| 电脑配置与最近连接缩略图 | 应用私有 SQLite（`library.db`），不存明文密码 |
| 已保存密码与 SSH 私钥 | 仅存储 `AES-GCM` 密文，主密钥保存在 Android Keystore（支持生物识别或设备凭据解锁） |
| 已知 SSH 主机指纹 | 应用私有 SQLite（`ssh.db`），主机密钥变化强制重验 |
| 活动会话画面、输入与媒体密钥 | 仅驻留内存，关闭时主动清零可变敏感缓冲，不写入日志或备份 |

- **隐私边界**：关闭 Android 系统备份（`allowBackup=false`）；正式发布包默认启用 `FLAG_SECURE` 防止系统截屏与最近任务预览泄露远程桌面内容。
- **现代 Android 适配**：文件访问全程基于 Storage Access Framework 按需授权，不申请全盘存储权限；网络发现同时适配 Android 16 `NsdManager` 与 Android 17 系统单设备本地网络选择器（`FLAG_USER_APPROVED_ONLY`）。
