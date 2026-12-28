# 功能范围与上游对照

[返回文档索引](README.md) · [架构与协议设计](architecture.md) · [界面与交互设计](interaction.md) · [测试与验证](validation.md)

Luiginette 改编自 iOS / iPadOS 开源客户端 [Marionette v1.0.1-1](../reference/UPSTREAM.md)，针对 Android 16+ 平台使用 Kotlin 与 Jetpack Compose 重新实现。核心功能均已在真实 Mac 与 Android 真机上完成验证；具体会话启用的视频编码（HEVC 4:4:4 / H.264）、10 位 HDR、双虚拟显示器及低延迟音频路径由设备硬件能力探测与 Mac 端协商结果共同决定。

## 1. 核心能力对照

| 领域 | 能力项 | 状态 | Android 实现与说明 |
|---|---|---|---|
| **协议与安全** | Apple `RFB 003.889` 握手与发现 | **已对齐** | 支持 NSD 局域网发现（适配 Android 16/17 权限模型）与手动 IPv4/IPv6 直连；明确拒绝非 Apple 服务端。 |
| | Mac 账户 SRP 与 DH 认证 | **已对齐** | 优先类型 36（SRP）并校验服务器证明；仅服务端不提供 SRP 时回退类型 30（DH），SRP 失败不降级。 |
| | 加密记录层与会话选择 | **已对齐** | 全程加密记录层与输入封装；支持请求共享当前屏幕、接入控制台会话或登录独立会话。 |
| | 传统普通 VNC 回落 | **设计取舍** | 不支持普通 VNC 密码或未加密 VNC 会话，专注 macOS 原生屏幕共享体验与安全性。 |
| **桌面显示** | 标准模式（全质量 / Adaptive） | **已对齐** | 支持单屏/多屏选择、共享 zlib 历史的 BGRX 帧缓冲、`0x3f3` 有状态分块解码与远端光标叠加。 |
| | 遮挡 Mac 屏幕（幕帘模式） | **已实现** | 标准模式下支持一键遮挡远端物理屏幕并编辑锁屏提示语，不可用时按服务端状态给出具体原因。 |
| | 高性能虚拟显示器与回落 | **已对齐** | 连接阶段直接协商，支持按设备分辨率自适应（优先 Retina 2×）或匹配物理屏；自动模式失败平滑回落标准模式。 |
| | 高性能视频（HEVC / H.264 / HDR） | **已实现** | 纯 Kotlin/JCA SRTP + `MediaCodec` 低延迟解码；运行时探测 HEVC Main 4:4:4 与 10 位 HDR（BT.2020 / ST2084）。 |
| | 高性能音频（AAC-ELD） | **已实现** | 48 kHz 双声道 10 ms 帧长解码至低延迟 `AudioTrack`，自动处理音频焦点、静音与耳机拔插路由变化。 |
| | 双虚拟显示器 | **已实现** | 支持双路视频流协商与独立解码，第二块虚拟显示器在当前窗口内以画中画（PiP）呈现并支持独立触控映射。 |
| | Android 外接物理显示器扩展 | **未实现** | 当前采用单应用窗口 + 画中画双虚拟屏设计，暂未接入 Android 外接显示器独立多窗口排列。 |
| **移动交互** | 触控、触控板与原生多点触控 | **已对齐** | 支持桌面触控（兼容服务端最多 5 指原生多点触控 `0x26`）与 Mac 风格触控板（平滑滚动、智能缩放、查询与三指空间手势）。 |
| | 统一键盘面板与中文输入 | **已实现** | 集成系统输入法（单行修饰辅助键 + 中文整句提交）、不压缩画面的六行全尺寸悬浮 Mac 键盘与分组键帽式快捷键面板。 |
| | 外接键鼠与主动式手写笔 | **已实现** | 自动检测外接键盘、鼠标/触控板（支持悬停、滚轮及双指平滑滚动/捏合）与手写笔（悬停与落笔拖拽）。 |
| **文件与连接** | 原生文件传输与双向剪贴板 | **已实现** | 支持文件/文件夹上传、下载、拖放与传输队列；开启共享后在前台自动双向同步文本与 HTML 剪贴板。 |
| | SSH 隧道与 SFTP 文件浏览 | **已实现** | 基于 ConnectBot `sshlib`（cbssh）封装，支持口令私钥（含 `bcrypt_pbkdf`）、TOFU 主机指纹校验、隧道连接与 SFTP 浏览传输。 |
| | 电脑库、缩略图与凭据保护 | **已实现** | 应用私有 SQLite 保存配置与最近会话桌面缩略图；密码与私钥通过 Android Keystore（可选生物识别）加密存储，禁用系统备份且正式版启用 `FLAG_SECURE`。 |

## 2. 模块与上游分层映射

| 上游 Marionette（Swift） | Luiginette（Kotlin / Android） | 说明 |
|---|---|---|
| `ARDProtocol` / `ARDCrypto` | `core/.../display`、`media`、`crypto` | 线协议分帧、SRP、记录层及纯 Kotlin/JCA SRTP 实现，无 JNI/NDK 依赖。 |
| `AppleScreenSharing` | `core/.../session`、`transfer` | 握手、标准模式引擎、高性能媒体控制器与原生文件传输状态机。 |
| `RemoteDesktopInteraction` | `core/.../interaction` + `app/.../desktop` | 平台无关的视口几何、手势与键位状态机位于 `core`，Android 输入法与外设适配位于 `app`。 |
| `RemoteDesktopDecode` / `Media` | `app/.../media`、`DesktopImage`、`HighPerformanceSurface` | 以 Android `MediaCodec`、`Surface` 与 `AudioTrack` 替代 Apple 平台的 VideoToolbox / Metal / AudioToolbox。 |
| `MarionetteKit` / `SwiftSSH2` | `core/.../ssh` + `app/.../library`、`ConnectionModel` | 基于 cbssh 实现 SSH/SFTP，结合 Android ViewModel、SQLite、NSD 与 Keystore 管理连接生命周期。 |

## 3. 关键工程选型

1. **零 NDK 纯 Kotlin 安全媒体栈**：SRTP/SRTCP（`AES_CM_256_HMAC_SHA1_80`）在纯 Kotlin/JCA 层通过缓存 cipher/MAC 与重放窗口高效实现，结合平台原生 `MediaCodec` 与 `AudioTrack`，避免跨架构 C/C++ 原生库维护与内存安全风险。
2. **运行时能力探测替代机型硬编码**：HEVC Main 4:4:4、10 位 HDR、双虚拟显示器及服务端原生触控均通过运行时编解码器探测与握手协商动态开启，不满足条件时自动分级回退（HDR → HEVC SDR → H.264 → 标准模式）。
3. **本地视口缩放与远端分辨率解耦**：全屏切换、软键盘弹出、悬浮键盘移动与分屏缩放全部在 Android 本地视口层即时完成，仅在物理显示方向或屏幕形态发生实质改变时重新协商高性能虚拟显示器，兼顾响应速度与画面清晰度。
