# Luiginette：Marionette 的 Android 移植可行性报告

**建议采用 Kotlin + Jetpack Compose，直接连接 macOS 内置的「屏幕共享」。** 第一项验收不是画出相似的首页，而是：一台只开启屏幕共享、未配置独立 VNC 密码、未开启远程登录的 Mac，能否让 Android 用获准的 Mac 账户登录，显示持续更新的桌面，接受一次点击和一段中文输入，然后干净地断开。

这个目标有明确的实现依据，值得做。**能否同时得到原版的低延迟、声音和清晰文字，需要另行验证。** Apple 标准模式没有声音；高性能模式不仅要收视频，还要接受 Mac 创建的虚拟显示器、传输加密媒体，并适配设备解码能力。若目标是带声音的日常使用，标准模式通过只能算中间成果。

本报告是源码与平台资料的静态分析，不是 Android 运行结果。文中的「上游」指可在指定版本查到的实现或原作者记录的观察；「建议」「验收」是 Android 设计，不代表已有相关功能。

| 阅读入口 | 回答的问题 |
|---|---|
| 本报告 | 是否值得移植？哪些能直接利用？代价和风险在哪里？ |
| [技术架构与协议设计](architecture.md) | Kotlin 如何划分职责、处理加密连接、画面与声音？哪些情况必须停止连接？ |
| [界面与输入设计](interaction.md) | 如何在手机、平板和折叠屏上还原原版交互？哪些地方遵循 Android？ |
| [验证设计与验收标准](validation.md) | 如何在投入完整移植前验证最大风险？怎样判断是兼容、降级还是失败？ |

## 1. 用户实际要做什么

**建议的产品支持范围：Android 16 起（最低 API 36，编译与目标 API 37），Mac 限 Apple 芯片、macOS 26 起。** 这是主动缩小测试和维护范围，不是协议本身的最低要求，也不是已验证的机型名单。Android 16 和 17 各保留一条系统行为测试线；不维护更早的 Android、Intel Mac 或旧式 VNC 登录兼容路径。服务端实际能力以协商结果为准。

| 使用目标 | Mac 端前提 | Android 侧结论 |
|---|---|---|
| 日常查看和操作 Mac | 系统设置 → 通用 → 共享 → 屏幕共享；允许目标账户连接；网络可达 | 首选 Apple 标准模式。无需另装服务端、浏览器扩展或常驻脚本，不要求单独的 VNC 密码。 |
| 听到 Mac 声音，按手机尺寸获得虚拟桌面 | 兼容的 Apple 芯片 Mac 和 macOS，服务器支持高性能模式，双方可直接收发 UDP，当前有可用会话名额 | 高性能模式单独验收。先测单屏 H.264 SDR + AAC-ELD；HEVC 4:4:4、HDR、双屏是更高一级的能力。 |
| 仅调整手机上显示的大小 | 无额外要求 | 标准模式也能本地缩放、平移；这不会改变 Mac 的分辨率，不能算创建了 Retina 虚拟显示器。 |
| 粘贴文字、传送文件 | 相应会话能力和账户权限 | 苹果原生传输不等于 SFTP；普通文件发送不必以 SSH 为前提。浏览远程目录是另一项需求。 |
| SSH 隧道或 SFTP 浏览 | 另开 macOS 自带的「远程登录」并授权 | 可选，不进入核心路径。上游 SSH 隧道只承载标准模式，没有高性能音频。 |
| 遮住 Mac 本机屏幕 | 上游观察到还需「远程管理」、可控制的控制台会话等条件 | 不计入仅开屏幕共享的承诺，不在高性能模式强行开启。 |

「免安装」不等于「零设置」或「自动穿透公网」。默认范围是可信局域网。已有可直达的 VPN 可独立验证，但不要求用户安装它，也不建议把屏幕共享端口映射到公网。高性能会话可能使 Mac 本机显示器暂时离线、改变窗口排列；不能把它当成无副作用的画质开关。

