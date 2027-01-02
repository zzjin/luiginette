# 功能范围与上游对照

[返回文档索引](README.md) · [架构与协议设计](architecture.md) · [界面与交互设计](interaction.md) · [测试与验证](validation.md)

Luiginette 改编自 iOS / iPadOS 开源客户端 [Marionette v1.0.2-1](../reference/UPSTREAM.md)，针对 Android 16+ 平台使用 Kotlin 与 Jetpack Compose 重新实现。核心功能均已在真实 Mac 与 Android 真机上完成验证；具体会话启用的视频编码（HEVC 4:4:4 / H.264）、10 位 HDR、双虚拟显示器及低延迟音频路径由设备硬件能力探测与 Mac 端协商结果共同决定。

## 1. 核心能力对照

| 领域 | 能力项 | 状态 | Android 实现与说明 |
|---|---|---|---|
| **协议与安全** | Apple `RFB 003.889` 握手与发现 | **已对齐** | 支持 NSD 局域网发现（适配 Android 16/17 权限模型）与手动 IPv4/IPv6 直连；明确拒绝非 Apple 服务端。 |
| | Mac 账户 SRP 与 DH 认证 | **已对齐** | 优先类型 36（SRP）并校验服务器证明；仅服务端不提供 SRP 时回退类型 30（DH），SRP 失败不降级。 |
| | 加密记录层与会话选择 | **已对齐** | 全程加密记录层与输入封装；支持请求共享当前屏幕、接入控制台会话或登录独立会话。 |
| | 传统普通 VNC 回落 | **设计取舍** | 不支持普通 VNC 密码或未加密 VNC 会话，专注 macOS 原生屏幕共享体验与安全性。 |
| | 明文剪贴板提前到达兼容 | **已对齐** | 在等待 rekey 阶段接受并丢弃 wayshare 等实现提前发送的 `ServerCutText`（`0x03`）与 Apple 剪贴板（`0x1f`）消息，不把明文内容当作会话状态。 |
| **桌面显示** | 标准模式（全质量 / Adaptive） | **已对齐** | 支持单屏/多屏选择、共享 zlib 历史的 BGRX 帧缓冲、`0x3f3` 有状态分块解码与远端光标叠加。 |
| | 遮挡 Mac 屏幕（幕帘模式） | **已实现** | 标准模式下支持一键遮挡远端物理屏幕并编辑锁屏提示语，不可用时按服务端状态给出具体原因。 |
| | 高性能虚拟显示器与回落 | **已对齐** | 连接阶段直接协商，支持按设备分辨率自适应（优先 Retina 2×）或匹配物理屏；自动模式失败平滑回落标准模式；布局只取本次会话自己且带流的虚拟显示器，忽略 Mac 额外列出的无流显示器。 |
| | 高性能视频（HEVC / H.264 / HDR） | **已实现** | 纯 Kotlin/JCA SRTP + `MediaCodec` 低延迟解码；运行时探测 HEVC Main 4:4:4 与 10 位 HDR（BT.2020 / ST2084）。 |
| | 高性能音频（AAC-ELD） | **已实现** | 48 kHz 双声道 10 ms 帧长解码至低延迟 `AudioTrack`，自动处理音频焦点、静音与耳机拔插路由变化。 |
| | 双虚拟显示器 | **已实现** | 支持双路视频流协商与独立解码，第二块虚拟显示器在当前窗口内以画中画（PiP）呈现并支持独立触控映射。 |
| | Android 外接物理显示器扩展 | **未实现** | 当前采用单应用窗口 + 画中画双虚拟屏设计，暂未接入 Android 外接显示器独立多窗口排列。 |
| | 光标形状刷新 | **已对齐** | 指针在移动、按键释放或滚动结束后按 150 ms / 1 s / 1.9 s 三次 Resting Nudge 刷新形状；释放后 600 ms 内不提前挪动，避免破坏双击；开始输入会取消后续 Nudge，Mac 隐藏光标时不发送。 |
| **移动交互** | 触控、触控板与原生多点触控 | **已对齐** | 支持桌面触控（兼容服务端最多 5 指原生多点触控 `0x26`）与 Mac 风格触控板（平滑滚动、智能缩放、查询与三指空间手势）。 |
| | 统一键盘面板与中文输入 | **已实现** | 集成系统输入法（单行修饰辅助键 + 中文整句提交）、不压缩画面的六行全尺寸悬浮 Mac 键盘与分组键帽式快捷键面板。 |
| | 实体键盘键码与 Mac 布局映射 | **已对齐** | 加密 `0x10` 键盘块携带 macOS virtual key code、ANSI 键盘类型与 keysym（flags `0x03`）；解析 `0x455` 输入源与安全输入状态，内置 264 套 macOS 布局表，按 Mac 布局匹配物理键并自动补 Shift / Option；Android 实体按键先映射为 USB HID usage。 |
| | 外接键鼠与主动式手写笔 | **已实现** | 自动检测外接键盘、鼠标/触控板（支持悬停、滚轮及双指平滑滚动/捏合）与手写笔（悬停与落笔拖拽）。 |
| **文件与连接** | 原生文件传输与双向剪贴板 | **已实现** | 支持文件/文件夹上传、下载、拖放与传输队列；下载自动保存到系统“下载/Luiginette”并在会话画面显示进度浮标；每台电脑可单独配置剪贴板模式（默认「粘贴时同步」：远端变更自动接收，本机复制后显示提示点并在粘贴时发送；可选「自动同步」或「关闭」）。 |
| | SSH 隧道与 SFTP 文件浏览 | **已实现** | 基于 ConnectBot `sshlib`（cbssh）封装，支持口令私钥（含 `bcrypt_pbkdf`）、TOFU 主机指纹校验、隧道连接与 SFTP 浏览传输。 |
| | 多地址电脑 | **本地差异** | 当前每台电脑仍保存一个主机地址与端口；上游 `AddressRace` 多地址并行拨号、逐地址端口及编辑页多地址列表尚未移植。 |
| | 电脑库、缩略图与凭据保护 | **已实现** | 应用私有 SQLite 保存配置与最近会话桌面缩略图；密码与私钥通过 Android Keystore（可选生物识别）加密存储，禁用系统备份且正式版启用 `FLAG_SECURE`；保存密码默认关闭，与上游一致。 |

