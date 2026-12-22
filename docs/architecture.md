# Android 客户端技术架构与协议设计

[返回可行性报告](README.md) · [界面与输入](interaction.md) · [验证标准](validation.md)

**设计约束：** Android 是客户端，不开发 Mac 端程序，不引入中转服务或云账户。主路径只与用户选定的 Mac 通信，不要求普通 VNC 密码、SSH 或远程管理。支持范围按 Android 16+（API 36，目标 37）及 Apple 芯片 Mac（macOS 26+）设计。主语言为 Kotlin，界面为 Jetpack Compose；C++/JNI 仅负责 Oboe 输出适配，另可独立接入经审核的 C 版 libsrtp。不引入 Rust。本文描述职责和接口语义，不是工程目录清单或实现代码。

## 1. 逻辑边界

坚持上游的两个分离：协议解析不读写套接字；前端看会话能力，不根据后端名称猜功能。与上游不同，Android 不强求每张硬解画面都是一个可供应用读取的像素对象。

| 逻辑单元 | 负责什么 | 不允许依赖或持有什么 |
|---|---|---|
| 会话契约 | 连接意图、阶段、可取消提示、错误、能力及不可用原因、显示布局代次、输入事件、帧就绪通知 | Activity、Context、Surface、密钥和具体服务器实现 |
| 协议与互操作 | 有界读写、消息分帧、协商、会话选择、记录层、输入编码、标准模式更新、媒体打包格式 | UI、网络 I/O、Android 窗口；密码学运算交给提供者 |
| 传输与会话 | TCP 有序收发、UDP 通道、连接尝试、终止、超时、重连、模式选择及能力变更 | 直接弹窗、长期保存密码、跨重连复用协议状态 |
| 交互 | 视口、指针、手势判定、修饰键、组合键和显示器尺寸策略 | 协议字节、Compose 状态、Android 事件对象；输入用平台无关的样本描述 |
| 媒体适配 | 标准模式帧缓冲、解码能力、SRTP 适配、硬解输出、音频播放、异常恢复 | Compose 重组、凭据存储、无限制缓存 |
| 平台服务 | DNS-SD、网络与权限、凭据、电脑库、剪贴板、文件选择、窗口及音频焦点 | 自行决定认证降级和连接重试 |
| 呈现 | ViewModel 汇总不可变 UI 状态，Compose 渲染并提交用户意图；宿主管理 Surface、IME 与系统回调 | 持有套接字、解析网络消息、将每帧像素塞进状态流 |