依据：[上游功能和使用条件](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/README.md)、[帮助文案](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Sources/MarionetteKit/Presentation.swift)、[显示器行为](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#virtual-displays-setdisplayconfiguration-0x1d)、[幕帘限制](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#curtain-mode)。

## 2. 源码基线与规模

- 上游：[TuringSoftware/Marionette](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac)，标签 `v1.0.1-1`，提交 `854290c3f68b9f6e46e73fc097eb10842d10f0ac`。[工程配置](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/project.yml) 标记应用版本 1.0.1，构建号 3。
- 仓库不直接打包上游 Swift 源码，本文档链接指向锁定提交的上游参考（也可通过 `./scripts/sync-reference.sh` 拉取到 `reference/marionette/` 本地对照，详见 [上游参考说明](../reference/UPSTREAM.md)）。上游原有的四个[直接子模块](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/.gitmodules)分别是 libsrtp、libssh2、LibVNCServer、OpenSSL；它们是上游参考，不代表 Android 需要全部打包。SwiftPM 的 [BigInt 5.7.0](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Package.resolved) 不是 Android 依赖。
- 规模按该提交跟踪的 Swift 文件统计，含注释、空行及内嵌测试数据。`Packages/*/Sources` 有 128 个文件、40,251 行，含模拟后端和测试支持；`App/Marionette` 有 40 个文件、6,737 行。另有包测试 86 个文件、29,925 行，UI 测试 12 个文件、3,027 行。不计清单、命令行工具、C 代码和资源。不能按行数推算完成比例。

### 上游分层与复用边界

| 上游位置 | Swift 文件 / 行数 | Android 处理方式 |
|---|---:|---|
| [AppleScreenSharing](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources) | 37 / 13,007 | 最有价值的部分。分为无 I/O 的 `ARDProtocol`、认证与记录层 `ARDCrypto`、连接及会话引擎。对照协议和测试移植，不依赖 macOS 私有框架在 Android 运行。 |
| [MarionetteKit](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Sources/MarionetteKit) | 32 / 10,090 | 复用连接策略、失败分类、能力、电脑库、输入面板及重连语义。将 2,285 行的 `SessionModel` 按连接、显示、输入、传输分责，不照搬为一个巨大 ViewModel。 |
| [RemoteDesktopCore](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopCore/Sources) | 19 / 4,811 | 复用会话契约、可用性原因、模拟场景及一致性断言。替换依赖 CoreVideo 的帧对象。 |
| [RemoteDesktopInteraction](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopInteraction/Sources/RemoteDesktopInteraction) | 13 / 3,610 | 手势、视口、组合键、显示器尺寸算法适合逐行为翻译为纯 Kotlin，保留原测试序列。 |
| [RemoteDesktopTransport](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopTransport/Sources/RemoteDesktopTransport) | 8 / 2,183 | 保留字节流、数据报、网络故障模拟的抽象。用 JVM 套接字及 Android 网络选择替代 Apple Network。 |
| [RemoteDesktopDecode](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Sources) 与 [RemoteDesktopMedia](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopMedia/Sources) | 10 / 2,543 | 复用解码能力探测、停滞判断和渲染几何的思路。VideoToolbox、AudioToolbox、Metal 和 CoreVideo 均需替换。 |
| [SwiftSRTP](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftSRTP)、[SwiftSSH2](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftSSH2)、[SwiftVNCClient](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftVNCClient) | 9 / 4,007 | 不能直接复用 Swift 包装层。仅 SRTP 对高性能必需；普通 VNC、SSH 独立评估。`COpenSSL` 不在这份 Swift 源文件统计内。 |
| [App/Marionette](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/App/Marionette) | 40 / 6,737 | 参考真实界面和行为，Compose 重建布局，Android 重新接入键盘、窗口、剪贴板、文件及凭据服务。 |

**能直接用于验证的是数据，不是 Swift 运行时代码。** 例如 [Adaptive 矩形样本](../core/src/test/resources/fixtures/adaptive/)（已随本仓打包进 `core` 测试资源）、[文件传输样本](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Tests/ARDProtocolTests/Fixtures/file-transfer)、[HEVC 码流和参考图](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Tests/RemoteDesktopDecodeTests/Fixtures) 可以在核对来源后作为测试输入。Swift 测试里内嵌的认证向量和媒体协商字节需要提取或重述；依赖 Swift Testing、VideoToolbox、XCTest 的测试不是拿来就能在 JVM 上跑的测试。

## 3. 为什么选 Kotlin + Jetpack Compose

| 方案 | 对本项目的实际收益 | 代价与决定 |
|---|---|---|
| Kotlin/JVM + Compose | 协议解析、状态机、手势在 JVM 上验证；Kotlin 使用 Android 网络、IME、MediaCodec、Keystore。声明式 UI 与 SwiftUI 的状态驱动思路近似。 | **采用**。低延迟 PCM 输出单独通过 JNI 调用 Oboe，不将整个媒体链或会话逻辑迁入 C++。 |
| 保留 Swift 核心跨平台编译 | 部分协议值类型可减少翻译量 | 现有包直接或间接使用 CommonCrypto、CryptoKit、CoreVideo、Network、UniformTypeIdentifiers 等；即使 Swift 编译器可用，也不能直接复用这套 SwiftUI/UIKit。引入第二套构建、绑定和调试链，不采用。 |
| Flutter + 平台插件 | 多平台 UI 同源 | 当前只有 Android 目标，既不能直接使用 SwiftUI，也绕不开 Surface、IME、音频焦点和折叠屏接口。多一层通道，没有相称收益。 |
| Kotlin + Rust 或 Go 核心 | 熟悉的系统语言、未来跨端共享 | 初期需维护两端类型、生命周期和构建链，仍然要重做 Apple 专用部分。**不引入 Rust、Cargo、Go 或对应绑定，也不预建这些接口。** |

### 框架复核：替换、保留与原因

| 层次 | 建议选型 | 与备选方案的取舍 |
|---|---|---|
| 音频输出 | **Oboe 1.11.2，使用 AAudio** | 替代直接使用 AudioTrack。后者也有低延迟模式，但 Oboe 更便于用原生实时回调控制缓冲、处理设备差异。相比直接写 AAudio，保留 Oboe 的设备适配和调优能力。不维护两套播放后端。 |
| 音视频解码 | **保留 MediaCodec**，画面直出 Compose `AndroidExternalSurface` | Oboe 不解码 AAC-ELD。Media3/ExoPlayer 的播放列表、容器和缓冲策略不能替代 Apple 的媒体协商及丢包反馈；不额外接入完整播放器或 WebRTC 栈。 |
| UI、导航、窗口 | Compose + Material 3 Adaptive、Navigation 3、WindowManager | 采用窗口大小与折叠姿态驱动布局、系统预测性返回；不维护传统 Fragment 导航或依赖锁定屏幕方向。 |
| 发现与传输 | 保留 `NsdManager`，使用持续服务信息回调；TCP/UDP 保留系统套接字 | 替代已弃用的一次性 `resolveService`。Android 17 可由用户只授权一台 Mac。HTTP 客户端不适合代替原始双向协议。 |
| 状态、数据和凭据 | 保留协程、Flow、ViewModel、DataStore、Keystore；电脑库选 **Room 3 + AndroidSQLiteDriver** | 结构化电脑记录与全局偏好分开。新项目无 Room 2 历史包袱，使用 Kotlin/KSP 和系统 SQLite，不额外打包数据库引擎；密码不存入普通偏好。 |
| 媒体保护 | 高性能优先验证上游 Cisco libsrtp；Jitsi SRTP 作候选对照 | 有声版已有 NDK，纯 JVM 不再能省掉这套工具链。上游相同库利于对照媒体行为，但是否纳入发布仍需单独审核。 |

**构建影响：** 仅验证标准模式不需 NDK；包含声音的 Android 客户端需要 NDK、CMake 和小型 C++/JNI 适配层。用户只安装一个 Android 应用，Mac 无新增依赖。Oboe 改变的是手机端播放延迟，不改变标准模式无声、Mac 的编码格式、网络抖动或蓝牙延迟。详见[音频设计](architecture.md#低延迟音频oboe-与-aaudio)和[验收方法](validation.md)。

## 4. 可行性判断与取舍

| 能力 | 判断 | 主要未知量及可接受的处理 |
|---|---|---|
| 电脑库、编辑器、会话外壳、折叠布局 | 高 | 原版信息结构明确；保留任务路径，不复制苹果系统控件、图标资源和系统键盘皮肤。 |
| 发现和连接 Mac | 较高 | mDNS 受权限、访客 Wi-Fi 隔离和双栈影响。允许手动添加；手动地址不绕过系统授权。 |
| Mac 账户 SRP + 加密标准模式 | 较高，但属首要验证项 | 有独立向量、模拟服务器和真实协议记录。仍要证明 Android 提供者、分段读取、会话选择、输入及加密切换均互通。不能用普通 VNC 成功代替。 |
| 全质量与自适应画面 | 全质量较高；自适应中等 | 先验证 Raw/zlib 增量更新，后测专用 8×8 分块解码的 CPU 和耗电；自适应失败回全质量并请求完整刷新。 |
| 中文输入、鼠标、触控板、快捷键 | 基本操作较高；完整手势中等 | IME 提交、系统截获快捷键、触控板与本地缩放冲突需实机验证。原生多点触摸依赖服务器能力，不等同于触摸模拟鼠标。 |
| 高性能单屏 H.264 + 声音 | 有依据，需实证 | 媒体协商、SRTP/SRTCP、反馈和丢包恢复是主要工作。H.264 在原作者弱网实验中容易停帧，不能只测干净网络。 |
| HEVC 4:4:4、10 位 HDR、双屏、外接屏 | 设备相关，不保证普遍等价 | 查到 HEVC 解码器不代表支持 Range Extensions 4:4:4。逐档实解、验色、测并发；失败时保留已验证的单屏 SDR。 |
| 剪贴板、文件及远端拖放 | 文本较高；拖放中等 | Android 前台焦点、文件授权、Mac 特殊文件语义均有限制。手动文本和普通单文件优先。 |
| 普通 VNC、SSH、SFTP、幕帘、商店功能 | 独立范围 | 前三者不是 Apple 直连的前置依赖；幕帘有额外条件；苹果商店、iCloud 钥匙串等不追求逐项移植。 |

## 5. 许可证与交付边界

[上游许可说明](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/README.md#licence)、[GPL 正文](../LICENSE)、[Apache 正文](../LICENSE-APACHE)和 [NOTICE](../NOTICE) 需要一起看。不能简单把整个仓库当成 Apache，也不能断言任何 Android 客户端都必须引入 LibVNCClient。

- Android 新选用的 [Oboe 使用 Apache-2.0](https://github.com/google/oboe/blob/1.11.2/LICENSE)。分发时按实际打包清单核对原生库、运行时及其声明；不能用上游 NOTICE 代替 Android 依赖审查。
- 上游 `App/Marionette` 的 40 个 Swift 文件均标注 GPL-3.0-or-later；`Packages/*/Sources` 中 124 个 Swift 文件标注 Apache-2.0，另 4 个位于 `SwiftVNCClient`，标注 GPL-3.0-or-later。[MarionetteKit 清单](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Package.swift)还明确区分了源文件许可与链接 VNC 后的组合分发。
- 对接近逐文件翻译的开源版本，建议按 GPL-3.0-or-later 兼容的方式规划发布，逐文件保留上游版权、许可、修改说明和第三方归属；分发安装包时落实对应源码和构建材料义务。换语言不会自动消除改编义务。
- 若要求宽松许可，应先限定只改编有相应许可的包，独立设计 UI，不翻译 GPL 界面源码或链接 GPL 后端，逐项复核素材和依赖后再确定。原截图只用于对照，商标、壁纸、字体和平台图标不默认获得再分发许可。此为工程侧风险判断，不是法律意见。

## 6. 投入判断

估算假设：一名熟悉 Android、网络和实时媒体的工程师，能持续使用获授权的测试 Mac、两类 Android 真机，有现成合规测试数据。以下是按可验收结果拆分的**增量人周**，不是承诺工期；不含上架、长期多版本维护或未解决的硬件兼容问题。

| 可独立判断的结果 | 粗估增量 | 何时需要重估 |
|---|---:|---|
| 账户认证、加密标准模式、单屏首帧和基础输入的最小闭环 | 3–6 人周 | 登录或记录层与真实 Mac 不一致，需补多版本验证时 |
| 可日用的基础客户端：电脑库、IME、手势、状态恢复、凭据和文本剪贴板 | 4–8 人周 | 涉及特殊输入设备、多窗口和后台常驻时 |
| 高性能单屏 H.264、AAC-ELD、Oboe 输出、带宽反馈、受限网络及回落 | 6–12 人周 | SRTP 库不匹配、原生音频路由或设备解码出现差异时需重估，包含原生集成的范围尚未实测 |
| 自适应、HEVC/HDR、双屏、文件、SSH/VNC 全量对齐 | 不合并报价 | 分别取决于设备能力、许可范围和用户优先级；先完成对应验证再估算 |

最值得提前确认的是**目标手机与 Mac 型号、常用音频输出设备和发布许可**。建议先验证单屏、局域网、仅 Apple、强制认证和加密的标准连接，同时独立验证 AAC-ELD 到 Oboe 的播放链。即使只支持新设备，也要保留标准模式作为 UDP 受阻时的安全回落，并在完善视觉细节前单独验收有声高性能会话。