## 2. 模块与上游分层映射

| 上游 Marionette（Swift） | Luiginette（Kotlin / Android） | 说明 |
|---|---|---|
| `ARDProtocol` / `ARDCrypto` | `core/.../display`、`media`、`crypto` | 线协议分帧、SRP、记录层及纯 Kotlin/JCA SRTP 实现，无 JNI/NDK 依赖。 |
| `AppleScreenSharing` | `core/.../session`、`transfer` | 握手、标准模式引擎、高性能媒体控制器与原生文件传输状态机。 |
| `RemoteDesktopCore` / `RemoteDesktopInteraction` | `core/.../interaction` + `app/.../desktop` | 平台无关的视口几何、手势与键位状态机位于 `core`；`MacKeyMap`、`MacVirtualKeyCode`、`MacTyping` 与键盘布局表位于 `core/.../interaction`；Android 输入法与 USB HID 映射位于 `app`。 |
| `RemoteDesktopDecode` / `Media` | `app/.../media`、`DesktopImage`、`HighPerformanceSurface` | 以 Android `MediaCodec`、`Surface` 与 `AudioTrack` 替代 Apple 平台的 VideoToolbox / Metal / AudioToolbox。 |
| `MarionetteKit` / `SwiftSSH2` | `core/.../ssh` + `app/.../library`、`ConnectionModel` | 基于 cbssh 实现 SSH/SFTP，结合 Android ViewModel、SQLite、NSD 与 Keystore 管理连接生命周期；上游的 `AddressRace` 多地址拨号尚未在本地实现。 |

## 3. 关键工程选型

1. **零 NDK 纯 Kotlin 安全媒体栈**：SRTP/SRTCP（`AES_CM_256_HMAC_SHA1_80`）在纯 Kotlin/JCA 层通过缓存 cipher/MAC 与重放窗口高效实现，结合平台原生 `MediaCodec` 与 `AudioTrack`，避免跨架构 C/C++ 原生库维护与内存安全风险。
2. **运行时能力探测替代机型硬编码**：HEVC Main 4:4:4、10 位 HDR、双虚拟显示器及服务端原生触控均通过运行时编解码器探测与握手协商动态开启，不满足条件时自动分级回退（HDR → HEVC SDR → H.264 → 标准模式）。
3. **本地视口缩放与远端分辨率解耦**：全屏切换只控制系统栏覆盖层与悬浮控件样式，不缩放远程画面；软键盘弹出、悬浮键盘移动与手动缩放全部在 Android 本地视口层即时完成，仅在物理显示方向或屏幕形态发生实质改变时重新协商高性能虚拟显示器，兼顾响应速度与画面清晰度。
4. **布局感知的键盘输入**：物理键盘使用 USB HID usage 作为稳定键位身份，`0x455` 给出 Mac 输入源后查找对应 `MacKeyMap`，`0x10` 块同时写入 Mac virtual key code、ANSI keyboard type 与 keysym；文本输入按目标布局成串按下/释放 Shift 与 Option，避免只靠 keysym 造成死键、Option 快捷键和中文标点行为偏差。