逻辑边界不要求一开始拆成七个 Gradle 模块。建议先分纯 Kotlin/JVM 核心与 Android 应用，测试替身与真实实现共享契约。根对象负责组装依赖，时钟、随机源、传输、凭据和媒体能力可替换；真实认证只使用安全随机源。参考 [Session](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Session.swift)、[Capabilities](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Capabilities.swift)、[模拟后端](https://github.com/TuringSoftware/Marionette/tree/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopCore/Sources/RemoteDesktopSimulated)。

### Swift 到 Kotlin 的语义对应

| Swift 表达 | Kotlin 设计 | 要保留的约束 |
|---|---|---|
| 含关联值的枚举、类型化错误 | 密封类型、不可变值对象、穷尽分支 | 认证失败、对端身份未证实、没有权限、网络中断、媒体阻断是不同事件。取消不是网络故障。 |
| actor、Task、异步流 | 结构化协程、单消费者队列、StateFlow 与独立事件通道 | 单线程调度器不等于跨挂起点的互斥；一次会话只有一个状态写入者。不可漏掉终止、按键松开和提示应答。 |
| 值语义的 Data、无符号整数 | 有所有权的字节缓冲、带边界的视图、显式位宽及字节序 | Kotlin 字节有符号、数组可变。共享之前明确借用期限；异步保留需移交所有权或复制。长度乘法先用宽类型检查。 |
| SwiftUI Observable 模型 | ViewModel 发布屏幕状态，Compose 仅保留局部展开、动画、滚动位置 | 设备旋转不重拨，进程被杀后只恢复非敏感配置，不还原已登录状态。 |
| CoreVideo 帧邮箱 | 显示目标、布局版本、帧可用和损坏区域；标准模式保留最新完整画面，高性能直出 Surface | 允许合并展示请求，不允许随意丢弃增量矩形或视频参考帧。 |

## 2. 从选中 Mac 到首帧

1. **确定网络。** 用户选择已保存电脑、附近设备或手动地址。发现使用 `NsdManager` 浏览 `_rfb._tcp`，保留服务实例、网络、解析端口及地址族。服务名、主机名和 IP 不构成服务器身份证明。多个同名广告不能自动覆盖可信记录。
2. **打开控制通道。** 在选定网络连接 TCP，默认端口 5900。识别 `RFB 003.889` 后才询问 Mac 账户；这只是协议标记，不是认证。非 Apple 后端在基础版返回「不支持该协议」，不弹出普通 VNC 登录框。
3. **进行账户认证。** 基础版要求 Apple SRP（类型 36），验证对端证明。认证失败只允许用户重新输入，在新连接上重试；用户取消、证明不符、服务端不支持安全基线时结束。不同于上游兼容模式，不自动尝试类型 30 或 2。
4. **扩展初始化和会话选择。** 处理实际服务器给出的选项，例如请求当前使用者同意或登录自己的会话。等待用户决定与网络握手分开计时；不支持的选项明确说明，不能默认选中另一人的会话。仅有查看权限时以只读模式进入。
5. **切换记录层。** 按上游顺序处理查看器信息、控制方式、可选剪贴板订阅和加密切换。登录成功不意味着后续已经加密。保留 TCP 读缓冲中跨边界的字节；完成加密验证前不发送远端操作、媒体密钥或文件内容。
6. **建立显示。** 标准模式请求布局、像素更新及光标；高性能模式协商虚拟屏、端口和媒体。只有当前会话、当前布局的完整首帧已可呈现才显示「已连接」。另设「输入就绪」，防止登录后短时间吞掉第一次操作。

参照 [ARDConnection](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDConnection.swift)、[AppleScreenSharingBackend](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/AppleScreenSharingBackend.swift)、[SessionSelect](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDProtocol/SessionSelect.swift)。

### 状态所有权与回落

每次拨号有独立尝试编号，每个活动会话有独立的协程作用域；显示布局、媒体流和 Surface 各有代次。连接提示只响应匹配的尝试和提示编号。旧拨号即使迟到成功也必须关闭，不可覆盖新会话。会话从已连接可进入暂停、恢复或终止，**终止不可逆**，重连创建新会话。

| 条件 | 自动选择 | 明确指定模式 |
|---|---|---|
| 仅实现标准模式，或 Mac 不支持高性能 | 选择 Apple 标准模式；能力说明无声音 | 高性能不可用时明示原因，不悄悄更改选择 |
| 高性能可用且用户已接受虚拟屏影响 | 根据实解结果选择 HEVC 4:4:4 或 H.264；优先保证单屏 SDR 可用 | 按指定模式连接；编码格式与模式分别显示 |
| UDP 端口被占用、媒体路径阻断 | 回收媒体并关闭旧会话，新建加密标准会话；显示回落原因 | 提供用户可点选的「改用标准模式」 |
| 持续丢包，不能获得完整图像 | 可先尝试受限带宽配置；仍不行再重连标准模式 | 受限带宽仍属于高性能；跨模式需用户同意 |
| 仅音频解码失败 | 保持可用视频，标记无声音及原因；有声验收不通过 | 不以切换到同样无声的标准模式掩盖问题 |
| 身份验证失败、加密要求不满足、完整性校验失败、权限拒绝或取消 | 停止；不降低安全要求，不再自动提交凭据 | 同左 |
| 已连接后暂时失网 | 前台有限次退避，回到可用网络后重新解析；不将旧按键和粘贴内容发给新会话 | 保留用户选择；重连耗尽后停下 |

上游 [ConnectionLadder](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Sources/MarionetteKit/ConnectionLadder.swift) 还可转普通 VNC，本设计刻意收窄。一般网络中断与高性能画面因丢包停滞不是同一问题。可参考 [SessionSupport](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/MarionetteKit/Sources/MarionetteKit/SessionSupport.swift) 的 4 次退避重连、初始 1 秒、上限 8 秒并加抖动；不对密码错误、取消或权限拒绝使用该策略。

## 3. 认证、协议与隐私

### 互操作边界

- [SRPLogin](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDCrypto/SRPLogin.swift) 采用 Apple 的 SASL 封装、SRP-6a、RFC 5054 的 4096 位组及 SHA-512/PBKDF2。通用库写着「支持 SRP」不等于消息封装、口令字节、证明和会话密钥派生符合 Mac。优先使用 JCA/JCE 或经审查的成熟实现，不照搬 Swift 的大数优化，不自行发明密码算法。涉及秘密值的运算需单独评审提供者和侧信道风险，不能以普通大整数 API 可用代替评审。
- 验证参数范围、无符号大端编码、前导零、UTF-8 密码及对端证明。用独立固定向量核对认证结果；保留上游将类型选择与首条认证消息合并提交的互操作行为，但不假设 TCP 有消息边界。所有昂贵操作在受限后台执行器处理，取消后不采用迟到结果。
- [RecordLayer](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDCrypto/RecordLayer.swift) 是苹果协议的有状态记录层，不是一个 TLS 套接字。读写方向独立，按协议维持链状态、序号和完整性检查。发送端由唯一写协程按确定顺序封装和写入；部分写失败不可跳过这条记录继续。支持时还需按 [InputCipher](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDCrypto/InputCipher.swift) 处理专用输入封装。协议兼容所需的历史算法不用于本地数据保护。
- [Wire](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDProtocol/Wire.swift) 区分「数据未到齐」与「已知长度的子字段越界」。前者在上限和截止时间内继续接收，后者立即拒绝。分配前检查消息大小、屏幕尺寸、矩形、解压结果、文件数量和总字节。未知且无法可靠跳过的消息终止会话，不猜下一个边界。

### 数据持久化

| 数据 | 建议存放 | 安全边界 |
|---|---|---|
| 电脑名称、地址、模式、最近连接、历史安全要求 | 应用私有 [Room 3](https://developer.android.com/jetpack/androidx/releases/room3) 数据库（KSP 编译、显式指定 [AndroidSQLiteDriver](https://developer.android.com/reference/kotlin/androidx/sqlite/driver/AndroidSQLiteDriver)）；小型全局偏好用 DataStore | 持久化稳定的本地记录标识；端点、账户变更后重新确认，不因同名广告转移凭据。删除电脑一并清理关联数据。 |
| 密码 | 默认不保存。用户显式同意后，用 Android Keystore 持有不可导出的密钥，私有存储只保存经认证加密的密文 | 可要求 BiometricPrompt 或设备凭据授权。密钥丢失或失效时重新输入，不回退到明文。密文、电脑库和预览默认排除出自动备份与设备迁移。 |
| 会话密钥、认证证明、输入、剪贴板、屏幕内容 | 仅活动会话需要的内存 | 不写入导航参数、保存状态、崩溃报告和日志；结束时释放引用并尽力清理可变缓冲。JVM 不承诺所有副本可被擦除。 |
| 桌面缩略图 | 默认使用设备占位图，保存预览须单独授权 | 启用后限量、私有加密存储、可清除；锁屏、敏感输入和后台不抓取。任务切换器隐藏敏感画面。 |

协议中的账户证明不等价于唯一硬件设备证书。若凭据相同，不应声称可以唯一识别某一台物理 Mac。平台实现参考 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 和 [生物识别](https://developer.android.com/identity/sign-in/biometric-auth)。

## 4. 画面、音频和实时性

### 标准模式：连续增量图像

标准模式在加密 TCP 记录中接收画面。建议基础版只声明实际支持的像素格式、Raw、zlib、必要的布局及光标能力，明确使用全质量而不是沿用上游默认 Adaptive。按 [ARDEngine](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDEngine.swift) 处理首布局、整屏请求、连续更新及布局变化后的重新订阅。

- [Framebuffer](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/Framebuffer.swift) 中每像素 4 字节 BGRX。Android 必须显式处理通道顺序、透明度和行跨度，不能把 X 当作有效 alpha。按顺序应用每块更新，维护同一连接的 zlib 历史，不能每个矩形新建解压器，单纯改尺寸也不能丢历史。
- 解码工作缓冲由单写者拥有。优先评估可复用像素缓冲、脏矩形上传与独立 Surface 绘制；显示落后可合并损坏区域并只展示最新结果，不能覆盖渲染线程正在读取的缓冲。Surface 恢复后从完整状态重绘，即使 Mac 桌面静止也不应黑屏。
- 1920×1080 的单份缓冲约 7.9 MiB，3840×2160 约 31.6 MiB，后者三份已近 95 MiB，尚未算 GPU、解压和分块缓存。按设备内存预算限制总像素和在途副本，优先选单个物理显示器；仅在手机上缩小画面不会减少服务器发送的像素。超预算时停止并说明，不冒险分配。
- [AdaptiveTiles](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDProtocol/AdaptiveTiles.swift) 的 `0x3f3` 是专用的有状态 8×8 分块，不是 JPEG。依赖前一画面和量化表；损坏时按上游改回全质量并请求完整更新。性能依据 Android 发布构建实测，不能引用苹果芯片上的耗时来承诺帧率。

### 高性能模式：独立媒体路径

控制通道贯穿整个会话，布局、输入和媒体协商仍走 TCP。高性能的前提包括已加密的控制通道、服务器支持、UDP 可达和可用解码能力。上游观察到音频通常使用 UDP 5900、视频 5901、第二屏 5902，两端使用相同端口号；以服务端协商结果为准并校验其合理性。沿用 TCP 实际连接的地址、IPv6 作用域和网络，不重新解析到另一地址。首版只允许一个高性能会话，不依赖不同系统对端口复用的一致性。

| 过程 | 设计要求 | 对照来源 |
|---|---|---|
| 虚拟屏与协商 | 先单屏 SDR。等本轮布局及端口齐备才提交一次 offer；过滤重复通知。协商包含专用二进制 plist 和 protobuf 字段，不能把通用 WebRTC 或播放器当作现成后端。改变尺寸后区分新旧媒体流；双屏数量从首次配置确定。 | [MediaNegotiation](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDProtocol/MediaNegotiation.swift)、[上游高性能说明](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#high-performance-mode) |
| 媒体保护与反馈 | 按方向和媒体流隔离 SRTP/SRTCP 上下文，验证通过再进入重排。保留接收报告、带宽估计、恢复请求和帧确认。不能只有解码没有反馈；不能将未经验证的数据报用于更新存活时间。 | [MediaStream](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/MediaStream.swift)、[SRTPSession](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftSRTP/Sources/SwiftSRTP/SRTPSession.swift) |
| 视频重组 | 按序列号、时间戳及流代次重组。H.264 需识别 Mac 的 `avc1`/`avcC` 配置与 FU-A，损坏后等可恢复的关键帧；HEVC 处理参数集和分片，遵循独立恢复规则。不能任意丢弃预测帧后当作连续解码。 | [VideoDepacketizer](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/ARDProtocol/VideoDepacketizer.swift)、[上游丢包观察](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#loss-and-recovery) |
| 解码与展示 | `MediaCodecList` 初筛，实际配置和实解后才启用；硬解优先直接输出 Surface。按能力使用低延迟解码和输出面解绑，不把它们视为新系统必备的硬件功能。 | [DecoderCapabilities](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Sources/RemoteDesktopDecode/DecoderCapabilities.swift)、[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec) |
| 声音 | Mac 发送 AAC-ELD、48 kHz、双声道、每声道每帧 480 个采样，即 10 ms，无 SBR。MediaCodec 按带外配置解码，Oboe 通过 AAudio 播放 PCM。标准模式不创建音频流。 | [AudioDecoder](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopDecode/Sources/RemoteDesktopDecode/AudioDecoder.swift)、[Oboe 1.11.2](https://github.com/google/oboe/tree/1.11.2) |

**解码能力要分四层判断：** Android [支持格式表](https://developer.android.com/media/platform/supported-formats)列出 AAC ELD 和 H.264，普通 HEVC 的移动端保证是 Main Profile，并不保证 Mac 使用的 Range Extensions 4:4:4。先证明 H.264 SDR 与 AAC-ELD，随后分别实测 8 位 HEVC 4:4:4、10 位 4:4:4、HDR 显示链。能解普通 Main10 不等于能解 10 位 4:4:4。视频颜色、全范围、PQ 和目标屏幕能力没有一起验证时只请求 SDR，不以软件强解 4K 作为默认兜底。

### 视频呈现与窗口切换

- 默认让 MediaCodec 直接输出到 Compose [AndroidExternalSurface](https://developer.android.com/reference/kotlin/androidx/compose/foundation/AndroidExternalSurface.composable) 提供的独立图层。Compose 负责控件与本地光标，不让压缩帧、解码像素经过 UI 状态流。实测独立图层无法满足放大、裁剪或变换对齐时，再比较内嵌 `AndroidEmbeddedExternalSurface` 的合成开销。标准模式仍需绘制增量像素，不能把 Raw/zlib 送给视频解码器。
- 按 [CodecCapabilities](https://developer.android.com/reference/android/media/MediaCodecInfo.CodecCapabilities) 分别检测 `FEATURE_LowLatency` 和 `FEATURE_DetachedSurface`。前者可用才请求 `KEY_LOW_LATENCY` 并测提交到显示的耗时；后者可用且处于正确状态时，才在旧面销毁前调用 `detachOutputSurface()`，新面可用后重新绑定。否则释放并重建视频解码器、请求恢复帧。两条路径均丢弃过期回调，不因旋转或折叠重拨 Mac，不让静止桌面在换面后一直黑屏。

### 低延迟音频：Oboe 与 AAudio

**输出路径：** 已通过验证并重排的 AAC-ELD → MediaCodec → 带时间戳的 PCM → JNI 批量交接 → 原生环形缓冲 → Oboe 数据回调 → AAudio。只有最后几步是原生输出适配。网络、账号、会话调度、解码控制和音频焦点仍在 Kotlin 一侧。

[AudioTrack 也有低延迟模式](https://developer.android.com/reference/android/media/AudioTrack#PERFORMANCE_MODE_LOW_LATENCY)，优势是无需 JNI。选择 Oboe 的理由是把按音频设备节奏取样的工作从 JVM 调度中分开，并复用设备适配和延迟调优；不是因为 AudioTrack 过时，也不是为了支持旧版 OpenSL ES。相比裸 AAudio，Oboe 增加一项依赖，但不需要自行维护同等的设备差异处理。参照 [Oboe 指南](https://github.com/google/oboe/blob/1.11.2/docs/FullGuide.md) 和 [Android 低延迟建议](https://developer.android.com/games/sdk/oboe/low-latency-audio)。

1. **打开流。** 用户要求有声且会话在前台时申请媒体音频焦点，按真实用途声明媒体播放。请求低延迟、优先独占；系统只给共享时直接接受，若独占打开失败可重试共享。记录实际后端、采样率、声道、PCM 格式、每次硬件传输的帧数（burst）和缓冲大小。跟随设备自然采样率，若与源端 48 kHz 不同，在非实时路径做一次必要转换，不重复重采样。
2. **跨语言边界。** 在解码工作线程按块将有效 PCM 拷入预分配的单生产者、单消费者环形缓冲，随后归还解码器缓冲，不持有已释放的 MediaCodec 指针。回调按本次请求的帧数取样，不能假定每次恰好 480 帧；不足补静音并计数。回调不调用 JVM、不分配或释放内存、不加锁、不等待网络、不解码、不记录日志，也不关闭流。关闭和重新打开由串行控制端执行，回调退出后才能回收相关内存。
3. **分开调两种缓冲。** 上游 [PlayoutCushion](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/RemoteDesktopMedia/Sources/RemoteDesktopRender/AudioPlayer.swift) 初始 60 ms，断粮加 40 ms、最高 240 ms，平稳 30 秒后减 20 ms。它补偿的是网络抖动，不是设备缓冲。Android 用环形缓冲的目标水位承担这部分，不另叠加一份固定预缓冲；先比较 20、40、60 ms 三档。设备缓冲则以约两个 burst 为试验起点，按实际欠载（XRuns）调整。区分上游缺帧、PCM 不足和设备欠载，避免一处卡顿导致两边同时加深队列。
4. **保持同步。** 对照媒体时间戳、单调时钟与实际已播放的帧位置监测积压和漂移；不同流时钟换算到同一时间轴，不能直接比较音视频的原始 RTP 时间戳。过期内容不无限补播；静音、重新协商和断开时清空对应代次的旧数据。不能靠拖慢交互画面来掩盖蓝牙输出延迟。
5. **路由和焦点。** Android 16 处理设备切换引起的流断开；Android 17 还要注册路由变化回调，设备变更但配置相容时可能不断流。两类事件由同一个控制端去重，按实际配置决定是否重建。耳机拔出转外放默认静音，待用户确认；不要因音频失败重启视频或降低连接安全性。失去音频焦点时暂停，完全不可见时停流并释放焦点，返回前台按用户的静音意图重新申请；申请失败保持无声并显示原因。见[音频焦点](https://developer.android.com/media/optimize/audio-focus)和 [Android 17 后台音频限制](https://developer.android.com/about/versions/17/changes/bg-audio)。

### SRTP 的依赖决策

上游用 [SwiftSRTP 清单](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/SwiftSRTP/Package.swift)中的 Cisco libsrtp，要求 `AES_CM_256_HMAC_SHA1_80`，同时处理 RTP 和 RTCP。标准模式不需要这项依赖。高性能候选必须先过独立向量、序号回绕、乱序、重放拒绝、重新协商和设备吞吐测试。

- **首选验证上游锁定的 Cisco libsrtp。** Oboe 已使完整客户端需要 NDK，因而优先保持与上游一致的配置和窗口行为。以独立 JNI 边界对接，不让音频实时回调参与数据报处理；核对当前维护版本、许可、原生打包、分组开销和缓冲所有权后再决定发布版本。使用同一库不代表能直接移植 Swift 包装层。
- JVM 对照候选为 [Jitsi SRTP](https://github.com/jitsi/jitsi-srtp/tree/26eaf3d03146da41fd08100c539a08a166ab1e1f)，**不视为已经可用**。该版本 [基础上下文](https://github.com/jitsi/jitsi-srtp/blob/26eaf3d03146da41fd08100c539a08a166ab1e1f/src/main/java/org/jitsi/srtp/BaseSrtpCryptoContext.java)的重放窗口为 64，Marionette 包装层默认 2048；大突发乱序的接受行为可能不同。还需确认目标配置、Android 无本地加速时的路径、传递依赖与许可证。
- Oboe 与 SRTP 的选择相互独立；若没有满足验证要求的 SRTP 实现，暂不开放高性能。不能关闭重放检查、自创保护机制或把未加密媒体作为回落。

## 5. 并发、暂停与资源释放

| 数据类别 | 交付语义 | 过载策略 |
|---|---|---|
| UI 当前状态、光标位置 | 最新值有效；内容按会话及布局隔离 | 合并更新，不让光标移动引起整页重组 |
| 密码提示、会话选择、终止事件 | 持有到回答或取消；回答只消费一次 | UI 重建可重新展示同一个待答提示；不重发已提交的内容 |
| 按下、释放、文本提交、协议控制 | 有序且不得悄悄丢弃 | 移动事件可在相同按键状态内合并；队列超限停止接收新输入并安全清理，不跨越按键边界合并 |
| 标准模式矩形、高性能数据报 | 前者顺序解码，后者按有限乱序窗口重组 | 只合并可展示结果；视频超限标记不连续并恢复，音频丢弃已过播放期限的数据 |
| 批量文件 | 固定大小分片、按已排队字节背压 | 大文件不能长期阻塞输入；已经封装的加密记录不可重排。参考 [ARDOutbound](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDOutbound.swift) |

- 主线程仅呈现和收集输入，网络阻塞工作与认证、解压分开；解码器和音轨各有串行所有者。取消协程同时关闭底层套接字，避免读阻塞悬挂。正常断开先尽力释放远端按键，再终止队列、媒体及连接，清除本地状态。重复断开安全。
- 区分焦点丢失、Surface 暂失、应用不可见和进程终止。弹窗或旋转不等于断线；失焦应停止输入、释放按键。完全不可见时暂停音视频和剪贴板同步，不依赖后台常驻；恢复先校验连接、布局和解码上下文。旧连接已死才重拨，后台不消耗重试次数。
- [上游计时参数](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDSessionCore.swift)可作为起点：握手与首帧各有独立预算，通常各 20 秒；媒体应答后约 3 秒未收有效数据报与持续约 6 秒收到残帧须分别诊断；控制通道静默约 15 秒用于失联判断。等待对方授权、首次登录或唤醒另计。**静止桌面可能长时间无新视频帧**，不能只看帧率就重连。

## 6. 平台权限和可选扩展

- **发现与授权：** 保留系统 [NsdManager](https://developer.android.com/reference/android/net/nsd/NsdManager)，不用 API 34 起已弃用的 `resolveService`。Android 16 基线用 `discoverServices` 发现，再为选定服务注册 `registerServiceInfoCallback(NsdServiceInfo, …)`，跟踪多地址和网络变化。退出发现或会话时释放对应订阅。新 `DiscoveryRequest` 回调重载及选择器标志只在 API 37 或已确认 T 扩展 22 以上时使用，不假定所有 API 36 设备都有。
- **Android 17（目标 37）：** 按[局域网访问规则](https://developer.android.com/privacy-and-security/local-network-permission)，优先用 `FLAG_SHOW_PICKER` 让用户选择单台 Mac。只用系统返回的网络和获授权的地址连接，重连时检查服务授权并重新获取地址；保存服务标识而非依赖旧 IP。需要完整自绘附近列表或手动直连未单独授权的局域网地址时，按需申请 `ACCESS_LOCAL_NETWORK`。分别验证 TCP 和媒体 UDP，不扩大授权范围；拒绝后不循环申请，不显示为密码错误。
- **剪贴板：** 默认手动、仅前台有焦点时操作，先支持 UTF-8 文本。Mac 归档使用同步冲刷、未结束的 zlib 流，不能简单写一个完整压缩文件。区分通知、拉取与本地确认；限制大小、抑制回环；不通过剪贴板静默搬运文件。见[上游说明](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#clipboard)。
- **原生文件传输：** 用 Android [Storage Access Framework](https://developer.android.com/guide/topics/providers/document-provider) 取得用户选择的 URI，不申请全盘访问。先支持普通单文件，校验长度、名称、目录边界和取消结果；拒绝路径穿越、符号链接和未经支持的资源分叉，避免静默数据丢失。上传取消可能在 Mac 留下部分文件，必须提示。拖放还受加密指针事件能力限制。见[文件协议](https://github.com/TuringSoftware/Marionette/blob/854290c3f68b9f6e46e73fc097eb10842d10f0ac/Docs/protocol/apple-screen-sharing.md#file-transfer)。
- **SSH 与 VNC：** 如需扩展，隧道与 SFTP 分开授权，SSH 主机密钥变化必须阻断并重新核验。普通 VNC 独立凭据域，不接收 Mac 账户密码。两者都不改变原生 Apple 客户端的安全要求。