## 4. 与上游 v1.0.2-1 的实现差异

### 已同步的协议与稳定性行为

- 加密 `0x10` 键盘块支持 `keyCodeFlags = 0x03`、ANSI keyboard type（`0x28`）、macOS virtual key code 与 keysym fallback；仅输入按键并保留 keysym 时仍使用 plain flags `0x00`。
- `MacKeyMap` 解析随仓库附带的 264 套 macOS 27 布局表；`MacTyping` 为不同 Mac 布局生成正确的 Shift / Option 组合，并支持死键、快捷键位置回退与输入法开启时单 ASCII 字符走键码。
- `0x455` 输入源标识与安全输入状态接入会话：输入法开启时沿用之前的键盘布局，安全输入时按 keysym 回退；系统输入法提交的文本与实体键盘事件走独立路径。
- 等待 rekey 时接受明文 `ServerCutText` / Apple pasteboard 帧并丢弃，兼容 wayshare。
- 高性能布局仅展示并协商属于本会话且带流的虚拟显示器，Mac 额外列出的无流显示器不会影响 offer 或导致媒体腿统计越界。
- 光标在移动、释放与滚动完成后按多阶段时间点刷新；输入、布局变化、按键仍按住或光标隐藏时遵循上游的取消/跳过规则。
- 上游对 UDP 连接复用 TCP 已连接地址的约束在本地通过直接绑定 `Socket.inetAddress` 满足，不对 UDP 目标再次解析主机名，IPv4 字面量保持 IPv4，避免 NAT64 将媒体流错误导向蜂窝接口。
- SSH 通道关闭后的读写调用会立即失败；Android 音频播放线程已捕获 `MediaCodec` / `AudioTrack` 启动或路由异常并停止/重置设备，不会因后台硬件被占用而崩溃。
- “记住密码”默认关闭；必须由用户显式选择 Keystore / 生物识别保存才落盘。

### 平台差异与未移植项

- **普通 VNC 回落**：本地设计不支持普通 VNC 或未加密会话，因此上游“非 Mac 服务器大写也显式按 Shift”的路径在本地只保留在 `MacTyping` 的通用实现中，UI 不会连接到这类服务器。
- **多地址电脑与并行拨号**：本地仍为单地址配置、无 `AddressRace`、无逐地址端口编辑；保存密码与身份标记仍按单一服务器地址路由。
- **会话工具栏重设计**：上游把 Controls 合并为可编排的统一工具栏并调整全屏窄屏侧栏、隐藏后顶部边缘召回和系统 sheet 按钮；本地保留自己的悬浮控制条与底部「更多」面板，仅吸收交互原则。
- **iOS 专属交互**：`Option-Tab → Command-Tab` 选项、避开摄像头的画面留白、后台 30 分钟停止自动重连及重连卡片文案为 iOS/iPadOS 场景；Display Zoom（更大字体 / 默认 / 更多空间）与「键入密码…」（可选自动按 Return）已在 Android「更多」面板对齐实现。
- **HDR 屏幕门槛**：上游以 EDR headroom > 2.1 判定真 HDR 屏幕；Android 端通过 `MediaCodec` 10-bit HEVC 4:4:4 探测、物理屏幕 `hdrCapabilities` 门控与 SPS 实际位深归因联合协商，不读取 iOS EDR 数值。
- **触控板惯性滚动**：触摸屏触控板模式双指快划已在本地实现 60Hz 指数衰减惯性滚动；外接触控板则直接消费系统 `AXIS_GESTURE_SCROLL_*` 手势流。
- **文件面板呈现**：本地文件面板把传输队列集中显示在顶部卡片，未改为上游的“在对应文件行显示下载状态”。
- **调试代理与商店资源**：上游 `marionettectl proxy --address/--port`、App Store 截图脚本与商店素材流水线不随 Android 工程携带；本地以 Android 单元测试、Robolectric 与设备回归替代。
- **外接显示器独立窗口**：上游支持 iPad 外接显示器独立会话窗口；本地维持单窗口 + 画中画双虚拟显示器方案。
